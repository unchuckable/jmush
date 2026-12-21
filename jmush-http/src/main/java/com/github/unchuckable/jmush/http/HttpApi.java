package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.ParseTo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The HTTP API's state on a game ({@code db.extension(HttpApi.class)}): its settings, the players'
 * keys and the webhooks. Everything but the settings is the game thread's; the settings are fixed
 * at installation, so the listener's threads may read them.
 */
public final class HttpApi {

  /** A player's key: kept as its hash; the key itself only until a restart. */
  static final class Key {
    final DbRef player;
    final String hash;

    /** The key, or null once it's known only by its hash (after a restart). */
    String secret;

    /** Requests of this key not yet answered. */
    int open;

    Key(DbRef player, String hash, String secret) {
      this.player = player;
      this.hash = hash;
      this.secret = secret;
    }
  }

  /** A route: requests to it run {@code attribute} of {@code object}. */
  record Webhook(String method, String path, DbRef object, AttributeDefinition attribute) {}

  /** What starting a request came to: an HTTP error, or the running request. */
  record Started(int status, String message, ApiRequest request, long timeoutMillis) {
    static Started error(int status, String message) {
      return new Started(status, message, null, 0);
    }
  }

  private static final SecureRandom RANDOM = new SecureRandom();

  final long timeoutMillis;
  final boolean privilegedKeys;
  final int openRequests;
  private final Set<String> corsOrigins;

  private final Map<String, Key> byHash = new HashMap<>();
  private final Map<DbRef, Key> byPlayer = new HashMap<>();
  private final Map<String, Webhook> webhooks = new TreeMap<>();

  HttpApi(int timeoutSeconds, boolean privilegedKeys, int openRequests, String corsOrigins) {
    this.timeoutMillis = Math.max(1, timeoutSeconds) * 1000L;
    this.privilegedKeys = privilegedKeys;
    this.openRequests = Math.max(1, openRequests);
    this.corsOrigins =
        Set.of(corsOrigins.strip().isEmpty() ? new String[0] : corsOrigins.strip().split("\\s+"));
  }

  /** The game's API state. */
  public static HttpApi of(Database db) {
    HttpApi api = db.extension(HttpApi.class);
    if (api == null) {
      throw new IllegalStateException("the http module isn't installed");
    }
    return api;
  }

  /** Whether a browser on {@code origin} may call the API ({@code http_cors_origins}). */
  boolean allowsOrigin(String origin) {
    return corsOrigins.contains("*") || corsOrigins.contains(origin);
  }

  // --- keys ---

  /**
   * {@code player}'s key: the one it has, or a new one (replacing one known only by its hash, as
   * after a restart).
   */
  String key(DbRef player) {
    Key key = byPlayer.get(player);
    if (key != null && key.secret != null) {
      return key.secret;
    }
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    revoke(player);
    add(new Key(player, hash(secret), secret));
    return secret;
  }

  void add(Key key) {
    byHash.put(key.hash, key);
    byPlayer.put(key.player, key);
  }

  /** Forgets {@code player}'s key (its last connection closed). */
  void revoke(DbRef player) {
    Key key = byPlayer.remove(player);
    if (key != null) {
      byHash.remove(key.hash);
    }
  }

  /** Every key, for saving. */
  Collection<Key> keys() {
    return byPlayer.values();
  }

  void clearKeys() {
    byHash.clear();
    byPlayer.clear();
  }

  static String hash(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("no SHA-256", e);
    }
  }

  // --- webhooks ---

  /**
   * A webhook path as {@code @webhook} takes it: {@code where} or {@code /where/more}, of letters,
   * digits and {@code -._~}; normalized to start with one {@code /}. {@code null} if it isn't one.
   */
  static String path(String text) {
    String path = text.strip();
    if (path.startsWith("/")) {
      path = path.substring(1);
    }
    if (path.isEmpty() || path.endsWith("/") || path.contains("//")) {
      return null;
    }
    for (int i = 0; i < path.length(); i++) {
      char c = path.charAt(i);
      if (!(CLocale.isAlnum(c) || c == '-' || c == '.' || c == '_' || c == '~' || c == '/')) {
        return null;
      }
    }
    return "/" + path;
  }

  void addWebhook(Webhook hook) {
    webhooks.put(hook.method() + " " + hook.path(), hook);
  }

  /** Removes {@code path}'s webhooks (both methods); how many. */
  int removeWebhooks(String path) {
    int removed = 0;
    for (String method : List.of("GET", "POST")) {
      if (webhooks.remove(method + " " + path) != null) {
        removed++;
      }
    }
    return removed;
  }

  /** The webhooks, by path, GET before POST. */
  Collection<Webhook> webhooks() {
    return webhooks.values();
  }

  // --- requests ---

  /**
   * Starts a request, on the game thread: checks the route, the key, its player (still connected),
   * the key's open requests and the player's command quota, then runs the webhook's attribute as
   * the player's typed commands in a new request context.
   */
  Started start(Database db, String method, String path, String secret, Map<String, String> args) {
    Webhook hook = webhooks.get(method + " " + path);
    if (hook == null) {
      return Started.error(404, "no such webhook\n");
    }
    Key key = secret == null ? null : byHash.get(hash(secret));
    MushObject player = key == null ? null : db.get(key.player);
    if (!MushObject.isGood(player)
        || player.getType() != ObjectType.PLAYER
        || !player.hasFlag(Flag.CONNECTED)) {
      return Started.error(401, "unknown key\n");
    }
    if (key.open >= openRequests) {
      return Started.error(429, "too many open requests\n");
    }
    if (!db.connections().spendQuota(player)) {
      return Started.error(429, "command quota spent\n");
    }
    MushObject holder = db.get(hook.object());
    String code =
        MushObject.isGood(holder)
            ? AttributeAccess.getInherited(db, holder, hook.attribute()).text()
            : "";
    if (code.isEmpty()) {
      return Started.error(500, "the webhook has no code\n");
    }
    Map<String, String> filtered = new LinkedHashMap<>();
    args.forEach((name, value) -> filtered.putIfAbsent(clean(db, name), clean(db, value)));
    ApiRequest request =
        new ApiRequest(player.getDbRef(), db.config().outputLimit(), method, filtered, key);
    key.open++;
    // the code's commands run as if the player typed them, one after the other (split as the
    // queue splits a command list): evaluated once, unlike a queued think; what they queue
    // ($-commands' actions, @dolist, @wait) carries the request
    CommandProcessor processor = CommandProcessor.of(db);
    ParseTo commands = new ParseTo(code, db.config().spaceCompress());
    while (!commands.done()) {
      String command = commands.next(';', 0);
      if (command != null && !command.isEmpty()) {
        processor.process(player, player, true, command, List.of(), "", false, request);
      }
    }
    if (request.pending() == 0) {
      request.finish(); // nothing was queued: complete now
    }
    return new Started(200, "", request, timeoutMillis);
  }

  /** Request text as typed text: printable ASCII only, one LBUF at most. */
  private static String clean(Database db, String text) {
    String filtered = db.text().filterInput(text);
    return filtered.length() > Lbuf.MAX_LENGTH ? filtered.substring(0, Lbuf.MAX_LENGTH) : filtered;
  }
}

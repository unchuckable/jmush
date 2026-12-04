package com.github.unchuckable.jmush.oracle;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.TextRules;
import java.io.Closeable;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The oracle side of a corpus file's {@link OracleCorpus.World}: realizes it on a live server with
 * real commands, in the same order {@link OracleWorld#build} uses, evaluates cases as the right
 * player, and tears the world down again.
 *
 * <p><b>What it writes to the oracle's database:</b> things are created fresh ({@code
 * create(name,)} -- 3.0's {@code create()} needs at least two arguments; an empty cost is the
 * default), named {@code JmushFixture_<key>}, and {@code @destroy}ed on {@link #close}, followed by {@code
 * @dbck} (3.0's {@code @destroy} only marks a thing {@code GOING}; {@code @dbck} purges it). World
 * players are persistent ({@code JmushMortal} etc., created once with {@code @pcreate}, password
 * {@link OracleWorld#PLAYER_PASSWORD}) and reset -- teleported to Limbo (#0) and homed there,
 * attributes {@code @wipe}d, locks the world sets removed, parent and zone cleared, flags removed --
 * before and after each file. Rooms are
 * {@code @dig}ged and destroyed like things. Exits can't be teleported, so God is teleported into
 * each exit's source to {@code @open} it there, and back to Limbo afterwards; they're destroyed
 * like things. #1 is never modified beyond that.
 *
 * <p>Every setup and reset command's response is checked against the replies a successful command
 * gives, and anything else fails the recording, so a world that silently didn't take effect (or
 * wasn't cleaned up) can't produce fixtures. Only {@code @pcreate} goes unchecked: it fails
 * whenever the persistent player already exists, which {@code num()} then confirms.
 */
final class OracleWorldSession implements Closeable {

  /** Flags removed from world players on reset, besides any the world itself sets. */
  private static final List<String> RESET_FLAGS =
      List.of(
          "VISUAL",
          "INHERIT",
          "ROYALTY",
          "WIZARD",
          "TERSE",
          "DARK",
          "MYOPIC",
          "OPAQUE",
          "TRANSPARENT",
          "HALTED");

  /**
   * {@code command.c}'s {@code indiv_attraccess_nametab}: the {@code @set obj/attr=<keyword>} name
   * for each instance flag that can be set at all (fixtures use {@code AttributeFlag} names).
   * {@code hidden} and {@code wizard} need a wizard setter.
   */
  private static final Map<String, String> ATTRIBUTE_FLAG_KEYWORDS =
      Map.of(
          "MDARK", "hidden",
          "WIZARD", "wizard",
          "NOPROG", "no_command",
          "PRIVATE", "no_inherit",
          "NOPARSE", "no_parse",
          "VISUAL", "visual",
          "REGEXP", "regexp",
          "HTML", "html");

  /** {@code @dig}'s success reply. */
  private static final Pattern DUG = Pattern.compile(".* created with room number (\\d+)\\.");

  private final OracleClient god;
  private final OracleCorpus.World world;
  private final Map<String, OracleClient> players = new LinkedHashMap<>();
  private final Map<String, DbRef> refs = new LinkedHashMap<>();
  private final Set<String> playerFlags = new LinkedHashSet<>(RESET_FLAGS);
  private final Set<String> playerLockTypes = new LinkedHashSet<>();

  /** Objects the cases created, destroyed on {@link #close}. */
  private final Set<DbRef> created = new LinkedHashSet<>();

  private OracleWorld placeholders;

  private OracleWorldSession(OracleClient god, OracleCorpus.World world) {
    this.god = god;
    this.world = world;
  }

  static OracleWorldSession realize(OracleClient god, OracleCorpus.World world) throws IOException {
    OracleWorldSession session = new OracleWorldSession(god, world);
    try {
      session.setUp();
    } catch (IOException | RuntimeException e) {
      try {
        session.close();
      } catch (IOException | RuntimeException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw e;
    }
    return session;
  }

  private void setUp() throws IOException {
    checkZone();
    refs.put(OracleWorld.GOD, DbRef.of(1));
    if (world == null) {
      placeholders = new OracleWorld(refs);
      return;
    }
    Map<String, OracleCorpus.ObjectSpec> playerSpecs = OracleWorld.orEmpty(world.players);
    Map<String, OracleCorpus.ObjectSpec> roomSpecs = OracleWorld.orEmpty(world.rooms);
    Map<String, OracleCorpus.ObjectSpec> thingSpecs = OracleWorld.orEmpty(world.things);
    for (OracleCorpus.ObjectSpec spec : playerSpecs.values()) {
      for (String flag : OracleWorld.orEmpty(spec.flags)) {
        playerFlags.add(flag.toUpperCase(Locale.ROOT));
      }
      playerLockTypes.addAll(OracleWorld.orEmpty(spec.locks).keySet());
    }

    for (String key : playerSpecs.keySet()) {
      String name = OracleWorld.playerName(key);
      god.command("@pcreate " + name + "=" + OracleWorld.PLAYER_PASSWORD);
      DbRef ref = DbRef.parse(god.eval("num(*" + name + ")").trim());
      refs.put(key, ref);
      resetPlayer(key);
      OracleClient client = new OracleClient();
      players.put(key, client);
      client.loginPlayer(name, OracleWorld.PLAYER_PASSWORD);
    }
    for (String key : roomSpecs.keySet()) {
      String reply = god.command("@dig " + OracleWorld.objectName(key, roomSpecs.get(key))).trim();
      Matcher dug = DUG.matcher(reply);
      if (!dug.matches()) {
        throw new IOException("@dig failed for " + key + ": " + reply);
      }
      refs.put(key, DbRef.of(Integer.parseInt(dug.group(1))));
    }
    for (String key : thingSpecs.keySet()) {
      String result =
          god.eval("create(" + OracleWorld.objectName(key, thingSpecs.get(key)) + ",)").trim();
      if (!result.startsWith("#") || result.startsWith("#-")) {
        throw new IOException("create() failed for " + key + ": " + result);
      }
      refs.put(key, DbRef.parse(result));
    }
    Map<String, OracleCorpus.ObjectSpec> owned = new LinkedHashMap<>(roomSpecs);
    owned.putAll(thingSpecs);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : owned.entrySet()) {
      String owner = entry.getValue().owner;
      if (owner != null && !owner.equals(OracleWorld.GOD)) {
        expectOk(
            god.command("@chown " + ref(entry.getKey()) + "=" + ref(owner)),
            "@chown " + entry.getKey());
      }
    }
    Map<String, OracleCorpus.ObjectSpec> all = new LinkedHashMap<>(playerSpecs);
    all.putAll(roomSpecs);
    all.putAll(thingSpecs);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      // @chzone, before the flags: nothing a world sets is stripped then
      if (entry.getValue().zone != null) {
        String command = "@chzone " + ref(entry.getKey()) + "=" + ref(entry.getValue().zone);
        String reply = god.command(command).trim();
        if (!reply.equals("Zone changed.")) {
          throw new IOException("world setup step failed: " + command + " -> " + reply);
        }
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      for (String flag : OracleWorld.orEmpty(entry.getValue().flags)) {
        expectOk(
            god.command("@set " + ref(entry.getKey()) + "=" + flag),
            "@set " + entry.getKey() + "=" + flag);
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      if (entry.getValue().parent != null) {
        expectOk(
            god.command("@parent " + ref(entry.getKey()) + "=" + ref(entry.getValue().parent)),
            "@parent " + entry.getKey());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      if (entry.getValue().location != null) {
        expectTeleported(
            god.command("@tel " + ref(entry.getKey()) + "=" + ref(entry.getValue().location)),
            "@tel " + entry.getKey());
      }
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      if (entry.getValue().home != null) {
        expectOk(
            god.command("@link " + ref(entry.getKey()) + "=" + ref(entry.getValue().home)),
            "@link " + entry.getKey());
      }
    }
    Map<String, OracleCorpus.ObjectSpec> exitSpecs = OracleWorld.orEmpty(world.exits);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : exitSpecs.entrySet()) {
      openExit(entry.getKey(), entry.getValue());
    }
    if (!exitSpecs.isEmpty()) {
      moveGod(OracleWorld.LIMBO);
    }
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : exitSpecs.entrySet()) {
      String key = entry.getKey();
      OracleCorpus.ObjectSpec spec = entry.getValue();
      if (spec.owner != null && !spec.owner.equals(OracleWorld.GOD)) {
        expectOk(god.command("@chown " + ref(key) + "=" + ref(spec.owner)), "@chown " + key);
      }
      for (String flag : OracleWorld.orEmpty(spec.flags)) {
        expectOk(god.command("@set " + ref(key) + "=" + flag), "@set " + key + "=" + flag);
      }
      if (spec.parent != null) {
        expectOk(god.command("@parent " + ref(key) + "=" + ref(spec.parent)), "@parent " + key);
      }
    }
    all.putAll(exitSpecs);
    placeholders = new OracleWorld(refs);
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      for (OracleCorpus.AttributeSpec spec : OracleWorld.orEmpty(entry.getValue().attributes)) {
        String setter =
            OracleWorld.setter(
                spec, entry.getKey(), entry.getValue(), playerSpecs.containsKey(entry.getKey()));
        OracleClient client = client(setter);
        String text = spec.text == null ? "" : placeholders.substitute(spec.text);
        String target = ref(entry.getKey()).toString();
        expectOk(
            client.command("&" + spec.name + " " + target + "=" + text),
            "&" + spec.name + " on " + entry.getKey());
        for (String flag : OracleWorld.orEmpty(spec.flags)) {
          String keyword = ATTRIBUTE_FLAG_KEYWORDS.get(flag.toUpperCase(Locale.ROOT));
          if (keyword == null) {
            throw new IllegalArgumentException("attribute flag can't be set in 3.0: " + flag);
          }
          expectOk(
              client.command("@set " + target + "/" + spec.name + "=" + keyword),
              "@set " + entry.getKey() + "/" + spec.name + "=" + flag);
        }
      }
    }
    setMoney();
    resetOutsideState();
    runSetup();
    // after the attributes: a key can only name user attributes that exist (atr_str)
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry : all.entrySet()) {
      for (Map.Entry<String, String> lock :
          OracleWorld.orEmpty(entry.getValue().locks).entrySet()) {
        OracleClient client =
            client(
                OracleWorld.ownerKey(
                    entry.getKey(), entry.getValue(), playerSpecs.containsKey(entry.getKey())));
        String command =
            "@lock/"
                + lock.getKey()
                + " "
                + ref(entry.getKey())
                + "="
                + placeholders.substitute(lock.getValue());
        String reply = client.command(command).trim();
        if (!reply.equals("Locked.")) {
          throw new IOException("world setup step failed: " + command + " -> " + reply);
        }
      }
    }
  }

  /**
   * Opens exit {@code key} in its source: God goes there ({@code @open} works only in the player's
   * location), opens and links it, and the new exit, first in the source's list, is looked up with
   * {@code exit()}.
   */
  private void openExit(String key, OracleCorpus.ObjectSpec spec) throws IOException {
    if (spec.source == null || spec.location != null || spec.home != null) {
      throw new IllegalArgumentException(
          "an exit has a source (and maybe a destination), no location or home: " + key);
    }
    DbRef source = ref(spec.source);
    moveGod(source);
    String name = OracleWorld.objectName(key, spec);
    String command = "@open " + name;
    String expected = "Opened.";
    if (spec.destination != null) {
      command += "=" + ref(spec.destination);
      expected += "\nLinked.";
    }
    String reply = god.command(command).trim().replace("\r\n", "\n");
    if (!reply.equals(expected)) {
      throw new IOException("world setup step failed: " + command + " -> " + reply);
    }
    String exit = god.eval("exit(" + source + ")").trim();
    String exitName = god.eval("name(" + exit + ")").trim();
    String typed = TextRules.COMPATIBLE.filterInput(name);
    if (!exitName.equals(typed.split(";", -1)[0].strip())) {
      throw new IOException("can't find the new exit " + key + ": " + exit + " " + exitName);
    }
    refs.put(key, DbRef.parse(exit));
  }

  /**
   * Teleports God to {@code where}; {@code @tel me} answers with a look at the new room, so the
   * move is checked with {@code loc(me)} instead.
   */
  private void moveGod(DbRef where) throws IOException {
    god.command("@tel me=" + where);
    String location = god.eval("loc(me)").trim();
    if (!location.equals(where.toString())) {
      throw new IOException("can't teleport God to " + where + ": in " + location);
    }
  }

  /**
   * Evaluates {@code input} as world player {@code as} (God if {@code null}), normalized. Stacks
   * and x-variables outlive commands on the oracle, so God and every world object start each case
   * without any (jmush builds a fresh world per case).
   */
  String eval(String as, String input) throws IOException {
    clearTransientState();
    OracleClient client = client(as == null ? OracleWorld.GOD : as);
    return placeholders.normalize(client.eval(placeholders.substitute(input)));
  }

  /**
   * Runs a command case: every viewer's pending output is discarded, then {@code as} (God if {@code
   * null}) types each command, and every viewer's output is collected; finally God thinks {@code
   * check}, if given. Returns {@link OracleWorld#transcript}, normalized.
   */
  String commands(String as, List<String> commands, String check) throws IOException {
    clearTransientState();
    String actor = as == null ? OracleWorld.GOD : as;
    Set<DbRef> before = allObjects();
    List<String> viewers = OracleWorld.viewerKeys(world, actor);
    for (String viewer : viewers) {
      client(viewer).drain();
    }
    List<Map<String, String>> received = new ArrayList<>();
    for (String command : commands) {
      Map<String, String> block = new LinkedHashMap<>();
      String typed = placeholders.substitute(command);
      String reply = client(actor).command(typed);
      // what the command queued runs before anyone's output is collected
      settleQueue();
      block.put(actor, placeholders.normalize(chomp(reply + client(actor).drain())));
      for (String viewer : viewers) {
        if (!viewer.equals(actor)) {
          block.put(viewer, placeholders.normalize(chomp(client(viewer).drain())));
        }
      }
      received.add(block);
    }
    String checked =
        check == null ? null : placeholders.normalize(god.eval(placeholders.substitute(check)));
    // nothing stays queued (a semaphore wait) into the next case; before the next reset, which
    // wipes the semaphore counts this leaves
    god.command("@halt/all");
    Set<Integer> made = new LinkedHashSet<>();
    for (DbRef ref : allObjects()) {
      if (!before.contains(ref)) {
        created.add(ref);
        made.add(ref.number());
      }
    }
    return OracleWorld.normalizeCreated(
        OracleWorld.transcript(commands, received, checked), made::contains);
  }

  /**
   * Waits until the oracle's queue has nothing left to run: no player, object or wait entries and
   * no semaphore waits with a timeout ({@code @ps/all} as God; what God receives meanwhile stays
   * for God's drain).
   */
  private void settleQueue() throws IOException {
    long deadline = System.nanoTime() + QUEUE_SETTLE_MILLIS * 1_000_000L;
    while (true) {
      String ps = god.command("@ps/all");
      if (queueSettled(ps)) {
        return;
      }
      if (System.nanoTime() - deadline > 0) {
        throw new IOException("the oracle's queue didn't empty: " + ps);
      }
      try {
        Thread.sleep(QUEUE_POLL_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted waiting for the oracle's queue", e);
      }
    }
  }

  /** Whether an {@code @ps/all} listing shows nothing that will still run by itself. */
  static boolean queueSettled(String ps) {
    for (String line : ps.lines().toList()) {
      if (TIMED_SEMAPHORE.matcher(line).find()) {
        return false;
      }
      if (line.startsWith("Totals:")) {
        return QUEUE_IDLE.matcher(line).find();
      }
    }
    return false;
  }

  private static final long QUEUE_SETTLE_MILLIS = 15_000;
  private static final long QUEUE_POLL_MILLIS = 100;
  private static final java.util.regex.Pattern TIMED_SEMAPHORE =
      java.util.regex.Pattern.compile("^\\[#\\d+/-?\\d+\\] ");
  private static final java.util.regex.Pattern QUEUE_IDLE =
      java.util.regex.Pattern.compile(
          "Player\\.\\.\\.0/0\\S*  Object\\.\\.\\.0/0\\S*  Wait\\.\\.\\.0/0");

  /** Drops the CRLF ending the last line of raw output. */
  private static String chomp(String raw) {
    return raw.endsWith("\r\n") ? raw.substring(0, raw.length() - 2) : raw;
  }

  /** {@code empty()} and {@code clearvars()} for God and each world object, checked to be quiet. */
  private void clearTransientState() throws IOException {
    String structures =
        "[null(iter(linstances(),destruct(##)))][null(iter(lstructures(),unstructure(##)))]";
    StringBuilder clear = new StringBuilder("[empty(me)][clearvars()]").append(structures);
    for (DbRef ref : refs.values()) {
      if (!ref.equals(DbRef.of(1))) {
        clear
            .append("[empty(")
            .append(ref)
            .append(")][objeval(")
            .append(ref)
            .append(",[clearvars()]")
            .append(structures)
            .append(")]");
      }
    }
    String reply = god.eval(clear.toString());
    if (!reply.isEmpty()) {
      throw new IOException("clearing stacks and variables replied: " + reply);
    }
  }

  private OracleClient client(String key) {
    if (key.equals(OracleWorld.GOD)) {
      return god;
    }
    OracleClient client = players.get(key);
    if (client == null) {
      throw new IllegalArgumentException("not a world player: " + key);
    }
    return client;
  }

  private DbRef ref(String key) {
    DbRef ref = refs.get(key);
    if (ref == null) {
      throw new IllegalArgumentException("unknown world object: " + key);
    }
    return ref;
  }

  /**
   * The world's {@code godReset} commands typed by God, then its {@code playerReset} commands by
   * each world player; their output, and whatever they make others receive, is discarded.
   */
  private void resetOutsideState() throws IOException {
    List<String> playerCommands = OracleWorld.orEmpty(world.playerReset);
    List<String> godCommands = OracleWorld.orEmpty(world.godReset);
    if (playerCommands.isEmpty() && godCommands.isEmpty()) {
      return;
    }
    // God's first: they can remove what the players' commands would otherwise empty out
    for (String command : godCommands) {
      god.command(command);
    }
    for (OracleClient client : players.values()) {
      for (String command : playerCommands) {
        client.command(command);
      }
    }
    for (OracleClient client : players.values()) {
      client.drain();
    }
    god.drain();
  }

  /** The world's {@code setup} commands; what anyone receives from them is discarded. */
  private void runSetup() throws IOException {
    List<OracleCorpus.SetupCommand> setup = OracleWorld.orEmpty(world.setup);
    if (setup.isEmpty()) {
      return;
    }
    for (OracleCorpus.SetupCommand step : setup) {
      client(step.as == null ? OracleWorld.GOD : step.as)
          .command(placeholders.substitute(step.command));
      settleQueue();
    }
    for (OracleClient client : players.values()) {
      client.drain();
    }
    god.drain();
  }

  private void resetPlayer(String key) throws IOException {
    String name = OracleWorld.playerName(key);
    // QUIET first: it silences the confirmations the steps below check for
    String unquiet = chomp(god.command("@set *" + name + "=!QUIET"));
    if (!unquiet.isEmpty() && !unquiet.equals("Cleared.")) {
      throw new IOException("world reset step failed: @set " + name + "=!QUIET -> " + unquiet);
    }
    // back to Limbo and homed there; teleporting also puts the player first in Limbo's contents
    expectTeleported(god.command("@tel *" + name + "=#0"), "@tel " + name + " to Limbo");
    expectOk(god.command("@link *" + name + "=#0"), "@link " + name + " to Limbo");
    expectReply(
        god.command("@wipe *" + name), "@wipe " + name, "Wiped.", "No matching attributes.");
    // @wipe leaves locks alone (lock attributes aren't Set_attr-able), so unlock what worlds set
    for (String lockType : playerLockTypes) {
      expectReply(
          god.command("@unlock/" + lockType + " *" + name),
          "@unlock/" + lockType + " " + name,
          "Unlocked.");
    }
    expectReply(god.command("@parent *" + name + "="), "@parent " + name, "Parent cleared.");
    expectReply(god.command("@chzone *" + name + "="), "@chzone " + name, "Zone changed.");
    for (String flag : playerFlags) {
      expectReply(
          god.command("@set *" + name + "=!" + flag), "@set " + name + "=!" + flag, "Cleared.");
    }
  }

  /**
   * Gives each world player its pennies ({@code give} by God, which may take money too). Last in
   * the setup: {@code @chown} charges the new owner, and a wizard's money doesn't change.
   */
  private void setMoney() throws IOException {
    for (Map.Entry<String, OracleCorpus.ObjectSpec> entry :
        OracleWorld.orEmpty(world.players).entrySet()) {
      String name = OracleWorld.playerName(entry.getKey());
      int money = OracleWorld.playerMoney(entry.getValue());
      boolean wizard = OracleWorld.orEmpty(entry.getValue().flags).contains("WIZARD");
      if (wizard) {
        expectReply(
            god.command("@set *" + name + "=!WIZARD"), "@set " + name + "=!WIZARD", "Cleared.");
      }
      int have = Integer.parseInt(god.eval("money(*" + name + ")").trim());
      if (have != money) {
        god.command("give/quiet *" + name + "=" + (money - have));
      }
      String now = god.eval("money(*" + name + ")").trim();
      if (wizard) {
        expectOk(god.command("@set *" + name + "=WIZARD"), "@set " + name + "=WIZARD");
      }
      if (!now.equals(Integer.toString(money))) {
        throw new IOException("can't give " + name + " " + money + " pennies: has " + now);
      }
    }
  }

  /**
   * Every object's dbref: {@code search(type=...)} as God for each type (a bare {@code search()}
   * leaves other players' objects out).
   */
  private Set<DbRef> allObjects() throws IOException {
    Set<DbRef> all = new LinkedHashSet<>();
    for (String type : List.of("player", "room", "exit", "thing")) {
      for (String word : god.eval("search(type=" + type + ")").trim().split(" ")) {
        if (!word.isEmpty()) {
          all.add(DbRef.parse(word));
        }
      }
    }
    return all;
  }

  /**
   * Fails unless the oracle formats times in {@link OracleWorld#ORACLE_ZONE}, which jmush's side of
   * the corpus assumes: {@code convsecs()} of a summer and a winter instant, against Java's.
   */
  private void checkZone() throws IOException {
    for (long secs : new long[] {1704110400L, 1719835200L}) {
      String oracle = god.eval("convsecs(" + secs + ")").trim();
      String expected =
          DateTimeFormatter.ofPattern("EEE MMM ppd HH:mm:ss yyyy", Locale.ROOT)
              .format(Instant.ofEpochSecond(secs).atZone(OracleWorld.ORACLE_ZONE));
      if (!oracle.equals(expected)) {
        throw new IOException(
            "the oracle's time zone isn't "
                + OracleWorld.ORACLE_ZONE
                + ": convsecs("
                + secs
                + ") is "
                + oracle
                + ", expected "
                + expected
                + " -- update OracleWorld.ORACLE_ZONE");
      }
    }
  }

  /** Fails unless {@code response} is only the success reply of a setup command. */
  private static void expectOk(String response, String what) throws IOException {
    // setting PUPPET (or a @listen) makes an object a hearer, which C announces first
    String trimmed = response.trim().replaceFirst("^[^\r\n]* is now listening\\.\r?\n", "");
    if (!(trimmed.equals("Set.")
        || trimmed.equals("Parent set.")
        || trimmed.startsWith("Owner changed")
        || trimmed.equals("Home set.")
        || trimmed.equals("Dropto set.")
        || trimmed.equals("Flag set."))) {
      throw new IOException("world setup step failed: " + what + " -> " + response);
    }
  }

  /** Fails unless the last line of {@code response} is one of the {@code accepted} replies. */
  private static void expectReply(String response, String what, String... accepted)
      throws IOException {
    List<String> lines = response.trim().lines().toList();
    String last = lines.isEmpty() ? "" : lines.get(lines.size() - 1);
    if (!List.of(accepted).contains(last)) {
      throw new IOException("world reset step failed: " + what + " -> " + response);
    }
  }

  /** Fails unless {@code response} is {@code @tel}'s success: departure notices, then this. */
  private static void expectTeleported(String response, String what) throws IOException {
    List<String> lines = response.trim().lines().toList();
    boolean ok = !lines.isEmpty() && lines.get(lines.size() - 1).equals("Teleported.");
    for (int i = 0; ok && i < lines.size() - 1; i++) {
      // what God overhears of the move: "X has left.", "X has arrived.", a world room's
      // @oxleave/@oxenter -- all about a world player
      String line = lines.get(i);
      ok =
          line.endsWith(" has left.") || line.endsWith(" has arrived.") || line.startsWith("Jmush");
    }
    if (!ok) {
      throw new IOException("world setup step failed: " + what + " -> " + response);
    }
  }

  /** One teardown step, run whatever the ones before it did. */
  @FunctionalInterface
  private interface Step {
    void run() throws IOException;
  }

  /**
   * Resets the world players, destroys the world's objects and logs the players out. Every step is
   * attempted even if earlier ones failed, every player connection is closed, and the first failure
   * is thrown with the later ones suppressed.
   */
  @Override
  public void close() throws IOException {
    List<Exception> failures = new ArrayList<>();
    if (world != null) {
      attempt(failures, this::resetOutsideState);
      // players first, out of the world's rooms before those go
      for (String key : OracleWorld.orEmpty(world.players).keySet()) {
        attempt(failures, () -> resetPlayer(key));
      }
      for (DbRef ref : created) {
        attempt(failures, () -> god.command("@destroy/override/instant " + ref));
      }
      List<String> destroyed = new ArrayList<>(OracleWorld.orEmpty(world.exits).keySet());
      destroyed.addAll(OracleWorld.orEmpty(world.things).keySet());
      destroyed.addAll(OracleWorld.orEmpty(world.rooms).keySet());
      for (String key : destroyed) {
        DbRef ref = refs.get(key);
        if (ref != null) {
          attempt(failures, () -> god.command("@destroy " + ref));
        }
      }
      // 3.0's @destroy only marks a thing GOING; @dbck purges GOING objects right away, so
      // nothing lingers in #1's inventory for later files' lcon()/inventory-style cases
      attempt(failures, () -> god.command("@dbck"));
    }
    for (OracleClient client : players.values()) {
      attempt(failures, client::quit);
      attempt(failures, client::close);
    }
    if (!failures.isEmpty()) {
      IOException first =
          failures.get(0) instanceof IOException io
              ? io
              : new IOException("world teardown failed", failures.get(0));
      for (Exception later : failures.subList(1, failures.size())) {
        first.addSuppressed(later);
      }
      throw first;
    }
  }

  private static void attempt(List<Exception> failures, Step step) {
    try {
      step.run();
    } catch (IOException | RuntimeException e) {
      failures.add(e);
    }
  }
}

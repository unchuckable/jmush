package com.github.unchuckable.jmush.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.module.HttpRoute;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.HttpListener;
import com.github.unchuckable.jmush.net.TextFiles;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The HTTP API end to end: a server with the module, players on sockets, requests over HTTP. */
class HttpModuleTest {

  @TempDir Path dir;

  private final HttpClient client = HttpClient.newHttpClient();
  private final List<Socket> sockets = new ArrayList<>();
  private GameServer server;
  private HttpListener http;
  private Thread thread;
  private int port;

  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{43}");

  /** A game with the module, a mortal Alice, and God's webhooks. */
  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    Database db = new Database(config);
    Players.makeMinimal(db);
    MushObject alice = Players.create(db, "Alice", "secret", false, m -> {});
    alice.setPennies(1000); // for the queue deposits of what the webhooks queue
    Locations.move(db, alice, Players.startRoom(db));
    Game game = Game.assemble(db, List.of(new HttpModule()));
    MushObject god = db.get(Database.GOD);
    for (String line :
        List.of(
            "@create Hooks",
            "&whoami hooks=think %n at [loc(me)] [httpmethod()]",
            "&args hooks=think [httpmethod()]:[httparg(name)]:[httparg(N)]:[httparg(missing)]",
            "&dolist hooks=@dolist a b=think ##;@wait 0=think last",
            "&wait hooks=think now;@wait 3=think later",
            "&doing hooks=@doing hello",
            "&color hooks=think [ansi(r,red)]",
            "&dollar hooks=+hello;think typed",
            "@create Greeter",
            "&cmd greeter=$+hello:@pemit %#=hello %n",
            "@set greeter=commands",
            "drop greeter",
            "@webhook/add dollar=hooks/dollar",
            "@webhook/add whoami=hooks/whoami",
            "@webhook/add /args=hooks/args",
            "@webhook/post args=hooks/args",
            "@webhook/add dolist=hooks/dolist",
            "@webhook/add wait=hooks/wait",
            "@webhook/add doing=hooks/doing",
            "@webhook/add color=hooks/color")) {
      game.processor().typed(god, line);
    }
    server = new GameServer(game.processor(), TextFiles.none());
    port = server.bind(new InetSocketAddress("127.0.0.1", 0));
    http = HttpListener.start(new InetSocketAddress("127.0.0.1", 0), server);
    for (Map.Entry<String, HttpRoute> route : game.modules().httpRoutes().entrySet()) {
      HttpRoute handler = route.getValue();
      http.route(route.getKey(), exchange -> handler.handle(exchange, server));
    }
    thread =
        new Thread(
            () -> {
              try {
                server.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    thread.start();
  }

  @AfterEach
  void stop() throws Exception {
    for (Socket s : sockets) {
      s.close();
    }
    if (http != null) {
      http.stop();
    }
    if (server != null) {
      server.shutdown();
      thread.join(5000);
    }
  }

  private static final AtomicInteger SENTINELS = new AtomicInteger();

  /** A telnet-less connection, logged in. */
  private final class Client {
    final Socket socket;
    final InputStream in;
    final OutputStream out;
    private final StringBuilder pending = new StringBuilder();

    Client(String name, String password) throws IOException {
      socket = new Socket("127.0.0.1", port);
      sockets.add(socket);
      socket.setSoTimeout(5000);
      in = socket.getInputStream();
      out = socket.getOutputStream();
      send("connect " + name + " " + password);
      sync();
    }

    void send(String line) throws IOException {
      out.write((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
    }

    String readUntil(String marker) throws IOException {
      byte[] buf = new byte[4096];
      while (pending.indexOf(marker) < 0) {
        int n = in.read(buf);
        if (n < 0) {
          throw new IOException("closed before " + marker + "; got: " + pending);
        }
        pending.append(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
      }
      int end = pending.indexOf(marker) + marker.length();
      String result = pending.substring(0, end);
      pending.delete(0, end);
      return result;
    }

    /** Everything received until a think sentinel comes back, without it. */
    String sync() throws IOException {
      String marker = "SYNC-" + SENTINELS.incrementAndGet() + "\r\n";
      send("think " + marker.strip());
      String got = readUntil(marker);
      return got.substring(0, got.length() - marker.length());
    }

    String command(String line) throws IOException {
      send(line);
      return sync();
    }

    String key() throws IOException {
      Matcher m = KEY.matcher(command("think apikey()"));
      assertTrue(m.find(), "no key");
      return m.group();
    }
  }

  private HttpResponse<String> get(String path, String key) throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
    if (key != null) {
      request.header("Authorization", "Bearer " + key);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> post(String path, String key, String type, String body)
      throws Exception {
    return client.send(
        HttpRequest.newBuilder(uri(path))
            .header("Authorization", "Bearer " + key)
            .header("Content-Type", type)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> options(String origin) throws Exception {
    return client.send(
        HttpRequest.newBuilder(uri("/api/whoami"))
            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
            .header("Origin", origin)
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + http.port() + path);
  }

  @Test
  void aWebhookRunsAsThePlayerAndAnswersWithWhatItWasTold() throws Exception {
    start("");
    Client alice = new Client("Alice", "secret");
    String key = alice.key();
    assertEquals(key, alice.key()); // the same key again
    HttpResponse<String> answer = get("/api/whoami", key);
    assertEquals(200, answer.statusCode());
    assertEquals("Alice at #0 GET\r\n", answer.body());
    assertTrue(answer.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
    assertEquals("", alice.sync()); // diverted: the connection saw nothing
  }

  @Test
  void argumentsComeFromTheQueryAFormOrJson() throws Exception {
    start("");
    String key = new Client("Alice", "secret").key();
    assertEquals("GET:Bob:x%y:\r\n", get("/api/args?NAME=Bob&n=x%25y", key).body());
    // evaluated once, as typed: request data stays text
    assertEquals("GET:[add(1,2)]%#::\r\n", get("/api/args?name=%5Badd(1,2)%5D%25%23", key).body());
    assertEquals(
        "POST:Carol:1:\r\n",
        post("/api/args", key, "application/x-www-form-urlencoded", "name=Carol&n=1").body());
    // the query's name comes first
    assertEquals(
        "POST:Dave:[1,2]:\r\n",
        post("/api/args?name=Dave", key, "application/json", "{\"name\":\"x\",\"n\": [1,2]}")
            .body());
    assertEquals(
        "POST:Eve:1:\r\n",
        post("/api/args", key, "application/json; charset=utf-8", "{\"Name\":\"Eve\",\"n\":true}")
            .body());
    assertEquals(400, post("/api/args", key, "application/json", "{\"name\":").statusCode());
    assertEquals(415, post("/api/args", key, "text/plain", "hello").statusCode());
  }

  @Test
  void theAnswerWaitsForEverythingTheRequestQueued() throws Exception {
    start("");
    String key = new Client("Alice", "secret").key();
    assertEquals("a\r\nb\r\nlast\r\n", get("/api/dolist", key).body());
    assertEquals("red\r\n", get("/api/color", key).body()); // ANSI stripped
    // the code is typed: a $-command's action is queued, and waited for
    assertEquals("typed\r\nhello Alice\r\n", get("/api/dollar", key).body());
  }

  @Test
  void aRequestPastTheTimeoutGets504AndItsLaterOutputGoesToThePlayer() throws Exception {
    start("http_timeout 1\n");
    Client alice = new Client("Alice", "secret");
    String key = alice.key();
    long begin = System.nanoTime();
    assertEquals(504, get("/api/wait", key).statusCode());
    assertTrue(System.nanoTime() - begin < 3_000_000_000L);
    assertEquals("later\r\n", alice.readUntil("later\r\n"));
  }

  @Test
  void commandsNeedingAConnectionAreRefused() throws Exception {
    start("");
    String key = new Client("Alice", "secret").key();
    assertEquals("Sorry, that needs a connection.\r\n", get("/api/doing", key).body());
  }

  @Test
  void refusals() throws Exception {
    start("");
    Client alice = new Client("Alice", "secret");
    String key = alice.key();
    assertEquals(401, get("/api/whoami", null).statusCode());
    assertEquals(
        "Bearer", get("/api/whoami", null).headers().firstValue("WWW-Authenticate").orElse(""));
    assertEquals(401, get("/api/whoami", "x".repeat(43)).statusCode());
    assertEquals(404, get("/api/nothing", key).statusCode());
    assertEquals(404, post("/api/whoami", key, "text/plain", "").statusCode()); // GET only
    HttpResponse<String> put =
        client.send(
            HttpRequest.newBuilder(uri("/api/whoami"))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(405, put.statusCode());
    // the key dies with the player's last connection
    alice.socket.close();
    int status = 0;
    for (int i = 0; i < 50 && status != 401; i++) {
      Thread.sleep(100);
      status = get("/api/whoami", key).statusCode();
    }
    assertEquals(401, status);
  }

  @Test
  void keysOnlyForConnectedMortalsTypingThemselves() throws Exception {
    start("");
    Client wizard = new Client("Wizard", "potrzebie");
    assertEquals("#-1 PERMISSION DENIED\r\n", wizard.command("think apikey()"));
    Client alice = new Client("Alice", "secret");
    // evaluated by Alice's thing: not a player
    alice.command("@create Box");
    alice.command("&k box=[apikey()]");
    assertEquals("#-1 PERMISSION DENIED\r\n", alice.command("think u(box/k)"));
    // run as Alice, but caused by the wizard
    wizard.command("@force *Alice=think apikey()");
    alice.readUntil("#-1 PERMISSION DENIED\r\n");
  }

  @Test
  void privilegedKeysWhenAllowed() throws Exception {
    start("http_privileged_keys yes\n");
    assertTrue(KEY.matcher(new Client("Wizard", "potrzebie").command("think apikey()")).find());
  }

  @Test
  void corsForTheConfiguredOrigins() throws Exception {
    start("http_cors_origins https://app.example\n");
    String key = new Client("Alice", "secret").key();
    HttpResponse<String> preflight = options("https://app.example");
    assertEquals(204, preflight.statusCode());
    assertEquals(
        "https://app.example",
        preflight.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    assertEquals(
        "Authorization, Content-Type",
        preflight.headers().firstValue("Access-Control-Allow-Headers").orElse(""));
    assertEquals(403, options("https://evil.example").statusCode());
    HttpResponse<String> answer =
        client.send(
            HttpRequest.newBuilder(uri("/api/whoami"))
                .header("Origin", "https://app.example")
                .header("Authorization", "Bearer " + key)
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(
        "https://app.example",
        answer.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
  }

  @Test
  void webhooksAreListedAndDeleted() throws Exception {
    start("");
    Client wizard = new Client("Wizard", "potrzebie");
    String list = wizard.command("@webhook/list");
    assertTrue(list.contains("GET /api/args -> #"), list);
    assertTrue(list.contains("POST /api/args -> #"), list);
    assertEquals("Webhook deleted.\r\n", wizard.command("@webhook/delete args"));
    assertEquals("No such webhook.\r\n", wizard.command("@webhook/delete args"));
    assertEquals("Bad webhook path.\r\n", wizard.command("@webhook/add a//b=me/x"));
    assertEquals("No such attribute.\r\n", wizard.command("@webhook/add a=me"));
    Client alice = new Client("Alice", "secret");
    assertTrue(alice.command("@webhook").contains("Permission denied."));
  }
}

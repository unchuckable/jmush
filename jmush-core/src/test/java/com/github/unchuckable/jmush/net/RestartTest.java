package com.github.unchuckable.jmush.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Connections.TextFile;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.module.CrashModule;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.module.ScriptLanguage;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import com.github.unchuckable.jmush.relay.Endpoint;
import com.github.unchuckable.jmush.relay.Frames;
import com.github.unchuckable.jmush.relay.Handshake;
import com.github.unchuckable.jmush.relay.Relay;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @restart} behind a {@link Relay}: one server after another on the same database, the
 * clients' sockets staying open throughout.
 */
class RestartTest {

  private static final byte[] SECRET = "a secret for the test".getBytes(StandardCharsets.US_ASCII);

  @TempDir Path dir;

  private Link link;
  private Set<PosixFilePermission> restartFileMode;

  private Relay relay;
  private Thread relayThread;
  private int port;
  private GameServer server;
  private Thread serverThread;
  private Database db;
  private Game game;
  private Persistence persistence;
  private final List<Socket> sockets = new ArrayList<>();
  private List<MushModule> modules = List.of(new CrashModule());

  @BeforeEach
  void startRelay() throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), "output_limit 16384\n");
    link = new Link();
    relay = relay(link.port(), SECRET).heartbeat(200, 1500);
    port = relay.port();
    relayThread = start(relay::run);
  }

  private static Relay relay(int serverPort, byte[] secret) throws IOException {
    return new Relay(
        new InetSocketAddress("127.0.0.1", 0), new Endpoint("127.0.0.1", serverPort), secret);
  }

  private interface Body {
    void run() throws IOException;
  }

  private static Thread start(Body body) {
    Thread thread =
        new Thread(
            () -> {
              try {
                body.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    thread.start();
    return thread;
  }

  /** What {@code Main} does, without a port of its own. */
  private void startServer() throws IOException {
    startServer(Clock.systemDefaultZone());
  }

  private void startServer(String conf) throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), conf);
    startServer();
  }

  private void startServer(Clock clock) throws IOException {
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    db = new Database(config);
    db.setClock(clock);
    persistence = new Persistence(db, new SqliteStore(dir.resolve("jmush.db")));
    if (!persistence.load()) {
      Players.makeMinimal(db);
    }
    Optional<RestartState> state = RestartState.take(dir.resolve("restart"));
    state.ifPresent(s -> s.markConnected(db));
    game = Game.assemble(db, modules);
    db.setDumps(persistence);
    server =
        new GameServer(
            game.processor(),
            TextFiles.none()
                .with(TextFile.CONNECT, "CONNECT SCREEN\n")
                .with(TextFile.QUIT, "BYE\n"));
    state.ifPresent(server::restore);
    server.relay.heartbeat = 200;
    server.relay.silence = 1500;
    link.server = server.bindRelay(new InetSocketAddress("127.0.0.1", 0), SECRET);
    serverThread = start(server::run);
  }

  /** Waits for the server to end after {@code @restart}, as {@code Main} does. */
  private void endServer() throws Exception {
    serverThread.join(10_000);
    assertFalse(serverThread.isAlive());
    assertTrue(persistence.dump());
    server.handedOver().orElseThrow().write(dir.resolve("restart"));
    restartFileMode = Files.getPosixFilePermissions(dir.resolve("restart"));
  }

  @AfterEach
  void stop() throws Exception {
    for (Socket s : sockets) {
      s.close();
    }
    if (server != null) {
      server.shutdown();
      serverThread.join(10_000);
    }
    relay.stop();
    relayThread.join(10_000);
    link.close();
  }

  /** The network between relay and server: every server gets a new port behind the same one. */
  private static final class Link {
    final ServerSocket listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    final List<Socket> open = new CopyOnWriteArrayList<>();

    /** Connections from before it was set pass nothing on, but stay open. */
    final AtomicInteger generation = new AtomicInteger();

    volatile int server;

    Link() throws IOException {
      daemon(
          () -> {
            while (true) {
              Socket in = listener.accept();
              open.add(in);
              try {
                // small buffers, so a slow client is felt by the server
                in.setSendBufferSize(65536);
                Socket out = new Socket();
                out.setReceiveBufferSize(65536);
                out.connect(new InetSocketAddress("127.0.0.1", server));
                open.add(out);
                int mine = generation.get();
                daemon(() -> pump(in, out, mine));
                daemon(() -> pump(out, in, mine));
              } catch (IOException e) {
                in.close();
              }
            }
          });
    }

    private static void daemon(Body body) {
      Thread thread =
          new Thread(
              () -> {
                try {
                  body.run();
                } catch (IOException e) {
                  // a connection or the test has ended
                }
              });
      thread.setDaemon(true);
      thread.start();
    }

    private void pump(Socket from, Socket to, int mine) throws IOException {
      byte[] buffer = new byte[8192];
      try {
        for (int n; (n = from.getInputStream().read(buffer)) >= 0; ) {
          if (generation.get() == mine) {
            to.getOutputStream().write(buffer, 0, n);
          }
        }
        if (generation.get() == mine) {
          to.shutdownOutput();
        }
      } catch (IOException e) {
        // one side was reset: so is the other
        if (generation.get() == mine) {
          from.close();
          to.close();
        }
      }
    }

    int port() {
      return listener.getLocalPort();
    }

    void cut() throws IOException {
      for (Socket s : open) {
        s.close();
      }
      open.clear();
    }

    void close() throws IOException {
      listener.close();
      cut();
    }
  }

  private final class Client {
    final Socket socket;
    private final StringBuilder pending = new StringBuilder();

    Client() throws IOException {
      this(new Socket());
    }

    Client(Socket socket) throws IOException {
      this(socket, port);
    }

    Client(Socket socket, int relayPort) throws IOException {
      this.socket = socket;
      socket.connect(new InetSocketAddress("127.0.0.1", relayPort));
      socket.setSoTimeout(10_000);
      sockets.add(socket);
    }

    void send(String text) throws IOException {
      socket.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    String until(String marker) throws IOException {
      byte[] buffer = new byte[4096];
      while (pending.indexOf(marker) < 0) {
        int n = socket.getInputStream().read(buffer);
        if (n < 0) {
          throw new IOException("closed before " + marker + ": " + pending);
        }
        pending.append(new String(buffer, 0, n, StandardCharsets.ISO_8859_1));
      }
      int end = pending.indexOf(marker) + marker.length();
      String got = pending.substring(0, end);
      pending.delete(0, end);
      return got;
    }

    String toTheEnd() throws IOException {
      byte[] rest = socket.getInputStream().readAllBytes();
      return pending + new String(rest, StandardCharsets.ISO_8859_1);
    }
  }

  private Client wizard() throws IOException {
    Client c = new Client();
    c.until("CONNECT SCREEN\r\n");
    c.send("connect Wizard potrzebie\nthink in\n");
    c.until("in\r\n");
    return c;
  }

  @Test
  void playersStayLoggedInAndNothingTypedIsLost() throws Exception {
    startServer();
    Client wiz = wizard();
    Client guest = new Client();
    guest.until("CONNECT SCREEN\r\n");
    wiz.send(
        "@pcreate Bob=secret\n@doing/header Busy\n@doing testing\nOUTPUTSUFFIX .\n"
            + "&A me=kept\nthink [conn(me)]-ready\n");
    wiz.until("-ready\r\n.\r\n");
    Socket before = wiz.socket;
    // the rest of the lines arrives together with @restart: the next server's
    wiz.send("@restart\nthink after [get(me/A)] [restarts()]\nthink ha");
    wiz.until("GAME: Restart by Wizard, please wait.\r\n");
    endServer();
    wiz.send("lf\n");
    guest.send("connect Bob secret\nthink bob is in\n");
    Client late = new Client();

    startServer();
    String back = wiz.until("half\r\n.\r\n");
    assertTrue(back.contains("GAME: Restart finished.\r\n"), back);
    assertTrue(back.contains("after kept 1\r\n"), back);
    assertFalse(back.contains("CONNECT SCREEN"), back);
    assertFalse(back.contains("Wizard has"), back);
    assertTrue(before == wiz.socket && before.isConnected());
    // a connection that wasn't logged in is as it was, without a second connect screen
    String bob = guest.until("bob is in\r\n");
    assertFalse(bob.contains("CONNECT SCREEN"), bob);
    late.until("CONNECT SCREEN\r\n");
    assertEquals(
        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), restartFileMode);
    wiz.send("DOING\n");
    String who = wiz.until("\r\n.\r\n");
    assertTrue(who.contains("Busy") && who.contains("testing") && who.contains("Bob"), who);

    wiz.send("QUIT\n");
    assertTrue(wiz.toTheEnd().contains("BYE"));
  }

  /** A script language that takes anything. */
  private static final class TextScripts implements MushModule {
    @Override
    public String name() {
      return "text";
    }

    @Override
    public void install(ModuleContext context) {
      context.scriptLanguage(
          new ScriptLanguage() {
            @Override
            public String name() {
              return "txt";
            }

            @Override
            public Optional<String> check(String source) {
              return Optional.empty();
            }
          });
    }
  }

  @Test
  void aHalfTypedScriptSurvivesRestartAndItsLinesNeverRunAsCommands() throws Exception {
    modules = List.of(new TextScripts());
    startServer();
    Client wiz = wizard();
    // @restart comes from a second connection, between two lines of the upload
    Client other = wizard();
    wiz.send("@create Box\n@script Box/CODE=txt\nsay one\n\n\tsay two\n");
    wiz.until("gives up.\r\n");
    other.send("think sync\n@restart\n");
    wiz.until("please wait.\r\n");
    endServer();
    wiz.send("say three\n.\n");
    startServer();
    String told = wiz.until("Script saved: 4 lines");
    assertFalse(told.contains("You say"), told);
    AttributeValue value = db.get(2).getAttribute(db.attributes().lookup("CODE"));
    assertEquals("say one\n\n\tsay two\nsay three", value.script().source());
  }

  @Test
  void twoRelaysShareOneServer() throws Exception {
    startServer();
    Relay second = relay(link.port(), SECRET).heartbeat(200, 1500);
    Thread secondThread = start(second::run);
    try {
      Client wiz = wizard();
      wiz.send("@pcreate Bob=secret\nthink made\n");
      wiz.until("made\r\n");
      Client bob = new Client(new Socket(), second.port());
      bob.until("CONNECT SCREEN\r\n");
      bob.send("connect Bob secret\nthink in\n");
      bob.until("in\r\n");
      wiz.send("page Bob=over there\n");
      bob.until("over there\r\n");
      bob.send("@pemit *Wizard=and back\n");
      wiz.until("and back\r\n");

      wiz.send("@restart\n");
      wiz.until("please wait.\r\n");
      bob.until("please wait.\r\n");
      endServer();
      startServer();
      wiz.until("GAME: Restart finished.\r\n");
      bob.until("GAME: Restart finished.\r\n");
      bob.send("think [words(lwho())] connected\n");
      assertEquals("2 connected\r\n", bob.until("connected\r\n"));
      wiz.send("page Bob=still there\n");
      bob.until("still there\r\n");

      // one relay going away leaves the other's players alone
      second.disconnect(5000);
      secondThread.join(10_000);
      assertFalse(secondThread.isAlive());
      wiz.until("Bob has disconnected.\r\n");
      wiz.send("think [words(lwho())] alone\n");
      assertEquals("1 alone\r\n", wiz.until("alone\r\n"));
    } finally {
      second.stop();
      secondThread.join(10_000);
    }
  }

  @Test
  void aSecondRestartWorksToo() throws Exception {
    startServer();
    Client wiz = wizard();
    for (int i = 1; i <= 3; i++) {
      wiz.send("@restart\n");
      wiz.until("please wait.\r\n");
      endServer();
      startServer();
      wiz.until("GAME: Restart finished.\r\n");
      wiz.send("think [restarts()] done\n");
      assertEquals(i + " done\r\n", wiz.until("done\r\n"));
    }
  }

  @Test
  void aPlayerWhoLeavesMeanwhileIsDisconnected() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("@pcreate Bob=secret\nthink made\n");
    wiz.until("made\r\n");
    Client bob = new Client();
    bob.send("connect Bob secret\nthink in\n");
    bob.until("in\r\n");
    wiz.send("@restart\n");
    wiz.until("please wait.\r\n");
    endServer();
    bob.socket.close();
    startServer();
    wiz.until("Bob has disconnected.\r\n");
  }

  @Test
  void outputASlowClientHasNotReadYetSurvives() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("@pcreate Bob=secret\nthink made\n");
    wiz.until("made\r\n");
    Socket small = new Socket();
    small.setReceiveBufferSize(65536);
    Client slow = new Client(small);
    slow.send("connect Bob secret\nthink in\n");
    slow.until("in\r\n");
    Descriptor bob =
        server.descriptors().stream().filter(d -> d.commandCount == 1).findFirst().orElseThrow();
    // more and more, until the sockets and the relay's buffer are full and some stays here
    String pemit = "@pemit *Bob=##:[repeat(x,7000)]";
    for (int round = 0; ; round++) {
      assertTrue(round < 50);
      wiz.send("@dolist lnum(1,90)={" + String.join(";", Collections.nCopies(4, pemit)) + "}\n");
      wiz.send("@force me=think filled\n");
      wiz.until("filled\r\n");
      // what's still moving between the sockets doesn't count
      int waiting = bob.outputSize;
      Thread.sleep(300);
      if (waiting > 0 && bob.outputSize == waiting) {
        break;
      }
    }
    wiz.send("@restart\n");
    wiz.until("please wait.\r\n");
    endServer();
    startServer();
    wiz.until("GAME: Restart finished.\r\n");
    slow.send("think slow is back\n");
    String got = slow.until("slow is back\r\n");
    assertTrue(got.contains("GAME: Restart finished.\r\n"));
    // only whole messages, whatever output_limit dropped between them
    assertTrue(got.contains("1:xx"));
    assertFalse(got.replaceAll("\\d+:x{7000}", "").contains("xx"));
  }

  @Test
  void afterACrashTheConnectionStaysButNotTheLogin() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("@dump\nthink dumped\n");
    wiz.until("dumped\r\n");
    // a killed server says nothing: its channels just close
    serverThread.setUncaughtExceptionHandler((t, e) -> {});
    for (Descriptor d : List.copyOf(server.descriptors())) {
      d.channel.close();
    }
    server.shutdown();
    serverThread.join(10_000);
    assertTrue(persistence.await());
    startServer();
    wiz.until("CONNECT SCREEN\r\n");
    wiz.send("connect Wizard potrzebie\nthink again\n");
    wiz.until("again\r\n");
  }

  /**
   * C's restart after a fatal signal: what changed since the checkpoint is gone, the players stay
   * connected, and what they typed after the failing command runs on the next server.
   */
  @Test
  void aFailureRestartsFromTheCheckpointAndKeepsTheSessions() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("&A me=checkpointed\n@dump\n&A me=lost\nthink set\n");
    wiz.until("set\r\n");
    serverThread.setUncaughtExceptionHandler((t, e) -> {});
    wiz.send("crash\nthink after [get(me/A)]\n");
    wiz.until("GAME: Fatal error caught, restarting with previous database.\r\n");
    serverThread.join(10_000);
    assertFalse(serverThread.isAlive());
    assertTrue(server.crashed());
    assertEquals("Wizard(#1): crash", game.processor().lastCommand());
    // what Main does: no dump but the one begun, the sessions to the next server
    assertTrue(persistence.await());
    server.handedOver().orElseThrow().write(dir.resolve("restart"));
    startServer();
    String back = wiz.until("after checkpointed\r\n");
    assertTrue(back.contains("GAME: Restart finished.\r\n"), back);
    assertFalse(back.contains("CONNECT SCREEN"), back);
  }

  @Test
  void withSignalActionExitAFailureDisconnects() throws Exception {
    startServer("output_limit 16384\nsignal_action exi\n");
    Client wiz = wizard();
    wiz.send("@pcreate Bob=secret\nthink made\n");
    wiz.until("made\r\n");
    Client bob = new Client();
    bob.send("connect Bob secret\nthink in\n");
    bob.until("in\r\n");
    serverThread.setUncaughtExceptionHandler((t, e) -> {});
    wiz.send("crash\n");
    String wizEnd = wiz.toTheEnd();
    String bobEnd = bob.toTheEnd();
    assertTrue(wizEnd.contains("Going down - Bye"));
    assertTrue(bobEnd.contains("Going down - Bye"));
    // nothing runs on the half-changed database: no disconnect announcements
    assertFalse(wizEnd.contains("has disconnected"), wizEnd);
    assertFalse(bobEnd.contains("has disconnected"), bobEnd);
    serverThread.join(10_000);
    assertFalse(server.crashed());
    assertTrue(server.handedOver().isEmpty());
  }

  /** A session's player must be the same after a rollback: same dbref, same name. */
  @Test
  void aSessionIsOnlyLoggedInAsThePlayerOfItsName() {
    Database minimal = new Database();
    Players.makeMinimal(minimal);
    assertEquals(minimal.get(1), RestartState.playerOf(minimal, session(1, "Wizard")));
    assertEquals(null, RestartState.playerOf(minimal, session(1, "Bob")));
    assertEquals(null, RestartState.playerOf(minimal, session(0, "Limbo")));
    assertEquals(null, RestartState.playerOf(minimal, session(7, "Wizard")));
  }

  private static RestartState.Session session(int player, String name) {
    return RestartState.Session.builder()
        .key("key")
        .address("127.0.0.1")
        .number(1)
        .player(player)
        .playerName(name)
        .build();
  }

  @Test
  void shutdownClosesTheClients() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("@shutdown\n");
    assertTrue(wiz.toTheEnd().endsWith("Going down - Bye\r\nBYE\r\n"));
    serverThread.join(10_000);
    assertTrue(server.handedOver().isEmpty());
  }

  /** What WHO shows a wizard, and the functions about connections. */
  @Test
  void whoIsAsBefore() throws Exception {
    startServer();
    AtomicLong ahead = new AtomicLong();
    db.setClock(shifted(ahead));
    Client wiz = wizard();
    wiz.send("@pcreate Bob=secret\nthink made\n");
    wiz.until("made\r\n");
    Client bob = new Client();
    bob.send("connect Bob secret\n@doing fishing\nthink in\n");
    bob.until("in\r\n");
    ahead.set(100);
    wiz.send("@restart\n");
    wiz.until("please wait.\r\n");
    endServer();
    RestartState.Session session =
        server.handedOver().orElseThrow().sessions().stream()
            .filter(s -> s.doing().equals("fishing"))
            .findFirst()
            .orElseThrow();
    startServer(shifted(ahead));
    wiz.until("GAME: Restart finished.\r\n");
    wiz.send("think [ports(Bob)] [doing(Bob)] [gte(idle(Bob),100)] [gte(conn(Bob),100)] end\n");
    assertEquals(session.number() + " fishing 1 1 end\r\n", wiz.until("end\r\n"));
    wiz.send("WHO\nthink end\n");
    String who = wiz.until("end\r\n");
    // on for, idle, room, commands, host
    assertTrue(Pattern.compile("Bob +00:01 +1m +#0 +2 +127\\.0\\.0\\.1").matcher(who).find(), who);
  }

  private static Clock shifted(AtomicLong seconds) {
    return new Clock() {
      @Override
      public ZoneId getZone() {
        return ZoneId.systemDefault();
      }

      @Override
      public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException();
      }

      @Override
      public Instant instant() {
        return Instant.now().plusSeconds(seconds.get());
      }
    };
  }

  /** Types {@code line} until its answer comes: the network may have swallowed the first ones. */
  private static String retry(Client c, String line, String answer) throws IOException {
    c.socket.setSoTimeout(300);
    for (int i = 0; i < 50; i++) {
      c.send(line + "\n");
      try {
        return c.until(answer);
      } catch (SocketTimeoutException e) {
        // again
      }
    }
    throw new IOException("no answer to " + line);
  }

  @Test
  void aLostConnectionToTheServerDoesNotLogAnyoneOut() throws Exception {
    startServer();
    Client wiz = wizard();
    link.cut();
    String got = retry(wiz, "think still [conn(me)]!", "!\r\n");
    assertTrue(got.matches("(?s)still \\d+!\r\n"), got);
  }

  /** Whatever is on its way when the connection breaks arrives once, in order. */
  @Test
  void nothingIsLostOrDoubledWhenConnectionsBreak() throws Exception {
    startServer("output_limit 1000000\ncommand_quota_max 100000\n");
    Client wiz = wizard();
    StringBuilder expected = new StringBuilder();
    for (int i = 0; i < 2000; i++) {
      wiz.send("think line " + i + " [repeat(x,50)]\n");
      expected.append("line ").append(i).append(' ').append("x".repeat(50)).append("\r\n");
      if (i % 200 == 100) {
        link.cut();
      }
    }
    wiz.send("think all\n");
    assertEquals(expected + "all\r\n", wiz.until("all\r\n"));
  }

  @Test
  void aSilentConnectionIsReplaced() throws Exception {
    startServer();
    Client wiz = wizard();
    // nothing gets through any more, and nobody is told
    link.generation.incrementAndGet();
    String got = retry(wiz, "think still [conn(me)]!", "!\r\n");
    assertTrue(got.matches("(?s)still \\d+!\r\n"), got);
  }

  @Test
  void anIdleConnectionIsKept() throws Exception {
    startServer();
    Client wiz = wizard();
    SocketChannel channel = server.descriptors().get(0).channel;
    Thread.sleep(2500); // longer than the silence either side accepts
    wiz.send("think here\n");
    assertEquals("here\r\n", wiz.until("here\r\n"));
    assertSame(channel, server.descriptors().get(0).channel);
  }

  @Test
  void aSessionTheRelayDoesNotBringBackEnds() throws Exception {
    startServer();
    Client wiz = wizard();
    server.relay.sessionWait = 500;
    wiz.send("@pcreate Bob=secret\nthink made\n");
    wiz.until("made\r\n");
    Relay other = relay(link.port(), SECRET);
    Thread otherThread = start(other::run);
    int own = port;
    port = other.port();
    Client bob = new Client();
    port = own;
    bob.send("connect Bob secret\nthink in\n");
    bob.until("in\r\n");
    // a relay that goes in order says so at once
    other.disconnect(5000);
    otherThread.join(5000);
    wiz.until("Bob has disconnected.\r\n");
  }

  @Test
  void aSignalRestartsTheServer() throws Exception {
    startServer();
    Client wiz = wizard();
    wiz.send("&A me=kept\nthink set\n");
    wiz.until("set\r\n");
    server.terminate();
    wiz.until("GAME: Restart by Wizard, please wait.\r\n");
    endServer();
    startServer();
    wiz.until("GAME: Restart finished.\r\n");
    wiz.send("think [get(me/A)]\n");
    wiz.until("kept\r\n");
  }

  @Test
  void aRelayWithAnotherSecretGetsNothing() throws Exception {
    startServer();
    Relay wrong = relay(link.port(), "not the same secret".getBytes(StandardCharsets.US_ASCII));
    Thread wrongThread = start(wrong::run);
    try (Socket client = new Socket("127.0.0.1", wrong.port())) {
      client.setSoTimeout(1000);
      assertThrows(SocketTimeoutException.class, () -> client.getInputStream().read());
      assertTrue(server.descriptors().isEmpty());
    }
    wrong.stop();
    wrongThread.join(10_000);
  }

  @Test
  void aClientWaitingForTheServerIsToldWhy() throws Exception {
    Relay waiting = relay(link.port(), SECRET).noticeAfter(200);
    Thread waitingThread = start(waiting::run);
    try (Socket socket = new Socket("127.0.0.1", waiting.port())) {
      socket.setSoTimeout(10_000);
      byte[] notice = new byte[Relay.WAITING_MESSAGE.length()];
      socket.getInputStream().readNBytes(notice, 0, notice.length);
      assertEquals(Relay.WAITING_MESSAGE, new String(notice, StandardCharsets.ISO_8859_1));
      startServer();
      readUntil(socket, "CONNECT SCREEN\r\n");
    }
    waiting.stop();
    waitingThread.join(10_000);
  }

  @Test
  void theRelayAnswersHealthChecks() throws Exception {
    int healthPort = relay.health(new InetSocketAddress("127.0.0.1", 0));
    HttpClient http = HttpClient.newHttpClient();
    HttpResponse<String> answer =
        http.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + healthPort + "/health"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, answer.statusCode());
    assertEquals("ok\n", answer.body());
  }

  @Test
  void tooManyClientsAreTurnedAway() throws Exception {
    Relay small = relay(link.port(), SECRET).limits(2, 1).messages("full", "busy", "");
    Thread smallThread = start(small::run);
    try (Socket first = new Socket("127.0.0.1", small.port());
        Socket busy = new Socket("127.0.0.1", small.port())) {
      busy.setSoTimeout(10_000);
      assertEquals("busy", new String(busy.getInputStream().readAllBytes()));
      startServer();
      first.setSoTimeout(10_000);
      readUntil(first, "CONNECT SCREEN\r\n");
      try (Socket second = new Socket("127.0.0.1", small.port());
          Socket full = new Socket("127.0.0.1", small.port())) {
        full.setSoTimeout(10_000);
        assertEquals("full", new String(full.getInputStream().readAllBytes()));
        second.setSoTimeout(10_000);
        readUntil(second, "CONNECT SCREEN\r\n");
      }
    }
    small.stop();
    smallThread.join(10_000);
  }

  private static void readUntil(Socket socket, String marker) throws IOException {
    StringBuilder got = new StringBuilder();
    while (got.indexOf(marker) < 0) {
      int c = socket.getInputStream().read();
      if (c < 0) {
        throw new IOException("closed before " + marker + ": " + got);
      }
      got.append((char) c);
    }
  }

  /** The relay hands nothing the client types to a server that can't prove itself. */
  @Test
  void aFalseServerGetsNothingFromTheClient() throws Exception {
    try (ServerSocket fake = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      Relay victim = relay(fake.getLocalPort(), SECRET);
      Thread victimThread = start(victim::run);
      try (Socket client = new Socket("127.0.0.1", victim.port())) {
        client.getOutputStream().write("connect Wizard potrzebie\n".getBytes());
        try (Socket link = fake.accept()) {
          link.setSoTimeout(5000);
          link.getOutputStream().write("JMUSH2 00\n".getBytes());
          link.getOutputStream().write(("JMUSH2 -1 " + "0".repeat(64) + "\n").getBytes());
          String got =
              new String(link.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
          assertFalse(got.contains("potrzebie"), got);
        }
      }
      victim.stop();
      victimThread.join(10_000);
    }
  }

  @Test
  void theSecretMustNotBeShort() throws Exception {
    Path file = dir.resolve("secret");
    Files.writeString(file, "too short\n");
    assertThrows(IOException.class, () -> Handshake.readSecret(file));
    Files.writeString(file, "  long enough for this \n");
    assertEquals("long enough for this", new String(Handshake.readSecret(file)));
  }

  @Test
  void aLostConnectionKeepsTheUnsentOutput() {
    Descriptor d = new Descriptor(null, "key", "127.0.0.1", 1, 16384);
    d.queueRaw("one\r\n");
    d.ping(); // not output
    d.queueRaw("two\r\n");
    d.detach(0);
    assertEquals("one\r\ntwo\r\n", new String(d.unsentOutput(), StandardCharsets.US_ASCII));
    assertEquals(3 * Frames.HEADER_LENGTH + 10 + Frames.COUNT_LENGTH, d.outputSize);
    // the relay had the start before the connection broke
    d.restoreSent(100, "zero\r\n".getBytes(StandardCharsets.US_ASCII));
    d.resume(104);
    assertEquals("\r\none\r\ntwo\r\n", new String(d.unsentOutput(), StandardCharsets.US_ASCII));
  }
}

package com.github.unchuckable.jmush.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.SqliteStore;
import com.github.unchuckable.jmush.relay.Relay;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @restart} behind a {@link Relay}: one server after another on the same database, the
 * clients' sockets staying open throughout.
 */
class RestartTest {

  @TempDir Path dir;

  private Relay relay;
  private Thread relayThread;
  private int port;
  private GameServer server;
  private Thread serverThread;
  private Database db;
  private Persistence persistence;
  private final List<Socket> sockets = new ArrayList<>();

  @BeforeEach
  void startRelay() throws IOException {
    Files.writeString(dir.resolve("netmush.conf"), "output_limit 16384\n");
    relay = new Relay(new InetSocketAddress("127.0.0.1", 0), dir.resolve("relay.sock"));
    port = relay.port();
    relayThread = start(relay::run);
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
    MushConfig config = ConfigLoader.load(dir.resolve("netmush.conf"));
    db = new Database(config);
    persistence = new Persistence(db, new SqliteStore(dir.resolve("jmush.db")));
    if (!persistence.load()) {
      Players.makeMinimal(db);
    }
    Optional<RestartState> state = RestartState.take(dir.resolve("restart"));
    state.ifPresent(s -> s.markConnected(db));
    Game game = Game.assemble(db, List.of());
    db.setDumps(persistence);
    server =
        new GameServer(
            game.processor(),
            TextFiles.none()
                .with(TextFiles.Kind.CONNECT, "CONNECT SCREEN\n")
                .with(TextFiles.Kind.QUIT, "BYE\n"));
    state.ifPresent(server::restore);
    server.bindRelay(dir.resolve("relay.sock"));
    serverThread = start(server::run);
  }

  /** Waits for the server to end after {@code @restart}, as {@code Main} does. */
  private void endServer() throws Exception {
    serverThread.join(10_000);
    assertFalse(serverThread.isAlive());
    assertTrue(persistence.dump());
    server.handedOver().orElseThrow().write(dir.resolve("restart"));
  }

  @AfterEach
  void stop() throws Exception {
    for (Socket s : sockets) {
      s.close();
    }
    server.shutdown();
    serverThread.join(10_000);
    relay.stop();
    relayThread.join(10_000);
  }

  private final class Client {
    final Socket socket;
    private final StringBuilder pending = new StringBuilder();

    Client() throws IOException {
      socket = new Socket("127.0.0.1", port);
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
    wiz.send("DOING\n");
    String who = wiz.until("\r\n.\r\n");
    assertTrue(who.contains("Busy") && who.contains("testing") && who.contains("Bob"), who);

    wiz.send("QUIT\n");
    assertTrue(wiz.toTheEnd().contains("BYE"));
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
    Client slow = new Client();
    slow.send("connect Bob secret\nthink in\n");
    slow.until("in\r\n");
    // about 5 MB: fills the sockets and the relay's buffer, and leaves some with the server
    String pemit = "@pemit *Bob=##:[repeat(x,7000)]";
    wiz.send("@dolist lnum(1,90)={" + String.join(";", Collections.nCopies(8, pemit)) + "}\n");
    wiz.send("@force me=think filled\n");
    wiz.until("filled\r\n");
    wiz.send("@restart\n");
    wiz.until("please wait.\r\n");
    endServer();
    assertTrue(
        server.handedOver().orElseThrow().sessions().stream().anyMatch(s -> s.output().length > 0));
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
    startServer();
    wiz.until("CONNECT SCREEN\r\n");
    wiz.send("connect Wizard potrzebie\nthink again\n");
    wiz.until("again\r\n");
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
}

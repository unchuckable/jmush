package com.github.unchuckable.jmush;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.relay.Endpoint;
import com.github.unchuckable.jmush.relay.Relay;
import com.github.unchuckable.jmush.relay.RelayMain;
import com.github.unchuckable.jmush.relay.Supervisor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link Main} as it is really run, in a process of its own: what it does on the way up and down,
 * its exit status, and the files it leaves. What sessions go through in between is {@code
 * net.RestartTest}'s.
 */
class MainTest {

  private static final String SECRET = "a secret for the test";
  private static final Pattern PORT = Pattern.compile("started .*port=\"(\\d+)\"");

  @TempDir Path dir;

  private Process process;
  private int port;
  private Relay relay;
  private final List<Socket> sockets = new ArrayList<>();

  @BeforeEach
  void configure() throws IOException {
    conf();
  }

  @AfterEach
  void stop() throws Exception {
    for (Socket socket : sockets) {
      socket.close();
    }
    if (process != null) {
      process.destroyForcibly().waitFor();
    }
    if (relay != null) {
      relay.stop();
    }
  }

  private void conf(String... lines) throws IOException {
    Files.writeString(
        dir.resolve("netmush.conf"),
        "port 0\nmodule crash\nsnapshot_database jmush.db\n" + String.join("\n", lines) + "\n");
  }

  /** Starts the server without waiting for it. */
  private void launch(boolean supervised) throws IOException {
    Files.deleteIfExists(dir.resolve("logs/jmush.log"));
    ProcessBuilder builder =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName(),
                dir.resolve("netmush.conf").toString())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("console").toFile());
    builder.environment().remove(Supervisor.SUPERVISED);
    if (supervised) {
      builder.environment().put(Supervisor.SUPERVISED, "1");
    }
    process = builder.start();
  }

  private void startServer() throws Exception {
    startServer(false);
  }

  private void startServer(boolean supervised) throws Exception {
    launch(supervised);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    Matcher started = PORT.matcher(log());
    while (!started.find()) {
      assertTrue(process.isAlive() && System.nanoTime() < deadline, console() + log());
      Thread.sleep(50);
      started = PORT.matcher(log());
    }
    port = Integer.parseInt(started.group(1));
  }

  private int exitStatus() throws Exception {
    assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the server doesn't end");
    return process.exitValue();
  }

  private String log() throws IOException {
    Path log = dir.resolve("logs/jmush.log");
    return Files.exists(log) ? Files.readString(log) : "";
  }

  private String console() throws IOException {
    return Files.readString(dir.resolve("console"));
  }

  private boolean left(String file) {
    return Files.exists(dir.resolve(file));
  }

  /** A relay in front of the server, which players then connect through. */
  private void startRelay(String... conf) throws IOException {
    int serverPort;
    try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      serverPort = free.getLocalPort();
    }
    Files.writeString(dir.resolve("secret"), SECRET);
    List<String> lines = new ArrayList<>(List.of(conf));
    lines.add("relay_listen " + serverPort);
    lines.add("relay_secret_file secret");
    conf(lines.toArray(String[]::new));
    relay =
        new Relay(
            new InetSocketAddress("127.0.0.1", 0),
            new Endpoint("127.0.0.1", serverPort),
            SECRET.getBytes(StandardCharsets.US_ASCII));
    Thread thread =
        new Thread(
            () -> {
              try {
                relay.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    thread.setDaemon(true);
    thread.start();
  }

  private Player connect() throws IOException {
    Player player = new Player(relay != null ? relay.port() : port);
    player.send("connect Wizard potrzebie");
    player.asks("think in", "in\r\n");
    return player;
  }

  private final class Player {
    private final Socket socket;
    private final StringBuilder pending = new StringBuilder();

    Player(int port) throws IOException {
      socket = new Socket("127.0.0.1", port);
      socket.setSoTimeout(30_000);
      sockets.add(socket);
    }

    void send(String line) throws IOException {
      socket.getOutputStream().write((line + "\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Sends {@code line} and reads up to {@code answer}. */
    void asks(String line, String answer) throws IOException {
      send(line);
      until(answer);
    }

    void until(String text) throws IOException {
      byte[] buffer = new byte[4096];
      while (pending.indexOf(text) < 0) {
        int n = socket.getInputStream().read(buffer);
        assertTrue(n >= 0, "closed before " + text + ": " + pending);
        pending.append(new String(buffer, 0, n, StandardCharsets.ISO_8859_1));
      }
      pending.delete(0, pending.indexOf(text) + text.length());
    }
  }

  /** What the next server has as the Wizard's {@code NOTE}. */
  private void assertNote(String text) throws Exception {
    startServer();
    connect().asks("think note=[get(me/note)].", "note=" + text + ".\r\n");
  }

  @Test
  void aNewGameIsSavedAtShutdownAndLoadedAgain() throws Exception {
    startServer();
    assertTrue(log().contains("no database yet, starting a new game"), log());
    Player wiz = connect();
    wiz.asks("&note me=kept", "Set.\r\n");
    wiz.send("@shutdown");
    assertEquals(0, exitStatus());
    assertFalse(left("jmush.db.CRASH"));
    assertFalse(left("jmush.db.restart"));
    assertNote("kept");
    assertTrue(log().contains("database loaded"), log());
  }

  @Test
  void aSignalSavesToo() throws Exception {
    startServer();
    connect().asks("&note me=kept", "Set.\r\n");
    process.destroy();
    assertEquals(128 + 15, exitStatus());
    assertNote("kept");
  }

  @Test
  void theEndOfTheSupervisorIsASignal() throws Exception {
    startServer(true);
    connect().asks("&note me=kept", "Set.\r\n");
    process.getOutputStream().close();
    assertEquals(0, exitStatus());
    assertNote("kept");
  }

  @Test
  void aFailureLeavesACrashDumpAndTheLastCheckpoint() throws Exception {
    startServer();
    Player wiz = connect();
    wiz.asks("&note me=saved", "Set.\r\n");
    wiz.send("@shutdown");
    assertEquals(0, exitStatus());
    startServer();
    wiz = connect();
    wiz.asks("&note me=lost", "Set.\r\n");
    wiz.send("crash");
    assertEquals(1, exitStatus());
    assertTrue(left("jmush.db.CRASH"));
    assertFalse(left("jmush.db.restart"));
    assertTrue(log().contains("server failed, writing a crash dump"), log());
    assertTrue(log().contains("command=\"Wizard(#1): crash\""), log());
    assertTrue(log().contains("a bug"), log());
    assertNote("saved");
    // what the crash dump has is what the server had
    process.destroyForcibly().waitFor();
    Files.copy(dir.resolve("jmush.db.CRASH"), dir.resolve("crashed.db"));
    conf("snapshot_database crashed.db");
    assertNote("lost");
  }

  @Test
  void aRestartKeepsTheSessions() throws Exception {
    startRelay();
    startServer();
    Player wiz = connect();
    wiz.asks("&note me=kept", "Set.\r\n");
    wiz.send("@restart");
    assertEquals(RelayMain.RESTART_STATUS, exitStatus());
    assertTrue(left("jmush.db.restart"));
    startServer();
    wiz.asks("think note=[get(me/note)].", "note=kept.\r\n");
    assertFalse(left("jmush.db.restart"));
  }

  @Test
  void aServerThatCannotStartLeavesTheSessionsToTheNext() throws Exception {
    startRelay();
    startServer();
    Player wiz = connect();
    wiz.send("@restart");
    assertEquals(RelayMain.RESTART_STATUS, exitStatus());
    byte[] sessions = Files.readAllBytes(dir.resolve("jmush.db.restart"));
    Path conf = dir.resolve("netmush.conf");
    String good = Files.readString(conf);
    try (ServerSocket taken = new ServerSocket(0)) {
      for (String bad : List.of("port " + taken.getLocalPort(), "crash_start yes")) {
        Files.writeString(conf, good + bad + "\n");
        launch(false);
        assertEquals(1, exitStatus());
        assertArrayEquals(sessions, Files.readAllBytes(dir.resolve("jmush.db.restart")), bad);
      }
    }
    Files.writeString(conf, good);
    startServer();
    wiz.asks("think still [name(me)]", "still Wizard\r\n");
  }

  @Test
  void aFailureBehindARelayKeepsTheSessionsOnTheLastCheckpoint() throws Exception {
    startRelay();
    startServer();
    Player wiz = connect();
    wiz.asks("&note me=saved", "Set.\r\n");
    wiz.send("@restart");
    assertEquals(RelayMain.RESTART_STATUS, exitStatus());
    startServer();
    wiz.asks("&note me=lost", "Set.\r\n");
    wiz.asks("crash", "GAME: Fatal error caught, restarting with previous database.\r\n");
    assertEquals(1, exitStatus());
    assertTrue(left("jmush.db.restart"));
    assertTrue(left("jmush.db.CRASH"));
    startServer();
    wiz.asks("think note=[get(me/note)].", "note=saved.\r\n");
  }

  @Test
  void anUnreadableRestartFileOnlyLogsPlayersOut() throws Exception {
    Files.writeString(dir.resolve("jmush.db.restart"), "nonsense");
    startServer();
    assertTrue(log().contains("can't read the restart state"), log());
    assertFalse(left("jmush.db.restart"));
    connect();
  }

  @Test
  void aRelayNeedsASecret() throws Exception {
    conf("relay_listen 0");
    launch(false);
    assertEquals(1, exitStatus());
    assertTrue(console().contains("relay_listen needs a relay_secret_file"), console());
    assertFalse(left("jmush.db"));
  }

  @Test
  void aPortInUseEndsTheServer() throws Exception {
    try (ServerSocket taken = new ServerSocket(0)) {
      // the last "port" counts
      conf("http_listen 0", "port " + taken.getLocalPort());
      launch(false);
      assertEquals(1, exitStatus());
    }
    assertTrue(console().contains("BindException"), console());
  }

  @Test
  void itAnswersHttp() throws Exception {
    conf("http_listen 0");
    startServer();
    Matcher address = Pattern.compile("answering HTTP address=\"([^\"]+)\"").matcher(log());
    assertTrue(address.find(), log());
    HttpResponse<String> answer =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create("http://" + address.group(1) + "/health"))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    assertEquals(200, answer.statusCode());
    // the listener ends with the server
    connect().send("@shutdown");
    assertEquals(0, exitStatus());
  }

  @Test
  void anAbortSavesNothingAndDisconnectsEveryone() throws Exception {
    startRelay();
    startServer();
    Player wiz = connect();
    wiz.asks("&note me=saved", "Set.\r\n");
    wiz.send("@restart");
    assertEquals(RelayMain.RESTART_STATUS, exitStatus());
    startServer();
    wiz.asks("&note me=lost", "Set.\r\n");
    wiz.asks("@shutdown/abort", "GAME: Aborted by Wizard\r\n");
    assertEquals(1, exitStatus());
    assertFalse(left("jmush.db.restart"));
    assertTrue(left("jmush.db.CRASH"));
    startServer();
    Player again = connect();
    again.asks("think note=[get(me/note)].", "note=saved.\r\n");
  }
}

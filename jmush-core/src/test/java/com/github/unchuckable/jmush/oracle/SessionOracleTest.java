package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.model.Connections.TextFile;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.net.GameServer;
import com.github.unchuckable.jmush.net.TextFiles;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Replays the {@link SessionScript}s recorded from the oracle against a jmush server on a new
 * database, over real sockets: after every line each connection must have received exactly what it
 * received from C.
 */
class SessionOracleTest {

  static Stream<Path> scripts() throws IOException {
    return Files.list(Paths.get("src/test/resources/oracle/sessions")).sorted();
  }

  @ParameterizedTest
  @MethodSource("scripts")
  void theSessionGoesAsOnTheOracle(Path path) throws Exception {
    SessionScript script = SessionScript.load(path);
    Database db = new Database(OracleWorld.loadOracleConfig());
    Players.makeMinimal(db);
    AtomicLong waited = new AtomicLong();
    Clock real = db.clock();
    db.setClock(
        new Clock() {
          @Override
          public ZoneId getZone() {
            return real.getZone();
          }

          @Override
          public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
          }

          @Override
          public Instant instant() {
            return real.instant().plusSeconds(waited.get());
          }
        });
    GameServer server =
        new GameServer(
            Game.assemble(db, List.of()).processor(),
            TextFiles.none().with(TextFile.QUIT, "*** TinyMUSH Disconnected ***\n"));
    int port = server.bind(new InetSocketAddress("127.0.0.1", 0));
    Thread game =
        new Thread(
            () -> {
              try {
                server.run();
              } catch (IOException e) {
                throw new RuntimeException(e);
              }
            });
    game.start();
    StringBuilder expected = new StringBuilder();
    StringBuilder actual = new StringBuilder();
    try (SessionScript.Runner runner = new SessionScript.Runner("127.0.0.1", port)) {
      runner.setup(script.setup);
      for (SessionScript.Step step : script.steps) {
        assertNotNull(step.expected, "unrecorded step (run SessionFixtureRecorder): " + step.line);
        show(expected, step, step.expected);
        show(actual, step, runner.replay(step, waited::addAndGet));
      }
    } finally {
      server.shutdown();
      game.join(5000);
    }
    assertEquals(expected.toString(), actual.toString());
  }

  private static void show(
      StringBuilder out, SessionScript.Step step, Map<String, String> received) {
    out.append(step.as).append("> ").append(step.line).append('\n');
    new TreeMap<>(received)
        .forEach(
            (key, text) ->
                out.append("    ")
                    .append(key)
                    .append("| ")
                    .append(text.replace("\r\n", "\\r\\n"))
                    .append('\n'));
  }
}

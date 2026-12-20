package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * Records the {@link SessionScript}s under {@code src/test/resources/oracle/sessions} from a live
 * oracle: {@code mvn test -pl jmush-core -Dtest=SessionFixtureRecorder}. A script's steps depend on
 * each other, so one with any step unrecorded is recorded as a whole; {@code
 * -Doracle.rerecord=true} does them all. Not run by normal builds, like {@link
 * OracleFixtureRecorder}; don't run the two at once.
 */
class SessionFixtureRecorder {

  @Test
  void recordSessions() throws IOException {
    assumeTrue(OracleClient.isReachable(), "No oracle server reachable");
    new OracleClient().close(); // refuses a remote host
    Path directory = Paths.get("src/test/resources/oracle/sessions");
    try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.json")) {
      for (Path path : files) {
        SessionScript script = SessionScript.load(path);
        if (Boolean.getBoolean("oracle.rerecord")
            || script.steps.stream().anyMatch(s -> s.expected == null)) {
          record(script);
          script.save(path);
          System.out.println("Recorded " + script.steps.size() + " steps in " + path.getFileName());
        }
      }
    }
  }

  private static void record(SessionScript script) throws IOException {
    try (SessionScript.Runner runner =
        new SessionScript.Runner(OracleClient.HOST, OracleClient.PORT)) {
      // God logs in with the first step; what an aborted recording left goes before the rest
      runner.setup(script.setup.subList(0, 1));
      runner.cleanup(script.cleanup);
      try {
        runner.setup(script.setup.subList(1, script.setup.size()));
        for (SessionScript.Step step : script.steps) {
          step.expected = runner.record(step);
        }
      } finally {
        runner.cleanup(script.cleanup);
      }
    }
  }
}

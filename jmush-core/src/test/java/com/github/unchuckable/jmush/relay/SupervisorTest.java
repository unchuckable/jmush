package com.github.unchuckable.jmush.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupervisorTest {

  @TempDir Path dir;

  /** A server that counts its starts in a file and ends with {@code status} from the third on. */
  private List<String> counting(int status) {
    Path count = dir.resolve("count");
    return List.of(
        "sh",
        "-c",
        "n=$(cat '"
            + count
            + "' 2>/dev/null || echo 0); n=$((n+1)); echo $n > '"
            + count
            + "'; [ $n -lt 3 ] && exit 75; exit "
            + status);
  }

  private int starts() throws Exception {
    return Integer.parseInt(Files.readString(dir.resolve("count")).strip());
  }

  @Test
  void aRestartStartsTheServerAgainAndANormalEndEndsIt() throws Exception {
    assertEquals(0, new Supervisor(counting(0), 1).run());
    assertEquals(3, starts());
  }

  @Test
  void restartsDoNotCountAsFailures() throws Exception {
    assertEquals(4, new Supervisor(counting(4), 1).run());
    assertEquals(3, starts());
  }

  @Test
  void itGivesUpAfterQuickFailures() throws Exception {
    long started = System.nanoTime();
    assertEquals(3, new Supervisor(List.of("sh", "-c", "exit 3"), 2).run());
    // one pause of a second between the two
    assertTrue(System.nanoTime() - started >= 1_000_000_000L);
  }

  @Test
  void aStoppedSupervisorStartsNoOtherServer() throws Exception {
    // like a server: it ends at the end of its input, asking for another
    Supervisor supervisor =
        new Supervisor(
            List.of(
                "sh",
                "-c",
                "[ \"$" + Supervisor.SUPERVISED + "\" = 1 ] && cat >/dev/null; exit 75"),
            Supervisor.NEVER);
    AtomicInteger status = new AtomicInteger(-1);
    Thread thread = new Thread(() -> status.set(supervisor.run()));
    thread.start();
    Thread.sleep(300);
    supervisor.stop();
    thread.join(10_000);
    assertFalse(thread.isAlive());
    assertTrue(supervisor.isStopped());
    assertEquals(75, status.get());
  }
}

package com.github.unchuckable.jmush.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the restart file keeps: every value of a session, each in its own place. */
class RestartStateTest {

  @TempDir Path dir;

  private RestartState.Session writtenAndTaken(RestartState.Session session) throws Exception {
    Path file = dir.resolve("restart");
    new RestartState(5, 6, "Doing", 7, List.of(session), List.of("over")).write(file);
    RestartState taken = RestartState.take(file).orElseThrow();
    assertFalse(Files.exists(file));
    assertEquals(5, taken.startTime());
    assertEquals(6, taken.restarts());
    assertEquals("Doing", taken.doingHeader());
    assertEquals(7, taken.recordPlayers());
    assertEquals(List.of("over"), taken.closed());
    assertEquals(1, taken.sessions().size());
    return taken.sessions().get(0);
  }

  private static void assertSame(RestartState.Session expected, RestartState.Session actual)
      throws Exception {
    for (RecordComponent component : RestartState.Session.class.getRecordComponents()) {
      Object wanted = component.getAccessor().invoke(expected);
      Object got = component.getAccessor().invoke(actual);
      if (wanted instanceof byte[] bytes) {
        assertArrayEquals(bytes, (byte[]) got, component.getName());
      } else {
        assertEquals(wanted, got, component.getName());
      }
    }
  }

  @Test
  void keepsEveryValue() throws Exception {
    // all different, so that two in each other's place are noticed
    RestartState.Session session =
        RestartState.Session.builder()
            .key("key")
            .address("address")
            .number(7)
            .player(10)
            .playerName("playerName")
            .connectedAt(17L)
            .lastTime(20L)
            .commandCount(22)
            .timeout(25)
            .hostInfo(28)
            .autoDark(true)
            .puebloClient(false)
            .gone(true)
            .doing("doing")
            .outputPrefix("outputPrefix")
            .outputSuffix("outputSuffix")
            .received(50L)
            .sentAcked(53L)
            .sent(new byte[] {57})
            .input(new byte[] {60})
            .output(new byte[] {63})
            .build();
    // the flags can't all differ: each is checked by itself below
    assertEquals("key", session.key());
    assertEquals("outputSuffix", session.outputSuffix());
    assertSame(session, writtenAndTaken(session));
  }

  @Test
  void keepsEachFlagApart() throws Exception {
    for (RestartState.Session session :
        List.of(
            RestartState.Session.builder().autoDark(true).build(),
            RestartState.Session.builder().puebloClient(true).build(),
            RestartState.Session.builder().gone(true).build())) {
      assertSame(session, writtenAndTaken(session));
    }
  }

  @Test
  void keepsWhatIsNotThere() throws Exception {
    RestartState.Session session = RestartState.Session.builder().build();
    assertEquals(-1, session.player());
    assertSame(session, writtenAndTaken(session));
  }
}

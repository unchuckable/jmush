package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link QueueCommands} and {@link QueueRunner}: what the oracle corpus ({@code
 * commands-queue.json}) can't show -- configuration, the queue limit and timing.
 */
class QueueCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject player;
  private MushObject widget;
  private CommandProcessor processor;
  private QueueRunner queue;

  private void start(String conf) throws IOException {
    MushConfig config = TestGames.config(dir, conf);
    db = new Database(config);
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_000), ZoneOffset.UTC));
    MushObject room = TestGames.object(0, "Room", ObjectType.ROOM, 1);
    MushObject god = TestGames.object(1, "God", ObjectType.PLAYER, 1);
    player =
        TestGames.object(2, "Player", ObjectType.PLAYER, 2)
            .setPennies(1000)
            .addFlag(Flag.CONNECTED);
    widget = TestGames.object(3, "Widget", ObjectType.THING, 2);
    for (MushObject x : List.of(room, god, player, widget)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    db.attributes()
        .getOrCreate("PING")
        .ifPresent(a -> widget.setAttribute(a, AttributeValue.of("@pemit %#=pong")));
    processor = TestGames.processor(db);
    queue = new QueueRunner(processor);
  }

  /** What the player was told by {@code line} and the queue runs after it. */
  private List<String> type(String line) {
    List<ExecutionContext> ran = new ArrayList<>();
    ran.add(processor.typed(player, line));
    queue.runTop(100, ran);
    return told(ran);
  }

  private List<String> told(List<ExecutionContext> contexts) {
    return TestGames.told(contexts, player);
  }

  @Test
  void typedCommandsShareRegistersUntilTheQueueRunsUnlessIsolated() throws IOException {
    start("");
    processor.typed(player, "think [setq(0,left)]");
    assertEquals(List.of("left"), told(List.of(processor.typed(player, "think %q0"))));
    queue.runTop(10); // do_top empties them, queue or not
    assertEquals(List.of(), told(List.of(processor.typed(player, "think %q0"))));

    start("isolated_registers yes\n");
    processor.typed(player, "think [setq(0,left)]");
    assertEquals(List.of(), told(List.of(processor.typed(player, "think %q0"))));
  }

  @Test
  void tooManyQueuedEntriesHaltTheOwnersObjects() throws IOException {
    start("player_queue_limit 2\n");
    type("@wait me=think 1");
    type("@wait me=think 2");
    List<String> told = type("@wait me=think 3");
    assertEquals(List.of("Run away objects: too many commands queued.  Halted."), told);
    assertTrue(player.hasFlag(Flag.HALTED));
    assertEquals(0, db.queue().semaphoreQueue().size());
  }

  @Test
  void waitsRunWhenTheirTimeComes() throws IOException {
    start("");
    assertEquals(List.of(), type("@wait 5=think later"));
    assertEquals(4, db.queue().nextTimeout(1_000_000));
    db.queue().second(db, 1_000_004);
    assertEquals(List.of(), told(runAll()));
    db.queue().second(db, 1_000_005);
    assertEquals(List.of("later"), told(runAll()));
  }

  @Test
  void waitsDueTogetherRunInArrivalOrder() throws IOException {
    start("");
    type("@wait 5=think a");
    type("@wait 3=think soon");
    type("@wait 5=think b");
    type("@wait 5=think c");
    db.queue().second(db, 1_000_005); // one wait per second, as C's do_second releases them
    assertEquals(List.of("soon"), told(runAll()));
    db.queue().second(db, 1_000_006);
    assertEquals(List.of("a"), told(runAll()));
    db.queue().second(db, 1_000_007);
    db.queue().second(db, 1_000_008);
    assertEquals(List.of("b", "c"), told(runAll()));
  }

  @Test
  void queuedCommandsDepositTheWaitCostUntilTheyRun() throws IOException {
    start("machine_command_cost 0\n");
    processor.typed(player, "@wait 0=think hi");
    assertEquals(990, player.getPennies());
    queue.runTop(10);
    assertEquals(1000, player.getPennies());
  }

  @Test
  void triggeredAttributesRunAsTheirObject() throws IOException {
    start("");
    assertEquals(List.of("Triggered.", "pong"), type("@trigger #3/ping"));
  }

  private List<ExecutionContext> runAll() {
    List<ExecutionContext> ran = new ArrayList<>();
    queue.runTop(100, ran);
    return ran;
  }
}

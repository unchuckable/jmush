package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.RequestContext;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Request contexts in the queue (the HTTP API's core): what a request's commands queue carries it,
 * the requester's messages are captured, and it completes when no entry carries it any more.
 */
class RequestContextTest {

  private Database db;
  private MushObject god;
  private MushObject player;
  private CommandProcessor processor;
  private QueueRunner queue;
  private final List<ExecutionContext> ran = new ArrayList<>();

  /** A request that remembers its answer. */
  private static final class Recorded extends RequestContext {
    String answer;

    Recorded(DbRef player, int outputLimit) {
      super(player, outputLimit);
    }

    @Override
    protected void completed(String output) {
      answer = output;
    }
  }

  @BeforeEach
  void setUp() {
    db = new Database(MushConfig.defaults());
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_000), ZoneOffset.UTC));
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .setPennies(1000)
            .addFlag(Flag.CONNECTED);
    MushObject widget =
        new MushObject().setDbRef(DbRef.of(3)).setName("Widget").setOwner(DbRef.of(2));
    for (MushObject x : List.of(room, god, player, widget)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    db.attributes()
        .getOrCreate("PING")
        .ifPresent(a -> widget.setAttribute(a, AttributeValue.of("@pemit %#=pong")));
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    queue = new QueueRunner(processor);
  }

  /** Queues {@code code} for the player in {@code request}, as the HTTP API does. */
  private Recorded start(String code, int outputLimit) {
    Recorded request = new Recorded(player.getDbRef(), outputLimit);
    ExecutionContext ctx = processor.context(player);
    ctx.command().setRequest(request);
    Queue.add(ctx, player, player, code, List.of(), CommandQueue.emptyRegisters());
    return request;
  }

  private Recorded start(String code) {
    return start(code, 10_000);
  }

  /** Runs the queue for a few seconds' worth of rounds. */
  private void settle() {
    for (int i = 0; i < 5; i++) {
      db.queue().second(db, db.clock().instant().getEpochSecond());
      queue.runTop(100, ran);
    }
  }

  /** What {@code who} got delivered by the commands that ran. */
  private List<String> delivered(MushObject who) {
    List<String> out = new ArrayList<>();
    for (ExecutionContext ctx : ran) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(who.getDbRef())) {
          out.add(n.message());
        }
      }
    }
    return out;
  }

  @Test
  void whatTheRequestQueuesRunsForItAndItsMessagesAreCaptured() {
    Recorded request = start("think a;@dolist x y=think ##;@trigger widget/ping;@pemit #1=hi");
    assertEquals(1, request.pending());
    settle();
    assertFalse(request.isOpen());
    assertEquals("a\r\nTriggered.\r\nx\r\ny\r\npong\r\n", request.answer);
    assertEquals(List.of(), delivered(player)); // diverted, not delivered
    assertEquals(List.of("hi"), delivered(god)); // others are told as usual
  }

  @Test
  void aWaitKeepsItOpenUntilItRunsOrIsHalted() {
    Recorded request = start("think now;@wait 100=think later");
    settle();
    assertTrue(request.isOpen());
    assertEquals(1, request.pending());
    db.queue().halt(db, DbRef.NOTHING, player.getDbRef());
    assertFalse(request.isOpen());
    assertEquals("now\r\n", request.answer);
  }

  @Test
  void aClosedRequestsEntriesRunAsIfTheyHadNone() {
    Recorded request = start("think now;@wait 1=think later");
    settle();
    request.close();
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_010), ZoneOffset.UTC));
    settle();
    assertNull(request.answer);
    assertEquals(List.of("later"), delivered(player));
  }

  @Test
  void nothingQueuedForAHaltedPlayer() {
    player.addFlag(Flag.HALTED);
    Recorded request = start("think a");
    assertEquals(0, request.pending());
  }

  @Test
  void outputPastTheLimitIsLeftOut() {
    Recorded request = start("think 12345;think 67890", 10);
    settle();
    assertEquals("12345\r\n", request.answer);
    assertTrue(request.outputCut());
  }

  @Test
  void commandsNeedingAConnectionAreRefused() {
    Recorded request = start("@doing hi;@program me=me/x");
    settle();
    assertEquals(
        Notify.NEEDS_CONNECTION + "\r\n" + Notify.NEEDS_CONNECTION + "\r\n", request.answer);
  }
}

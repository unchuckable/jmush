package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link CommandProcessor}: dispatch, permissions, switches and argument preparation -- the parts
 * the oracle corpus can't show (a SLAVE or VERBOSE player breaks its sentinels, queued commands
 * need the queue) or shows only through a real command's output.
 */
class CommandProcessorTest {

  private static final int UNIQUE_A = 1;
  private static final int MULTI_B = 2;

  private final List<CommandCall> calls = new ArrayList<>();
  private Database db;
  private MushObject room;
  private MushObject player;
  private CommandProcessor processor;

  @BeforeEach
  void setUp() {
    db = new Database();
    room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    MushObject god =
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
            .setOwner(DbRef.of(2));
    db.add(room);
    db.add(god);
    db.add(player);
    com.github.unchuckable.jmush.model.Locations.move(db, god, room.getDbRef());
    com.github.unchuckable.jmush.model.Locations.move(db, player, room.getDbRef());
    List<CommandEntry> commands = new ArrayList<>(BuiltinCommands.all());
    commands.add(probe("probe1", CallSequence.ONE_ARG));
    commands.add(probe("probe2", CallSequence.TWO_ARG));
    commands.add(probe("probeargv", CallSequence.TWO_ARG | CallSequence.ARGV));
    commands.add(probe("probeinterp", CallSequence.TWO_ARG | CallSequence.INTERP));
    commands.add(probe("probenoint", CallSequence.ONE_ARG | CallSequence.NOINTERP));
    commands.add(
        new CommandEntry(
            "probeloc", List.of(), CommandAccess.LOCATION, 0, CallSequence.ONE_ARG, calls::add));
    processor = new CommandProcessor(CommandTable.of(commands), TestParsers.PARSER, db);
  }

  private CommandEntry probe(String name, int callSequence) {
    return new CommandEntry(
        name,
        List.of(
            Switch.of("alpha", 1, UNIQUE_A),
            Switch.of("beta", 1, MULTI_B | Switch.MULTIPLE),
            Switch.of("noeval", 1, Switch.NOEVAL | Switch.MULTIPLE)),
        CommandAccess.PUBLIC,
        0,
        callSequence,
        calls::add);
  }

  private static List<String> received(ExecutionContext ctx, MushObject who) {
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(who.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  private List<String> type(String line) {
    return received(processor.typed(player, line), player);
  }

  @Test
  void twoArgumentCommandsSplitAtTheFirstTopLevelEquals() {
    type("probe2   a  [add(1,2)] =  f(x=y)  b ");
    CommandCall call = calls.get(0);
    // the first argument is always evaluated; the second isn't for an interactive non-INTERP one
    assertEquals("a 3", call.arg1());
    assertEquals("f(x=y) b", call.arg2());
    assertEquals("probe2 a [add(1,2)] = f(x=y) b", call.unparsed());
  }

  @Test
  void interpCommandsEvaluateTheSecondArgumentWithBracesStripped() {
    type("probeinterp x={a, b} [add(1,2)]");
    assertEquals("a, b 3", calls.get(0).arg2());
    type("probeinterp/noeval x={a, b} [add(1,2)]");
    assertEquals("a, b [add(1,2)]", calls.get(1).arg2());
    assertEquals(0, calls.get(1).key());
  }

  @Test
  void argvCommandsSplitAtTopLevelCommas() {
    type("probeargv x=a, b(c,d) ,{e,f}");
    assertEquals(List.of("a", "b(c,d)", "{e,f}"), calls.get(0).args());
  }

  @Test
  void queuedCommandsEvaluateTheirArgumentUnlessNointerp() {
    processor.process(player, player, false, "probe1 [add(1,2)]%0", List.of(Value.of("!")));
    assertEquals("3!", calls.get(0).arg1());
    processor.process(player, player, false, "probenoint [add(1,2)]%0", List.of(Value.of("!")));
    assertEquals("[add(1,2)]%0", calls.get(1).arg1());
    type("probe1 [add(1,2)]%0");
    assertEquals("[add(1,2)]%0", calls.get(2).arg1());
  }

  @Test
  void aQueuedThinkEvaluatesTwice() {
    assertEquals(List.of("[add(1,2)]"), type("think \\[add(1,2)\\]"));
    ExecutionContext queued =
        processor.process(player, player, false, "think \\[add(1,2)\\]", List.of());
    assertEquals(List.of("3"), received(queued, player));
  }

  @Test
  void switchesAreMinimallyMatchedAndUniqueOnesExclusive() {
    type("probe1/al/b/be x");
    assertEquals(UNIQUE_A | MULTI_B, calls.get(0).key());
    assertEquals(List.of("Illegal combination of switches."), type("probe1/alpha/alpha x"));
    assertEquals(List.of("Unrecognized switch 'zz' for command 'probe1'."), type("probe1/zz x"));
    assertEquals(List.of("Command think does not take switches."), type("think/x y"));
    assertEquals(1, calls.size());
  }

  @Test
  void commandNamesAreCaseInsensitiveAndHaveUnderscoreForms() {
    assertEquals(List.of("hi"), type("THINK hi"));
    assertEquals(List.of("hi"), type("__think hi"));
  }

  @Test
  void percentCIsTheCommandLineWithoutLeadingSpacesNotCompressed() {
    assertEquals(List.of("think   %c"), type("   think   %c"));
  }

  @Test
  void anUnmatchedLineIsEvaluatedThenAnsweredWithHuh() {
    ExecutionContext ctx = processor.typed(player, "xyzzy [setq(0,side)]");
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), received(ctx, player));
    assertEquals("side", ctx.command().getRegister(0).asString());
  }

  @Test
  void slavesMayNotThinkOrSpeak() {
    player.addFlag(Flag.SLAVE);
    assertEquals(List.of(Matching.NOPERM_MESSAGE), type("think hi"));
    assertEquals(List.of(Matching.NOPERM_MESSAGE), type("say hi"));
  }

  @Test
  void verbosePlayersSeeTheirCommandsFirst() {
    player.addFlag(Flag.VERBOSE);
    assertEquals(List.of("Player] think   hi", "hi"), type("think   hi"));
  }

  @Test
  void aHaltedObjectsCommandIsRefusedToItsOwner() {
    MushObject thing =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Thing")
            .setType(ObjectType.THING)
            .setOwner(DbRef.of(2))
            .addFlag(Flag.HALTED);
    db.add(thing);
    ExecutionContext ctx = processor.process(thing, player, false, "think hi", List.of());
    assertEquals(List.of("Attempt to execute command by halted object #3"), received(ctx, player));
    assertEquals(List.of(), received(ctx, thing));
    // a halted player may still type
    player.addFlag(Flag.HALTED);
    assertEquals(List.of("hi"), type("think hi"));
  }

  @Test
  void locationCommandsNeedAnInvokerWithALocation() {
    // a room has no location; it hears nothing itself, so look at the handler instead
    processor.typed(room, "probeloc x");
    assertEquals(List.of(), calls);
    processor.typed(player, "probeloc x");
    assertEquals(1, calls.size());
  }
}

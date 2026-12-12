package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.command.QueueRunner;
import com.github.unchuckable.jmush.model.CommandQueue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import com.github.unchuckable.jmush.persist.Snapshots;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Differential test: evaluates a corpus of mushcode snippets against jmush, asserting the result
 * matches oracle output recorded from a real TinyMUSH server. The corpus lives as JSON fixture
 * files under {@code src/test/resources/oracle/corpus/} (one per category, discovered
 * automatically) and is read straight off the classpath -- no live oracle connection or network
 * access is needed to run this test. When a corpus file gains new snippets, or oracle behavior
 * needs re-verification, run {@link OracleFixtureRecorder} against a live oracle to (re-)populate
 * the {@code expected} fields, then commit the updated fixtures.
 */
class CompatibilityOracleTest {

  // the parser keeps no per-evaluation state (that lives in ExecutionContext), so one instance
  // serves every snippet; the registry is the shared one plus the oracle config's aliases
  private static final MushcodeParser PARSER =
      new MushcodeParser(TestParsers.BUILTINS.forConfig(OracleWorld.ORACLE_CONFIG));

  private static final CommandTable COMMANDS =
      CommandTable.of(BuiltinCommands.all(), OracleWorld.ORACLE_CONFIG);

  /**
   * One test container per corpus file, discovered from the corpus directory on the test classpath
   * -- adding a category needs only a new JSON file, no code.
   */
  /**
   * The classpath directory holding the corpus files: core's; a module's corpus test overrides it
   * (with {@link #processor}), running its own files with this harness from core's test-jar.
   */
  protected String corpusDirectory() {
    return "/oracle/corpus";
  }

  /**
   * Both sides of every comparison go through this: a module whose output carries what can't be
   * reproduced (the wall-clock time of the recording) replaces it with a marker here. Unchanged by
   * default.
   */
  protected String normalizeVolatile(String transcript) {
    return transcript;
  }

  /** The command processor a case runs in, on its freshly built world. */
  protected CommandProcessor processor(OracleWorld.Built built) {
    // a table of its own, as @admin changes it
    return new CommandProcessor(COMMANDS.copy(), PARSER, built.database());
  }

  @TestFactory
  Stream<DynamicContainer> corpusMatchesOracle() throws IOException {
    List<String> names;
    try (Stream<Path> files = Files.list(OracleCorpus.classpathResource(corpusDirectory()))) {
      names =
          files
              .map(path -> path.getFileName().toString())
              .filter(name -> name.endsWith(".json"))
              .sorted()
              .toList();
    }
    List<DynamicContainer> containers = new ArrayList<>();
    for (String name : names) {
      containers.add(dynamicContainer(name, corpusTests(name)));
    }
    return containers.stream();
  }

  private Stream<DynamicTest> corpusTests(String resourceName) throws IOException {
    OracleCorpus.CorpusFile corpus =
        OracleCorpus.loadFromClasspath(corpusDirectory() + "/" + resourceName);
    // fail early on a malformed world, rather than once per case
    OracleWorld.build(corpus.world);
    return corpus.cases.stream()
        .map(
            c ->
                dynamicTest(
                    "\"" + c.describe() + "\"",
                    () -> {
                      assertNotNull(
                          c.expected,
                          () ->
                              "unrecorded case (no \"expected\" key) in "
                                  + resourceName
                                  + ": "
                                  + c.describe()
                                  + " -- run mvn test -Dtest=OracleFixtureRecorder");
                      assertEquals(
                          normalizeVolatile(c.expected),
                          normalizeVolatile(
                              c.commands != null
                                  ? runCommands(corpus.world, c)
                                  : evaluate(corpus.world, c)),
                          () -> "mismatch for: " + c.describe());
                    }));
  }

  /**
   * Evaluates one case in a freshly built copy of the file's world (so cases can't affect each
   * other), as the case's viewer, with world dbrefs placeholder-normalized like the recording.
   */
  private String evaluate(OracleCorpus.World world, OracleCorpus.Case c) {
    OracleWorld.Built built = OracleWorld.build(world);
    MushObject viewer = built.viewer(c.as);
    CommandProcessor processor = processor(built);
    runSetup(world, built, processor);
    // the oracle receives the input over a connection, so it passes process_input's filter, and
    // runs it as the typed command "think <input>"
    String input = TextRules.COMPATIBLE.filterInput(built.placeholders().substitute(c.input));
    ExecutionContext ctx = processor.typed(viewer, "think " + input);
    // what the viewer's connection received: messages the evaluation notified (e.g. "I don't see
    // that here."), then think's result -- each on its own line; an empty result prints nothing
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(viewer.getDbRef())) {
        lines.add(n.message());
      }
    }
    String shown = String.join("\r\n", lines);
    // queue_string: with ansi_colors on, a player without the ANSI flag gets the codes stripped
    if (built.database().config().ansiColors() && !viewer.hasFlag(Flag.ANSI)) {
      shown = Ansi.strip(shown);
    }
    return built.placeholders().normalize(shown);
  }

  /**
   * Runs a command case in a freshly built world: {@code as} types each command, and every viewer's
   * received messages are collected, as {@link OracleWorldSession#commands} does on the oracle.
   */
  private String runCommands(OracleCorpus.World world, OracleCorpus.Case c) {
    OracleWorld.Built built = OracleWorld.build(world);
    CommandProcessor processor = processor(built);
    runSetup(world, built, processor);
    Database db = built.database();
    List<ObjectRecord> before = Snapshots.objects(db);
    db.clearChanged(db.changedObjects());
    String actorKey = c.as == null ? OracleWorld.GOD : c.as;
    MushObject actor = built.viewer(c.as);
    int worldTop = built.database().top();
    List<String> viewers = OracleWorld.viewerKeys(world, actorKey);
    List<Map<String, String>> received = new ArrayList<>();
    QueueRunner queue = new QueueRunner(processor);
    for (String command : c.commands) {
      List<ExecutionContext> ran = new ArrayList<>();
      ran.add(processor.typed(actor, typed(built, command)));
      settleQueue(built.database(), queue, ran);
      Map<String, String> block = new LinkedHashMap<>();
      for (String viewer : viewers) {
        block.put(viewer, receivedBy(built, ran, built.viewer(viewer)));
      }
      received.add(block);
    }
    String checked = null;
    if (c.check != null) {
      MushObject god = built.viewer(null);
      checked =
          receivedBy(built, List.of(processor.typed(god, typed(built, "think " + c.check))), god);
    }
    assertChangesMarked(db, before);
    int top = built.database().top();
    return OracleWorld.normalizeCreated(
        OracleWorld.transcript(c.commands, received, checked),
        number -> number >= worldTop && number < top);
  }

  /**
   * The dump's safety net: every object whose saved form differs from {@code before} (or that is
   * new) must be marked as changed, or a dump would lose the change.
   */
  private static void assertChangesMarked(Database db, List<ObjectRecord> before) {
    BitSet marked = db.changedObjects();
    for (ObjectRecord now : Snapshots.objects(db)) {
      int number = now.dbRef().number();
      ObjectRecord old = number < before.size() ? before.get(number) : null;
      if (old != null && !old.dbRef().equals(now.dbRef())) {
        old = null;
      }
      if (!now.equals(old) && !marked.get(number)) {
        throw new AssertionError(
            "#" + number + " changed without being marked for the dump: " + old + " -> " + now);
      }
    }
  }

  /** The world's {@code setup} commands, typed before the case; their messages aren't kept. */
  private static void runSetup(
      OracleCorpus.World world, OracleWorld.Built built, CommandProcessor processor) {
    if (world == null || world.setup == null) {
      return;
    }
    QueueRunner queue = new QueueRunner(processor);
    for (OracleCorpus.SetupCommand step : world.setup) {
      List<ExecutionContext> ran = new ArrayList<>();
      ran.add(processor.typed(built.viewer(step.as), typed(built, step.command)));
      settleQueue(built.database(), queue, ran);
    }
  }

  /** A command line as the oracle receives it: placeholders filled, through process_input. */
  private static String typed(OracleWorld.Built built, String line) {
    return TextRules.COMPATIBLE.filterInput(built.placeholders().substitute(line));
  }

  /**
   * Runs the queue until nothing is left to run by itself, as the recorder waits for the oracle's:
   * the player queue, then the object queue a second later, then waits and timed semaphores, the
   * clock moved on to each; the commands that ran go to {@code ran}. Semaphore waits without a
   * timeout stay.
   */
  private static void settleQueue(Database db, QueueRunner queue, List<ExecutionContext> ran) {
    CommandQueue entries = db.queue();
    for (int step = 0; step < 10_000; step++) {
      if (entries.hasTop()) {
        queue.runTop(Integer.MAX_VALUE, ran);
        continue;
      }
      long now = db.clock().instant().getEpochSecond();
      long due = entries.nextDue();
      if (!entries.hasObjectEntries() && due == Long.MAX_VALUE) {
        break;
      }
      // the next second C's timer would handle something in
      long next = entries.hasObjectEntries() ? now + 1 : Math.max(now + 1, due);
      db.setClock(Clock.fixed(Instant.ofEpochSecond(next), db.clock().getZone()));
      entries.second(db, next);
    }
    queue.runTop(0, ran); // do_top always empties the registers
  }

  /**
   * What {@code viewer}'s connection received during the commands, ANSI-stripped and normalized.
   */
  private static String receivedBy(
      OracleWorld.Built built, List<ExecutionContext> contexts, MushObject viewer) {
    List<String> lines = new ArrayList<>();
    for (ExecutionContext ctx : contexts) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(viewer.getDbRef())) {
          lines.add(n.message());
        }
      }
    }
    String shown = String.join("\r\n", lines);
    if (built.database().config().ansiColors() && !viewer.hasFlag(Flag.ANSI)) {
      shown = Ansi.strip(shown);
    }
    return built.placeholders().normalize(shown);
  }
}

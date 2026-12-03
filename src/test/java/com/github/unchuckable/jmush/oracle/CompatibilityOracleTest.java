package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.TextRules;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
      new MushcodeParser(TestParsers.BUILTINS.withAliases(OracleWorld.ORACLE_CONFIG));

  /**
   * One test container per corpus file, discovered from the corpus directory on the test classpath
   * -- adding a category needs only a new JSON file, no code.
   */
  @TestFactory
  Stream<DynamicContainer> corpusMatchesOracle() throws IOException {
    List<String> names;
    try (Stream<Path> files = Files.list(OracleCorpus.classpathResource("/oracle/corpus"))) {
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
    OracleCorpus.CorpusFile corpus = OracleCorpus.loadFromClasspath(resourceName);
    // fail early on a malformed world, rather than once per case
    OracleWorld.build(corpus.world);
    return corpus.cases.stream()
        .map(
            c ->
                dynamicTest(
                    "\"" + c.input + "\"",
                    () -> {
                      assertNotNull(
                          c.expected,
                          () ->
                              "unrecorded case (no \"expected\" key) in "
                                  + resourceName
                                  + ": "
                                  + c.input
                                  + " -- run mvn test -Dtest=OracleFixtureRecorder");
                      assertEquals(
                          c.expected, evaluate(corpus.world, c), () -> "mismatch for: " + c.input);
                    }));
  }

  /**
   * Evaluates one case in a freshly built copy of the file's world (so cases can't affect each
   * other), as the case's viewer, with world dbrefs placeholder-normalized like the recording.
   */
  private String evaluate(OracleCorpus.World world, OracleCorpus.Case c) {
    OracleWorld.Built built = OracleWorld.build(world);
    ExecutionContext ctx =
        ExecutionContext.builder()
            .parser(PARSER)
            .database(built.database())
            .player(built.viewer(c.as))
            .build();
    // the oracle receives the input over a connection, so it passes process_input's filter
    String input = TextRules.COMPATIBLE.filterInput(built.placeholders().substitute(c.input));
    String result = PARSER.parse(input).evaluateExpression(ctx).toString();
    // think shows the messages the evaluation notified the viewer (e.g. "I don't see that here.")
    // before its result, each on its own line -- and an empty result prints no line at all
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(ctx.getExecutor().getDbRef())) {
        lines.add(n.message());
      }
    }
    if (!result.isEmpty() || lines.isEmpty()) {
      lines.add(result);
    }
    String shown = String.join("\r\n", lines);
    // queue_string: with ansi_colors on, a player without the ANSI flag gets the codes stripped
    if (built.database().config().ansiColors() && !ctx.getExecutor().hasFlag(Flag.ANSI)) {
      shown = Ansi.strip(shown);
    }
    return built.placeholders().normalize(shown);
  }
}

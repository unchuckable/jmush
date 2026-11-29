package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
public class CompatibilityOracleTest {

  private static final String ENACTOR_NAME = "Wizard";
  private static final String ENACTOR_DBREF = "#1";

  // the parser is stateless (all per-evaluation state lives in ExecutionContext), so one
  // instance serves every snippet -- rebuilding the reflection/LambdaMetafactory registry per
  // dynamic test was pure waste
  private static final MushcodeParser PARSER =
      new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));

  /**
   * One test container per corpus file, discovered from the corpus directory on the test classpath
   * -- adding a category needs only a new JSON file, no code.
   */
  @TestFactory
  Stream<DynamicContainer> corpusMatchesOracle() throws IOException, URISyntaxException {
    URL dir = CompatibilityOracleTest.class.getResource("/oracle/corpus");
    if (dir == null) {
      throw new IOException("corpus directory not found on the classpath");
    }
    List<String> names;
    try (Stream<Path> files = Files.list(Paths.get(dir.toURI()))) {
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
    OracleCorpus.File corpus = OracleCorpus.loadFromClasspath(resourceName);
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
                      assertEquals(c.expected, evaluate(c.input), () -> "mismatch for: " + c.input);
                    }));
  }

  private String evaluate(String mushcode) {
    ExecutionContext ctx =
        new ExecutionContext()
            .setEnactor(
                new MushObject().setName(ENACTOR_NAME).setDbRef(DbRef.parse(ENACTOR_DBREF)));
    return PARSER.parse(mushcode).evaluateExpression(ctx).toString();
  }
}

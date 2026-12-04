package com.github.unchuckable.jmush.oracle;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Regenerates the corpus fixture files under {@code src/test/resources/oracle/corpus/} by querying
 * a live oracle for every snippet's expected output. Not named {@code *Test}/{@code *Tests}/{@code
 * *TestCase}, so Surefire's default include globs skip it during normal {@code mvn test}/{@code mvn
 * clean install} runs; invoke it explicitly with {@code mvn test -Dtest=OracleFixtureRecorder}
 * whenever a corpus file gains new snippets or oracle behavior needs re-verification. Requires a
 * live TinyMUSH server, found through {@link OracleClient}'s connection parameters
 * (ORACLE_HOST/ORACLE_PORT/ORACLE_USER/ORACLE_PASS; a loopback host unless explicitly allowed).
 * Each file's world is first built on the jmush side ({@link OracleWorld#build}), so a malformed
 * world fails before anything is sent to the oracle.
 *
 * <p>By default every corpus file is re-recorded. To limit a run to specific files (e.g. after a
 * small edit to just one category), pass their names -- with or without the {@code .json} extension
 * -- as a comma-separated {@code oracle.corpus} system property: {@code mvn test
 * -Dtest=OracleFixtureRecorder -Doracle.corpus=math-functions,logic-functions}.
 *
 * <p>By default only <b>unrecorded</b> cases -- ones with no {@code "expected"} key at all (an
 * empty string is a real recorded result) -- are sent to the oracle; files with nothing new are
 * left untouched. So adding cases means writing just their {@code "input"} and running the
 * recorder. To re-verify every case against the oracle (e.g. after a server rebuild), add {@code
 * -Doracle.rerecord=true}.
 */
class OracleFixtureRecorder {

  private static OracleClient oracle;

  @BeforeAll
  static void connect() {
    assumeTrue(
        OracleClient.isReachable(),
        "No oracle server reachable at " + OracleClient.HOST + ":" + OracleClient.PORT);
    try {
      oracle = new OracleClient();
      oracle.login();
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @AfterAll
  static void disconnect() throws IOException {
    if (oracle != null) {
      try {
        oracle.quit();
      } finally {
        oracle.close();
      }
    }
  }

  /**
   * The corpus directory, relative to the module being built: core's; a module's recorder overrides
   * it, recording its own files with this recorder from core's test-jar.
   */
  protected Path corpusDirectory() {
    return Paths.get("src/test/resources/oracle/corpus");
  }

  @Test
  void recordCorpusFiles() throws IOException {
    Set<String> only = requestedCorpusNames();
    try (DirectoryStream<Path> files = Files.newDirectoryStream(corpusDirectory(), "*.json")) {
      for (Path path : files) {
        if (only.isEmpty() || only.contains(path.getFileName().toString())) {
          record(path);
        }
      }
    }
  }

  /**
   * Parses the {@code oracle.corpus} system property (comma-separated file names, with or without
   * {@code .json}) into the exact file names to restrict recording to. Empty means "all files".
   */
  private static Set<String> requestedCorpusNames() {
    String property = System.getProperty("oracle.corpus", "");
    if (property.trim().isEmpty()) {
      return new HashSet<>();
    }
    return Arrays.stream(property.split(","))
        .map(String::trim)
        .filter(name -> !name.isEmpty())
        .map(name -> name.endsWith(".json") ? name : name + ".json")
        .collect(Collectors.toCollection(HashSet::new));
  }

  private void record(Path path) throws IOException {
    boolean rerecord = Boolean.getBoolean("oracle.rerecord");
    OracleCorpus.CorpusFile corpus = OracleCorpus.loadFromFile(path);
    boolean anyToRecord = corpus.cases.stream().anyMatch(c -> rerecord || c.expected == null);
    if (!anyToRecord) {
      return;
    }
    // the same validation CompatibilityOracleTest does, before the oracle is touched
    OracleWorld.build(corpus.world);
    int recorded = 0;
    boolean perCase = corpus.cases.stream().anyMatch(c -> c.commands != null);
    if (perCase) {
      // commands change the world: each case gets a fresh one
      for (OracleCorpus.Case c : corpus.cases) {
        if (rerecord || c.expected == null) {
          try (OracleWorldSession world = OracleWorldSession.realize(oracle, corpus.world)) {
            c.expected =
                c.commands != null
                    ? world.commands(c.as, c.commands, c.check)
                    : world.eval(c.as, c.input);
          }
          recorded++;
        }
      }
    } else {
      try (OracleWorldSession world = OracleWorldSession.realize(oracle, corpus.world)) {
        for (OracleCorpus.Case c : corpus.cases) {
          if (rerecord || c.expected == null) {
            c.expected = world.eval(c.as, c.input);
            recorded++;
          }
        }
      }
    }
    OracleCorpus.save(path, corpus);
    System.out.println("Recorded " + recorded + " case(s) in " + path.getFileName());
  }
}

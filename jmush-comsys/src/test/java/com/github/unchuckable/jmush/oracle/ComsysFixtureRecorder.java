package com.github.unchuckable.jmush.oracle;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Records the comsys corpus against a live oracle: {@code mvn test -pl jmush-comsys
 * -Dtest=ComsysFixtureRecorder} (see {@link OracleFixtureRecorder}).
 */
class ComsysFixtureRecorder extends OracleFixtureRecorder {

  @Override
  protected Path corpusDirectory() {
    return Paths.get("src/test/resources/oracle/comsys");
  }
}

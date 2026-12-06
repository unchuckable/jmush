package com.github.unchuckable.jmush.oracle;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Records the mail corpus against a live oracle: {@code mvn test -pl jmush-mail
 * -Dtest=MailFixtureRecorder} (see {@link OracleFixtureRecorder}).
 */
class MailFixtureRecorder extends OracleFixtureRecorder {

  @Override
  protected Path corpusDirectory() {
    return Paths.get("src/test/resources/oracle/mail");
  }
}

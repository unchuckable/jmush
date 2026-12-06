package com.github.unchuckable.jmush.oracle;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.mail.MailModule;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The mail corpus ({@code src/test/resources/oracle/mail/}), run with core's oracle harness in
 * games with the mail module installed. Messages carry the time they were sent ({@code ctime()}
 * text, with or without seconds), which the recording can't reproduce: both sides show it as {@code
 * <time>}.
 */
class MailOracleTest extends CompatibilityOracleTest {

  private static final Pattern CTIME =
      Pattern.compile(
          "[A-Z][a-z]{2} [A-Z][a-z]{2} +[0-9]{1,2} [0-9]{2}:[0-9]{2}(:[0-9]{2})? [0-9]{4}");

  @Override
  protected String corpusDirectory() {
    return "/oracle/mail";
  }

  @Override
  protected String normalizeVolatile(String transcript) {
    return CTIME.matcher(transcript).replaceAll("<time>");
  }

  @Override
  protected CommandProcessor processor(OracleWorld.Built built) {
    return Game.assemble(built.database(), List.of(new MailModule())).processor();
  }
}

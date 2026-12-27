package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.HelpChecks;
import java.io.IOException;
import org.junit.jupiter.api.Test;

/** The module's {@code help.txt} and {@code wizhelp.txt}. */
class HelpTest {

  @Test
  void everyCommandAndFunctionHasATopic() throws IOException {
    HelpChecks.assertDocumented(new HttpModule(), HttpFunctions.class, WebhookCommands.class);
  }
}

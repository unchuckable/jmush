package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** What the oracle corpora can't show: subjects past LBUF, and the compiled-program size limit. */
class RegexpTest {

  @Test
  void deepBacktrackingDoesNotUseTheJavaStack() throws Exception {
    String subject = "ab".repeat(200_000);
    Regexp.Match match = Regexp.compile("^(ab)*$").exec(subject);
    assertEquals(subject.length(), match.group(0).length());
    assertEquals("ab", match.group(1));
    assertNull(Regexp.compile("^(ab)*$").exec(subject + "a"));
  }

  @Test
  void groupsKeepTheLastPassOnTheMatchingPath() throws Exception {
    Regexp.Match match = Regexp.compile("((a)|b)*").exec("aba");
    assertEquals("aba", match.group(0));
    assertEquals("a", match.group(1));
    assertEquals("a", match.group(2));
  }

  @Test
  void programsOf32767BytesOrMoreAreTooBig() {
    Regexp.RegexpException e =
        assertThrows(Regexp.RegexpException.class, () -> Regexp.compile("[ -~]".repeat(400)));
    assertEquals("regexp too big", e.getMessage());
  }
}

package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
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
  void catastrophicBacktrackingRunsOutOfStepsAndDoesntMatch() {
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> {
          assertNull(Regexp.compile("(a|aa)*[bc]").exec("a".repeat(40)));
          assertNull(Regexp.compile("a*a*a*a*[bc]").exec("a".repeat(200)));
          // the same patterns still match where they can
          assertEquals("aab", Regexp.compile("(a|aa)*[bc]").exec("aab").group(0));
        });
  }

  @Test
  void charactersBeyondLatin1AreNotTheEndOfTheString() throws Exception {
    // U+0100's low byte is 0, C's string terminator: it must not end the subject or the pattern
    String u100 = String.valueOf((char) 0x100);
    String u200 = String.valueOf((char) 0x200);
    String u141 = String.valueOf((char) 0x141);
    assertNull(Regexp.compile("a$").exec("a" + u100));
    assertNotNull(Regexp.compile("a.b").exec("a" + u100 + "b"));
    assertEquals(
        "a" + u100 + "b", Regexp.compile("a" + u100 + "b").exec("xa" + u100 + "b").group(0));
    assertNull(Regexp.compile("a" + u100 + "b").exec("a" + u200 + "b"));
    // nor is it cut to its low byte (0x41 is A)
    assertNull(Regexp.compile("a" + u141).exec("aA"));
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

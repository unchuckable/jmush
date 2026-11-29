package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class WildcardMatcherTest {

  @Test
  void starAndQuestionMark() {
    assertTrue(WildcardMatcher.matches("*", ""));
    assertTrue(WildcardMatcher.matches("a*c", "abbbc"));
    assertTrue(WildcardMatcher.matches("a*c", "ac"));
    assertFalse(WildcardMatcher.matches("a*c", "acb"));
    assertTrue(WildcardMatcher.matches("a?c", "abc"));
    assertFalse(WildcardMatcher.matches("a?c", "ac"));
    assertFalse(WildcardMatcher.matches("", "a"));
    assertTrue(WildcardMatcher.matches("", ""));
    assertTrue(WildcardMatcher.matches("**?", "x"));
  }

  @Test
  void backslashEscapesTheNextCharacter() {
    assertTrue(WildcardMatcher.matches("a\\*", "a*"));
    assertFalse(WildcardMatcher.matches("a\\*", "ab"));
    assertTrue(WildcardMatcher.matches("\\?", "?"));
    assertFalse(WildcardMatcher.matches("\\?", "x"));
    assertTrue(WildcardMatcher.matches("\\\\", "\\"));
  }

  @Test
  void trailingBackslashIsIgnored() {
    assertTrue(WildcardMatcher.matches("a\\", "a"));
    assertFalse(WildcardMatcher.matches("a\\", "ab"));
    assertTrue(WildcardMatcher.matches("*\\", "anything"));
  }

  @Test
  void caseFoldingIsAsciiOnly() {
    assertTrue(WildcardMatcher.matches("A*", "abc"));
    assertTrue(WildcardMatcher.matches("abc", "ABC"));
    // C's ToLower only folds A-Z, unlike Character.toLowerCase
    assertFalse(WildcardMatcher.matches("Ä", "ä"));
  }

  @Test
  void pathologicalPatternRunsInPolynomialTime() {
    String subject = "a".repeat(20_000);
    String pattern = "*a".repeat(30) + "*b";
    assertTimeoutPreemptively(
        Duration.ofSeconds(2), () -> assertFalse(WildcardMatcher.matches(pattern, subject)));
  }

  @Test
  void longSubjectDoesNotOverflowTheStack() {
    String subject = "x".repeat(1_000_000);
    assertTrue(WildcardMatcher.matches("x*?", subject));
    assertTrue(WildcardMatcher.matches("?".repeat(1_000_000), subject));
  }
}

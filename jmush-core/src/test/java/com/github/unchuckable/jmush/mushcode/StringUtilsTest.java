package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** {@link StringUtils#parseTo}: C's {@code parse_to} stopping rules. */
class StringUtilsTest {

  private static int parseTo(char delim, String s) {
    return StringUtils.parseTo(delim, s, 0, s.length());
  }

  @Test
  void runsOffTheEndWithoutTheDelimiter() {
    assertEquals(-1, parseTo(';', "Hans"));
  }

  @Test
  void escapesSkipTheNextCharacter() {
    assertEquals(2, parseTo(')', "%#)"));
    assertEquals(6, parseTo(')', "room%()"));
    assertEquals(6, parseTo(')', "room\\))"));
  }

  @Test
  void nestedBracketsAreSkipped() {
    assertEquals(8, parseTo(')', "room(%#))"));
    assertEquals(13, parseTo(',', "lcon(here,%#),name(##))"));
  }

  @Test
  void aCloserNotOnTheStackIsTheDelimiterEvenWithBracketsOpen() {
    // '(' unwinds to its own entry; the second ')' finds only ']' on the stack
    assertEquals(9, parseTo(')', "[room(%#))"));
    assertEquals(2, parseTo(')', "[a)b]"));
    assertEquals(2, parseTo(']', "(a]b)"));
  }

  @Test
  void aCloserUnwindsEverythingAboveItsEntry() {
    // ')' pops the '[' above its '(', so the ']' after it is no longer nested
    assertEquals(3, parseTo(']', "([)]"));
  }

  @Test
  void otherDelimitersCountOnlyWithTheStackEmpty() {
    assertEquals(-1, parseTo(',', "(a,b"));
    assertEquals(5, parseTo('}', "a[b]c}"));
    assertEquals(-1, parseTo('}', "a[b}"));
  }

  @Test
  void bracesAreSkippedCountingOnlyBraces() {
    assertEquals(5, parseTo(',', "{a,(}," + "x"));
    assertEquals(-1, parseTo(',', "{a,b"));
  }

  @Test
  void theStackForgetsBracketsPastItsLimit() {
    String deep = "(".repeat(StringUtils.NESTING_LIMIT + 1);
    // the 33rd '(' wasn't pushed, so the first ')' pops the 32nd and the 32 others close the rest
    String closed = deep + ")".repeat(StringUtils.NESTING_LIMIT) + ",";
    assertEquals(closed.length() - 1, parseTo(',', closed));
  }
}

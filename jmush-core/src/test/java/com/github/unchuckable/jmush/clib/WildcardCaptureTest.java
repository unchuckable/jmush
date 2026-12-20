package com.github.unchuckable.jmush.clib;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@link WildcardMatcher#capture} against a brute-force statement of the rule (each {@code *} takes
 * as little as lets the rest match, in order). That C's {@code wild()} follows this rule is checked
 * on the real server by the oracle corpora: {@code wildcard-captures.json} (200 seeded random
 * patterns) and {@code commands-listen.json}.
 */
class WildcardCaptureTest {

  @Test
  void capturesWhatEachWildcardMatched() {
    assertArrayEquals(new String[] {"a", "b", "cd"}, WildcardMatcher.capture("*?x*", "abxcd", 3));
    assertArrayEquals(new String[] {null, "aa"}, WildcardMatcher.capture("**x", "aax", 2));
    assertArrayEquals(
        new String[] {"a", null, "bc", "d"}, WildcardMatcher.capture("?**?", "abcd", 4));
    assertArrayEquals(new String[] {" world"}, WildcardMatcher.capture("HELLO*", "hello world", 1));
    assertArrayEquals(new String[] {"a"}, WildcardMatcher.capture("?*?", "abc", 1));
    assertArrayEquals(new String[2], WildcardMatcher.capture("abc", "ABC", 2));
    assertNull(WildcardMatcher.capture("a*", "bcd", 10));
  }

  @Test
  void matchesTheRuleOnRandomPatterns() {
    Random random = new Random(20261204);
    String patternChars = "ab*?";
    String subjectChars = "abA";
    for (int n = 0; n < 50_000; n++) {
      String pattern = randomString(random, patternChars, 1 + random.nextInt(8));
      String subject = randomString(random, subjectChars, random.nextInt(9));
      int nargs = random.nextInt(4) == 0 ? random.nextInt(3) : 10;
      String[] expected = shortestFirst(pattern, subject, nargs);
      String[] actual = WildcardMatcher.capture(pattern, subject, nargs);
      String what = pattern + " / " + subject + " / " + nargs;
      if (expected == null) {
        assertNull(actual, what);
      } else {
        assertArrayEquals(expected, actual, what);
      }
      assertEquals(expected != null, WildcardMatcher.matches(pattern, subject), what);
    }
  }

  private static String randomString(Random random, String chars, int length) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < length; i++) {
      s.append(chars.charAt(random.nextInt(chars.length())));
    }
    return s.toString();
  }

  /**
   * The rule itself, by brute force: try every way to split the subject, each {@code *} taking as
   * little as it can before the next one gets a turn, {@code ?} exactly one character, letters
   * compared without ASCII case. Returns the first {@code max} captures ({@code null} for an empty
   * one), or {@code null} if nothing matches. Exponential, fine for short random inputs.
   */
  private static String[] shortestFirst(String pattern, String subject, int max) {
    List<String> captures = new ArrayList<>();
    if (!match(pattern, 0, subject, 0, captures)) {
      return null;
    }
    String[] result = new String[max];
    for (int i = 0; i < max && i < captures.size(); i++) {
      result[i] = captures.get(i).isEmpty() ? null : captures.get(i);
    }
    return result;
  }

  private static boolean match(String pattern, int p, String subject, int s, List<String> out) {
    if (p == pattern.length()) {
      return s == subject.length();
    }
    char c = pattern.charAt(p);
    if (c == '*') {
      for (int end = s; end <= subject.length(); end++) {
        out.add(subject.substring(s, end));
        if (match(pattern, p + 1, subject, end, out)) {
          return true;
        }
        out.remove(out.size() - 1);
      }
      return false;
    }
    if (s == subject.length()) {
      return false;
    }
    if (c == '?') {
      out.add(subject.substring(s, s + 1));
      if (match(pattern, p + 1, subject, s + 1, out)) {
        return true;
      }
      out.remove(out.size() - 1);
      return false;
    }
    return lower(c) == lower(subject.charAt(s)) && match(pattern, p + 1, subject, s + 1, out);
  }

  private static char lower(char c) {
    return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
  }
}

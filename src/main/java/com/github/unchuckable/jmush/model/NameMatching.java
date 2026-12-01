package com.github.unchuckable.jmush.model;

/**
 * {@code stringutil.c}'s name comparisons, as object matching uses them: {@code string_compare}
 * (with {@code space_compress} on, the default), {@code string_prefix}, {@code string_match} and
 * {@code matches_exit_from_list}. Case folding and character classes are ASCII-only, like C's in
 * the C locale.
 */
public final class NameMatching {

  /** {@code EXIT_DELIMITER}: separates an exit's name from its aliases. */
  public static final char EXIT_DELIMITER = ';';

  private NameMatching() {
    // static helpers, do not instantiate
  }

  /**
   * {@code !string_compare(s1, s2)} with {@code space_compress}: ASCII case-insensitive, leading
   * whitespace ignored, any run of whitespace in one matching any run in the other, trailing
   * whitespace on either side ignored.
   */
  public static boolean stringCompare(String s1, String s2) {
    int i = skipSpace(s1, 0);
    int j = skipSpace(s2, 0);
    while (i < s1.length() && j < s2.length()) {
      char c1 = s1.charAt(i);
      char c2 = s2.charAt(j);
      if (isSpace(c1) && isSpace(c2)) {
        i = skipSpace(s1, i);
        j = skipSpace(s2, j);
      } else if (toLower(c1) == toLower(c2)) {
        i++;
        j++;
      } else {
        break;
      }
    }
    if (i < s1.length() && j < s2.length()) {
      return false;
    }
    if (i < s1.length() && isSpace(s1.charAt(i))) {
      return skipSpace(s1, i) == s1.length();
    }
    if (j < s2.length() && isSpace(s2.charAt(j))) {
      return skipSpace(s2, j) == s2.length();
    }
    return i == s1.length() && j == s2.length();
  }

  /**
   * {@code string_prefix(string, prefix)} as a truth value: {@code prefix} is a non-empty,
   * case-insensitive prefix of {@code string} starting at {@code from} (C returns the matched
   * length, so an empty prefix counts as no match).
   */
  public static boolean stringPrefix(String string, int from, String prefix) {
    int n = prefix.length();
    if (n == 0 || string.length() - from < n) {
      return false;
    }
    for (int k = 0; k < n; k++) {
      if (toLower(string.charAt(from + k)) != toLower(prefix.charAt(k))) {
        return false;
      }
    }
    return true;
  }

  /**
   * {@code string_match(src, sub)}: {@code sub} is a non-empty prefix of a word of {@code src},
   * words starting after any run of non-alphanumeric characters (so {@code box} matches {@code
   * Fixture_box} and {@code red ball}'s {@code ba}).
   */
  public static boolean stringMatch(String src, String sub) {
    if (sub.isEmpty()) {
      return false;
    }
    int i = 0;
    int n = src.length();
    while (i < n) {
      if (stringPrefix(src, i, sub)) {
        return true;
      }
      while (i < n && isAlnum(src.charAt(i))) {
        i++;
      }
      while (i < n && !isAlnum(src.charAt(i))) {
        i++;
      }
    }
    return false;
  }

  /**
   * {@code matches_exit_from_list(str, pattern)}: {@code str} is, case-insensitively, one of the
   * {@code ;}-separated names in {@code pattern} (an exit's full name), whitespace after each name
   * ignored. Names are matched whole, never as prefixes.
   */
  public static boolean matchesExitFromList(String str, String pattern) {
    int p = 0;
    int n = pattern.length();
    while (p < n) {
      int s = 0;
      while (s < str.length()
          && p < n
          && toLower(str.charAt(s)) == toLower(pattern.charAt(p))
          && pattern.charAt(p) != EXIT_DELIMITER) {
        s++;
        p++;
      }
      if (s == str.length()) {
        while (p < n && isSpace(pattern.charAt(p))) {
          p++;
        }
        if (p == n || pattern.charAt(p) == EXIT_DELIMITER) {
          return true;
        }
      }
      // on to the next name: past the next delimiter, and the whitespace after it
      while (p < n && pattern.charAt(p++) != EXIT_DELIMITER) {
        // skip
      }
      while (p < n && isSpace(pattern.charAt(p))) {
        p++;
      }
    }
    return false;
  }

  /** C-locale {@code isspace}. */
  static boolean isSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  private static int skipSpace(String s, int i) {
    while (i < s.length() && isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  private static boolean isAlnum(char c) {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
  }

  private static char toLower(char c) {
    return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c;
  }
}

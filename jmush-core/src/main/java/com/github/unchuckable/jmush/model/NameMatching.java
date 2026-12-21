package com.github.unchuckable.jmush.model;

import static com.github.unchuckable.jmush.clib.CLocale.isSpace;
import static com.github.unchuckable.jmush.clib.CLocale.skipSpace;

/**
 * {@code stringutil.c}'s name comparisons, as object matching uses them: {@code string_compare}
 * (with {@code space_compress} on, the default), {@code string_prefix}, {@code string_match} and
 * {@code matches_exit_from_list}. Names are text, so case folding and word characters follow the
 * server's {@link TextRules} (ASCII-only in compatible mode, as in C); whitespace is syntax and
 * always C's {@code isspace}.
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
  public static boolean stringCompare(TextRules text, String s1, String s2) {
    int i = skipSpace(s1, 0);
    int j = skipSpace(s2, 0);
    while (i < s1.length() && j < s2.length()) {
      char c1 = s1.charAt(i);
      char c2 = s2.charAt(j);
      if (isSpace(c1) && isSpace(c2)) {
        i = skipSpace(s1, i);
        j = skipSpace(s2, j);
      } else if (text.fold(c1) == text.fold(c2)) {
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
  public static boolean stringPrefix(TextRules text, String string, int from, String prefix) {
    int n = prefix.length();
    if (n == 0 || string.length() - from < n) {
      return false;
    }
    for (int k = 0; k < n; k++) {
      if (text.fold(string.charAt(from + k)) != text.fold(prefix.charAt(k))) {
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
  public static boolean stringMatch(TextRules text, String src, String sub) {
    return stringMatchAt(text, src, sub) >= 0;
  }

  /**
   * Where {@link #stringMatch} matched (C's {@code string_match} returns the position): the start
   * of the first word of {@code src} that {@code sub} is a prefix of, or -1.
   */
  public static int stringMatchAt(TextRules text, String src, String sub) {
    if (sub.isEmpty()) {
      return -1;
    }
    int i = 0;
    int n = src.length();
    while (i < n) {
      if (stringPrefix(text, src, i, sub)) {
        return i;
      }
      while (i < n && text.isWordChar(src.charAt(i))) {
        i++;
      }
      while (i < n && !text.isWordChar(src.charAt(i))) {
        i++;
      }
    }
    return -1;
  }

  /**
   * {@code matches_exit_from_list(str, pattern)}: {@code str} is, case-insensitively, one of the
   * {@code ;}-separated names in {@code pattern} (an exit's full name), whitespace after each name
   * ignored. Names are matched whole, never as prefixes.
   */
  public static boolean matchesExitFromList(TextRules text, String str, String pattern) {
    int p = 0;
    int n = pattern.length();
    while (p < n) {
      int s = 0;
      while (s < str.length()
          && p < n
          && text.fold(str.charAt(s)) == text.fold(pattern.charAt(p))
          && pattern.charAt(p) != EXIT_DELIMITER) {
        s++;
        p++;
      }
      if (s == str.length()) {
        p = skipSpace(pattern, p, n);
        if (p == n || pattern.charAt(p) == EXIT_DELIMITER) {
          return true;
        }
      }
      // on to the next name: past the next delimiter, and the whitespace after it
      while (p < n && pattern.charAt(p++) != EXIT_DELIMITER) {
        // skip
      }
      p = skipSpace(pattern, p, n);
    }
    return false;
  }
}

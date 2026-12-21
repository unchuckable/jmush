package com.github.unchuckable.jmush.clib;

/**
 * C's {@code <ctype.h>} in the "C" locale, which TinyMUSH runs in: only ASCII letters have case,
 * only ASCII digits are digits, and {@code isspace} is space plus tab through carriage return
 * (codes 9-13). Every other character -- including Latin-1's accented letters -- is none of these,
 * and case mapping leaves it alone. Java's own {@link Character} and {@link String} case methods
 * follow Unicode instead ({@code "ß".toUpperCase()} is {@code "SS"}, {@code 'é'} is a letter, codes
 * 28-31 are whitespace), so MUSH syntax and compatible-mode text use these.
 *
 * <p>The string methods return their argument itself when nothing changes, so the usual all-ASCII,
 * already-normalized case allocates nothing.
 */
public final class CLocale {

  private CLocale() {
    // static helpers, do not instantiate
  }

  /** {@code isspace}: space, or tab through carriage return (codes 9-13). */
  public static boolean isSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  /** {@code isdigit}: {@code 0}-{@code 9}. */
  public static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  /** {@code isupper}: {@code A}-{@code Z}. */
  public static boolean isUpper(char c) {
    return c >= 'A' && c <= 'Z';
  }

  /** {@code isalpha}: ASCII letters. */
  public static boolean isAlpha(char c) {
    return (c >= 'a' && c <= 'z') || isUpper(c);
  }

  /** {@code isalnum}: ASCII letters and digits. */
  public static boolean isAlnum(char c) {
    return isAlpha(c) || isDigit(c);
  }

  /** {@code toupper}: ASCII lowercase letters only. */
  public static char toUpper(char c) {
    return c >= 'a' && c <= 'z' ? (char) (c - 32) : c;
  }

  /** {@code tolower}: ASCII uppercase letters only. */
  public static char toLower(char c) {
    return isUpper(c) ? (char) (c + 32) : c;
  }

  /** {@link #toUpper(char)} over {@code s}; {@code s} itself if nothing changes. */
  public static String toUpper(String s) {
    int i = 0;
    while (i < s.length() && !(s.charAt(i) >= 'a' && s.charAt(i) <= 'z')) {
      i++;
    }
    if (i == s.length()) {
      return s;
    }
    char[] chars = s.toCharArray();
    for (; i < chars.length; i++) {
      chars[i] = toUpper(chars[i]);
    }
    return new String(chars);
  }

  /** {@link #toLower(char)} over {@code s}; {@code s} itself if nothing changes. */
  public static String toLower(String s) {
    int i = 0;
    while (i < s.length() && !isUpper(s.charAt(i))) {
      i++;
    }
    if (i == s.length()) {
      return s;
    }
    char[] chars = s.toCharArray();
    for (; i < chars.length; i++) {
      chars[i] = toLower(chars[i]);
    }
    return new String(chars);
  }

  /**
   * {@code minmatch(typed, name, minlen)}: all of {@code typed} starts {@code name} (case ignored),
   * and it is at least {@code minLength} long unless it's the whole name -- how C's name tables
   * ({@code search_nametab}) take abbreviations.
   */
  public static boolean minmatch(String typed, String name, int minLength) {
    int n = typed.length();
    return n <= name.length()
        && regionMatchesIgnoreCase(typed, 0, name, 0, n)
        && (n >= minLength || n == name.length());
  }

  /** Equal ignoring ASCII case only ({@code strcasecmp} in the C locale). */
  public static boolean equalsIgnoreCase(String a, String b) {
    return a.length() == b.length() && regionMatchesIgnoreCase(a, 0, b, 0, a.length());
  }

  /**
   * {@link String#regionMatches(boolean, int, String, int, int)} ignoring ASCII case only: false if
   * either region runs past its string.
   */
  public static boolean regionMatchesIgnoreCase(
      String s, int offset, String other, int otherOffset, int length) {
    if (offset < 0
        || otherOffset < 0
        || offset > s.length() - length
        || otherOffset > other.length() - length) {
      return false;
    }
    for (int k = 0; k < length; k++) {
      if (toLower(s.charAt(offset + k)) != toLower(other.charAt(otherOffset + k))) {
        return false;
      }
    }
    return true;
  }

  /** The first index at or after {@code from} that isn't {@link #isSpace}, or {@code to}. */
  public static int skipSpace(CharSequence s, int from, int to) {
    int i = from;
    while (i < to && isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  /** {@link #skipSpace(CharSequence, int, int)} up to the end of {@code s}. */
  public static int skipSpace(CharSequence s, int from) {
    return skipSpace(s, from, s.length());
  }

  /** The first index at or after {@code from} that is {@link #isSpace}, or the end of {@code s}. */
  public static int skipNonSpace(CharSequence s, int from) {
    int i = from;
    while (i < s.length() && !isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  /** {@code s} without leading {@link #isSpace} characters. */
  public static String stripLeading(String s) {
    int start = skipSpace(s, 0);
    return start == 0 ? s : s.substring(start);
  }

  /**
   * {@code s} trimmed of {@link #isSpace} characters, every inner run of them one space ({@code
   * munge_space}); {@code s} itself if that changes nothing.
   */
  public static String compressSpaces(String s) {
    int start = skipSpace(s, 0);
    int end = s.length();
    while (end > start && isSpace(s.charAt(end - 1))) {
      end--;
    }
    boolean clean = start == 0 && end == s.length();
    for (int i = start; clean && i < end; i++) {
      char c = s.charAt(i);
      clean = !isSpace(c) || (c == ' ' && !isSpace(s.charAt(i + 1)));
    }
    if (clean) {
      return s;
    }
    StringBuilder out = new StringBuilder(end - start);
    for (int i = start; i < end; ) {
      if (isSpace(s.charAt(i))) {
        out.append(' ');
        i = skipSpace(s, i, end);
      } else {
        out.append(s.charAt(i++));
      }
    }
    return out.toString();
  }

  /** {@code s} without leading and trailing {@link #isSpace} characters. */
  public static String strip(String s) {
    int start = skipSpace(s, 0);
    int end = s.length();
    while (end > start && isSpace(s.charAt(end - 1))) {
      end--;
    }
    return start == 0 && end == s.length() ? s : s.substring(start, end);
  }
}

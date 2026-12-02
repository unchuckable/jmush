package com.github.unchuckable.jmush.model;

/**
 * C's number reading, the one copy everything shares: {@code strtol}/{@code atoi} (glibc, LP64),
 * {@code predicates.c}'s {@code is_integer}/{@code is_number}, and {@code db.c}'s {@code
 * parse_dbref}. Character ranges rather than substrings, and nothing allocated, since {@code atoi}
 * is on the evaluator's hottest path. Digits and spaces are the C locale's ({@link CLocale}).
 */
public final class CNumbers {

  private CNumbers() {
    // static helper class, do not instantiate
  }

  /**
   * {@code strtol(s, NULL, 10)} on {@code s[from, to)}: leading C whitespace, an optional sign,
   * then digits as far as they go; {@code 0} if there are none. Out of range saturates at {@link
   * Long#MAX_VALUE}/{@link Long#MIN_VALUE}, as glibc does.
   */
  public static long strtol(CharSequence s, int from, int to) {
    int i = from;
    while (i < to && CLocale.isSpace(s.charAt(i))) {
      i++;
    }
    boolean negative = false;
    if (i < to && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    long parsed = 0; // accumulated negatively, so Long.MIN_VALUE is representable
    for (; i < to && CLocale.isDigit(s.charAt(i)); i++) {
      int digit = s.charAt(i) - '0';
      if (parsed < (Long.MIN_VALUE + digit) / 10) {
        return negative ? Long.MIN_VALUE : Long.MAX_VALUE;
      }
      parsed = parsed * 10 - digit;
    }
    if (negative) {
      return parsed;
    }
    return parsed == Long.MIN_VALUE ? Long.MAX_VALUE : -parsed;
  }

  /** {@link #strtol(CharSequence, int, int)} on all of {@code s}. */
  public static long strtol(CharSequence s) {
    return strtol(s, 0, s.length());
  }

  /**
   * C's {@code atoi}: {@code (int) strtol}, so large values wrap to 32 bits rather than clamp
   * ({@code 4294967297} is {@code 1}, {@code 99999999999999999999} is {@code -1}).
   */
  public static int atoi(CharSequence s, int from, int to) {
    return (int) strtol(s, from, to);
  }

  /** {@link #atoi(CharSequence, int, int)} on all of {@code s}. */
  public static int atoi(CharSequence s) {
    return (int) strtol(s, 0, s.length());
  }

  /** {@code is_integer}: optional spaces, an optional sign, at least one digit, spaces. */
  public static boolean isInteger(CharSequence s, int from, int to) {
    int i = skipSpace(s, from, to);
    if (i < to && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i == to) {
        return false;
      }
    }
    if (i >= to || !CLocale.isDigit(s.charAt(i))) {
      return false;
    }
    while (i < to && CLocale.isDigit(s.charAt(i))) {
      i++;
    }
    return skipSpace(s, i, to) == to;
  }

  /** {@link #isInteger(CharSequence, int, int)} on all of {@code s}. */
  public static boolean isInteger(CharSequence s) {
    return isInteger(s, 0, s.length());
  }

  /** {@code is_number}: like {@link #isInteger} plus an optional fraction; a digit somewhere. */
  public static boolean isNumber(CharSequence s, int from, int to) {
    int i = skipSpace(s, from, to);
    if (i < to && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
      i++;
      if (i == to) {
        return false;
      }
    }
    boolean gotOne = i < to && CLocale.isDigit(s.charAt(i));
    while (i < to && CLocale.isDigit(s.charAt(i))) {
      i++;
    }
    if (i < to && s.charAt(i) == '.') {
      i++;
    }
    if (i < to && CLocale.isDigit(s.charAt(i))) {
      gotOne = true;
    }
    while (i < to && CLocale.isDigit(s.charAt(i))) {
      i++;
    }
    return gotOne && skipSpace(s, i, to) == to;
  }

  /** {@link #isNumber(CharSequence, int, int)} on all of {@code s}. */
  public static boolean isNumber(CharSequence s) {
    return isNumber(s, 0, s.length());
  }

  /**
   * {@code parse_dbref} on {@code s[from, to)} (the text after a {@code #}): digits only, then
   * {@link #atoi}, so it wraps ({@code 4294967297} is {@code 1}); {@code -1} (NOTHING) for any
   * non-digit or a negative result. An empty range is {@code 0}, as in C.
   */
  public static int parseDbref(CharSequence s, int from, int to) {
    for (int i = from; i < to; i++) {
      if (!CLocale.isDigit(s.charAt(i))) {
        return -1;
      }
    }
    int x = atoi(s, from, to);
    return x >= 0 ? x : -1;
  }

  private static int skipSpace(CharSequence s, int i, int to) {
    while (i < to && CLocale.isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }
}

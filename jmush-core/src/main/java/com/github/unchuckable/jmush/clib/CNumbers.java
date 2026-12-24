package com.github.unchuckable.jmush.clib;

import java.util.HexFormat;
import java.util.OptionalInt;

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
    int i = CLocale.skipSpace(s, from, to);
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

  /**
   * {@code sscanf(s, "%d", &i)} on 64-bit glibc: {@link #atoi}, but empty when {@code s} holds no
   * number at all (C then leaves the target alone).
   */
  public static OptionalInt scanInt(CharSequence s) {
    int i = CLocale.skipSpace(s, 0);
    if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      i++;
    }
    return i < s.length() && CLocale.isDigit(s.charAt(i))
        ? OptionalInt.of(atoi(s))
        : OptionalInt.empty();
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
    int i = CLocale.skipSpace(s, from, to);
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
    return CLocale.skipSpace(s, i, to) == to;
  }

  /** {@link #isInteger(CharSequence, int, int)} on all of {@code s}. */
  public static boolean isInteger(CharSequence s) {
    return isInteger(s, 0, s.length());
  }

  /** {@code is_number}: like {@link #isInteger} plus an optional fraction; a digit somewhere. */
  public static boolean isNumber(CharSequence s, int from, int to) {
    int i = CLocale.skipSpace(s, from, to);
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
    return gotOne && CLocale.skipSpace(s, i, to) == to;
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

  /**
   * C's {@code atof}/{@code strtod} as {@code functions.c}'s {@code aton()} uses it: the longest
   * leading numeric prefix (after C-locale whitespace and a sign: {@code NaN}, {@code Inf[inity]},
   * a {@code 0x} hex float, or a decimal), {@code 0.0} on anything that doesn't start like a number
   * -- never throws. Allocation-free on the common plain-integer path. {@code Value#aton()} is this
   * over the value's text.
   */
  public static double atof(String s) {
    return atof(s, 0, s.length());
  }

  /** {@link #atof(String)} of {@code s[from, to)}. */
  public static double atof(String s, int from, int to) {
    // C99 strtod (which aton()/atof() ultimately delegate to) also recognizes NaN, Inf[inity] and
    // hex-float leading forms -- oracle-verified: e.g. eq(NaN,0) -> 0 (a real NaN compares unequal
    // to everything, including itself), add(Infinity,1) -> Inf, add(0x10,1) -> 17 (hex, no exponent
    // required despite the C99 grammar technically mandating one -- glibc's strtod accepts it).
    // A hand-written scanner for strtod's leading forms (whitespace, sign, then NaN, Inf[inity],
    // 0x hex float or decimal); no regex, and no allocation on the common plain-integer path.
    int n = to;
    int i = CLocale.skipSpace(s, from, to);
    boolean negative = false;
    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    if (i + 3 <= n && CLocale.regionMatchesIgnoreCase(s, i, "nan", 0, 3)) {
      return Double.NaN;
    }
    if (i + 3 <= n && CLocale.regionMatchesIgnoreCase(s, i, "inf", 0, 3)) {
      return negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
    }
    if (i + 1 < n && s.charAt(i) == '0' && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
      double hex = scanHexFloat(s, i + 2, n);
      if (!Double.isNaN(hex)) {
        return negative ? -hex : hex;
      }
    }
    int numberStart = i;
    long mantissa = 0;
    int digits = 0;
    while (i < n && CLocale.isDigit(s.charAt(i))) {
      if (digits < 18) {
        mantissa = mantissa * 10 + (s.charAt(i) - '0');
      }
      digits++;
      i++;
    }
    boolean simple = digits > 0 && digits <= 15;
    if (i < n && s.charAt(i) == '.') {
      int fractionStart = ++i;
      while (i < n && CLocale.isDigit(s.charAt(i))) {
        i++;
      }
      if (digits == 0 && i == fractionStart) {
        return 0.0; // a lone "." is no number
      }
      simple &= i == fractionStart;
    } else if (digits == 0) {
      return 0.0;
    }
    if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
      int j = i + 1;
      if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) {
        j++;
      }
      if (j < n && CLocale.isDigit(s.charAt(j))) {
        while (j < n && CLocale.isDigit(s.charAt(j))) {
          j++;
        }
        i = j;
        simple = false;
      }
    }
    if (simple) {
      // Up to 15 digits are exact in a double: no need for the decimal parser.
      return negative ? -(double) mantissa : (double) mantissa;
    }
    double magnitude = Double.parseDouble(s.substring(numberStart, i));
    return negative ? -magnitude : magnitude;
  }

  /**
   * The hex-float body after {@code 0x}, up to {@code n}: hex digits, an optional {@code .} and
   * fraction digits, an optional binary exponent {@code p[+-]digits}. NaN if there's no digit at
   * all (then strtod reads just the {@code 0}). The span is handed to {@link Double#parseDouble},
   * which rounds once and correctly, as glibc's {@code strtod} does ({@code 0x1000000000000081} is
   * {@code 2^60 + 256}); adding digits up in a double would round at every step.
   */
  private static double scanHexFloat(String s, int i, int n) {
    int start = i;
    boolean any = false;
    while (i < n && HexFormat.isHexDigit(s.charAt(i))) {
      i++;
      any = true;
    }
    int mantissaEnd = i;
    if (i < n && s.charAt(i) == '.') {
      i++;
      while (i < n && HexFormat.isHexDigit(s.charAt(i))) {
        i++;
        any = true;
      }
      mantissaEnd = i;
    }
    if (!any) {
      return Double.NaN;
    }
    int exponent = 0;
    if (i < n && (s.charAt(i) == 'p' || s.charAt(i) == 'P')) {
      int j = i + 1;
      boolean negativeExponent = false;
      if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) {
        negativeExponent = s.charAt(j) == '-';
        j++;
      }
      while (j < n && CLocale.isDigit(s.charAt(j))) {
        exponent = Math.min(exponent * 10 + (s.charAt(j++) - '0'), 100_000);
      }
      exponent = negativeExponent ? -exponent : exponent;
    }
    return Double.parseDouble("0x" + s.substring(start, mantissaEnd) + "p" + exponent);
  }
}

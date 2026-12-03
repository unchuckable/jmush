package com.github.unchuckable.jmush.config;

import java.util.OptionalInt;

/**
 * The few C-library rules config parsing needs, in the C locale TinyMUSH runs in: {@code isspace},
 * ASCII-only case mapping and {@code strtol}-based number reading. {@code config} depends on
 * nothing else in jmush, so these are kept here rather than shared with {@code model.CLocale} /
 * {@code model.CNumbers}, which follow the same rules.
 */
final class CText {

  private CText() {
    // static helpers, do not instantiate
  }

  /** {@code isspace}: space, or tab through carriage return (codes 9-13). */
  static boolean isSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  /** ASCII-only lowercase, as C's {@code tolower} (Java's folds Latin-1 too). */
  static String toLower(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      out.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
    }
    return out.toString();
  }

  /** ASCII-only uppercase, as C's {@code toupper} ({@code ß} stays {@code ß}). */
  static String toUpper(String s) {
    StringBuilder out = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      out.append(c >= 'a' && c <= 'z' ? (char) (c - 32) : c);
    }
    return out.toString();
  }

  /**
   * {@code sscanf(s, "%d", &i)} on 64-bit glibc: leading white space, an optional sign and at least
   * one digit, read by {@code strtol} (saturating at the {@code long} range) and stored into an
   * {@code int}, which keeps the low 32 bits -- {@code 4294967298} is {@code 2}, {@code
   * 99999999999999999999} is {@code -1}. Empty when there is no number (C leaves the target alone).
   */
  static OptionalInt scanInt(String s) {
    int i = 0;
    while (i < s.length() && isSpace(s.charAt(i))) {
      i++;
    }
    boolean negative = false;
    if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
      negative = s.charAt(i) == '-';
      i++;
    }
    int digits = i;
    long value = 0; // accumulated negatively, so Long.MIN_VALUE itself fits
    boolean overflow = false;
    for (; i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9'; i++) {
      int digit = s.charAt(i) - '0';
      if (value < (Long.MIN_VALUE + digit) / 10) {
        overflow = true;
      } else {
        value = value * 10 - digit;
      }
    }
    if (i == digits) {
      return OptionalInt.empty();
    }
    long result;
    if (overflow) {
      result = negative ? Long.MIN_VALUE : Long.MAX_VALUE;
    } else if (negative) {
      result = value;
    } else {
      result = value == Long.MIN_VALUE ? Long.MAX_VALUE : -value;
    }
    return OptionalInt.of((int) result);
  }

  /** {@code atoi}: {@code (int) strtol(s, NULL, 10)} -- {@link #scanInt}, but {@code 0} if none. */
  static int atoi(String s) {
    return scanInt(s).orElse(0);
  }
}

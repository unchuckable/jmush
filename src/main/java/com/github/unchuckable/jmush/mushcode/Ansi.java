package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.CLocale;

/**
 * ANSI color codes, as TinyMUSH 3.0 makes and measures them: the letter tables behind {@code
 * %x<letter>} ({@code eval.c}'s {@code ansi_chartab}) and {@code ansi()} ({@code funceval.c}'s
 * {@code ansi_nchartab}), {@code log.c}'s {@code strip_ansi}, and the visible length the measuring
 * functions take. Codes only ever come from {@code %x} and {@code ansi()}: connection input never
 * carries an escape character ({@code process_input}'s filter, {@code TextRules.filterInput}).
 *
 * <p>Lowercase letters are foreground colors and attributes, uppercase ones backgrounds: {@code
 * x}/{@code X} black, {@code r}/{@code R} red, {@code g}/{@code G} green, {@code y}/{@code Y}
 * yellow, {@code b}/{@code B} blue, {@code m}/{@code M} magenta, {@code c}/{@code C} cyan, {@code
 * w}/{@code W} white; {@code h} hilite, {@code i} inverse, {@code f} flash (blink), {@code u}
 * underline, {@code n} normal. Every other character has no code.
 */
public final class Ansi {

  /** {@code ESC_CHAR}. */
  public static final char ESC = '\033';

  /**
   * {@code ANSI_NORMAL}: what {@code %xn} emits, and what ends an {@code ansi()} or open {@code
   * %x}.
   */
  public static final String NORMAL = "\033[0m";

  /** The letters and their SGR numbers ({@code ansi.h}'s {@code N_ANSI_*}). */
  private static final String[][] CODES = {
    {"x", "30"}, {"r", "31"}, {"g", "32"}, {"y", "33"}, {"b", "34"}, {"m", "35"}, {"c", "36"},
    {"w", "37"}, {"X", "40"}, {"R", "41"}, {"G", "42"}, {"Y", "43"}, {"B", "44"}, {"M", "45"},
    {"C", "46"}, {"W", "47"}, {"h", "1"}, {"i", "7"}, {"f", "5"}, {"u", "4"}, {"n", "0"}
  };

  /** {@code ansi_nchartab}, by character (ASCII only: the rest of C's table is empty). */
  private static final String[] NUMBERS = new String[128];

  /** {@code ansi_chartab}: the full escape sequence for each letter. */
  private static final String[] SEQUENCES = new String[128];

  static {
    for (String[] code : CODES) {
      char letter = code[0].charAt(0);
      NUMBERS[letter] = code[1];
      SEQUENCES[letter] = ESC + "[" + code[1] + "m";
    }
  }

  private Ansi() {}

  /** The escape sequence {@code %x<c>} emits ({@code ansi_chartab}), or {@code null} if none. */
  public static String sequence(char c) {
    return c < SEQUENCES.length ? SEQUENCES[c] : null;
  }

  /** The SGR number {@code ansi()} emits for {@code c} ({@code ansi_nchartab}), or {@code null}. */
  public static String number(char c) {
    return c < NUMBERS.length ? NUMBERS[c] : null;
  }

  /**
   * {@code strip_ansi}: {@code s} without its escape sequences. An escape runs from the {@code ESC}
   * to the next C-locale letter, inclusive, or to the end. {@code s} itself if it has no escape.
   */
  public static String strip(String s) {
    int esc = s.indexOf(ESC);
    if (esc < 0) {
      return s;
    }
    StringBuilder out = new StringBuilder(s.length());
    out.append(s, 0, esc);
    int i = esc;
    int n = s.length();
    while (i < n) {
      char c = s.charAt(i);
      if (c == ESC) {
        i = skipSequence(s, i);
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }

  /** {@code strlen(strip_ansi(s))}, without building the stripped string. */
  public static int visibleLength(String s) {
    int esc = s.indexOf(ESC);
    if (esc < 0) {
      return s.length();
    }
    int length = esc;
    int i = esc;
    int n = s.length();
    while (i < n) {
      if (s.charAt(i) == ESC) {
        i = skipSequence(s, i);
      } else {
        length++;
        i++;
      }
    }
    return length;
  }

  /** The index after the escape sequence starting at {@code s[esc]}. */
  private static int skipSequence(String s, int esc) {
    int i = esc;
    int n = s.length();
    while (i < n && !CLocale.isAlpha(s.charAt(i))) {
      i++;
    }
    return i < n ? i + 1 : n;
  }
}

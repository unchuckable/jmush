package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;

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

  /**
   * What ends an {@code ansi()} with the {@code fix_ansi} patch on: an outer {@code ansi()} puts
   * its own codes in its place, and what is left is sent as {@link #NORMAL} ({@link
   * #endsToNormal}). Production's database is full of them. It is long as {@code NORMAL}, but isn't
   * one to the functions that look for it. Terminals would strike the text through.
   */
  public static final String ANSI_END = "\033[9m";

  /** {@code ANSI_HILITE}: bold. */
  public static final String HILITE = "\033[1m";

  /** {@code ANSI_CSI}: what every code starts with. */
  public static final String CSI = ESC + "[";

  /** The letters with a code; {@link #SGR} holds each one's SGR number ({@code N_ANSI_*}). */
  private static final String LETTERS = "xrgybmcwXRGYBMCWhifun";

  private static final int[] SGR = {
    30, 31, 32, 33, 34, 35, 36, 37, 40, 41, 42, 43, 44, 45, 46, 47, 1, 7, 5, 4, 0
  };

  /** The inverse of {@link #SGR} ({@code stringutil.c}'s {@code ansi_numtab}); 0 where none. */
  private static final char[] LETTER_BY_SGR = new char[48];

  /** {@code ansi_nchartab}, by character (ASCII only: the rest of C's table is empty). */
  private static final String[] NUMBERS = new String[128];

  /** {@code ansi_chartab}: the full escape sequence for each letter. */
  private static final String[] SEQUENCES = new String[128];

  static {
    for (int i = 0; i < LETTERS.length(); i++) {
      char letter = LETTERS.charAt(i);
      NUMBERS[letter] = Integer.toString(SGR[i]);
      SEQUENCES[letter] = CSI + SGR[i] + "m";
      LETTER_BY_SGR[SGR[i]] = letter;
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
   * The letter whose code has SGR number {@code sgr} ({@code translate()}'s {@code ansi_numtab}),
   * or 0 if none.
   */
  public static char letterFor(int sgr) {
    return sgr >= 0 && sgr < LETTER_BY_SGR.length ? LETTER_BY_SGR[sgr] : 0;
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
        i = sequenceEnd(s, i);
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }

  /** {@code s} as it is sent with {@code fix_ansi} on: every {@link #ANSI_END} a real reset. */
  public static String endsToNormal(String s) {
    return s.indexOf(ESC) < 0 ? s : s.replace(ANSI_END, NORMAL);
  }

  /**
   * {@code normal_to_white}, for a NOBLEED player: every return to normal ({@code ESC[0m}) is
   * followed by white, for clients that let the previous color bleed. Unlike C's, it never leaves a
   * sequence half written at the end of a buffer.
   */
  public static String normalToWhite(String s) {
    return s.indexOf(ESC) < 0 ? s : s.replace(NORMAL, NORMAL + ESC + "[37m");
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
        i = sequenceEnd(s, i);
      } else {
        length++;
        i++;
      }
    }
    return length;
  }

  /**
   * The index after the escape sequence starting at {@code s[esc]}, by {@code strip_ansi}'s rule:
   * through the next C-locale letter, or to the end. {@code strtrunc()} and {@code columns()} cut
   * by this rule too; compare {@link #codeEnd}.
   */
  public static int sequenceEnd(String s, int esc) {
    int i = esc;
    int n = s.length();
    while (i < n && !CLocale.isAlpha(s.charAt(i))) {
      i++;
    }
    return i < n ? i + 1 : n;
  }

  /**
   * The index after the escape sequence starting at {@code s[esc]}, by the rule {@code mid()},
   * {@code left()}, {@code right()}, {@code delete()} and {@code edit()} copy codes with: through
   * the next {@code m} ({@code ANSI_END}), or to the end. It differs from {@link #sequenceEnd} when
   * a letter other than {@code m} comes first -- only possible in text cut out of a code.
   */
  public static int codeEnd(String s, int esc) {
    int m = s.indexOf('m', esc);
    return m < 0 ? s.length() : m + 1;
  }

  /**
   * Whether the code at {@code s[i]} is {@link #NORMAL} (C's {@code strncmp(p, ANSI_NORMAL, 4)}).
   */
  public static boolean isNormalAt(String s, int i) {
    return s.startsWith(NORMAL, i);
  }

  /**
   * The copy loop {@code functions.c}'s {@code mid}/{@code left}/{@code right}/{@code delete}
   * share, for text with codes: visible characters are counted while fewer than {@code limit} have
   * been seen, and the one at count {@code c} is copied iff {@code from <= c < to} equals {@code
   * keepInside}. Every code met on the way is copied whole ({@link #codeEnd}), wherever it is, and
   * a {@link #NORMAL} follows unless the last one was a reset (cut, like C's {@code
   * safe_ansi_normal}, at LBUF). Codes after the last counted character aren't reached.
   */
  public static String copyVisible(String s, int limit, int from, int to, boolean keepInside) {
    AnsiWriter out = new AnsiWriter(s.length() + NORMAL.length());
    int count = 0;
    int i = 0;
    int n = s.length();
    while (i < n && count < limit) {
      char c = s.charAt(i);
      if (c == ESC) {
        i = out.appendCode(s, i);
      } else {
        if ((count >= from && count < to) == keepInside) {
          out.appendChar(c);
        }
        i++;
        count++;
      }
    }
    return out.finish();
  }

  /**
   * {@code strtrunc()}'s (and {@code columns()}'s) cut of text with codes: the first {@code number}
   * visible characters, with every code before the last of them ({@link #sequenceEnd}'s rule), and
   * a {@link #NORMAL} if there was any code at all (cut at LBUF).
   */
  public static String truncate(String s, int number) {
    StringBuilder out = new StringBuilder(s.length() + NORMAL.length());
    boolean coded = false;
    int count = 0;
    int i = 0;
    int n = s.length();
    while (i < n && count != number) {
      if (s.charAt(i) == ESC) {
        coded = true;
        int end = sequenceEnd(s, i);
        out.append(s, i, end);
        i = end;
      } else {
        int next = s.indexOf(ESC, i);
        int end = Math.min(next < 0 ? n : next, i + (number - count));
        out.append(s, i, end);
        count += end - i;
        i = end;
      }
    }
    if (coded) {
      Lbuf.appendTruncating(out, NORMAL);
    }
    return out.toString();
  }
}

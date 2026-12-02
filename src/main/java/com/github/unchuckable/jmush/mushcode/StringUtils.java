package com.github.unchuckable.jmush.mushcode;

/**
 * Scanning helper for the mushcode tokenizer: where {@code eval.c}'s {@code parse_to} would stop.
 */
public final class StringUtils {

  /** C's {@code stacklim}: {@code parse_to} remembers at most this many open brackets. */
  public static final int NESTING_LIMIT = 32;

  private static final char ESC = '\033';

  private StringUtils() {
    // static helper class, do not instantiate
  }

  /**
   * Index of the {@code delim} in {@code string[start, end)} where {@code parse_to(.., delim, ..)}
   * stops, or {@code -1} if it runs off the end. Its rules, which aren't plain bracket matching:
   *
   * <ul>
   *   <li>{@code \\} and {@code %} skip the next character.
   *   <li>{@code [} and {@code (} push their closer on a stack of at most {@value #NESTING_LIMIT}
   *       entries (past that they're forgotten); a {@code [} right after an ANSI escape doesn't.
   *   <li>A {@code ]} or {@code )} unwinds the stack down to the nearest matching entry, dropping
   *       any above it. If there's none, it <em>is</em> the delimiter when it equals {@code delim}
   *       -- even with other brackets still open -- and otherwise ordinary text.
   *   <li>{@code {} skips to its matching {@code }}, counting only braces (and escapes); unclosed,
   *       it runs to the end.
   *   <li>Any other {@code delim} (a {@code ,} or {@code }}) counts only with the stack empty.
   * </ul>
   */
  public static int parseTo(char delim, String string, int start, int end) {
    int sp = 0; // stack depth
    int closers = 0; // bit i set: stack[i] is ')', clear: ']'
    int i = start;
    while (i < end) {
      char c = string.charAt(i);
      switch (c) {
        case '\\':
        case '%':
          i += 2;
          break;
        case ']':
        case ')':
          {
            boolean paren = c == ')';
            int tp = sp - 1;
            while (tp >= 0 && (((closers >>> tp) & 1) == 1) != paren) {
              tp--;
            }
            if (tp >= 0) {
              sp = tp;
            } else if (c == delim) {
              return i;
            }
            i++;
          }
          break;
        case '{':
          {
            int level = 1;
            i++;
            while (i < end && level > 0) {
              char inner = string.charAt(i);
              if ((inner == '\\' || inner == '%') && i + 1 < end) {
                i++;
              } else if (inner == '{') {
                level++;
              } else if (inner == '}') {
                level--;
              }
              i++;
            }
          }
          break;
        default:
          if (c == delim && sp == 0) {
            return i;
          }
          if (sp < NESTING_LIMIT) {
            if (c == '(') {
              closers |= 1 << sp;
              sp++;
            } else if (c == '[' && (i == 0 || string.charAt(i - 1) != ESC)) {
              closers &= ~(1 << sp);
              sp++;
            }
          }
          i++;
          break;
      }
    }
    return -1;
  }
}

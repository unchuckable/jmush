package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code eval.c}'s {@code parse_to} as commands use it: splits a line at a delimiter, obeying
 * nesting, and transforms the piece it returns the way C's in-place copy does -- space compression,
 * brace stripping, escape stripping and the cleanup's trailing-space and {@code EV_STRIP_AROUND}
 * rules. (The parser has its own scans: {@link StringUtils#parseTo} finds where a piece ends,
 * {@link MushcodeParser#noEvalText} transforms a function argument.)
 *
 * <p>A cursor: {@link #next} returns the piece up to the next delimiter and moves past it; once a
 * piece ran off the end of the line, {@link #done} is true (C's {@code *dstr = NULL}).
 */
public final class ParseTo {

  /** {@code EV_STRIP}: a {@code {...}} group loses its braces. */
  public static final int STRIP = 0x1;

  /** {@code EV_STRIP_ESC}: a backslash escape loses its backslash. */
  public static final int STRIP_ESC = 0x2;

  /** {@code EV_STRIP_LS}: leading spaces go even without {@code space_compress}. */
  public static final int STRIP_LS = 0x4;

  /** {@code EV_STRIP_TS}: a trailing space goes even without {@code space_compress}. */
  public static final int STRIP_TS = 0x8;

  /** {@code EV_STRIP_AROUND}: a piece that is one {@code {...}} group loses the braces. */
  public static final int STRIP_AROUND = 0x10;

  /** {@code EV_NO_COMPRESS}: no space compression at all. */
  public static final int NO_COMPRESS = 0x20;

  private static final int STACK_LIMIT = StringUtils.NESTING_LIMIT;

  private final String line;
  private final boolean spaceCompress;
  private int pos;
  private boolean done;

  /**
   * @param spaceCompress {@code mudconf.space_compress}
   */
  public ParseTo(String line, boolean spaceCompress) {
    this(line, 0, spaceCompress);
  }

  public ParseTo(String line, int start, boolean spaceCompress) {
    this.line = line;
    this.pos = start;
    this.spaceCompress = spaceCompress;
  }

  /**
   * {@code parse_arglist}'s split: {@code text} (its whole extent first cut as a NUL-delimited
   * piece, like C's {@code parse_to(&text, '\0', 0)}) split at top-level commas into at most {@code
   * max} pieces, the last taking the rest, each cut with the mask {@code eval}.
   */
  public static List<String> arglist(String text, boolean spaceCompress, int eval, int max) {
    ParseTo cursor = new ParseTo(new ParseTo(text, spaceCompress).next('\0', 0), spaceCompress);
    List<String> pieces = new ArrayList<>();
    while (pieces.size() < max && !cursor.done()) {
      pieces.add(pieces.size() < max - 1 ? cursor.next(',', eval) : cursor.next('\0', eval));
    }
    return pieces;
  }

  /** Whether a piece ran off the end of the line: C's {@code dstr} is {@code NULL}. */
  public boolean done() {
    return done;
  }

  /** Consumes {@code c} if the rest of the line starts with it (C's {@code *dstr == c; dstr++}). */
  public boolean skip(char c) {
    if (done || pos >= line.length() || line.charAt(pos) != c) {
      return false;
    }
    pos++;
    return true;
  }

  /** The rest of the line, unconsumed; {@code null} once {@link #done}. */
  public String rest() {
    return done ? null : line.substring(pos);
  }

  /**
   * The next piece up to {@code delim} ({@code '\0'} for the end of the line), transformed per
   * {@code eval}; {@code null} once {@link #done}, as C returns {@code NULL} for a {@code NULL}
   * {@code dstr}.
   */
  public String next(char delim, int eval) {
    if (done) {
      return null;
    }
    int n = line.length();
    if (pos >= n) {
      done = true;
      return "";
    }
    boolean compress = spaceCompress && (eval & NO_COMPRESS) == 0;
    int c = pos;
    if ((spaceCompress || (eval & STRIP_LS) != 0) && (eval & NO_COMPRESS) == 0) {
      while (c < n && CLocale.isSpace(line.charAt(c))) {
        c++;
      }
    }
    StringBuilder out = new StringBuilder(n - c);
    int sp = 0;
    int closers = 0; // bit i set: stack[i] is ')', clear: ']'
    boolean first = true;
    while (c < n) {
      char ch = line.charAt(c);
      switch (ch) {
        case '\\', '%' -> {
          if (ch == '\\' && (eval & STRIP_ESC) != 0) {
            c++;
          } else {
            out.append(ch);
            c++;
          }
          if (c < n) {
            out.append(line.charAt(c));
            c++;
          }
          first = false;
        }
        case ']', ')' -> {
          boolean paren = ch == ')';
          int tp = sp - 1;
          while (tp >= 0 && (((closers >>> tp) & 1) == 1) != paren) {
            tp--;
          }
          if (tp >= 0) {
            sp = tp;
          } else if (ch == delim) {
            return finish(out, eval, first, c, c + 1);
          }
          first = false;
          out.append(ch);
          c++;
        }
        case '{' -> {
          int level = 1;
          if ((eval & STRIP) == 0) {
            out.append(ch);
          }
          c++;
          while (c < n && level > 0) {
            char inner = line.charAt(c);
            switch (inner) {
              case '\\', '%' -> {
                if (c + 1 < n) {
                  if (inner == '\\' && (eval & STRIP_ESC) != 0) {
                    c++;
                  } else {
                    out.append(inner);
                    c++;
                  }
                }
              }
              case '{' -> level++;
              case '}' -> level--;
              default -> {
                // copied below
              }
            }
            if (level > 0) {
              out.append(line.charAt(c));
              c++;
            }
          }
          if (level == 0) {
            if ((eval & STRIP) == 0) {
              out.append('}');
            }
            c++;
          }
          first = false;
        }
        default -> {
          if (ch == delim && sp == 0) {
            return finish(out, eval, first, c, c + 1);
          }
          switch (ch) {
            case ' ' -> {
              if (compress) {
                if (first) {
                  c++;
                  continue;
                } else if (line.charAt(c - 1) == ' ' && out.length() > 0) {
                  out.setLength(out.length() - 1);
                }
              }
            }
            case '[' -> {
              if (c > 0 && line.charAt(c - 1) == Ansi.ESC) {
                first = false;
              } else {
                if (sp < STACK_LIMIT) {
                  closers &= ~(1 << sp);
                  sp++;
                }
                first = false;
              }
            }
            case '(' -> {
              if (sp < STACK_LIMIT) {
                closers |= 1 << sp;
                sp++;
              }
              first = false;
            }
            default -> first = false;
          }
          out.append(ch);
          c++;
        }
      }
    }
    String piece = cleanup(out, eval, first, n);
    done = true;
    return piece;
  }

  private String finish(StringBuilder out, int eval, boolean first, int at, int resume) {
    String piece = cleanup(out, eval, first, at);
    pos = resume;
    return piece;
  }

  /** {@code parse_to_cleanup}, for a piece that stopped at index {@code at} of the line. */
  private String cleanup(StringBuilder out, int eval, boolean first, int at) {
    boolean noCompress = (eval & NO_COMPRESS) != 0;
    if ((spaceCompress || (eval & STRIP_TS) != 0)
        && !noCompress
        && !first
        && at > 0
        && line.charAt(at - 1) == ' '
        && out.length() > 0) {
      out.setLength(out.length() - 1);
    }
    if ((eval & STRIP_AROUND) != 0
        && out.length() > 0
        && out.charAt(0) == '{'
        && out.charAt(out.length() - 1) == '}') {
      int start = 1;
      int end = out.length() - 1;
      if ((spaceCompress && !noCompress) || (eval & STRIP_LS) != 0) {
        while (start < out.length() && CLocale.isSpace(out.charAt(start))) {
          start++;
        }
      }
      if ((spaceCompress && !noCompress) || (eval & STRIP_TS) != 0) {
        while (end > start && CLocale.isSpace(out.charAt(end - 1))) {
          end--;
        }
      }
      return start >= end ? "" : out.substring(start, end);
    }
    return out.toString();
  }
}

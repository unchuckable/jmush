package com.github.unchuckable.jmush.mushcode;

/**
 * An LBUF being written by C's code-aware copy loops ({@code functions.c}'s {@code mid}/{@code
 * left}/{@code right}/{@code delete}, {@code set.c}'s {@code edit_string} and {@code
 * COPY_ANSI_STR}): characters are added with {@code safe_chr}, color codes whole ({@link
 * Ansi#codeEnd}, cut at the buffer's end), and it remembers whether the last code was a reset
 * ({@code have_normal}, true before any code) so {@link #finish} can close a color left open.
 */
public final class AnsiWriter {

  private final StringBuilder out;
  private boolean haveNormal = true;

  /** An empty buffer with room for {@code capacity} characters before it grows. */
  public AnsiWriter(int capacity) {
    out = new StringBuilder(capacity);
  }

  /** The text so far, for writers that append to it directly ({@code safe_str} pieces). */
  public StringBuilder buffer() {
    return out;
  }

  /** {@code safe_chr}: {@code c}, unless the buffer is full. */
  public void appendChar(char c) {
    if (out.length() < Lbuf.MAX_LENGTH) {
      out.append(c);
    }
  }

  /**
   * Copies the code starting at {@code s[esc]} whole (through the next {@code m}, see {@link
   * Ansi#codeEnd}; cut at the buffer's end) and notes whether it was a reset.
   *
   * @return the index after the code
   */
  public int appendCode(String s, int esc) {
    int end = Ansi.codeEnd(s, esc);
    Lbuf.appendTruncating(out, s, esc, end);
    haveNormal = Ansi.isNormalAt(s, esc);
    return end;
  }

  /** {@code COPY_ANSI_STR}: all of {@code s}, character by character, each code whole. */
  public void appendCoded(String s) {
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c == Ansi.ESC) {
        i = appendCode(s, i);
      } else {
        appendChar(c);
        i++;
      }
    }
  }

  /** Whether the last code copied was {@link Ansi#NORMAL} (true if there was none). */
  public boolean lastCodeWasReset() {
    return haveNormal;
  }

  /**
   * The text, with a {@link Ansi#NORMAL} added unless the last code was a reset (C's {@code
   * safe_ansi_normal}, cut at LBUF).
   */
  public String finish() {
    if (!haveNormal) {
      Lbuf.appendTruncating(out, Ansi.NORMAL);
    }
    return out.toString();
  }

  @Override
  public String toString() {
    return out.toString();
  }
}

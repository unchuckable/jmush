package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.clib.CBuffers;
import com.github.unchuckable.jmush.clib.CNumbers;

/**
 * C's reading primitives over a flatfile's text ({@code db.c}'s {@code getref}, {@code
 * getstring_noalloc}, and {@code getc}/{@code ungetc}), read as ISO-8859-1 bytes.
 */
public final class FlatfileInput {

  /** {@code EOF}. */
  public static final int EOF = -1;

  /** {@code CBuffers.SBUF_SIZE}: {@code getref}'s {@code fgets} reads at most this minus one. */
  private final String text;

  private int pos;

  public FlatfileInput(String text) {
    this.text = text;
  }

  public int getc() {
    return pos < text.length() ? text.charAt(pos++) : EOF;
  }

  public void ungetc(int c) {
    if (c != EOF) {
      pos--;
    }
  }

  public int peek() {
    return pos < text.length() ? text.charAt(pos) : EOF;
  }

  /** The line number of the next character, for messages. */
  public int line() {
    int line = 1;
    for (int i = 0; i < pos && i < text.length(); i++) {
      if (text.charAt(i) == '\n') {
        line++;
      }
    }
    return line;
  }

  /** {@code getref}: {@code fgets} a line (at most 63 characters) and {@code atoi} it. */
  public int getref() {
    int start = pos;
    while (pos < text.length() && pos - start < CBuffers.SBUF_SIZE - 1) {
      if (text.charAt(pos++) == '\n') {
        break;
      }
    }
    return CNumbers.atoi(text, start, pos);
  }

  /**
   * {@code getstring_noalloc}: with {@code quoted} strings ({@code V_QUOTED}) and a leading {@code
   * "}, up to the next unescaped {@code "} ({@code \\} quotes the next character) and the newline
   * after it; otherwise up to a newline not after a CR. A NUL or the end ends it either way.
   */
  public String getstring(boolean quoted) {
    StringBuilder buf = new StringBuilder();
    int c = getc();
    if (!quoted || c != '"') {
      ungetc(c);
      int lastc = 0;
      while (true) {
        int prev = lastc;
        c = getc();
        lastc = c;
        if (c == 0 || c == EOF) {
          return buf.toString();
        }
        if (c == '\n' && prev != '\r') {
          return buf.toString();
        }
        buf.append((char) c);
      }
    }
    while (true) {
      c = getc();
      if (c == '"') {
        c = getc();
        if (c != '\n') {
          ungetc(c);
        }
        return buf.toString();
      } else if (c == '\\') {
        c = getc();
      }
      if (c == 0 || c == EOF) {
        return buf.toString();
      }
      buf.append((char) c);
    }
  }
}

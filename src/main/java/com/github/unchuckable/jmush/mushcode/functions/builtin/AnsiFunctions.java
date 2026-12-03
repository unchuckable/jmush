package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/**
 * The color functions ({@code funceval.c}): {@code ansi()} and {@code stripansi()}. The functions
 * that measure text ({@code strlen}, {@code ljust}, {@code pos}, ...) skip codes themselves, see
 * {@link Ansi#visibleLength}.
 */
public final class AnsiFunctions {

  /**
   * {@code ansi(codes, text)}: {@code text} in the colors {@code codes} names, one letter each
   * (letters without a code are skipped, see {@link Ansi}), followed by a reset. With {@code
   * ansi_colors} off or no {@code codes}, just {@code text}; with only unknown letters, {@code
   * text} and the reset.
   *
   * <p>The codes and text stop at {@code LBUF_SIZE - 5} (so the reset always fits), each code and
   * the text with {@code safe_str}'s cut rule, then the reset. A listed divergence (DESIGN.md): C
   * writes straight into the buffer it's called in and counts these limits from that buffer's start
   * -- writing nothing at all once it holds more than {@code LBUF_SIZE - 11} characters -- while
   * jmush measures from the start of {@code ansi()}'s own result, as if called at the start of a
   * fresh buffer, and leaves the cut to the enclosing output's LBUF limit. Tracking C's write
   * position cost every function call a few percent; the difference shows only within a few
   * characters of 8000.
   */
  @MushFunction(name = "ansi")
  public static Value ansi(ExecutionContext ctx, Value codes, Value text) {
    String letters = codes.asString();
    if (!ctx.database().config().ansiColors() || letters.isEmpty()) {
      return text;
    }
    int max = Lbuf.SIZE - 5;
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < letters.length(); i++) {
      String number = Ansi.number(letters.charAt(i));
      if (number != null) {
        if (out.length() > 0) {
          if (out.length() < max) {
            out.append(';');
          }
        } else {
          copyAnywhere(out, "\033[", max);
        }
        copySafe(out, number, max);
      }
    }
    if (out.length() > 0 && out.length() < max) {
      out.append('m');
    }
    copySafe(out, text.asString(), max);
    copyAnywhere(out, Ansi.NORMAL, Lbuf.MAX_LENGTH);
    return Value.of(out.toString());
  }

  /** {@code stripansi(text)}: {@code text} without its color codes ({@link Ansi#strip}). */
  @MushFunction(name = "stripansi")
  public static Value stripansi(ExecutionContext ctx, Value text) {
    String s = text.asString();
    String stripped = Ansi.strip(s);
    return stripped == s ? text : Value.of(stripped);
  }

  /**
   * {@code safe_copy_str} with a limit: whole if it fits, else cut only past 7 characters' room.
   */
  private static void copySafe(StringBuilder out, String s, int max) {
    int room = max - out.length();
    if (s.length() <= room) {
      out.append(s);
    } else if (room > 7) {
      out.append(s, 0, room);
    }
  }

  /** {@code safe_copy_known_str} of a short string ({@code safe_copy_chr} too): cut anywhere. */
  private static void copyAnywhere(StringBuilder out, String s, int max) {
    int room = max - out.length();
    if (room > 0) {
      out.append(s, 0, Math.min(s.length(), room));
    }
  }

  private AnsiFunctions() {
    // static provider class, do not instantiate
  }
}

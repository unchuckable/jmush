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
   * Where {@code ansi()}'s codes and text stop ({@code LBUF_SIZE - 5}), so the closing reset always
   * fits.
   */
  private static final int ANSI_LIMIT = Lbuf.SIZE - 5;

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
   *
   * <p>With the {@code fix_ansi} production patch on, the call ends with {@link Ansi#ANSI_END}
   * instead of a reset, and those in {@code text}, where nested calls ended, become this call's
   * codes (none if no letter has one) before the cut. A {@code %xn} in {@code text} stays a reset.
   */
  @MushFunction(name = "ansi")
  public static Value ansi(ExecutionContext ctx, Value codes, Value text) {
    String letters = codes.asString();
    if (!ctx.database().config().ansiColors() || letters.isEmpty()) {
      return text;
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < letters.length(); i++) {
      String number = Ansi.number(letters.charAt(i));
      if (number != null) {
        if (out.length() > 0) {
          if (out.length() < ANSI_LIMIT) {
            out.append(';');
          }
        } else {
          Lbuf.appendTruncating(out, Ansi.CSI, 0, Ansi.CSI.length(), ANSI_LIMIT);
        }
        Lbuf.appendSafeStr(out, number, ANSI_LIMIT);
      }
    }
    if (out.length() > 0 && out.length() < ANSI_LIMIT) {
      out.append('m');
    }
    String body = text.asString();
    boolean fix = ctx.database().config().fixAnsi();
    if (fix && body.indexOf(Ansi.ESC) >= 0) {
      body = body.replace(Ansi.ANSI_END, out);
    }
    Lbuf.appendSafeStr(out, body, ANSI_LIMIT);
    Lbuf.appendTruncating(out, fix ? Ansi.ANSI_END : Ansi.NORMAL);
    return Value.of(out.toString());
  }

  /** {@code stripansi(text)}: {@code text} without its color codes ({@link Ansi#strip}). */
  @MushFunction(name = "stripansi")
  public static Value stripansi(ExecutionContext ctx, Value text) {
    String s = text.asString();
    String stripped = Ansi.strip(s);
    return stripped == s ? text : Value.of(stripped);
  }

  private AnsiFunctions() {
    // static provider class, do not instantiate
  }
}

package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * {@code %x<letter>}/{@code %X<letter>} ({@code eval.c}'s {@code case 'x'}), and the {@link #RESET}
 * an {@code exec()} appends when its text left a color open. Both emit nothing while {@code
 * ansi_colors} is off -- not even an unknown letter -- which is why they read the configuration at
 * evaluation time and aren't constant. With it on, a letter with a code ({@link Ansi#sequence})
 * emits the escape sequence, any other letter is copied (uppercased for {@code %X}, C's {@code
 * isupper(savec)} step, which leaves a sequence's {@code ESC} alone).
 */
public final class AnsiExpression implements Expression {

  /**
   * {@code exec()}'s closing {@code safe_ansi_normal}: added by the parser at the end of a scan
   * whose last coded {@code %x} wasn't {@code %xn}.
   */
  public static final AnsiExpression RESET = new AnsiExpression(Ansi.NORMAL, "%xn");

  private static final Value EMPTY = Value.of("");

  private final Value colored;

  /** The substitution as written, for {@link #toString}. */
  private final String source;

  private AnsiExpression(String colored, String source) {
    this.colored = Value.of(colored);
    this.source = source;
  }

  /** {@code %x<letter>}, or {@code %X<letter>} when {@code upper}. */
  public static AnsiExpression of(char letter, boolean upper) {
    String sequence = Ansi.sequence(letter);
    String source = (upper ? "%X" : "%x") + letter;
    if (sequence != null) {
      return new AnsiExpression(sequence, source);
    }
    return new AnsiExpression(String.valueOf(upper ? CLocale.toUpper(letter) : letter), source);
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return context.database().config().ansiColors() ? colored : EMPTY;
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  @Override
  public String toString() {
    return source;
  }
}

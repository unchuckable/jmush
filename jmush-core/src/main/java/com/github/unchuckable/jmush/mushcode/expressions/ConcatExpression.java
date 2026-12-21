package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;

/**
 * A sequence of sub-expressions whose results are concatenated in order -- what the parser produces
 * for any text mixing literals with substitutions or function calls. Constant exactly when every
 * child is.
 *
 * <p>The result is one of C's LBUFs ({@code exec()}'s output buffer), so it stops at {@link
 * Lbuf#MAX_LENGTH} characters; every child is still evaluated, for its side effects, after it's
 * full. Each child is cut the way C's writer for it cuts (oracle-verified, {@code
 * output-limits.json}): literal text, {@code %q} registers, {@code %r} and the like anywhere
 * ({@code exec()}'s copy, {@code safe_known_str}); {@code %0}-{@code %9} and {@code %_} variables
 * with {@code safe_str}'s rule (dropped with 7 or fewer characters of room); a {@code [...]} block
 * like the rest, except when the buffer is already past {@link Lbuf#NESTED_EXEC_THRESHOLD} -- then
 * C evaluates it into a fresh LBUF and copies that back with {@code safe_str}. A function called in
 * place writes its pieces into C's shared buffer with its own primitives; here its finished result
 * is cut anywhere, which can differ from C in the last piece when the buffer fills up inside it.
 */
public final class ConcatExpression implements Expression {

  private static final byte TRUNCATE = 0;
  private static final byte SAFE_STR = 1;
  private static final byte NESTED_EXEC = 2;

  private final List<Expression> expressions;
  private final byte[] overflowModes;
  private final boolean constant;

  /**
   * The previous result's length, to size the next builder: the same node tends to produce
   * similar-sized output each time (an attribute body run per list element). Only a hint, so an
   * unsynchronized race on it is harmless.
   */
  private int sizeHint = 16;

  public ConcatExpression(List<Expression> expressions) {
    this.expressions = expressions;
    this.constant = areAllConstant(expressions);
    this.overflowModes = new byte[expressions.size()];
    for (int i = 0; i < overflowModes.length; i++) {
      overflowModes[i] = overflowMode(expressions.get(i));
    }
  }

  private static boolean areAllConstant(List<Expression> expressions) {
    for (Expression thisExpression : expressions) {
      if (!thisExpression.isConstant()) {
        return false;
      }
    }
    return true;
  }

  private static byte overflowMode(Expression expression) {
    if (expression instanceof MandatoryMatchExpression) {
      return NESTED_EXEC;
    }
    if (expression instanceof ArgumentExpression || expression instanceof VariableExpression) {
      return SAFE_STR;
    }
    return TRUNCATE;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    StringBuilder builder = new StringBuilder(sizeHint);
    for (int i = 0; i < overflowModes.length; i++) {
      String piece = expressions.get(i).evaluateExpression(context).asString();
      if (piece.length() <= Lbuf.MAX_LENGTH - builder.length()) {
        builder.append(piece);
      } else {
        appendOverflowing(builder, piece, overflowModes[i]);
      }
    }
    sizeHint = Math.max(16, builder.length());
    return Value.of(builder.toString());
  }

  private static void appendOverflowing(StringBuilder builder, String piece, byte mode) {
    if (mode == SAFE_STR
        || (mode == NESTED_EXEC && builder.length() > Lbuf.NESTED_EXEC_THRESHOLD)) {
      Lbuf.appendSafeStr(builder, piece);
    } else {
      Lbuf.appendTruncating(builder, piece);
    }
  }

  @Override
  public boolean isConstant() {
    return this.constant;
  }

  /** A debugging form: the pieces' own, one after another. */
  @Override
  public String toString() {
    StringBuilder text = new StringBuilder();
    for (Expression expression : expressions) {
      text.append(expression);
    }
    return text.toString();
  }
}

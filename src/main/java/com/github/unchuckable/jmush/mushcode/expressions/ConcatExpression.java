package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;

/**
 * A sequence of sub-expressions whose results are concatenated in order -- what the parser produces
 * for any text mixing literals with substitutions or function calls. Constant exactly when every
 * child is.
 */
public class ConcatExpression implements Expression {

  private final List<Expression> expressions;
  private final boolean constant;

  public ConcatExpression(List<Expression> expressions) {
    this.expressions = expressions;
    this.constant = areAllConstant(expressions);
  }

  private boolean areAllConstant(List<Expression> expressions) {
    for (Expression thisExpression : expressions) {
      if (!thisExpression.isConstant()) {
        return false;
      }
    }
    return true;
  }

  /**
   * The previous result's length, to size the next builder: the same node tends to produce
   * similar-sized output each time (an attribute body run per list element). Only a hint, so an
   * unsynchronized race on it is harmless.
   */
  private int sizeHint = 16;

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    StringBuilder builder = new StringBuilder(sizeHint);
    for (Expression thisExpression : expressions) {
      builder.append(thisExpression.evaluateExpression(context).asString());
    }
    sizeHint = Math.max(16, builder.length());
    return Value.of(builder.toString());
  }

  @Override
  public boolean isConstant() {
    return this.constant;
  }
}

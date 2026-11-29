package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * {@code %0}-{@code %9}: an argument of the current evaluation ({@link
 * ExecutionContext#getArgument}), empty when there's no such argument (as at top level).
 */
public final class ArgumentExpression implements Expression {

  private static final ArgumentExpression[] INSTANCES = new ArgumentExpression[10];

  static {
    for (int i = 0; i < INSTANCES.length; i++) {
      INSTANCES[i] = new ArgumentExpression(i);
    }
  }

  private final int index;

  private ArgumentExpression(int index) {
    this.index = index;
  }

  /** The shared instance for {@code %<digit>}. */
  public static ArgumentExpression of(int digit) {
    return INSTANCES[digit];
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return context.getArgument(index);
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  @Override
  public String toString() {
    return "%" + index;
  }
}

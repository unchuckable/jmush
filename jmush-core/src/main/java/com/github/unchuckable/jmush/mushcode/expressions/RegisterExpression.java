package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/** {@code %q0}-{@code %q9} local-register substitution. */
public final class RegisterExpression implements Expression {

  private final int index;

  public RegisterExpression(int index) {
    this.index = index;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return context.command().getRegister(index);
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  @Override
  public String toString() {
    return "%q" + index;
  }
}

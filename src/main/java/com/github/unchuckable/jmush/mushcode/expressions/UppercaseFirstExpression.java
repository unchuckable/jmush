package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * Wraps a %-substitution expression to capitalize the first character of its result -- the
 * uppercase-substitution-letter convention (%N vs %n, %Q vs %q, ...) from eval.c.
 */
public class UppercaseFirstExpression implements Expression {

  private final Expression inner;

  public UppercaseFirstExpression(Expression inner) {
    this.inner = inner;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return Value.of(StringUtils.capitalize(inner.evaluateExpression(context).asString()));
  }

  @Override
  public boolean isConstant() {
    return inner.isConstant();
  }
}

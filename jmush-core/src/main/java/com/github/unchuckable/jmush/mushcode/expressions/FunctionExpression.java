package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunctionHandler;
import java.util.List;

/**
 * A function call whose name the parser resolved statically: the resolved handler plus its
 * unevaluated argument expressions. The handler decides whether and when to evaluate each argument
 * (see {@link MushFunctionHandler}). Never constant -- a function may have side effects.
 */
public class FunctionExpression implements Expression {

  private final MushFunctionHandler function;
  private final List<Expression> parameters;

  public FunctionExpression(MushFunctionHandler function, List<Expression> parameters) {
    this.function = function;
    this.parameters = parameters;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return function.execute(context, parameters);
  }

  @Override
  public boolean isConstant() {
    return false;
  }
}

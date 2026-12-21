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
public final class FunctionExpression implements Expression {

  private final String name;
  private final MushFunctionHandler function;
  private final List<Expression> parameters;

  /** {@code name} is only for {@link #toString}; the call runs {@code function}. */
  public FunctionExpression(
      String name, MushFunctionHandler function, List<Expression> parameters) {
    this.name = name;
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

  /** A debugging form: the name and the arguments' own debugging forms. */
  @Override
  public String toString() {
    StringBuilder text = new StringBuilder(name).append('(');
    for (int i = 0; i < parameters.size(); i++) {
      if (i > 0) {
        text.append(',');
      }
      text.append(parameters.get(i));
    }
    return text.append(')').toString();
  }
}

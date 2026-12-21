package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.TransientState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * {@code %_x}/{@code %_<name>}: the executor's x-variable {@code name} (eval.c's {@code case '_'}),
 * empty when unset. {@code name} is already lowercased by the parser; it's cut to the executor's
 * key length here, which depends on its dbref (see {@link TransientState#variableKey}).
 */
public final class VariableExpression implements Expression {

  private final String name;

  public VariableExpression(String name) {
    this.name = name;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    MushObject executor = context.getExecutor();
    TransientState state = executor.findTransientState();
    if (state == null) {
      return Value.of("");
    }
    String text = state.variable(TransientState.variableKey(executor, name));
    return text == null ? Value.of("") : Value.of(text);
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  @Override
  public String toString() {
    return name.length() == 1 ? "%_" + name : "%_<" + name + ">";
  }
}

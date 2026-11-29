package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/** Substitutions that read the executor/enactor straight off the {@link ExecutionContext}. */
public enum ContextExpressions implements Expression {
  /** {@code %#}. */
  ENACTOR_REF {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.of(context.getEnactor().getDbRef().toString());
    }
  },

  /** {@code %!}: the executor's dbref. */
  EXECUTOR_REF {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.of(context.getExecutor().getDbRef().toString());
    }
  },

  /** {@code %n}. */
  ENACTOR_NAME {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.of(context.getEnactor().getName());
    }
  };

  @Override
  public boolean isConstant() {
    return false;
  }
}

package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;

public final class ObjectFunctions {

  public static Value getEnactorName(ExecutionContext ctx, List<Expression> params) {
    return Value.of(ctx.getEnactor().getName());
  }

  public static Value getEnactorDbRef(ExecutionContext ctx, List<Expression> params) {
    return Value.of(ctx.getEnactor().getDbRef().toString());
  }

  private ObjectFunctions() {
    // static provider class, do not instantiate
  }
}

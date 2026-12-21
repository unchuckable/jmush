package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.expressions.FunctionExpression;
import com.github.unchuckable.jmush.mushcode.functions.MushFunctionHandler;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/**
 * A {@code FunctionExpression} built straight from a lambda handler, bypassing the registry -- kept
 * when the old {@code ObjectFunctions} stub (which this used to exercise) became a real provider
 * (code review 2.9/7.5).
 */
public class ObjectFunctionsTest {

  @Test
  public void testLambdaHandlerReadsEnactor() {
    MushFunctionHandler enactorName = (ctx, params) -> Value.of(ctx.getEnactor().getName());
    ExecutionContext ctx = ExecutionContext.forCommand(new MushObject().setName("Caller"));
    Expression e = new FunctionExpression("enactorname", enactorName, Collections.emptyList());

    assertEquals("Caller", e.evaluateExpression(ctx).asString());
  }
}

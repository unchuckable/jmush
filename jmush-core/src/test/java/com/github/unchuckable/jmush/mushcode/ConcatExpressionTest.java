package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.expressions.ConcatExpression;
import com.github.unchuckable.jmush.mushcode.expressions.FunctionExpression;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

public class ConcatExpressionTest {

  private static final MushcodeParser PARSER =
      new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));

  private static String eval(String code) {
    MushObject player = new MushObject().setName("P").setDbRef(DbRef.of(1));
    ExecutionContext ctx = ExecutionContext.builder().parser(PARSER).player(player).build();
    return PARSER.parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  public void testConcatExpression() {
    ExecutionContext ctx = ExecutionContext.forCommand(new MushObject().setName("Caller"));

    Expression e =
        new ConcatExpression(
            Arrays.asList(
                Value.of("Hello, "),
                new FunctionExpression(
                    "name", (c, p) -> Value.of(c.getEnactor().getName()), Arrays.asList())));

    assertEquals("Hello, Caller", e.evaluateExpression(ctx).asString());
  }

  @Test
  public void stopsAtLbufButEvaluatesEveryChild() {
    ExecutionContext ctx = ExecutionContext.forCommand(new MushObject().setName("Caller"));
    int[] calls = new int[1];
    Expression big =
        new FunctionExpression(
            "big",
            (c, p) -> {
              calls[0]++;
              return Value.of("x".repeat(6000));
            },
            List.of());
    Expression e = new ConcatExpression(List.of(big, big, big));
    assertEquals(Lbuf.MAX_LENGTH, e.evaluateExpression(ctx).asString().length());
    assertEquals(3, calls[0]);
  }

  @Test
  public void doublingARegisterStaysWithinLbuf() {
    // 22 rounds of doubling would be 4 * 2^22 characters without the cap
    String code = "[setq(0,abcd)]" + "[setq(0,%q0%q0)]".repeat(22) + "[strlen(%q0)]";
    assertEquals("7999", eval(code));
  }

  @Test
  public void everyFunctionResultStopsAtLbuf() {
    assertEquals("7999", eval("strlen(cat(repeat(a,7999),repeat(b,7999)))"));
  }

  @Test
  public void parseCutsTheSubstitutedBodyAtLbuf() {
    // the element fills the body text, so the setq() is cut off before it's evaluated
    assertEquals("7999|", eval("strlen(parse(repeat(x,7990),##[setq(0,hit)]))|%q0"));
  }
}

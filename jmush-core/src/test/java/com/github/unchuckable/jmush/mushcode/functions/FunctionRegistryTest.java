package com.github.unchuckable.jmush.mushcode.functions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.mushcode.Value;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class FunctionRegistryTest {

  private static final MushcodeParser PARSER = TestParsers.PARSER;

  private Expression parse(String code) {
    return PARSER.parse(code);
  }

  private String eval(String code) {
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));
    return parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  public void testVariadicAdd() {
    assertEquals("15", eval("add(12,3)"));
    assertEquals("18", eval("add(10,5,3)"));
    // lenient atof-style parsing, not throwing -- garbage coerces to 0
    assertEquals("3", eval("add(abc,3)"));
    assertEquals("15", eval("add(12abc,3)"));
  }

  @Test
  public void testFixedAritySub() {
    assertEquals("7", eval("sub(10,3)"));
    assertEquals("-3", eval("sub(abc,3)"));
  }

  @Test
  public void testFixedArityAbs() {
    assertEquals("5", eval("abs(-5)"));
    assertEquals("5.5", eval("abs(-5.5)"));
    assertEquals("0", eval("abs(abc)"));
  }

  @Test
  public void testArgCountValidation() {
    // add is FN_VARARGS in functions.c with a hand-rolled minimum check, declared here via
    // arityMessage = TOO_FEW_ARGUMENTS: the shared "#-1 TOO FEW ARGUMENTS", not a generic
    // "EXPECTS AT LEAST N ARGUMENTS" (oracle-verified). add() collapses to zero arguments.
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("add(1)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("add()"));
    assertEquals("#-1 FUNCTION (SUB) EXPECTS 2 ARGUMENTS", eval("sub(1)"));
  }

  @Test
  public void testVariadicMul() {
    assertEquals("24", eval("mul(2,3,4)"));
    assertEquals("0", eval("mul(2,abc)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("mul(2)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("mul()"));
  }

  @Test
  public void testDivFdivMod() {
    // div/mod are integer (atoi-based, truncating toward zero); fdiv is float
    assertEquals("3", eval("div(7,2)"));
    assertEquals("-3", eval("div(-7,2)"));
    assertEquals("-3", eval("div(7,-2)"));
    assertEquals("#-1 DIVIDE BY ZERO", eval("div(7,0)"));
    assertEquals("3.5", eval("fdiv(7,2)"));
    assertEquals("#-1 DIVIDE BY ZERO", eval("fdiv(7,0)"));
    assertEquals("1", eval("mod(7,3)"));
    assertEquals("-1", eval("mod(-7,3)"));
    // mod's zero-divisor falls back to 1, not an error -- oracle-verified
    assertEquals("0", eval("mod(7,0)"));
  }

  @Test
  public void testComparisons() {
    assertEquals("1", eval("eq(1,1)"));
    assertEquals("0", eval("eq(1,2)"));
    assertEquals("1", eval("eq(1.0,1)"));
    assertEquals("1", eval("neq(1,2)"));
    assertEquals("1", eval("gt(2,1)"));
    assertEquals("1", eval("gte(2,2)"));
    assertEquals("1", eval("lt(1,2)"));
    assertEquals("1", eval("lte(2,2)"));
  }

  @Test
  public void testLogicFunctions() {
    assertEquals("1", eval("and(1,1)"));
    assertEquals("0", eval("and(1,0)"));
    assertEquals("#-1 TOO FEW ARGUMENTS", eval("and(1)"));
    assertEquals("1", eval("or(0,1)"));
    assertEquals("0", eval("or(0,0)"));
    assertEquals("1", eval("xor(1,0)"));
    assertEquals("0", eval("xor(1,1)"));
    assertEquals("1", eval("not(0)"));
    assertEquals("0", eval("not(5)"));
    // not() uses atoi (integer-prefix truncation), distinct from add/sub's aton -- "0.5"
    // truncates to integer 0, so not(0.5) is truthy-negated to 1, not 0 (oracle-verified)
    assertEquals("1", eval("not(0.5)"));
  }

  @Test
  public void testStringFunctions() {
    assertEquals("a b c", eval("cat(a,b,c)"));
    assertEquals("a", eval("cat(a)"));
    assertEquals("", eval("cat()"));
    assertEquals("5", eval("strlen(hello)"));
    assertEquals("0", eval("strlen()"));
    assertEquals("11", eval("strlen(hello world)"));
  }

  private String evalWithLimits(String code, int invocations, int nesting) {
    ExecutionContext ctx =
        ExecutionContext.builder()
            .player(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")))
            .limits(new CommandState.Limits(invocations, nesting))
            .build();
    return parse(code).evaluateExpression(ctx).asString();
  }

  @Test
  public void testRecursionLimitCountsFunctionBodiesNotArguments() {
    // nesting limit 3: the third nested *body* evaluation fails (C checks nest_lev >= limit)
    assertEquals("ok", evalWithLimits("switch(1,1,switch(1,1,ok))", 2500, 3));
    assertEquals(
        "#-1 FUNCTION RECURSION LIMIT EXCEEDED",
        evalWithLimits("switch(1,1,switch(1,1,switch(1,1,ok)))", 2500, 3));
    // arguments are evaluated before their function nests, so this is nesting level 1 throughout
    assertEquals("5", evalWithLimits("add(1,add(1,add(1,add(1,1))))", 2500, 3));
  }

  @Test
  public void testInvocationLimitFailsEveryLaterCallWithoutAborting() {
    // limit 3: calls 1 and 2 run, the third and every later one fail; text around them survives
    assertEquals(
        "2|2|#-1 FUNCTION INVOCATION LIMIT EXCEEDED|#-1 FUNCTION INVOCATION LIMIT EXCEEDED",
        evalWithLimits("[add(1,1)]|[add(1,1)]|[add(1,1)]|[add(1,1)]", 3, 50));
    // a wrong argument count is rejected before counting
    assertEquals(
        "#-1 FUNCTION (SUB) EXPECTS 2 ARGUMENTS|2", evalWithLimits("[sub(1)]|[add(1,1)]", 2, 50));
  }

  @Test
  public void testIterStopsLoopingAtInvocationLimit() {
    // iter (call 1) and lnum (call 2) leave room for two body calls before the limit at 5;
    // the third body call fails and iter then stops instead of running the rest of the list
    assertEquals(
        "2 2 #-1 FUNCTION INVOCATION LIMIT EXCEEDED",
        evalWithLimits("iter(lnum(10),add(1,1))", 5, 50));
  }

  @Test
  public void testTooFewArgumentsRequiresUnboundedMax() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FunctionRegistry.build(List.of(BoundedTooFewProvider.class)));
  }

  @Test
  public void testZeroArityCollapsesLoneEmptyArgument() {
    FunctionRegistry registry = FunctionRegistry.build(List.of(Provider.class));
    MushFunctionHandler zero = registry.lookup("zero").handler();
    ExecutionContext ctx = ExecutionContext.forCommand(new MushObject());
    assertEquals("z", zero.execute(ctx, List.of()).asString());
    assertEquals("z", zero.execute(ctx, List.of(Value.of(""))).asString());
    assertEquals(
        "#-1 FUNCTION (ZERO) EXPECTS 0 ARGUMENTS",
        zero.execute(ctx, List.of(Value.of("x"))).asString());
  }

  @Test
  public void testArgumentsEvaluatedBeforeArityCheck() {
    // C evaluates the arguments before checking their count, so side effects still land
    // (oracle-verified: [sub(setq(0,hi))]%q0 is the error followed by "hi")
    assertEquals("#-1 FUNCTION (SUB) EXPECTS 2 ARGUMENTShi", eval("[sub(setq(0,hi))]%q0"));
    assertEquals("#-1 FUNCTION (PI) EXPECTS 0 ARGUMENTSyo", eval("[pi(setr(0,yo))]%q0"));
    // ...whereas setq() returns "", so this is a lone empty argument, which collapses
    assertEquals("3.141592654yo", eval("[pi(setq(0,yo))]%q0"));
  }

  @Test
  public void testDuplicateNameAcrossProvidersIsRejected() {
    assertThrows(
        IllegalStateException.class,
        () -> FunctionRegistry.build(List.of(Provider.class, DuplicateProvider.class)));
  }

  @Test
  public void testNonFinalProviderIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FunctionRegistry.build(List.of(NonFinalProvider.class)));
  }

  @Test
  public void testInstantiableProviderIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FunctionRegistry.build(List.of(PublicConstructorProvider.class)));
  }

  @Test
  public void testConventionalProviderBuilds() {
    FunctionRegistry registry = FunctionRegistry.build(List.of(Provider.class));
    assertEquals(true, registry.lookup("DUP") != null);
  }

  static final class Provider {
    private Provider() {}

    @MushFunction(name = "dup")
    public static Value dup(ExecutionContext ctx, Value a) {
      return a;
    }

    @MushFunction(name = "zero")
    public static Value zero(ExecutionContext ctx) {
      return Value.of("z");
    }
  }

  static final class BoundedTooFewProvider {
    private BoundedTooFewProvider() {}

    @MushFunction(
        name = "bounded",
        minArgs = 2,
        maxArgs = 3,
        arityMessage = MushFunction.ArityMessage.TOO_FEW_ARGUMENTS)
    public static Value bounded(ExecutionContext ctx, List<Value> args) {
      return Value.of("");
    }
  }

  static final class DuplicateProvider {
    private DuplicateProvider() {}

    @MushFunction(name = "Dup")
    public static Value dup(ExecutionContext ctx, Value a) {
      return a;
    }
  }

  static class NonFinalProvider {
    private NonFinalProvider() {}
  }

  static final class PublicConstructorProvider {
    public PublicConstructorProvider() {}
  }

  @Test
  public void stubRegistryNamesAreCaseInsensitive() {
    MushFunctionHandler stub = (ctx, args) -> Value.of("stub");
    FunctionRegistry registry = FunctionRegistry.of(Map.of("Foo", stub));
    assertEquals(stub, registry.lookup("foo").handler());
    assertEquals(stub, registry.lookup("FOO").handler());
  }

  @Test
  public void arityErrorWording() {
    assertEquals("#-1 FUNCTION (X) EXPECTS 2 ARGUMENTS", FunctionRegistry.arityError("x", 2, 2));
    assertEquals(
        "#-1 FUNCTION (X) EXPECTS 1 OR 2 ARGUMENTS", FunctionRegistry.arityError("x", 1, 2));
    assertEquals(
        "#-1 FUNCTION (X) EXPECTS BETWEEN 1 AND 3 ARGUMENTS",
        FunctionRegistry.arityError("x", 1, 3));
  }

  /** A function with C permission bits ({@code CA_SQL_OK}'s, as {@code sql()} has). */
  static final class Restricted {
    private Restricted() {}

    @MushFunction(name = "restricted", perms = 0x40)
    static Value restricted(ExecutionContext ctx) {
      return Value.of("ok");
    }
  }

  static final class WizardAndPerms {
    private WizardAndPerms() {}

    @MushFunction(name = "both", wizardOnly = true, perms = 0x40)
    static Value both(ExecutionContext ctx) {
      return Value.of("ok");
    }
  }

  private static String call(FunctionRegistry registry, String name, int dbref) {
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("X").setDbRef(new DbRef(dbref)));
    return registry.lookup(name).handler().execute(ctx, List.of()).asString();
  }

  @Test
  public void declaredPermissionsLetOnlyGodInUntilTheirCheckIsInstalled() {
    FunctionRegistry registry = FunctionRegistry.build(List.of(Restricted.class));
    assertEquals(Map.of("restricted", 0x40), registry.declaredPermissions());
    assertEquals(Integer.valueOf(0x40), registry.permissions("restricted", 0x2));
    assertEquals("ok", call(registry, "restricted", 1));
    assertEquals("#-1 PERMISSION DENIED", call(registry, "restricted", 5));
    // what Game.assemble does with check_access
    registry.setPermissions("restricted", 0x40, ctx -> ctx.getExecutor().getDbRef().number() == 5);
    assertEquals("ok", call(registry, "restricted", 5));
    assertEquals("#-1 PERMISSION DENIED", call(registry, "restricted", 6));
  }

  @Test
  public void wizardOnlyAndPermsDontGoTogether() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FunctionRegistry.build(List.of(WizardAndPerms.class)));
  }
}

package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.Collections;
import org.junit.jupiter.api.Test;

public class MushcodeParserTest {

  private static final MushcodeParser BUILTINS =
      new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));

  private static String evalBuiltin(String text) {
    ExecutionContext ctx =
        ExecutionContext.builder()
            .parser(BUILTINS)
            .player(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")))
            .build();
    return BUILTINS.parse(text).evaluateExpression(ctx).asString();
  }

  @Test
  public void deepBraceNestingIsCutOffNotOverflowed() {
    String text = "{".repeat(2600) + "x" + "}".repeat(2600);
    // braces are kept at every level, and past the depth limit they're plain text anyway
    assertEquals(text, evalBuiltin(text));
  }

  @Test
  public void alternatingBracketsAndBracesDontOverflow() {
    String text = "[{".repeat(1500) + "x" + "}]".repeat(1500);
    assertTrue(evalBuiltin(text).contains("x"));
    // and unterminated
    assertEquals("[{".repeat(1500), evalBuiltin("[{".repeat(1500)));
  }

  @Test
  public void deepFunctionNestingDoesntOverflow() {
    String text = "add(1,".repeat(1300) + "1" + ")".repeat(1300);
    assertTrue(!evalBuiltin(text).isEmpty());
  }

  @Test
  public void nestingBelowTheLimitEvaluatesNormally() {
    // (not nested [...]: parse_to's 32-entry stack makes deep [[[...]]] close early, as in C)
    int depth = MushcodeParser.MAX_NESTING_DEPTH - 10;
    assertEquals(
        "{".repeat(depth) + "3" + "}".repeat(depth),
        evalBuiltin("{".repeat(depth) + "[add(1,2)]" + "}".repeat(depth)));
  }

  @Test
  public void nestingPastTheLimitIsPlainText() {
    int depth = MushcodeParser.MAX_NESTING_DEPTH + 10;
    String result = evalBuiltin("{".repeat(depth) + "[add(1,2)]" + "}".repeat(depth));
    assertTrue(result.contains("[add(1,2)]"), result);
  }

  @Test
  public void parseCacheIsBoundedByTextSize() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    for (int i = 0; i < 400; i++) {
      parser.parseCached(i + "x".repeat(8000), EvalFlags.DEFAULT);
    }
    long cached = parser.cachedChars(EvalFlags.DEFAULT);
    assertTrue(cached > 0 && cached <= MushcodeParser.CACHE_CHARS, "cached " + cached);
    // a text over the per-entry threshold isn't cached at all
    parser.parseCached("y".repeat(MushcodeParser.MAX_CACHED_TEXT + 1), EvalFlags.DEFAULT);
    assertEquals(cached, parser.cachedChars(EvalFlags.DEFAULT));
    // hits still come from the cache
    Expression first = parser.parseCached("399" + "x".repeat(8000), EvalFlags.DEFAULT);
    assertTrue(first == parser.parseCached("399" + "x".repeat(8000), EvalFlags.DEFAULT));
  }

  @Test
  public void testEnactorAndTabSubstitution() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));

    assertEquals("Hello,\t#1.", parser.parse("Hello,%t%#.").evaluateExpression(ctx).asString());
  }

  @Test
  public void testInteriorSpaceCompression() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx = ExecutionContext.forCommand(new MushObject().setName("Vexy"));

    assertEquals("Hello, vexy", parser.parse("Hello,  vexy").evaluateExpression(ctx).asString());
  }

  @Test
  public void testInvokerNameSubstitution() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("vexy").setDbRef(DbRef.parse("#1")));

    // %n is the invoker's name -- not a newline
    assertEquals("vexy", parser.parse("%n").evaluateExpression(ctx).asString());

    // %N uppercases the first character of the substitution's result
    assertEquals("Vexy", parser.parse("%N").evaluateExpression(ctx).asString());
  }

  @Test
  public void testRegisterSubstitution() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("vexy").setDbRef(DbRef.parse("#1")));
    ctx.command().setRegister(0, Value.of("hello"));

    assertEquals("hello", parser.parse("%q0").evaluateExpression(ctx).asString());
    assertEquals("Hello", parser.parse("%Q0").evaluateExpression(ctx).asString());
    // unset register substitutes to empty, not a literal
    assertEquals("", parser.parse("%q1").evaluateExpression(ctx).asString());
  }

  @Test
  public void testVariableAttributeSubstitution() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    MushObject caller = new MushObject().setName("vexy").setDbRef(DbRef.parse("#1"));
    caller.setAttribute(BuiltinAttributes.VA, "hello");
    ExecutionContext ctx = ExecutionContext.forCommand(caller);

    // %v<letter> is case-insensitive on the attribute letter
    assertEquals("hello", parser.parse("%va").evaluateExpression(ctx).asString());
    assertEquals("hello", parser.parse("%vA").evaluateExpression(ctx).asString());
    // %V uppercases the first character of the result, like other substitutions
    assertEquals("Hello", parser.parse("%Va").evaluateExpression(ctx).asString());
    // unset attribute substitutes to empty, not a literal
    assertEquals("", parser.parse("%vz").evaluateExpression(ctx).asString());

    // the char after 'v' is always consumed if present, even when invalid -- an eval.c
    // misfeature also shared by %q (oracle-verified: "a%v1b" -> "ab", not "a1b")
    assertEquals("ab", parser.parse("a%v1b").evaluateExpression(ctx).asString());
    assertEquals("a", parser.parse("a%v").evaluateExpression(ctx).asString());
  }

  @Test
  public void testRegisterSubstitutionSwallowsInvalidChar() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("vexy").setDbRef(DbRef.parse("#1")));

    // the char after 'q' is always consumed if present, even when it isn't a digit --
    // oracle-verified: "a%qzb" -> "ab", not "azb"
    assertEquals("ab", parser.parse("a%qzb").evaluateExpression(ctx).asString());
    assertEquals("a", parser.parse("a%q").evaluateExpression(ctx).asString());
  }

  @Test
  public void testForcedEvaluation() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));

    assertEquals("#1", parser.parse("[%#]").evaluateExpression(ctx).asString());
    assertEquals("x#1y", parser.parse("x[%#]y").evaluateExpression(ctx).asString());
    // no closing bracket: the '[' itself is literal, but the rest of the string is still
    // parsed normally (%# still substitutes)
    assertEquals("x[#1", parser.parse("x[%#").evaluateExpression(ctx).asString());
  }

  @Test
  public void testFunctionCallFollowedByTrailingText() {
    MushcodeParser parser =
        new MushcodeParser(
            FunctionRegistry.of(
                Collections.singletonMap(
                    "f",
                    (ctx, params) ->
                        Value.of("F(" + params.get(0).evaluateExpression(ctx).asString() + ")"))));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));

    // trailing text after the closing paren must not be swallowed/reparsed
    assertEquals("F(a)REST", parser.parse("f(a)REST").evaluateExpression(ctx).asString());

    // EV_FCHECK is one-shot per scan: only the *first* '(' is ever eligible to be recognized as
    // a function call, regardless of whether it matches -- a second, unbracketed f(...) right
    // after is always left literal (oracle-verified: e.g. "add(1,2)add(3,4)" -> "3add(3,4)", not
    // "37"; wrapping the second call in [...] starts a fresh scan and re-enables it).
    assertEquals("F(a)f(b)", parser.parse("f(a)f(b)").evaluateExpression(ctx).asString());
    assertEquals("F(a)F(b)", parser.parse("f(a)[f(b)]").evaluateExpression(ctx).asString());
  }

  @Test
  public void testLiteralGrouping() {
    MushcodeParser parser =
        new MushcodeParser(
            FunctionRegistry.of(
                Collections.singletonMap(
                    "f",
                    (ctx, params) ->
                        Value.of("F(" + params.get(0).evaluateExpression(ctx).asString() + ")"))));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));

    // {} keeps its braces in the output by default (no EV_STRIP) -- it is not stripped,
    // literal-with-no-braces text as previously implemented
    assertEquals(
        "a{plain text}b", parser.parse("a{plain text}b").evaluateExpression(ctx).asString());

    // %-substitutions still evaluate inside {}
    assertEquals("a{is #1}b", parser.parse("a{is %#}b").evaluateExpression(ctx).asString());

    // but function calls do not evaluate inside {} -- only substitutions
    assertEquals("{f(a)}", parser.parse("{f(a)}").evaluateExpression(ctx).asString());

    // EV_STRIP removes the braces
    assertEquals(
        "plain text",
        parser
            .parse("{plain text}", EvalFlags.DEFAULT.withStrip(true))
            .evaluateExpression(ctx)
            .asString());
  }

  @Test
  public void testLeadingAndTrailingSpaceStripping() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));
    ExecutionContext ctx =
        ExecutionContext.forCommand(new MushObject().setName("Vexy").setDbRef(DbRef.parse("#1")));

    // leading/trailing spaces are fully removed, not merely compressed to one
    assertEquals("a b", parser.parse("a b ").evaluateExpression(ctx).asString());
    assertEquals("a b", parser.parse(" a b").evaluateExpression(ctx).asString());
    assertEquals("a b", parser.parse("a  b").evaluateExpression(ctx).asString());
    assertEquals("", parser.parse("   ").evaluateExpression(ctx).asString());
    // trailing space after a substitution is still stripped
    assertEquals("a#1", parser.parse("a[%#] ").evaluateExpression(ctx).asString());

    // EV_NO_COMPRESS-equivalent (compression disabled): spaces pass through untouched
    EvalFlags noCompress = EvalFlags.DEFAULT.withSpaceCompression(false);
    assertEquals(" a  b ", parser.parse(" a  b ", noCompress).evaluateExpression(ctx).asString());
  }

  @Test
  public void testAllConstantTextIsFoldedAtParseTime() {
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.of(Collections.emptyMap()));

    Expression folded = parser.parse("a[b]c");
    assertTrue(folded instanceof Value);
    assertEquals("abc", ((Value) folded).asString());

    Expression substituted = parser.parse("a[%#]c");
    assertFalse(substituted instanceof Value);
  }

  @Test
  public void testExpressionTreesPrintSourceLikeForms() {
    MushcodeParser parser =
        new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));

    assertEquals("x[add(%q0,##)]%N", parser.parse("x[add(%q0,##)]%N").toString());
    assertEquals("[%q0(1,2)]", parser.parse("[%q0(1,2)]").toString());
  }

  /** Command texts are kept only once they come again: most typed lines never do. */
  @Test
  public void commandTextsAreCachedFromTheSecondTimeOn() {
    MushcodeParser parser = new MushcodeParser(TestParsers.BUILTINS);
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).player(new MushObject().setName("P")).build();
    for (int i = 0; i < 100; i++) {
      String text = "[add(" + i + ",1)]";
      assertEquals(
          String.valueOf(i + 1), parser.evaluateCommand(ctx, text, EvalFlags.DEFAULT).asString());
    }
    assertEquals(0, parser.cachedTexts());
    parser.evaluateCommand(ctx, "[add(1,1)]", EvalFlags.DEFAULT);
    for (int i = 0; i < 3; i++) {
      assertEquals("2", parser.evaluateCommand(ctx, "[add(1,1)]", EvalFlags.DEFAULT).asString());
      assertEquals(1, parser.cachedTexts());
    }
    parser.clearCache();
    assertEquals("2", parser.evaluateCommand(ctx, "[add(1,1)]", EvalFlags.DEFAULT).asString());
  }
}

package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.MandatoryMatchException;
import java.util.List;

/**
 * What happens when a function call's name text meets its {@code (}: eval.c's {@code hashfind} on
 * the text accumulated since the last call, and under {@code EV_FMAND} the hard {@code #-1 FUNCTION
 * (name) NOT FOUND} error when that fails. The one home of that decision for both kinds of call:
 * {@code MushcodeParser} resolves constant names at parse time, {@code
 * expressions.DynamicFunctionExpression} names a substitution supplies at evaluation time. What a
 * failed name without {@code EV_FMAND} becomes -- literal text -- differs between the two (the
 * dynamic one's documented divergence), so that stays with each caller.
 *
 * <p>Also hands out the argument parsing a resolved function needs ({@link #arguments}), so an
 * evaluation-time call needs this and not the whole parser.
 */
public final class FunctionCallResolver {

  /** Parses a call's whole argument text in the form {@code entry}'s function takes it. */
  @FunctionalInterface
  public interface ArgumentParser {
    List<Expression> parse(
        String text, FunctionRegistry.FunctionEntry entry, EvalFlags flags, int depth);
  }

  private final FunctionRegistry registry;
  private final ArgumentParser argumentParser;

  public FunctionCallResolver(FunctionRegistry registry, ArgumentParser argumentParser) {
    this.registry = registry;
    this.argumentParser = argumentParser;
  }

  /**
   * The function name {@code exec()} looks up for the text before a {@code (}: under {@code
   * EV_FMAND} (inside {@code [...]}) with {@code space_compress} (always on in jmush) trailing
   * {@code isspace} characters go -- oracle-verified {@code [add (1,2)]} and {@code [add%t(1,2)]}
   * are {@code 3}, while a bare {@code add (1,2)} stays literal.
   */
  public static String functionName(CharSequence text, EvalFlags flags) {
    int end = text.length();
    if (flags.fmand()) {
      while (end > 0 && CLocale.isSpace(text.charAt(end - 1))) {
        end--;
      }
    }
    return text.subSequence(0, end).toString();
  }

  /**
   * The function {@code nameText} names, or {@code null} if there is none and the caller falls back
   * to literal text. Under {@code EV_FMAND} a failed match throws instead, the error followed by
   * {@code errorSuffix} (what the failing scan still appends, e.g. an open color's reset; usually
   * empty).
   *
   * @throws MandatoryMatchException under {@code EV_FMAND} when no function matches
   */
  public FunctionRegistry.FunctionEntry resolve(
      CharSequence nameText, EvalFlags flags, String errorSuffix) {
    String name = functionName(nameText, flags);
    FunctionRegistry.FunctionEntry entry = registry.lookup(name);
    if (entry == null && flags.fmand()) {
      throw MandatoryMatchException.functionNotFound(name, errorSuffix);
    }
    return entry;
  }

  /**
   * A call's whole argument {@code text} parsed in the form {@code entry}'s function takes it (see
   * {@link ArgumentParser}); {@code depth} is the call's nesting depth.
   */
  public List<Expression> arguments(
      String text, FunctionRegistry.FunctionEntry entry, EvalFlags flags, int depth) {
    return argumentParser.parse(text, entry, flags, depth);
  }
}

package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.MandatoryMatchException;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import java.util.List;

/**
 * A function call whose name isn't known until evaluation -- e.g. {@code %q0(1,2)} where {@code
 * %q0} holds {@code "add"}. Real TinyMUSH resolves function names from whatever text ends up in the
 * interpreter's *output* buffer (eval.c's {@code oldp}/{@code hashfind} mechanism), so a
 * substitution can supply a function name; {@code MushcodeParser} normally resolves names
 * statically at parse time, and only builds this node when the accumulated name-candidate contains
 * a non-constant piece. Arguments are eagerly comma-split by the caller ({@code
 * MushcodeParser.handleFunctionCall}, the same {@code getParameters} call the static path uses) and
 * handed over pre-parsed as {@link #arguments} -- correct for the common case, since most resolved
 * names won't be {@code catenateArgs} functions (see {@code @MushFunction#catenateArgs}'s javadoc).
 * For the rare case where the resolved name *does* catenate (oracle-verified: {@code
 * [setq(0,lcstr)]%q0(HELLO,add(1,2))} resolves identically to calling {@code lcstr(...)} directly
 * -- there's no static/dynamic split in the real mechanism, since C resolves the name from
 * accumulated text regardless of where that text came from), the raw, not-yet-comma-split argument
 * span ({@link #rawArguments}) is also retained and parsed as a single expression on demand via
 * {@link #parser}. The resolved name -- and thus the form -- can differ between evaluations (e.g.
 * inside a loop where the register holds a different function name each iteration), but each form
 * depends only on the function's {@code catenateArgs}/{@code lazy}/{@code rawArgs} flags, so each
 * of those (at most eight) forms is parsed once, on first use, and kept.
 *
 * <p>Under {@code EV_FMAND} trailing whitespace is stripped from the resolved name, as on the
 * static path ({@link MushcodeParser#functionName}): {@code [setq(0,add)][%q0 (1,2)]} is {@code 3}.
 *
 * <p>Known divergence from the oracle: when the resolved name doesn't match a function, real
 * TinyMUSH continues scanning the parenthesized text char-by-char with a *contaminated* accumulator
 * (carrying the failed name's text forward), so a nested, otherwise-valid function call inside
 * those "arguments" still won't fire (e.g. {@code unknownfunc(add(1,2),3)} stays fully literal on a
 * real server). This class instead evaluates the arguments independently and rejoins them with
 * literal commas, so a nested valid call inside a failed dynamic name's arguments *will* fire here.
 */
public class DynamicFunctionExpression implements Expression {

  private final FunctionRegistry functionRegistry;
  private final Expression nameExpression;
  private final List<Expression> arguments;
  private final String rawArguments;
  private final EvalFlags flags;
  private final MushcodeParser parser;
  private final int depth;

  /**
   * Whether the scan this call is in left a color open before its {@code (} (see {@link
   * AnsiExpression#RESET}): a mandatory-match failure ends that scan there, so its error carries
   * the reset.
   */
  private final boolean ansiOpen;

  /**
   * The argument forms parsed so far, indexed by {@link #form}; the plain comma-split one is {@link
   * #arguments}, parsed up front.
   */
  private final List<?>[] forms = new List<?>[8];

  public DynamicFunctionExpression(
      FunctionRegistry functionRegistry,
      Expression nameExpression,
      List<Expression> arguments,
      String rawArguments,
      EvalFlags flags,
      MushcodeParser parser,
      int depth,
      boolean ansiOpen) {
    this.functionRegistry = functionRegistry;
    this.nameExpression = nameExpression;
    this.arguments = arguments;
    this.rawArguments = rawArguments;
    this.flags = flags;
    this.parser = parser;
    this.depth = depth;
    this.ansiOpen = ansiOpen;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    String evaluatedName = nameExpression.evaluateExpression(context).asString();
    String name = MushcodeParser.functionName(evaluatedName, flags);
    FunctionRegistry.FunctionEntry entry = functionRegistry.lookup(name);
    if (entry != null) {
      return entry.handler().execute(context, argumentsFor(entry));
    }

    // EV_FMAND ([...] forced-eval): a failed match is a hard error, not a literal fallback --
    // thrown here since dynamic names only resolve at evaluation time. Caught either by
    // FunctionRegistry's argument evaluation (localizing to just the enclosing argument, if this
    // call is itself one -- oracle-verified [setq(0,badname)][cat(%q0(1),2)] keeps " 2" despite
    // %q0(1) failing) or, if this is the [...] block's own top-level scan, by
    // MandatoryMatchExpression.
    if (flags.fmand()) {
      // the scan ends here (C's alldone), so a color the name text opened is closed after the error
      throw ansiOpen
          ? MandatoryMatchException.functionNotFound(
              name, AnsiExpression.RESET.evaluateExpression(context).asString())
          : MandatoryMatchException.functionNotFound(name);
    }

    StringBuilder fallback = new StringBuilder(evaluatedName).append('(');
    for (int i = 0; i < arguments.size(); i++) {
      if (i > 0) {
        fallback.append(',');
      }
      fallback.append(arguments.get(i).evaluateExpression(context).asString());
    }
    return Value.of(fallback.append(')').toString());
  }

  /**
   * The arguments in the form {@code entry} takes. FN_NO_EVAL (lazy) functions don't inherit
   * EV_FMAND into their own arguments -- see FunctionEntry's javadoc -- which is only knowable once
   * the name resolves; the up-front {@link #arguments} were parsed under the ambient flags, where a
   * static name failure inside one of switch()'s branches would already be a hard error, which real
   * TinyMUSH never makes it (oracle-verified: {@code [setq(0,switch)][%q0(1,1,badname(1),2)]}
   * literal-falls-back to {@code badname(1)}). A catenated argument localizes a
   * MandatoryMatchException to itself, like {@code MushcodeParser.parseArgument}: once {@code %q0}
   * resolves to {@code lcstr}, a failure inside its argument becomes that argument's error value,
   * and lcstr() lowercases it.
   */
  @SuppressWarnings("unchecked")
  private List<Expression> argumentsFor(FunctionRegistry.FunctionEntry entry) {
    int form = (entry.catenateArgs() ? 4 : 0) | (entry.lazy() ? 2 : 0) | (entry.rawArgs() ? 1 : 0);
    if (form == 0) {
      return arguments;
    }
    List<Expression> parsed = (List<Expression>) forms[form];
    if (parsed == null) {
      EvalFlags argumentFlags = entry.lazy() ? flags.withFmand(false) : flags;
      parsed =
          parser.parseArguments(
              rawArguments, argumentFlags, entry.catenateArgs(), entry.rawArgs(), depth);
      forms[form] = parsed;
    }
    return parsed;
  }

  @Override
  public boolean isConstant() {
    return false;
  }
}

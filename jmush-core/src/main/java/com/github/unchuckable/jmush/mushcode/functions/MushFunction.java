package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.config.ProductionPatch;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a static method in a provider class (e.g. {@code MathFunctions}) as a built-in mushcode
 * function, mirroring {@code functions.c}'s {@code FUNCTION()} macro table. {@link
 * FunctionRegistry} reflects over an explicit list of provider classes and adapts each annotated
 * method into the uniform {@link MushFunctionHandler} the parser expects.
 *
 * <p>The annotated method's first parameter must be {@code ExecutionContext}. The remaining
 * parameters are either a fixed number of {@code Value} parameters (for readability -- e.g. {@code
 * sub(ExecutionContext ctx, Value a, Value b)}), or a single trailing {@code List<Value>} for
 * genuinely variadic functions (e.g. {@code add()}) -- {@link FunctionRegistry} evaluates every
 * argument eagerly before calling either shape, matching pure functions over already-evaluated
 * values ({@code functions.c}'s ordinary, non-{@code FN_NO_EVAL} functions).
 *
 * <p>Set {@link #lazy} to {@code true} for a function that needs raw, unevaluated access to its
 * arguments instead (mirroring {@code functions.c}'s {@code FN_NO_EVAL} flag -- e.g. {@code
 * switch()}, which must only evaluate its matching branch). A lazy method's signature is fixed:
 * {@code (ExecutionContext, List<Expression>)}; it is registered as-is with no evaluation wrapper,
 * so it's responsible for calling {@code Expression.evaluateExpression} itself, selectively.
 *
 * <p>{@link #minArgs} and {@link #maxArgs} are only consulted for the {@code List<Value>}
 * (variadic) and {@code lazy} shapes, where arity isn't derivable from the signature. For the
 * fixed-arity {@code Value...} shape, {@link FunctionRegistry} derives the required argument count
 * directly from the parameter count -- these are ignored there, so there's no way for the declared
 * arity and the annotation to drift out of sync.
 *
 * <p>Arity is checked the way {@code eval.c} does it, in this order: arguments are evaluated first
 * (so side effects such as {@code setq()} in an argument happen even when the count turns out wrong
 * -- oracle-verified {@code [sub(setq(0,hi))]%q0} is the error message followed by {@code hi});
 * then, for a function whose C table entry has {@code nargs == 0} (every variadic/{@code
 * FN_VARARGS} function, and the genuinely zero-argument ones like {@code pi()}), a single empty
 * argument collapses to <em>no</em> arguments -- {@code parse_arglist} reports {@code f()} as one
 * empty argument, and the dispatcher undoes that (oracle-verified {@code max()} and {@code
 * max(%q9)} with an empty register both report too few arguments); then the count is checked. Here,
 * "variadic" means the {@code List<Value>} shape, a {@code lazy} method whose {@code minArgs !=
 * maxArgs}, or the zero-parameter fixed shape.
 *
 * <p>{@link #arityMessage} picks how a wrong count is reported: by default {@code eval.c}'s/{@code
 * fn_range_check}'s generic {@code "#-1 FUNCTION (NAME) EXPECTS ..."} text; {@link
 * ArityMessage#TOO_FEW_ARGUMENTS} for the {@code FN_VARARGS} functions that instead hand-roll an
 * {@code nfargs < N} check producing {@code "#-1 TOO FEW ARGUMENTS"} (e.g. {@code add}/{@code
 * mul}/{@code and}/{@code max}) -- that style requires an unbounded {@link #maxArgs}, since those C
 * bodies never check an upper bound.
 *
 * <p>Set {@link #catenateArgs} to {@code true} for a function matching one of the 13 entries in
 * {@code functions.c}'s table with a negative {@code nargs} ({@code CAPSTR}, {@code ESCAPE}, {@code
 * HTML_ESCAPE}, {@code HTML_UNESCAPE}, {@code LCSTR}, {@code REVERSE}, {@code S}, {@code SEARCH},
 * {@code SECURE}, {@code STRLEN}, {@code UCSTR}, {@code URL_ESCAPE}, {@code URL_UNESCAPE}) --
 * {@code -1} is the only negative value used anywhere in that table, and it means {@code
 * parse_arglist} does not comma-split the argument at all: the whole parenthesized text is
 * evaluated as a single expression (commas and all, literal except where they still happen to parse
 * as nested constructs) rather than split at top-level commas first. In practice always paired with
 * the single-{@code Value} {@code MushFunction1} shape, since every real {@code nargs = -1}
 * function takes exactly one (uncomma-split) argument -- {@link
 * com.github.unchuckable.jmush.mushcode.MushcodeParser} is what actually skips comma-splitting for
 * a {@code catenateArgs} function, both for statically- and dynamically-resolved names (see {@link
 * com.github.unchuckable.jmush.mushcode.expressions.DynamicFunctionExpression}).
 *
 * <p>Set {@link #patch} for a function that only exists with a production patch switched on (see
 * {@link ProductionPatch}). It may share its name with a vanilla function, which it then replaces
 * while the switch is on ({@code BOOLFIX}'s lazy {@code andbool}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface MushFunction {

  String name();

  int minArgs() default 0;

  int maxArgs() default Integer.MAX_VALUE;

  boolean lazy() default false;

  boolean catenateArgs() default false;

  /**
   * With {@code lazy}: each argument also carries the text C hands an {@code FN_NO_EVAL} function
   * ({@link com.github.unchuckable.jmush.mushcode.expressions.RawArgument}) -- for bodies that work
   * on their arguments' source, as {@code parse()}/{@code loop()} substitute {@code ##} into theirs
   * textually before evaluating.
   */
  boolean rawArgs() default false;

  ArityMessage arityMessage() default ArityMessage.FUNCTION_EXPECTS;

  /**
   * A listing function: whenever it succeeds it returns a {@link
   * com.github.unchuckable.jmush.mushcode.ListValue}, so scripts can have the elements themselves;
   * any other value it returns is a failure.
   */
  boolean lists() default false;

  /** {@code CA_WIZARD}: for wizards only, until {@code function_access} says otherwise. */
  boolean wizardOnly() default false;

  /**
   * C's permission bits for the function ({@code FUN.perms}: {@code CommandAccess}'s {@code CA_*}
   * constants, e.g. {@code sql()}'s {@code CA_SQL_OK}), for a restriction {@link #wizardOnly} can't
   * say; 0 (the default) is everyone. They're checked as {@code check_access} checks them once the
   * game is assembled ({@code Game.assemble} installs the check, before the config's {@code
   * function_access} lines, which may change them); a registry used without that lets only God call
   * such a function. Not together with {@code wizardOnly}.
   */
  int perms() default 0;

  /**
   * The production patch this function belongs to -- none (vanilla) or one; {@link
   * FunctionRegistry#forConfig} includes it only when that patch's switch is on.
   */
  ProductionPatch[] patch() default {};

  /** How a wrong argument count is reported; see the class javadoc. */
  enum ArityMessage {
    /** {@code "#-1 FUNCTION (NAME) EXPECTS ... ARGUMENTS"}, from the dispatcher/fn_range_check. */
    FUNCTION_EXPECTS,
    /** {@code "#-1 TOO FEW ARGUMENTS"}, a variadic body's own minimum check. */
    TOO_FEW_ARGUMENTS
  }
}

package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Lbuf.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeSep;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseFillChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseOutputSeparator;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitList;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.expressions.RawArgument;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.List;

/**
 * Control and evaluation functions. Most need raw, unevaluated access to their arguments
 * (functions.c's {@code FN_NO_EVAL}) -- e.g. {@code switch()} evaluates its subject once, then only
 * the winning branch, never the losing ones (oracle-verified: a losing branch's side effect, e.g. a
 * {@code setq()}, never fires). Those are marked {@code lazy = true}, so {@code FunctionRegistry}
 * registers the method as-is, with no eager-evaluation wrapper -- see {@code @MushFunction}'s
 * javadoc -- and {@code list}/{@code parse}/{@code loop}/{@code lit}/{@code objeval} also {@code
 * rawArgs}, receiving the unevaluated text. {@code s}, {@code subeval} and {@code null} are
 * ordinary eager functions.
 *
 * <p>Unlike an ordinary eager function's arguments, these bodies' branches never see EV_FMAND at
 * all -- {@code MushcodeParser.handleFunctionCall} and {@code DynamicFunctionExpression} both
 * suppress it (via {@code EvalFlags.withFmand(false)}) before parsing/evaluating a {@code lazy}
 * function's arguments, since real TinyMUSH's {@code switch}/{@code ifelse}/{@code iter} don't
 * propagate it into their own branches either -- oracle-verified: {@code
 * [switch(1,1,badname(1),2)]} literal-falls-back to {@code "badname(1)"} even directly inside
 * {@code [...]}, it never hard-errors. See {@code FunctionEntry}'s javadoc.
 */
public final class ControlFunctions {

  /**
   * {@code switch(subject, pattern1, branch1[, pattern2, branch2, ...][, default])}. Evaluates
   * {@code subject} once, then each {@code pattern} in turn (patterns can contain code) until one
   * wildcard-matches, at which point only that pattern's branch is evaluated and returned -- later
   * patterns/branches are never touched. Falls through to a trailing unpaired argument (the
   * default) if present. Oracle-verified: fewer than 2 arguments (including zero) returns "", not
   * an error, and without evaluating the one argument there is ({@code fun_switch} checks {@code
   * nfargs} first).
   */
  @MushFunction(name = "switch", lazy = true)
  public static Value switchFunction(ExecutionContext context, List<Expression> args) {
    if (args.size() < 2) {
      return Value.of("");
    }
    Value subjectValue = args.get(0).evaluateExpression(context);
    String subject = subjectValue.asString();
    int i = 1;
    for (; i + 1 < args.size(); i += 2) {
      String pattern = args.get(i).evaluateExpression(context).asString();
      if (WildcardMatcher.matches(pattern, subject)) {
        return inSwitch(context, subjectValue, args.get(i + 1));
      }
    }
    if (i < args.size()) {
      return inSwitch(context, subjectValue, args.get(i));
    }
    return Value.of("");
  }

  /** Evaluates a switch branch with {@code #$} (and {@code #!}'s switch depth) set. */
  private static Value inSwitch(ExecutionContext context, Value subject, Expression branch) {
    context.command().pushSwitch(subject);
    try {
      return branch.evaluateExpression(context);
    } finally {
      context.command().popSwitch();
    }
  }

  /**
   * {@code switchall(subject, pattern1, branch1[, ...][, default])}: {@link #switchFunction}, but
   * every matching branch is evaluated, their results run together; the default only if none
   * matched. {@code #$} is the subject in each.
   */
  @MushFunction(name = "switchall", lazy = true)
  public static Value switchall(ExecutionContext context, List<Expression> args) {
    if (args.size() < 2) {
      return Value.of("");
    }
    Value subjectValue = args.get(0).evaluateExpression(context);
    String subject = subjectValue.asString();
    StringBuilder out = new StringBuilder();
    boolean matched = false;
    int i = 1;
    for (; i + 1 < args.size(); i += 2) {
      String pattern = args.get(i).evaluateExpression(context).asString();
      if (WildcardMatcher.matches(pattern, subject)) {
        matched = true;
        appendSafeStr(out, inSwitch(context, subjectValue, args.get(i + 1)).asString());
      }
    }
    if (!matched && i < args.size()) {
      appendSafeStr(out, inSwitch(context, subjectValue, args.get(i)).asString());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code case(subject, value1, branch1[, ...][, default])}: {@link #switchFunction} with exact
   * (case-sensitive) comparison instead of wildcards, and no {@code #$}.
   */
  @MushFunction(name = "case", lazy = true)
  public static Value caseFunction(ExecutionContext context, List<Expression> args) {
    if (args.size() < 2) {
      return Value.of("");
    }
    String subject = args.get(0).evaluateExpression(context).asString();
    int i = 1;
    for (; i + 1 < args.size(); i += 2) {
      if (args.get(i).evaluateExpression(context).asString().equals(subject)) {
        return args.get(i + 1).evaluateExpression(context);
      }
    }
    if (i < args.size()) {
      return args.get(i).evaluateExpression(context);
    }
    return Value.of("");
  }

  /**
   * {@code ifelse(condition, iftrue, iffalse)}. Evaluates {@code condition} once, then only the
   * winning branch (oracle-verified via {@code setr()} side effects: the losing branch never
   * fires). Truthiness is {@link Value#isTruthy()} (functions.c's {@code xlate()}), not the {@code
   * atoi}-truncating check {@code not()}/{@code and()}/{@code or()} use -- e.g. {@code
   * ifelse(abc,yes,no)} is {@code "yes"}, unlike {@code not(abc)} treating {@code "abc"} as falsy.
   */
  @MushFunction(name = "ifelse", lazy = true, minArgs = 3, maxArgs = 3)
  public static Value ifelseFunction(ExecutionContext context, List<Expression> args) {
    boolean condition = args.get(0).evaluateExpression(context).isTruthy();
    return args.get(condition ? 1 : 2).evaluateExpression(context);
  }

  /**
   * {@code iter(list, body[, sep[, osep]])}. Evaluates {@code list} once, splits it on {@code sep}
   * (default space), then evaluates {@code body} once per element with {@code ##}/{@code #@}/{@code
   * #!} (see {@link com.github.unchuckable.jmush.mushcode.expressions.LoopExpressions}) resolving
   * to that element/its 1-based index/the enclosing nesting depth -- joining results with {@code
   * osep} (default space). {@code sep}/{@code osep} are themselves evaluated and must be exactly
   * one character (see {@link BuiltinSupport#parseFillChar}).
   *
   * <p>The join is oracle-verified to follow a simple "no separator until something's been written"
   * rule -- {@code osep} is prepended before every result *after* the first one actually appended,
   * even if that result is itself empty (so a trailing empty result still gets a trailing
   * separator, but a leading one doesn't get a leading separator): {@code iter(a b
   * c,switch(##,b,,##))} evaluates to {@code "a"}, then {@code osep}, then the empty middle result,
   * then {@code osep} again, then {@code "c"} -- i.e. {@code osep} appears twice in a row around
   * the empty result, not once.
   *
   * <p>List-splitting is oracle-verified to differ by separator: the default space separator
   * collapses runs and trims leading/trailing occurrences (matching eval.c's general {@code
   * at_space} space-compression), but a custom single-char separator does a plain, non-collapsing
   * split -- consecutive/leading/trailing occurrences produce empty elements (oracle-verified:
   * {@code iter(a--b,##,-)} splits into three elements {@code "a"}/{@code ""}/{@code "b"}, not
   * two). An empty (post-trim, for the default separator) list produces zero iterations, not one
   * empty-string element (oracle-verified: {@code iter(,X##)} is {@code ""}, not {@code "X"}).
   */
  @MushFunction(name = "iter", lazy = true, minArgs = 2, maxArgs = 4)
  public static Value iterFunction(ExecutionContext context, List<Expression> args) {
    String list = args.get(0).evaluateExpression(context).asString();
    char sep = args.size() > 2 ? parseFillChar(args.get(2).evaluateExpression(context), ' ') : ' ';
    String osep =
        args.size() > 3 ? parseOutputSeparator(args.get(3).evaluateExpression(context)) : " ";
    return iterate(context, list, sep, args.get(1), osep);
  }

  /**
   * {@code iter()}'s loop: {@code body} once per element of {@code list} (split on {@code sep}),
   * the results joined with {@code osep}. Also production's {@code itersq()}, with no separator.
   */
  static Value iterate(
      ExecutionContext context, String list, char sep, Expression body, String osep) {
    List<String> elements = splitList(list, sep);

    StringBuilder result = new StringBuilder();
    for (int i = 0; i < elements.size() && !context.command().invocationLimitReached(); i++) {
      context.command().pushLoop(Value.of(elements.get(i)), i + 1);
      try {
        String elementResult = body.evaluateExpression(context).asString();
        if (result.length() > 0) {
          appendSafeSep(result, osep);
        }
        // C writes the body's text with safe_str's rule: dropped, not cut, with 7 or fewer
        // characters of room -- so a full buffer ends in a run of separators
        appendSafeStr(result, elementResult);
      } finally {
        context.command().popLoop();
      }
    }
    return Value.of(result.toString());
  }

  /**
   * {@code list(list, body[, sep])}: {@link #iterFunction} without a result -- each element's
   * result is sent to the enactor instead ({@code notify(cause, ...)}). The separator isn't
   * evaluated ({@code varargs_preamble}).
   */
  @MushFunction(name = "list", lazy = true, rawArgs = true, minArgs = 2, maxArgs = 3)
  public static Value list(ExecutionContext context, List<Expression> args) {
    String list = args.get(0).evaluateExpression(context).asString();
    char sep =
        args.size() > 2 ? parseFillChar(Value.of(RawArgument.textOf(args.get(2))), ' ') : ' ';
    List<String> elements = splitList(list, sep);
    for (int i = 0; i < elements.size() && !context.command().invocationLimitReached(); i++) {
      context.command().pushLoop(Value.of(elements.get(i)), i + 1);
      try {
        String result = args.get(1).evaluateExpression(context).asString();
        context.command().notify(context.getEnactor().getDbRef(), result);
      } finally {
        context.command().popLoop();
      }
    }
    return Value.of("");
  }

  /**
   * {@code parse(list, body[, sep[, osep]])}: like {@code iter()}, but C's {@code perform_loop}:
   * the body's <em>text</em> has every {@code ##} replaced by the element and then every {@code #@}
   * by its position, and that text is evaluated (with brace stripping) -- so an element is spliced
   * into code, and a nested {@code parse()} sees the outer element where it says {@code ##}. No
   * loop frame is entered: {@code #!} doesn't count it.
   *
   * <p>The substituted text differs per element, so it's parsed directly rather than through the
   * parse cache (it would only evict attribute bodies that do repeat).
   */
  @MushFunction(name = "parse", lazy = true, rawArgs = true, minArgs = 2, maxArgs = 4)
  public static Value parse(ExecutionContext context, List<Expression> args) {
    char sep = args.size() > 2 ? parseFillChar(args.get(2).evaluateExpression(context), ' ') : ' ';
    String osep =
        args.size() > 3 ? parseOutputSeparator(args.get(3).evaluateExpression(context)) : " ";
    return performLoop(context, args, sep, osep, false);
  }

  /**
   * {@code loop(list, body[, sep])}: {@link #parse}'s substitution, with {@link #list}'s output --
   * each result goes to the enactor, the function returns nothing. The separator isn't evaluated.
   */
  @MushFunction(name = "loop", lazy = true, rawArgs = true, minArgs = 2, maxArgs = 3)
  public static Value loop(ExecutionContext context, List<Expression> args) {
    char sep =
        args.size() > 2 ? parseFillChar(Value.of(RawArgument.textOf(args.get(2))), ' ') : ' ';
    return performLoop(context, args, sep, " ", true);
  }

  private static final EvalFlags LOOP_BODY_FLAGS = EvalFlags.DEFAULT.withStrip(true);

  private static Value performLoop(
      ExecutionContext context, List<Expression> args, char sep, String osep, boolean notify) {
    String list = args.get(0).evaluateExpression(context).asString();
    List<String> elements = splitList(list, sep);
    String body = RawArgument.textOf(args.get(1));
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < elements.size() && !context.command().invocationLimitReached(); i++) {
      if (!notify && out.length() > 0) {
        appendSafeSep(out, osep);
      }
      String text =
          replaceString("#@", Integer.toString(i + 1), replaceString("##", elements.get(i), body));
      String result =
          context.parser().parse(text, LOOP_BODY_FLAGS).evaluateExpression(context).asString();
      if (notify) {
        context.command().notify(context.getEnactor().getDbRef(), result);
      } else {
        appendSafeStr(out, result);
      }
    }
    return Value.of(out.toString());
  }

  /**
   * C's {@code replace_string}: {@code s} with every {@code old} replaced by {@code with}, built in
   * one LBUF -- the other characters written with {@code safe_chr} (cut anywhere), each {@code
   * with} with {@code safe_str} (dropped whole with 7 or fewer characters of room). So text past
   * the LBUF is gone before it's evaluated (oracle-verified: {@code
   * parse(repeat(x,7990),##[setq(0,hit)])} never sets the register).
   */
  static String replaceString(String old, String with, String s) {
    if (s.length() <= Lbuf.MAX_LENGTH && !s.contains(old)) {
      return s;
    }
    StringBuilder out = new StringBuilder(Math.min(s.length() + 16, Lbuf.MAX_LENGTH));
    int i = 0;
    while (out.length() < Lbuf.MAX_LENGTH) {
      int hit = s.indexOf(old, i);
      Lbuf.appendTruncating(out, s, i, hit < 0 ? s.length() : hit); // safe_chr: cut anywhere
      if (hit < 0) {
        break;
      }
      Lbuf.appendSafeStr(out, with);
      i = hit + old.length();
    }
    return out.toString();
  }

  /**
   * {@code lit(text)}: the argument as written -- not evaluated, only C's argument pass applied
   * (escapes and, where stripping is on, outer braces removed; spaces compressed).
   */
  @MushFunction(name = "lit", lazy = true, rawArgs = true, minArgs = 1, maxArgs = 1)
  public static Value lit(ExecutionContext context, List<Expression> args) {
    return Value.of(RawArgument.textOf(args.get(0)));
  }

  /**
   * {@code localize(expr)}: evaluates {@code expr} and then restores the {@code %q} registers to
   * what they were before -- {@code ulocal()} for inline code.
   */
  @MushFunction(name = "localize", lazy = true, minArgs = 1, maxArgs = 1)
  public static Value localize(ExecutionContext context, List<Expression> args) {
    CommandState state = context.command();
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    try {
      return args.get(0).evaluateExpression(context);
    } finally {
      state.restoreRegisters(saved);
    }
  }

  /**
   * {@code objeval(object, expr)}: evaluates {@code expr} as {@code object} (the executor), keeping
   * the enactor and {@code %0}-{@code %9} -- if the executor owns the same as it, or is a Wizard,
   * and it isn't God; otherwise as the executor itself. Nothing if {@code object} is written empty.
   * ({@code objeval_requires_control}, which C can set to demand control instead, isn't honored
   * yet: C's default, the ownership rule, applies.)
   */
  @MushFunction(name = "objeval", lazy = true, rawArgs = true, minArgs = 2, maxArgs = 2)
  public static Value objeval(ExecutionContext context, List<Expression> args) {
    if (RawArgument.textOf(args.get(0)).isEmpty()) {
      return Value.of("");
    }
    String name = args.get(0).evaluateExpression(context).asString();
    MushObject obj = evaluator(context, Matching.matchThing(context, name));
    List<Value> arguments = new ArrayList<>(context.argumentCount());
    for (int i = 0; i < context.argumentCount(); i++) {
      arguments.add(context.getArgument(i));
    }
    return args.get(1).evaluateExpression(context.withFrame(obj, context.getEnactor(), arguments));
  }

  /**
   * Whom {@code objeval()} evaluates as: {@code obj} if the executor owns the same as it or is a
   * Wizard, and it isn't God; otherwise the executor itself. Also production's {@code obju()}.
   */
  static MushObject evaluator(ExecutionContext context, MushObject obj) {
    MushObject player = context.getExecutor();
    if (obj == null
        || AttributeAccess.isGod(obj)
        || (!obj.getOwner().equals(player.getOwner())
            && !AttributeAccess.isWizard(context.database(), player))) {
      return player;
    }
    return obj;
  }

  /**
   * {@code nonzero(test, iftrue, iffalse)}: TinyMUX's {@code ifelse} -- {@code iffalse} if {@code
   * test} is empty or a number that {@code atoi}s to zero, {@code iftrue} otherwise; only the
   * chosen branch is evaluated.
   */
  @MushFunction(name = "nonzero", lazy = true, minArgs = 3, maxArgs = 3)
  public static Value nonzero(ExecutionContext context, List<Expression> args) {
    Value test = args.get(0).evaluateExpression(context);
    String s = test.asString();
    boolean zero = s.isEmpty() || (test.atoi() == 0 && CNumbers.isNumber(s));
    return args.get(zero ? 2 : 1).evaluateExpression(context);
  }

  /**
   * {@code s(text)}: {@code text} (already evaluated as an argument) evaluated once more, without
   * function checks -- substitutions and {@code [...]} only. Not comma-split.
   */
  @MushFunction(name = "s", catenateArgs = true)
  public static Value s(ExecutionContext context, Value text) {
    return context
        .parser()
        .parseCached(text.asString(), EvalFlags.FIGNORE)
        .evaluateExpression(context);
  }

  /**
   * {@code subeval(text)}: like {@link #s}, but {@code [...]} isn't evaluated either -- only {@code
   * %}-substitutions are (C's {@code EV_NOFCHECK}) -- and spaces aren't compressed ({@code
   * EV_NO_COMPRESS}).
   */
  @MushFunction(name = "subeval")
  public static Value subeval(ExecutionContext context, Value text) {
    return context
        .parser()
        .parseCached(
            text.asString(), EvalFlags.FIGNORE.withSpaceCompression(false).withBracketEval(false))
        .evaluateExpression(context);
  }

  /** {@code null(expr)}: nothing -- {@code expr} is evaluated for its side effects only. */
  @MushFunction(name = "null")
  public static Value nullFunction(ExecutionContext context, Value ignored) {
    return Value.of("");
  }

  private ControlFunctions() {
    // static provider class, do not instantiate
  }
}

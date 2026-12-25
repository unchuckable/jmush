package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.MandatoryMatchException;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.expressions.RawArgument;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * An {@code @function}: C's {@code UFUN}, a softcode function -- the text of {@code attribute} on
 * {@code object}, read when called -- under a global name.
 *
 * <p>A call ({@code eval.c}'s {@code ufp} branch) takes up to 30 arguments as they come (`f()` has
 * one empty argument), evaluated unless {@link #NO_EVAL}, in which case it gets their text. It then
 * counts against the function limits like a built-in ({@code #-1 FUNCTION RECURSION/INVOCATION
 * LIMIT EXCEEDED}), refuses a GOING invoker ({@code #-1 BAD INVOKER}), and evaluates the
 * attribute's own value (no parents, no permission check) with the arguments as {@code %0}-{@code
 * %9}: as the caller, or with {@link #PRIVILEGED} as {@code object}, the enactor unchanged; with
 * the call's own evaluation flags (C passes its {@code eval} on -- so inside {@code [...]} an
 * unknown function in the body is an error, and in a command argument braces are stripped), or
 * plain {@code EV_FCHECK | EV_EVAL} with {@link #NO_EVAL}. With {@link #PRESERVE} the {@code %q}
 * registers are put back afterwards. With production's {@code SAVE_INVOKER}, the caller is {@code
 * %@} in the body.
 *
 * @param name the name as C keeps it, uppercased
 * @param flags {@link #NO_EVAL}, {@link #PRIVILEGED}, {@link #PRESERVE} (C's {@code FN_*} bits)
 */
public record UserFunction(String name, DbRef object, AttributeDefinition attribute, int flags) {

  /** {@code FN_NO_EVAL}: the arguments aren't evaluated. */
  public static final int NO_EVAL = 2;

  /** {@code FN_PRIV}: the body runs as {@link #object}. */
  public static final int PRIVILEGED = 4;

  /** {@code FN_PRES}: the {@code %q} registers are restored after the body. */
  public static final int PRESERVE = 8;

  private static final Value BAD_INVOKER = Value.of("#-1 BAD INVOKER");

  /** Whether the arguments are passed unevaluated. */
  public boolean noEval() {
    return (flags & NO_EVAL) != 0;
  }

  /**
   * A handler for calls parsed with {@code callFlags}; {@code guard} says who may call it ({@code
   * null}: anyone).
   */
  MushFunctionHandler handler(EvalFlags callFlags, Predicate<ExecutionContext> guard) {
    EvalFlags bodyFlags = noEval() ? EvalFlags.DEFAULT : callFlags.withFunctionCheck(true);
    return (ctx, args) -> call(ctx, args, bodyFlags, guard);
  }

  private Value call(
      ExecutionContext ctx,
      List<Expression> args,
      EvalFlags bodyFlags,
      Predicate<ExecutionContext> guard) {
    List<Value> values = new ArrayList<>(args.size());
    for (Expression arg : args) {
      values.add(
          noEval()
              ? Value.of(RawArgument.textOf(arg))
              : FunctionAdapter.evaluateArgument(arg, ctx));
    }
    CommandState state = ctx.command();
    Value limitError = state.enterFunction();
    try {
      if (limitError != null) {
        return limitError;
      }
      MushObject player = ctx.getExecutor();
      if (player.hasFlag(Flag.GOING)) {
        return BAD_INVOKER;
      }
      if (guard != null && !guard.test(ctx)) {
        return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
      }
      MushObject holder = ctx.database().get(object);
      if (holder == null) {
        return Value.of("");
      }
      String text = AttributeAccess.get(holder, attribute).text();
      // permission checks in softcode rely on this: without it, %@ in the body would be whoever
      // called u() last, anywhere in the game
      ctx.database().recordInvoker(player);
      MushObject executor = (flags & PRIVILEGED) != 0 ? holder : player;
      CommandState.RegisterSnapshot saved = (flags & PRESERVE) != 0 ? state.saveRegisters() : null;
      try {
        return Lbuf.cap(evaluate(ctx.withFrame(executor, values), text, bodyFlags));
      } finally {
        if (saved != null) {
          state.restoreRegisters(saved);
        }
      }
    } finally {
      state.exitFunction();
    }
  }

  /**
   * The body evaluated with {@code flags}; under {@code EV_FMAND} an unknown function ends it with
   * its error, as an {@code exec} of its own (see {@code MandatoryMatchExpression}).
   */
  private static Value evaluate(ExecutionContext frame, String text, EvalFlags flags) {
    try {
      return frame.parser().evaluate(frame, text, flags);
    } catch (MandatoryMatchException e) {
      return Value.of(e.getMessage());
    }
  }
}

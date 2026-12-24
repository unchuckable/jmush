package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.MandatoryMatchException;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Turns a {@code @MushFunction} method into the {@link MushFunctionHandler} the parser dispatches
 * to, once, at startup: the adapters are built via {@code MethodHandle}/{@code LambdaMetafactory}
 * (not per-call reflective {@code Method.invoke}), so the natural-parameter style costs nothing at
 * runtime once JIT-warmed -- the same mechanism the JVM uses for ordinary lambdas/method
 * references. Around the body it applies what every function has in common: evaluating the
 * arguments, checking their count, the command's limits, {@link MushValueException} -&gt; {@code
 * #-1 ...} and the result's LBUF.
 */
public final class FunctionAdapter {

  /** {@link FunctionRegistry.FunctionEntry#fixedArgs} of a function whose body checks the count. */
  static final int VARIABLE_ARGS = -1;

  private FunctionAdapter() {
    // static helpers, do not instantiate
  }

  /**
   * The erased signature shared by the two {@code List}-taking method shapes: lazy methods take
   * {@code (ExecutionContext, List<Expression>)}, variadic ones {@code (ExecutionContext,
   * List<Value>)} -- indistinguishable after erasure, so one {@link #adapt} signature serves both.
   */
  private static final MethodType LIST_SHAPE =
      MethodType.methodType(Value.class, ExecutionContext.class, List.class);

  /**
   * The shape of a variadic, non-{@code lazy} {@code @MushFunction} method -- pure over
   * already-evaluated {@link Value}s. The variadic branch of {@link #buildHandler} bridges from the
   * {@code Expression}-based {@link MushFunctionHandler} contract by evaluating every argument into
   * a fresh list first. Fixed-arity methods skip the intermediate list entirely ({@link
   * #adaptFixedArity}'s wrapper evaluates each argument straight into the {@link
   * MushFunction1}/{@link MushFunction2} call), and {@code lazy} methods are adapted straight to
   * {@link MushFunctionHandler} with no evaluation at all.
   *
   * <p>Internal: public only because the adapters are defined in each provider's own class (and
   * class loader, for a module's), and must be able to implement it.
   */
  @FunctionalInterface
  public interface EagerFunctionHandler {
    Value execute(ExecutionContext context, List<Value> parameters);
  }

  /** The argument count C's table fixes ({@code FUN.nargs} without {@code FN_VARARGS}). */
  static int fixedArgs(Method method, MushFunction annotation) {
    Class<?>[] types = method.getParameterTypes();
    if (types.length == 2 && types[1] == List.class) {
      return annotation.minArgs() == annotation.maxArgs() ? annotation.minArgs() : VARIABLE_ARGS;
    }
    return types.length - 1;
  }

  /** The handler for a {@code @MushFunction} method: arguments, count, limits, body, result. */
  static MushFunctionHandler buildHandler(
      MethodHandles.Lookup lookup, Method method, MushFunction annotation) {
    if (!Modifier.isStatic(method.getModifiers())) {
      throw new IllegalArgumentException("@MushFunction method must be static: " + method);
    }
    Class<?>[] paramTypes = method.getParameterTypes();
    if (paramTypes.length < 1 || paramTypes[0] != ExecutionContext.class) {
      throw new IllegalArgumentException(
          "@MushFunction method's first parameter must be ExecutionContext: " + method);
    }

    // Each shape below evaluates (or, lazily, doesn't), collapses a lone empty argument where C
    // would, checks the count, and only then calls the body -- see @MushFunction's javadoc for
    // why that order. MushValueException conversion is applied uniformly afterwards.
    MushFunctionHandler core;
    if (annotation.lazy()) {
      if (paramTypes.length != 2 || paramTypes[1] != List.class) {
        throw new IllegalArgumentException(
            "lazy @MushFunction method must take (ExecutionContext, List<Expression>): " + method);
      }
      MushFunctionHandler body =
          ProviderSupport.adapt(
              lookup,
              method,
              MushFunctionHandler.class,
              "execute",
              LIST_SHAPE,
              mh ->
                  (ctx, args) -> {
                    try {
                      return (Value) mh.invokeExact(ctx, args);
                    } catch (Throwable t) {
                      throw ProviderSupport.rethrow(t);
                    }
                  });
      ArityCheck arity = arityCheck(method, annotation, annotation.minArgs(), annotation.maxArgs());
      boolean collapses = annotation.minArgs() != annotation.maxArgs();
      core =
          (ctx, args) -> {
            // FN_NO_EVAL arguments are raw text, so only a literally-empty one collapses; a
            // constant expression is side-effect-free to evaluate for that check.
            if (collapses && args.size() == 1 && isEmptyConstant(args.get(0), ctx)) {
              args = List.of();
            }
            Value error = arity.check(args.size());
            if (error != null) {
              return ctx.command().refuse(error);
            }
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : body.execute(ctx, args);
            } finally {
              state.exitFunction();
            }
          };
    } else if (paramTypes.length == 2 && paramTypes[1] == List.class) {
      // variadic: arity isn't derivable from the signature, so the annotation must say
      EagerFunctionHandler body =
          ProviderSupport.adapt(
              lookup,
              method,
              EagerFunctionHandler.class,
              "execute",
              LIST_SHAPE,
              mh ->
                  (ctx, values) -> {
                    try {
                      return (Value) mh.invokeExact(ctx, values);
                    } catch (Throwable t) {
                      throw ProviderSupport.rethrow(t);
                    }
                  });
      ArityCheck arity = arityCheck(method, annotation, annotation.minArgs(), annotation.maxArgs());
      core =
          (ctx, args) -> {
            List<Value> values = collapseLoneEmpty(evaluateAll(args, ctx));
            Value error = arity.check(values.size());
            if (error != null) {
              return ctx.command().refuse(error);
            }
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : body.execute(ctx, values);
            } finally {
              state.exitFunction();
            }
          };
    } else if (allTrailingParamsAreValue(paramTypes)) {
      // fixed-arity: the Value parameter count *is* the arity, so derive it rather than
      // trust the annotation to restate it correctly
      int arity = paramTypes.length - 1;
      core = adaptFixedArity(lookup, method, arity, arityCheck(method, annotation, arity, arity));
    } else {
      throw new IllegalArgumentException(
          "@MushFunction method must take (ExecutionContext, Value...), "
              + "(ExecutionContext, List<Value>), or (with lazy=true) "
              + "(ExecutionContext, List<Expression>): "
              + method);
    }

    return (ctx, argExpressions) -> {
      List<Expression> args =
          argExpressions == null ? Collections.<Expression>emptyList() : argExpressions;
      try {
        // every C function writes into an LBUF: no result is longer, whatever the body built
        return Lbuf.cap(core.execute(ctx, args));
      } catch (MushValueException e) {
        return ctx.command().refuse(Value.of(e.getMessage()));
      }
    };
  }

  /** Returns the error {@link Value} for a wrong argument count, or {@code null} if it's fine. */
  @FunctionalInterface
  private interface ArityCheck {
    Value check(int count);
  }

  private static ArityCheck arityCheck(
      Method method, MushFunction annotation, int minArgs, int maxArgs) {
    if (annotation.arityMessage() == MushFunction.ArityMessage.TOO_FEW_ARGUMENTS) {
      if (maxArgs != Integer.MAX_VALUE) {
        throw new IllegalArgumentException(
            "arityMessage = TOO_FEW_ARGUMENTS requires an unbounded maxArgs: " + method);
      }
      Value tooFew = Value.of(MushErrors.TOO_FEW_ARGUMENTS);
      return count -> count < minArgs ? tooFew : null;
    }
    Value expects = Value.of(arityError(annotation.name(), minArgs, maxArgs));
    return count -> count < minArgs || count > maxArgs ? expects : null;
  }

  /**
   * {@code eval.c}'s {@code nargs == 0} special case: {@code parse_arglist} reports {@code f()} as
   * one empty argument, and the dispatcher turns a lone empty (evaluated) argument back into none.
   */
  static List<Value> collapseLoneEmpty(List<Value> values) {
    return values.size() == 1 && values.get(0).asString().isEmpty() ? List.of() : values;
  }

  private static boolean isEmptyConstant(Expression expression, ExecutionContext context) {
    return expression.isConstant() && expression.evaluateExpression(context).asString().isEmpty();
  }

  /*
   * Every shape runs its body inside the command's invocation/recursion accounting ({@link
   * CommandState#enterFunction}): the body doesn't run at all once a limit is reached, and the call
   * yields the limit error instead. Written out inline in each shape (enterFunction, try, finally
   * exitFunction) rather than through a shared helper taking a lambda, since a capturing lambda
   * would allocate on every function call. Fixed-arity arguments are evaluated before entering,
   * outside the nesting level, as C evaluates them before the call.
   */

  static List<Value> evaluateAll(List<Expression> parameters, ExecutionContext context) {
    List<Value> values = new ArrayList<>(parameters.size());
    for (Expression parameter : parameters) {
      values.add(evaluateArgument(parameter, context));
    }
    return values;
  }

  /**
   * Evaluates one function-call argument, localizing a {@link MandatoryMatchException} (an EV_FMAND
   * name-resolution failure inside {@code [...]}) to just this argument's {@link Value} instead of
   * letting it unwind past sibling arguments -- the eval-time half of the scoping {@code
   * MushcodeParser.parseArgument} implements at parse time (needed here too since a
   * dynamically-resolved name, e.g. {@code %q0(1)}, can only fail at evaluation time). Used by both
   * {@link #evaluateAll} and {@link #adaptFixedArity}, the two places an eager (non-{@code lazy})
   * function's arguments get evaluated.
   */
  static Value evaluateArgument(Expression expression, ExecutionContext context) {
    try {
      return expression.evaluateExpression(context);
    } catch (MandatoryMatchException e) {
      return Value.of(e.getMessage());
    }
  }

  private static boolean allTrailingParamsAreValue(Class<?>[] paramTypes) {
    for (int i = 1; i < paramTypes.length; i++) {
      if (paramTypes[i] != Value.class) {
        return false;
      }
    }
    return true;
  }

  /**
   * The {@code #-1 FUNCTION (NAME) EXPECTS ... ARGUMENTS} message for a count outside {@code
   * minArgs}-{@code maxArgs} ({@code fn_range_check}'s wording) -- the one place it's built, shared
   * by the registry's own check and the bodies that check their range themselves.
   */
  public static String arityError(String name, int minArgs, int maxArgs) {
    return "#-1 FUNCTION ("
        + CLocale.toUpper(name)
        + ") EXPECTS "
        + expectedArgsDescription(minArgs, maxArgs)
        + " ARGUMENTS";
  }

  private static String expectedArgsDescription(int minArgs, int maxArgs) {
    if (minArgs == maxArgs) {
      return String.valueOf(minArgs);
    }
    if (maxArgs == Integer.MAX_VALUE) {
      return "AT LEAST " + minArgs;
    }
    // Oracle-verified: a two-value range (e.g. ljust/rjust's 2-3) reads "N OR M ARGUMENTS", not
    // "BETWEEN N AND M ARGUMENTS" -- that phrasing only kicks in for a wider range (e.g. trim's
    // 1-3, confirmed "BETWEEN 1 AND 3 ARGUMENTS").
    if (maxArgs - minArgs == 1) {
      return minArgs + " OR " + maxArgs;
    }
    return "BETWEEN " + minArgs + " AND " + maxArgs;
  }

  /**
   * Wraps a fixed-arity method. On the right argument count, the wrapper evaluates the arguments
   * and then runs the body inside the invocation/recursion accounting. On a wrong count every
   * argument is still evaluated, for its side effects, before the error is returned (see
   * {@code @MushFunction}'s javadoc). Arity 0 is C's {@code nargs == 0}, so a lone empty argument
   * collapses to none first.
   */
  private static MushFunctionHandler adaptFixedArity(
      MethodHandles.Lookup lookup, Method method, int arity, ArityCheck arityCheck) {
    switch (arity) {
      case 0:
        {
          MushFunction0 fn =
              ProviderSupport.adapt(
                  lookup,
                  method,
                  MushFunction0.class,
                  "apply",
                  MethodType.methodType(Value.class, ExecutionContext.class),
                  mh ->
                      ctx -> {
                        try {
                          return (Value) mh.invokeExact(ctx);
                        } catch (Throwable t) {
                          throw ProviderSupport.rethrow(t);
                        }
                      });
          return (ctx, args) -> {
            Value error =
                arityCheck.check(
                    args.isEmpty() ? 0 : collapseLoneEmpty(evaluateAll(args, ctx)).size());
            if (error != null) {
              return ctx.command().refuse(error);
            }
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : fn.apply(ctx);
            } finally {
              state.exitFunction();
            }
          };
        }
      case 1:
        {
          MushFunction1 fn =
              ProviderSupport.adapt(
                  lookup,
                  method,
                  MushFunction1.class,
                  "apply",
                  MethodType.methodType(Value.class, ExecutionContext.class, Value.class),
                  mh ->
                      (ctx, a) -> {
                        try {
                          return (Value) mh.invokeExact(ctx, a);
                        } catch (Throwable t) {
                          throw ProviderSupport.rethrow(t);
                        }
                      });
          return (ctx, args) -> {
            if (args.size() != 1) {
              return wrongCount(arityCheck, ctx, args);
            }
            Value a0 = evaluateArgument(args.get(0), ctx);
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : fn.apply(ctx, a0);
            } finally {
              state.exitFunction();
            }
          };
        }
      case 2:
        {
          MushFunction2 fn =
              ProviderSupport.adapt(
                  lookup,
                  method,
                  MushFunction2.class,
                  "apply",
                  MethodType.methodType(
                      Value.class, ExecutionContext.class, Value.class, Value.class),
                  mh ->
                      (ctx, a, b) -> {
                        try {
                          return (Value) mh.invokeExact(ctx, a, b);
                        } catch (Throwable t) {
                          throw ProviderSupport.rethrow(t);
                        }
                      });
          return (ctx, args) -> {
            if (args.size() != 2) {
              return wrongCount(arityCheck, ctx, args);
            }
            Value a0 = evaluateArgument(args.get(0), ctx);
            Value a1 = evaluateArgument(args.get(1), ctx);
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : fn.apply(ctx, a0, a1);
            } finally {
              state.exitFunction();
            }
          };
        }
      case 3:
        {
          MushFunction3 fn =
              ProviderSupport.adapt(
                  lookup,
                  method,
                  MushFunction3.class,
                  "apply",
                  MethodType.methodType(
                      Value.class, ExecutionContext.class, Value.class, Value.class, Value.class),
                  mh ->
                      (ctx, a, b, c) -> {
                        try {
                          return (Value) mh.invokeExact(ctx, a, b, c);
                        } catch (Throwable t) {
                          throw ProviderSupport.rethrow(t);
                        }
                      });
          return (ctx, args) -> {
            if (args.size() != 3) {
              return wrongCount(arityCheck, ctx, args);
            }
            Value a0 = evaluateArgument(args.get(0), ctx);
            Value a1 = evaluateArgument(args.get(1), ctx);
            Value a2 = evaluateArgument(args.get(2), ctx);
            CommandState state = ctx.command();
            Value limitError = state.enterFunction();
            try {
              return limitError != null ? limitError : fn.apply(ctx, a0, a1, a2);
            } finally {
              state.exitFunction();
            }
          };
        }
      default:
        throw new IllegalArgumentException(
            "No arity-specific MushFunctionN interface for "
                + arity
                + " Value arguments: "
                + method
                + " -- add one, or use the List<Value> variadic form.");
    }
  }

  /** A wrong count for a fixed arity: every argument is still evaluated, for its side effects. */
  private static Value wrongCount(
      ArityCheck arityCheck, ExecutionContext ctx, List<Expression> args) {
    evaluateAll(args, ctx);
    return ctx.command().refuse(arityCheck.check(args.size()));
  }
}

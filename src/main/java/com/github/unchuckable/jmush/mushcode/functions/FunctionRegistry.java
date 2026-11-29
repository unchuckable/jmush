package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.MandatoryMatchException;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reflects over an explicit list of provider classes (for the builtins, {@code
 * BuiltinFunctions.providers()}) and builds a lookup of {@code name -> FunctionEntry} (the handler
 * plus its per-function flags), one entry per {@code @MushFunction}-annotated method. {@link
 * MushcodeParser} holds a reference to a {@code FunctionRegistry} instance (via {@link
 * #build(List)}) rather than the raw {@code Map} directly -- separates "how function names resolve"
 * from "how mushcode gets scanned," and lets a future caller that only needs name resolution (not
 * parsing) depend on this type instead of the whole parser. Adapters are built once here via {@code
 * MethodHandle}/{@code LambdaMetafactory} (not per-call reflective {@code Method.invoke}), so the
 * natural-parameter style costs nothing at runtime once JIT-warmed -- the same mechanism the JVM
 * uses for ordinary lambdas/method references. Generic arg-count validation and {@link
 * MushValueException} -> {@code #-1 ...} conversion are applied here too, so individual function
 * bodies stay free of that boilerplate.
 */
public class FunctionRegistry {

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
   */
  private interface EagerFunctionHandler {
    Value execute(ExecutionContext context, List<Value> parameters);
  }

  /**
   * A resolved function's handler bundled with its per-function flags: {@code catenateArgs}
   * (mirroring {@code functions.c}'s negative-{@code nargs} functions: the sole argument shouldn't
   * be comma-split at all) and {@code lazy} (functions.c's {@code FN_NO_EVAL}: the function
   * controls its own argument evaluation -- {@code switch}/{@code ifelse}/{@code iter} -- and,
   * oracle-verified, does *not* inherit EV_FMAND into its arguments the way an ordinary eager
   * function does: {@code [switch(1,1,badname(1),2)]} literal-falls-back to {@code "badname(1)"}
   * even directly inside {@code [...]}, it never hard-errors). Both {@code
   * MushcodeParser.handleFunctionCall} and {@code DynamicFunctionExpression} need these flags
   * alongside the handler at the same lookup, so bundling them here means one map lookup resolves
   * both, rather than two separate lookups for the same name.
   */
  public record FunctionEntry(MushFunctionHandler handler, boolean catenateArgs, boolean lazy) {}

  private final Map<String, FunctionEntry> functions;

  private FunctionRegistry(Map<String, FunctionEntry> functions) {
    this.functions = functions;
  }

  /**
   * Wraps an arbitrary, already-built {@code name -> MushFunctionHandler} map directly, bypassing
   * the {@code @MushFunction} reflection pipeline entirely -- for tests that want to inject a stub
   * handler without a real provider class. No name catenates or is lazy under this constructor,
   * since there's no annotation to read those flags from.
   */
  public static FunctionRegistry of(Map<String, MushFunctionHandler> handlers) {
    Map<String, FunctionEntry> functions = new HashMap<>();
    for (Map.Entry<String, MushFunctionHandler> entry : handlers.entrySet()) {
      functions.put(entry.getKey(), new FunctionEntry(entry.getValue(), false, false));
    }
    return new FunctionRegistry(functions);
  }

  /**
   * Builds a registry from every {@code @MushFunction} method on the given provider classes.
   *
   * @throws IllegalArgumentException if a provider class isn't a {@code final} class with only
   *     private constructors (the static-provider convention, machine-checked here), or a
   *     {@code @MushFunction} method has an unsupported shape
   * @throws IllegalStateException if two methods register the same (case-insensitive) name --
   *     {@code getDeclaredMethods()} order is unspecified, so silently letting one shadow the other
   *     would pick a winner nondeterministically
   */
  public static FunctionRegistry build(List<Class<?>> providerClasses) {
    Map<String, FunctionEntry> registry = new HashMap<>();
    Map<String, Method> registeredBy = new HashMap<>();
    MethodHandles.Lookup lookup = MethodHandles.lookup();
    for (Class<?> providerClass : providerClasses) {
      checkProviderConvention(providerClass);
      for (Method method : providerClass.getDeclaredMethods()) {
        MushFunction annotation = method.getAnnotation(MushFunction.class);
        if (annotation == null) {
          continue;
        }
        String name = annotation.name().toLowerCase(Locale.ROOT);
        Method previous = registeredBy.putIfAbsent(name, method);
        if (previous != null) {
          throw new IllegalStateException(
              "Duplicate @MushFunction name '" + name + "': " + previous + " and " + method);
        }
        MushFunctionHandler handler = buildHandler(lookup, method, annotation);
        registry.put(
            name, new FunctionEntry(handler, annotation.catenateArgs(), annotation.lazy()));
      }
    }
    return new FunctionRegistry(registry);
  }

  private static void checkProviderConvention(Class<?> providerClass) {
    if (!Modifier.isFinal(providerClass.getModifiers())) {
      throw new IllegalArgumentException(
          "@MushFunction provider class must be final: " + providerClass.getName());
    }
    for (Constructor<?> constructor : providerClass.getDeclaredConstructors()) {
      if (!Modifier.isPrivate(constructor.getModifiers())) {
        throw new IllegalArgumentException(
            "@MushFunction provider class must have only private constructors: "
                + providerClass.getName());
      }
    }
  }

  /** Returns {@code null} if {@code name} doesn't resolve to a known function. */
  public FunctionEntry lookup(String name) {
    return functions.get(name.toLowerCase(Locale.ROOT));
  }

  private static MushFunctionHandler buildHandler(
      MethodHandles.Lookup lookup, Method method, MushFunction annotation) {
    if (!Modifier.isStatic(method.getModifiers())) {
      throw new IllegalArgumentException("@MushFunction method must be static: " + method);
    }
    Class<?>[] paramTypes = method.getParameterTypes();
    if (paramTypes.length < 1 || paramTypes[0] != ExecutionContext.class) {
      throw new IllegalArgumentException(
          "@MushFunction method's first parameter must be ExecutionContext: " + method);
    }

    // "core" always operates on unevaluated Expressions -- each shape below decides how (and
    // whether) to evaluate them, so arg-count validation and MushValueException conversion can
    // be applied uniformly regardless of laziness.
    MushFunctionHandler core;
    int minArgs;
    int maxArgs;
    if (annotation.lazy()) {
      if (paramTypes.length != 2 || paramTypes[1] != List.class) {
        throw new IllegalArgumentException(
            "lazy @MushFunction method must take (ExecutionContext, List<Expression>): " + method);
      }
      core = adapt(lookup, method, MushFunctionHandler.class, "execute", LIST_SHAPE);
      minArgs = annotation.minArgs();
      maxArgs = annotation.maxArgs();
    } else if (paramTypes.length == 2 && paramTypes[1] == List.class) {
      // variadic: arity isn't derivable from the signature, so the annotation must say
      EagerFunctionHandler eagerHandler =
          adapt(lookup, method, EagerFunctionHandler.class, "execute", LIST_SHAPE);
      core = (ctx, args) -> eagerHandler.execute(ctx, evaluateAll(args, ctx));
      minArgs = annotation.minArgs();
      maxArgs = annotation.maxArgs();
    } else if (allTrailingParamsAreValue(paramTypes)) {
      // fixed-arity: the Value parameter count *is* the arity, so derive it rather than
      // trust the annotation to restate it correctly
      int arity = paramTypes.length - 1;
      core = adaptFixedArity(lookup, method, arity);
      minArgs = arity;
      maxArgs = arity;
    } else {
      throw new IllegalArgumentException(
          "@MushFunction method must take (ExecutionContext, Value...), "
              + "(ExecutionContext, List<Value>), or (with lazy=true) "
              + "(ExecutionContext, List<Expression>): "
              + method);
    }

    String name = annotation.name();
    return (ctx, argExpressions) -> {
      List<Expression> args =
          argExpressions == null ? Collections.<Expression>emptyList() : argExpressions;
      if (args.size() < minArgs || args.size() > maxArgs) {
        return Value.of(
            "#-1 FUNCTION ("
                + name.toUpperCase(Locale.ROOT)
                + ") EXPECTS "
                + expectedArgsDescription(minArgs, maxArgs)
                + " ARGUMENTS");
      }
      try {
        return core.execute(ctx, args);
      } catch (MushValueException e) {
        return Value.of(e.getMessage());
      }
    };
  }

  private static List<Value> evaluateAll(List<Expression> parameters, ExecutionContext context) {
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
  private static Value evaluateArgument(Expression expression, ExecutionContext context) {
    try {
      return expression.evaluateExpression(context);
    } catch (MandatoryMatchException e) {
      return Value.of(e.getMessage());
    }
  }

  private static boolean allTrailingParamsAreValue(Class<?>[] paramTypes) {
    if (paramTypes.length < 2) {
      return false;
    }
    for (int i = 1; i < paramTypes.length; i++) {
      if (paramTypes[i] != Value.class) {
        return false;
      }
    }
    return true;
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
   * Wraps a fixed-arity method in a handler that evaluates each argument expression directly into
   * the {@code MushFunctionN} call -- the arity was already validated by the wrapper in {@link
   * #buildHandler}, so the positional gets are safe, and no intermediate {@code List<Value>} (as
   * the variadic shape needs) is built.
   */
  private static MushFunctionHandler adaptFixedArity(
      MethodHandles.Lookup lookup, Method method, int arity) {
    switch (arity) {
      case 1:
        {
          MushFunction1 fn =
              adapt(
                  lookup,
                  method,
                  MushFunction1.class,
                  "apply",
                  MethodType.methodType(Value.class, ExecutionContext.class, Value.class));
          return (ctx, args) -> fn.apply(ctx, evaluateArgument(args.get(0), ctx));
        }
      case 2:
        {
          MushFunction2 fn =
              adapt(
                  lookup,
                  method,
                  MushFunction2.class,
                  "apply",
                  MethodType.methodType(
                      Value.class, ExecutionContext.class, Value.class, Value.class));
          return (ctx, args) ->
              fn.apply(ctx, evaluateArgument(args.get(0), ctx), evaluateArgument(args.get(1), ctx));
        }
      case 3:
        {
          MushFunction3 fn =
              adapt(
                  lookup,
                  method,
                  MushFunction3.class,
                  "apply",
                  MethodType.methodType(
                      Value.class, ExecutionContext.class, Value.class, Value.class, Value.class));
          return (ctx, args) ->
              fn.apply(
                  ctx,
                  evaluateArgument(args.get(0), ctx),
                  evaluateArgument(args.get(1), ctx),
                  evaluateArgument(args.get(2), ctx));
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

  /**
   * Builds a {@code LambdaMetafactory} adapter from the annotated static method onto the given
   * single-abstract-method interface -- the same class-spinning mechanism {@code javac} uses for
   * method references, so post-JIT the call costs the same as an ordinary lambda invocation.
   */
  private static <T> T adapt(
      MethodHandles.Lookup lookup,
      Method method,
      Class<T> samInterface,
      String samMethodName,
      MethodType samSignature) {
    try {
      MethodHandle target = lookup.unreflect(method);
      CallSite site =
          LambdaMetafactory.metafactory(
              lookup,
              samMethodName,
              MethodType.methodType(samInterface),
              samSignature,
              target,
              target.type());
      return samInterface.cast(site.getTarget().invoke());
    } catch (Throwable t) {
      throw new IllegalStateException("Failed to adapt " + method, t);
    }
  }
}

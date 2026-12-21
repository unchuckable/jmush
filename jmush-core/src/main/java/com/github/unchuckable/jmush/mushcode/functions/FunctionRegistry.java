package com.github.unchuckable.jmush.mushcode.functions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Reflects over an explicit list of provider classes (for the builtins, {@code
 * BuiltinFunctions.providers()}) and builds a lookup of {@code name -> FunctionEntry} (the handler
 * plus its per-function flags), one entry per {@code @MushFunction}-annotated method. {@code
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
public final class FunctionRegistry {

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

  /**
   * A resolved function's handler bundled with its per-function flags: {@code catenateArgs}
   * (mirroring {@code functions.c}'s negative-{@code nargs} functions: the sole argument shouldn't
   * be comma-split at all) and {@code lazy} (functions.c's {@code FN_NO_EVAL}: the function
   * controls its own argument evaluation -- {@code switch}/{@code ifelse}/{@code iter} -- and,
   * oracle-verified, does *not* inherit EV_FMAND into its arguments the way an ordinary eager
   * function does: {@code [switch(1,1,badname(1),2)]} literal-falls-back to {@code "badname(1)"}
   * even directly inside {@code [...]}, it never hard-errors) -- and {@code rawArgs} (only with
   * {@code lazy}: the arguments arrive as {@code expressions.RawArgument}s carrying the unevaluated
   * text C hands an {@code FN_NO_EVAL} function, for bodies that substitute into the text, e.g.
   * {@code parse()}). Both {@code MushcodeParser.handleFunctionCall} and {@code
   * DynamicFunctionExpression} need these flags alongside the handler at the same lookup, so
   * bundling them here means one map lookup resolves both, rather than two separate lookups for the
   * same name.
   */
  public record FunctionEntry(
      MushFunctionHandler handler,
      boolean catenateArgs,
      boolean lazy,
      boolean rawArgs,
      UserFunction userFunction,
      int fixedArgs,
      Predicate<ExecutionContext> guard) {

    /** A built-in function's entry. */
    public FunctionEntry(
        MushFunctionHandler handler, boolean catenateArgs, boolean lazy, boolean rawArgs) {
      this(handler, catenateArgs, lazy, rawArgs, null, VARIABLE_ARGS, null);
    }

    /**
     * The handler for a call parsed with {@code flags}: a built-in's own; for an {@code @function},
     * one that evaluates its attribute with the call's flags, as C's {@code exec} passes its own
     * {@code eval} on to the body.
     */
    public MushFunctionHandler handlerFor(EvalFlags flags) {
      return userFunction == null ? handler : userFunction.handler(flags, guard);
    }

    /** An {@code @function}'s entry for callers {@code guard} accepts: every handler checks it. */
    FunctionEntry withGuard(Predicate<ExecutionContext> guard) {
      return new FunctionEntry(
          userFunction.handler(EvalFlags.DEFAULT, guard),
          catenateArgs,
          lazy,
          rawArgs,
          userFunction,
          fixedArgs,
          guard);
    }
  }

  /** {@link FunctionEntry#fixedArgs} of a function whose body checks the count (C's varargs). */
  private static final int VARIABLE_ARGS = -1;

  private static final Value PERMISSION_DENIED = Value.of(MushErrors.PERMISSION_DENIED);

  private final Map<String, FunctionEntry> functions;

  /** The unguarded entries of the functions that aren't for everyone, by name. */
  private final Map<String, FunctionEntry> open;

  /** The {@link MushFunction#perms} the annotations declare, by name. */
  private final Map<String, Integer> declared;

  /** The permissions {@link #setPermissions} gave, by name (built-ins and {@code @function}s). */
  private final Map<String, Integer> permissions = new HashMap<>();

  /**
   * The functions production patches add or replace, by patch: not resolvable until {@link
   * #forConfig} switches their patch on.
   */
  private final Map<ProductionPatch, Map<String, FunctionEntry>> patched;

  /**
   * The {@code @function}s defined so far, by lowercased name (C's {@code ufunc_htab}): consulted
   * only for names that aren't built-in, and never saved (C's aren't either: they come from
   * {@code @startup}s).
   */
  private final Map<String, FunctionEntry> userFunctions = new LinkedHashMap<>();

  /** The built-in functions' own names (lowercase), aliases left out: C's {@code flist}. */
  private final Set<String> names;

  private FunctionRegistry(
      Map<String, FunctionEntry> functions,
      Map<ProductionPatch, Map<String, FunctionEntry>> patched,
      Set<String> names,
      Map<String, FunctionEntry> open,
      Map<String, Integer> declared) {
    // mutable for function_alias at runtime (@admin); read on the game thread only
    this.functions = new HashMap<>(functions);
    this.patched = patched;
    this.names = Set.copyOf(names);
    this.open = new HashMap<>(open);
    this.declared = Map.copyOf(declared);
  }

  /**
   * The built-in functions' names, lowercase, without aliases ({@code flist}, which {@code @list
   * functions} shows): the vanilla ones and those of the production patches switched on.
   */
  public Set<String> builtinNames() {
    return names;
  }

  /**
   * Wraps an arbitrary, already-built {@code name -> MushFunctionHandler} map directly, bypassing
   * the {@code @MushFunction} reflection pipeline entirely -- for tests that want to inject a stub
   * handler without a real provider class. Names are case-insensitive, as {@link #lookup} reads
   * them. No name catenates or is lazy under this constructor, since there's no annotation to read
   * those flags from.
   */
  public static FunctionRegistry of(Map<String, MushFunctionHandler> handlers) {
    Map<String, FunctionEntry> functions = new HashMap<>();
    for (Map.Entry<String, MushFunctionHandler> entry : handlers.entrySet()) {
      functions.put(
          CLocale.toLower(entry.getKey()),
          new FunctionEntry(entry.getValue(), false, false, false));
    }
    return new FunctionRegistry(functions, Map.of(), functions.keySet(), Map.of(), Map.of());
  }

  /**
   * Builds a registry from every {@code @MushFunction} method on the given provider classes.
   *
   * @throws IllegalArgumentException if a provider class isn't a {@code final} class with only
   *     private constructors (the static-provider convention, machine-checked here), or a
   *     {@code @MushFunction} method has an unsupported shape
   * @throws IllegalStateException if two methods register the same (case-insensitive) name for the
   *     same patch (or both for none) -- {@code getDeclaredMethods()} order is unspecified, so
   *     silently letting one shadow the other would pick a winner nondeterministically
   */
  public static FunctionRegistry build(List<Class<?>> providerClasses) {
    Map<String, FunctionEntry> registry = new HashMap<>();
    Map<ProductionPatch, Map<String, FunctionEntry>> patched = new EnumMap<>(ProductionPatch.class);
    Map<String, Method> registeredBy = new HashMap<>();
    Map<String, FunctionEntry> open = new HashMap<>();
    Map<String, Integer> declared = new HashMap<>();
    for (Class<?> providerClass : providerClasses) {
      ProviderSupport.checkConvention(providerClass, "@MushFunction");
      MethodHandles.Lookup lookup = ProviderSupport.lookup(providerClass);
      for (Method method : providerClass.getDeclaredMethods()) {
        MushFunction annotation = method.getAnnotation(MushFunction.class);
        if (annotation == null) {
          continue;
        }
        String name = CLocale.toLower(annotation.name());
        if (annotation.patch().length > 1) {
          throw new IllegalArgumentException("@MushFunction names more than one patch: " + method);
        }
        ProductionPatch patch = annotation.patch().length == 0 ? null : annotation.patch()[0];
        Method previous =
            registeredBy.putIfAbsent(patch == null ? name : patch.directive() + ":" + name, method);
        if (previous != null) {
          throw new IllegalStateException(
              "Duplicate @MushFunction name '" + name + "': " + previous + " and " + method);
        }
        MushFunctionHandler handler = buildHandler(lookup, method, annotation);
        if (annotation.rawArgs() && !annotation.lazy()) {
          throw new IllegalArgumentException("rawArgs needs lazy = true: " + method);
        }
        FunctionEntry entry =
            new FunctionEntry(
                handler,
                annotation.catenateArgs(),
                annotation.lazy(),
                annotation.rawArgs(),
                null,
                fixedArgs(method, annotation),
                null);
        if (annotation.wizardOnly() && annotation.perms() != 0) {
          throw new IllegalArgumentException("@MushFunction has wizardOnly and perms: " + method);
        }
        if (annotation.perms() != 0) {
          open.put(name, entry);
          declared.put(name, annotation.perms());
          // fail closed until Game.assemble installs check_access for the bits
          entry = guarded(name, entry, ctx -> AttributeAccess.isGod(ctx.getExecutor()));
        }
        if (annotation.wizardOnly()) {
          open.put(name, entry);
          entry =
              guarded(
                  name, entry, ctx -> AttributeAccess.isWizard(ctx.database(), ctx.getExecutor()));
        }
        if (patch == null) {
          registry.put(name, entry);
        } else {
          patched.computeIfAbsent(patch, p -> new HashMap<>()).put(name, entry);
        }
      }
    }
    return new FunctionRegistry(registry, patched, registry.keySet(), open, declared);
  }

  /**
   * The functions as {@code config} has them: those of the production patches it switches on added
   * (replacing a vanilla function of the same name), then its {@code function_alias} entries, each
   * resolving to its target's entry. Like C's {@code hashadd}, an alias can't take an existing
   * function's name; and since jmush doesn't have every C function yet, an alias to one it lacks is
   * reported (to the config's diagnostics) rather than silently dropped.
   */
  public FunctionRegistry forConfig(MushConfig config) {
    Map<String, FunctionEntry> extended = new HashMap<>(functions);
    for (Map.Entry<ProductionPatch, Map<String, FunctionEntry>> patch : patched.entrySet()) {
      if (config.patchEnabled(patch.getKey())) {
        extended.putAll(patch.getValue());
      }
    }
    Map<String, FunctionEntry> base = Map.copyOf(extended);
    Set<String> builtins = new HashSet<>(names);
    for (Map.Entry<ProductionPatch, Map<String, FunctionEntry>> patch : patched.entrySet()) {
      if (config.patchEnabled(patch.getKey())) {
        builtins.addAll(patch.getValue().keySet());
      }
    }
    for (Map.Entry<String, String> alias : config.functionAliases().entrySet()) {
      FunctionEntry target = base.get(alias.getValue());
      String problem =
          base.containsKey(alias.getKey())
              ? "name already taken by a function"
              : target == null ? "target not implemented in jmush (yet)" : null;
      if (problem != null) {
        config.report(
            MushConfig.Diagnostic.builder()
                .kind(MushConfig.Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("function_alias")
                .detail(alias.getKey() + " -> " + alias.getValue() + ": " + problem)
                .source(config.sourceOf("function_alias " + alias.getKey()).orElse(null))
                .build());
      } else {
        extended.put(alias.getKey(), target);
      }
    }
    return new FunctionRegistry(extended, patched, builtins, open, declared);
  }

  /** How many names resolve to built-in functions ({@code func_htab}'s entries, aliases too). */
  public int size() {
    return functions.size();
  }

  /**
   * Returns {@code null} if {@code name} doesn't resolve to a known function: a built-in, else an
   * {@code @function}.
   */
  public FunctionEntry lookup(String name) {
    String key = CLocale.toLower(name);
    FunctionEntry entry = functions.get(key);
    if (entry == null && !userFunctions.isEmpty()) {
      entry = userFunctions.get(key);
    }
    return entry;
  }

  /** Whether {@code name} is a built-in function here (an alias or switched-on patch included). */
  public boolean isBuiltin(String name) {
    return functions.containsKey(CLocale.toLower(name));
  }

  /** The {@code @function} named {@code name}, or {@code null}. */
  public UserFunction userFunction(String name) {
    FunctionEntry entry = userFunctions.get(CLocale.toLower(name));
    return entry == null ? null : entry.userFunction();
  }

  /**
   * A built-in function (or {@code function_alias}) by name, never an {@code @function}: C's {@code
   * func_htab}. {@code null} if none.
   */
  public FunctionEntry builtin(String name) {
    return functions.get(CLocale.toLower(name));
  }

  /**
   * {@code function_alias} at runtime ({@code cf_alias} into {@code func_htab}): {@code alias}
   * (lowercased) becomes another name for {@code target} -- unless a built-in or alias has that
   * name already ({@code hashadd}). A parser using this registry must drop its cache ({@code
   * MushcodeParser.clearCache}), as for {@link #define}.
   *
   * @return whether it was added
   */
  public boolean addAlias(String alias, FunctionEntry target) {
    return functions.putIfAbsent(CLocale.toLower(alias), target) == null;
  }

  /**
   * Defines (or redefines) {@code function}. Texts parsed before may have read its name as plain
   * text, or its arguments in the other form, so a parser using this registry must drop what it has
   * cached ({@code MushcodeParser.clearCache}).
   */
  public void define(UserFunction function) {
    FunctionEntry old = userFunctions.get(CLocale.toLower(function.name()));
    Predicate<ExecutionContext> guard = old == null ? null : old.guard();
    userFunctions.put(
        CLocale.toLower(function.name()),
        new FunctionEntry(
            function.handler(EvalFlags.DEFAULT, guard),
            false,
            function.noEval(),
            function.noEval(),
            function,
            VARIABLE_ARGS,
            guard));
  }

  /**
   * The permission bits a function has ({@code FUN.perms}, {@code UFUN.perms}): those {@link
   * #setPermissions} gave it, else its {@link MushFunction#perms}, else {@code wizard} for a {@link
   * MushFunction#wizardOnly} one and 0 for the rest. {@code null} if {@code name} is neither a
   * built-in (aliases aren't: C searches {@code flist}) nor an {@code @function}.
   */
  public Integer permissions(String name, int wizard) {
    String key = CLocale.toLower(name);
    if (!names.contains(key) && !userFunctions.containsKey(key)) {
      return null;
    }
    Integer changed = permissions.get(key);
    if (changed != null) {
      return changed;
    }
    Integer perms = declared.get(key);
    return perms != null ? perms : open.containsKey(key) ? wizard : 0;
  }

  /**
   * The {@link MushFunction#perms} of the built-ins that declare any, by lowercased name: what
   * {@code Game.assemble} gives {@link #setPermissions} with C's {@code check_access}.
   */
  public Map<String, Integer> declaredPermissions() {
    return declared;
  }

  /**
   * {@code function_access}: gives the function the permission bits {@code perms}, which {@code
   * allowed} tests ({@code null}: anyone may call it). Only a restricted function's calls pay for
   * the check. A parser using this registry must drop its cache ({@code
   * MushcodeParser.clearCache}), since parsed texts hold the handlers.
   */
  public void setPermissions(String name, int perms, Predicate<ExecutionContext> allowed) {
    String key = CLocale.toLower(name);
    permissions.put(key, perms);
    if (!names.contains(key)) {
      userFunctions.computeIfPresent(key, (k, old) -> old.withGuard(allowed));
      return;
    }
    FunctionEntry current = functions.get(key);
    FunctionEntry original = open.computeIfAbsent(key, k -> current);
    FunctionEntry changed = allowed == null ? original : guarded(key, original, allowed);
    // aliases are the same FUN in C
    functions.replaceAll((k, entry) -> entry == current ? changed : entry);
  }

  /**
   * {@code entry} for callers {@code allowed} accepts only; the others get {@code #-1 PERMISSION
   * DENIED} where {@code eval.c} gives it: after the arguments are evaluated (unless the function
   * does that itself), a fixed argument count is checked and the call is counted -- but before the
   * body, which is where a varying count is checked.
   */
  private static FunctionEntry guarded(
      String name, FunctionEntry entry, Predicate<ExecutionContext> allowed) {
    int fixed = entry.fixedArgs();
    MushFunctionHandler handler =
        (ctx, args) -> {
          if (allowed.test(ctx)) {
            return entry.handler().execute(ctx, args);
          }
          int count = args == null ? 0 : args.size();
          if (count > 0 && !entry.lazy()) {
            List<Value> values = evaluateAll(args, ctx);
            count = fixed == 0 ? collapseLoneEmpty(values).size() : values.size();
          }
          if (fixed != VARIABLE_ARGS && count != fixed) {
            return Value.of(arityError(name, fixed, fixed));
          }
          CommandState state = ctx.command();
          Value limitError = state.enterFunction();
          state.exitFunction();
          return limitError != null ? limitError : PERMISSION_DENIED;
        };
    return new FunctionEntry(
        handler, entry.catenateArgs(), entry.lazy(), entry.rawArgs(), null, fixed, null);
  }

  /** The argument count C's table fixes ({@code FUN.nargs} without {@code FN_VARARGS}). */
  private static int fixedArgs(Method method, MushFunction annotation) {
    Class<?>[] types = method.getParameterTypes();
    if (types.length == 2 && types[1] == List.class) {
      return annotation.minArgs() == annotation.maxArgs() ? annotation.minArgs() : VARIABLE_ARGS;
    }
    return types.length - 1;
  }

  /**
   * The {@code @function}s in the order they were first defined (C's {@code ufun_head} list; a
   * redefinition keeps its place).
   */
  public List<UserFunction> userFunctions() {
    return userFunctions.values().stream().map(FunctionEntry::userFunction).toList();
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
              return error;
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
              return error;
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
        return Value.of(e.getMessage());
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
  private static List<Value> collapseLoneEmpty(List<Value> values) {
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
              return error;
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
    return arityCheck.check(args.size());
  }
}

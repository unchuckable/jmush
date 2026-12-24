---
type: Reference
title: "Function registry"
description: "Declaring built-in functions with @MushFunction, argument evaluation and arity, adapters, @function user functions."
tags: [functions]
---

# Function registry

- `functions/` package holds the built-in-function *registration machinery* (not the tree-node types
  above, and not the function bodies themselves):
  - `MushFunctionHandler` — the uniform functional interface
    `(ExecutionContext, List<Expression>) -> Value` that the
    parser/`FunctionExpression`/`DynamicFunctionExpression` dispatch to. Parameters are unevaluated,
    so a handler can choose to evaluate all of them eagerly (the common case), only some of them, or
    none — mirroring `functions.c`'s `FN_NO_EVAL` functions (e.g. `switch()`, which only evaluates
    its matching branch; see `functions/builtin/ControlFunctions`).
  - `@MushFunction` — annotation marking a static provider method as a built-in function (`name`,
    `minArgs`, `maxArgs` — consulted only for the variadic `List<Value>` and `lazy` shapes; for
    fixed-arity `Value...` methods the arity is derived from the parameter count, not restated). By
    default an annotated method takes already-evaluated `Value`s, not `Expression`s —
    `FunctionRegistry` evaluates every argument eagerly before delegating to it, so most function
    bodies never need to think about laziness at all. Set `lazy = true` for a method that needs raw,
    unevaluated access instead (fixed signature `(ExecutionContext, List<Expression>)`, mirroring
    `functions.c`'s `FN_NO_EVAL` — e.g. `switch()`, which must only evaluate its matching branch;
    see `functions/builtin/ControlFunctions`); `FunctionRegistry` registers it as-is, with no
    evaluation wrapper. Its arguments are parsed as C's `FN_NO_EVAL` functions evaluate them: from
    `MushcodeParser.noEvalText` (backslash escapes gone, so `switch(a,a,\[ucstr(x)\])` is `X`) with
    `EV_STRIP` on, whatever the caller's flags (`noeval-escapes.json`). Arity follows `eval.c`'s
    order: arguments are evaluated *first* (side effects land even on a wrong count —
    `[sub(setq(0,hi))]%q0` → error + `hi`), then for C `nargs == 0` functions (the `List<Value>`
    shape, `lazy` with `minArgs != maxArgs`, and zero-parameter methods) a lone empty argument
    collapses to none (`max()`/`max(%q9)` → too few), then the count is checked.
    `arityMessage = TOO_FEW_ARGUMENTS` selects the hand-rolled `#-1 TOO FEW ARGUMENTS` message some
    `FN_VARARGS` bodies use (`add`/`mul`/`and`/`max`/…; requires unbounded `maxArgs`, checked at
    build) instead of the default `#-1 FUNCTION (X) EXPECTS ...`. A body that must act before its
    range check (C's `fun_trim` returns `""` on zero args first) declares no arity and calls
    `BuiltinSupport.checkArgRange` (a `fn_range_check` port) itself.
    `returns` declares what a successful result means (`ResultKind`: `NUMBER`, `POSITION`,
    `BOOLEAN`, `DBREF`, `LIST` -- a `ListValue` -- or the default, `TEXT`), so Lua's `mush.fn` can
    give it as that type; mushcode never sees it. Declare it only for a function that always answers that way: any other
    text it returns is taken as a failure. A `1`/`0` that is a count is a `NUMBER`.
  - `MushFunction0`…`MushFunction3` — natural-parameter shapes (`(ExecutionContext[, Value...])`)
    for fixed-arity annotated methods, for readability over the raw `List<Value>` form (beyond 3
    parameters, use `List<Value>` with `minArgs == maxArgs`, as `dist2d`/`dist3d` do).
  - `FunctionRegistry` — reflects over an explicit list of provider classes passed to
    `FunctionRegistry.build(List)` (the builtins come from
    `functions/builtin/BuiltinFunctions.providers()`, so the machinery package doesn't depend on the
    bodies package), and for each `@MushFunction` method has `FunctionAdapter` build a
    `MethodHandle`/`LambdaMetafactory`-based adapter (not per-call `Method.invoke`). Non-lazy
    methods are adapted into an internal `Value`-based `EagerFunctionHandler`, then wrapped in a
    `MushFunctionHandler` that evaluates all `Expression` arguments before delegating; `lazy`
    methods are adapted straight to `MushFunctionHandler`, no wrapper. Generic arg-count validation
    and `MushValueException` → `#-1 ...` conversion are applied uniformly to both afterward. `build`
    also machine-checks conventions at startup: a duplicate (case-insensitive) function name throws
    `IllegalStateException`, and every provider class must be `final` with only private
    constructors. It returns a `FunctionRegistry` instance (not a raw `Map`) with a `lookup(String)`
    method returning a `FunctionEntry` record (`handler`, `catenateArgs`, `lazy`) — bundling those
    flags with the handler at the same lookup avoids a second map lookup for the same name, and
    `FunctionEntry` is the intended growth point for further per-function flags as more of
    `functions.c`'s behavior gets ported. `@function`s (`UserFunction`, C's `ufunc_htab`) live in
    the registry the parser uses (`MushcodeParser.functions()`), consulted only for names no
    built-in has; their `FunctionEntry` carries the `UserFunction`, and call sites take
    `entry.handlerFor(flags)`, since C evaluates the body with the call's own eval flags (so in
    `[...]` an unknown name in the body is an error). Defining one clears the parse cache
    (`clearCache`): texts parsed before may have read the name as plain text. The table isn't saved,
    as in C. `MushcodeParser` holds a `FunctionRegistry` reference rather than the map directly, and
    both kinds of call resolve names through one `FunctionCallResolver` (`functionName`'s
    trailing-space rule under `EV_FMAND`, the lookup, the `#-1 FUNCTION (name) NOT FOUND` error; the
    literal fallback stays with each caller): the parser at parse time, `DynamicFunctionExpression`
    (below) at evaluation time -- which holds the resolver, not the parser, and parses the argument
    forms it needs through it. `FunctionRegistry.of(Map)` wraps an arbitrary pre-built map instead,
    bypassing reflection entirely — for tests that want a stub handler.

See also: [Built-in functions](builtin-functions.md), [Values and errors](values-and-errors.md), [Configuration](../server/configuration.md).

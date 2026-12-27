---
type: Reference
title: "Mushcode parser and evaluation"
description: "How mushcode text becomes an Expression tree and is evaluated: contexts, eval flags, TRACE, nodes, where spans end, dynamic function names."
tags: [parser, eval.c]
---

# Mushcode parser and evaluation

`MushcodeParser.parse(String)` (`jmush-core/src/main/java/.../mushcode/MushcodeParser.java`) turns
raw mushcode text into a tree of `Expression` objects, which are then evaluated against an
`ExecutionContext` to produce a `Value`. This split (parse once, evaluate many times against
different contexts) is the core design of the interpreter:

## Evaluation state

- `Expression` — interface with `evaluateExpression(ExecutionContext)` and `isConstant()`. All
  parsed nodes implement this.
- `ExecutionContext` — one evaluation's view, mirroring `eval.c`'s `exec(player, cause, cargs)`: the *executor*
  (`%!`, whose code runs; `%v<letter>` reads its attributes), the *enactor* (`%#`/`%n`, who caused
  the command; unchanged through nesting — 3.0 has no separate caller `%@`), and the arguments
  `%0`-`%9` (empty at top level). Also carries the `Database` and the `MushcodeParser` (needed by
  functions that evaluate attribute text; without one `parser()` throws). Immutable;
  `ExecutionContext.builder()` (parser, database, limits optional; a player or executor/enactor
  required) starts a command, `forCommand(player)` is the shorthand for a fresh empty database,
  `withFrame(executor, args)` makes a nested evaluation (for `u()` and friends) that shares the same
  `CommandState`.
- `CommandState` — what's global to one command in C's `mudstate`, shared by every nested
  evaluation: the `%q0`-`%q9` registers (accessed only via `getRegister`/`setRegister`, bounds via
  `isValidRegister`/`REGISTER_COUNT`; unset reads as `""`; `saveRegisters`/`restoreRegisters` (an
  opaque `RegisterSnapshot`) for `ulocal`/`localize`/lock keys; writes are cut at LBUF) and the
  `iter()` loop-frame stack (innermost on top; empty means "not in a loop") backing `##`/`#@`/`#!`,
  the notifications C would `notify()` during the command (`notify(target, message)`; with a
  `CommandState.Sink` set -- a running server -- they go straight to connections instead, e.g.
  failed matches; the oracle harness shows the viewer's before the result, as `think` does; held per
  target up to `output_limit` bytes, oldest dropped, like `queue_write`), and the per-command
  function limits (`Limits`, default 2500 invocations / 50 nesting levels): `FunctionRegistry`'s
  wrapper calls `enterFunction`/`exitFunction` around every dispatch after the argument-count check,
  returning `#-1 FUNCTION INVOCATION/RECURSION LIMIT EXCEEDED` instead of running the body.
  Exceeding a limit never aborts evaluation (every later call just fails), and looping functions
  check `invocationLimitReached()` per iteration, as C's do.
- `EvalFlags` — a record of parse-time flags (value equality keys the parse cache;
  `EvalFlags.FIGNORE` is the no-function-check set `s()`/`v()`/lock keys use) modeling the subset of
  `eval.c`'s `EV_*` constants that are structural rather than per-evaluation: `functionCheck`
  (`EV_FCHECK`, whether `(...)` is parsed as a function call), `strip` (`EV_STRIP`, whether a
  `{...}` group's braces are removed), `compressSpaces` (absence of `EV_NO_COMPRESS`), `bracketEval`
  (absence of `EV_NOFCHECK`: without it `[...]` is plain text, as in `subeval()`), `fmand`
  (`EV_FMAND`, whether a function-name candidate that fails to resolve is a hard
  `#-1 FUNCTION (name) NOT FOUND` error instead of the ordinary literal-text fallback — only `[...]`
  forced-eval sets it). Threaded through `parse(String, EvalFlags)`; `parse(String)` defaults to
  top-level command flags. `{...}` keeps its braces and still evaluates substitutions inside by
  default — only function-call parsing is suppressed inside a brace group (matches real TinyMUSH;
  verified against the oracle).

## TRACE

- **TRACE**: code that evaluates text goes through `MushcodeParser.evaluate(frame, text, flags)` (or
  `evaluateUncached`), which for a TRACE executor parses with `EvalFlags.trace` -- a separate cached
  tree where every scan (`ParseRun`, C's `exec()` call) is an `expressions.TraceExpression`
  reporting `Name(#n)} 'source' -> 'result'` to the owner through `CommandState`'s trace cache
  (`trace_topdown`, `trace_output_limit`, created on first use so commands pay nothing). Untraced
  trees have no trace nodes; never evaluate text by `parseCached(...).evaluateExpression` directly.
  The quoted text is the raw source, not C's `parse_to` copy (a listed divergence).
  `commands-trace.json`, `TraceTest`.

## Expression nodes

- `expressions/` package holds `Expression` tree-node implementations only:
  - `ConcatExpression` — sequence of sub-expressions joined at evaluation time; tracks whether all
    children are constant, and the parser folds an all-constant one (literal text and `[...]` groups
    of it) to its `Value` at parse time. Its result is one LBUF: it stops at
    `mushcode.Lbuf.MAX_LENGTH` (7999), cutting each child as C's writer for it would (see its
    javadoc); `FunctionRegistry` caps every function's result the same way.
  - `FunctionExpression` — a parsed `functionname(args...)` call whose name was resolved *statically*,
    at parse time; holds a `functions.MushFunctionHandler` and its unevaluated argument
    `Expression`s (the handler itself decides whether/when to evaluate each — see
    `MushFunctionHandler` below).
  - `DynamicFunctionExpression` — a function call whose name depends on a substitution (e.g.
    `%q0(1,2)` where the `%q0` register holds `"add"`), resolved at evaluation time; see the
    "Dynamic function names" note below.
  - `ContextExpressions` — enum of built-in expressions that read from `ExecutionContext` (`%#`
    enactor dbref, `%n` enactor name, `%!` executor dbref).
  - `ArgumentExpression` — `%0`-`%9`, the current evaluation's arguments.
  - `RegisterExpression` — `%q0`-`%q9` register lookup.
  - `LoopExpressions` (enum singletons `TOKEN`/`INDEX`/`DEPTH`) — `##`/`#@`/`#!`, `iter()`'s
    current-element/1-based-index/enclosing-nesting-depth tokens; read `ExecutionContext`'s
    loop-frame stack, falling back to literal text (`"##"` etc.) outside any loop, matching eval.c
    exactly. Not `%`-prefixed, so `MushcodeParser` has a dedicated `'#'` tokenizer case for them
    (parallel to `'%'`), distinct from `%#` (`ContextExpressions.ENACTOR_REF`).
  - `UppercaseFirstExpression` — wraps another expression to apply the uppercase-substitution-letter
    convention (`%N` vs `%n`, etc.).
  - `AnsiExpression` — `%x<letter>`/`%X<letter>` and `RESET`, the `ESC[0m` an `exec()` appends when
    its text left a color open (decided at parse time per scan, after the trailing-space deletion;
    also appended to an `EV_FMAND` error that ends the scan). Reads `ansi_colors` at evaluation time
    (off: nothing at all, not even an unknown letter), so it's never constant.
  - `AttributeExpression` — `%v<A-Z>` variable-attribute substitution, reading the executor's
    `VA`-`VZ` attribute with inheritance and no permission check (eval.c's `atr_pget`),
    case-insensitive on the letter, empty when unset.

## Parse cache and scanner

`MushcodeParser.parseCached(text, flags)` parses through an LRU cache (bounded by entry count and
total text length; long texts aren't cached) keyed by text and `EvalFlags` — keyed by the text
itself, an attribute write can never be served a stale parse.

A command's line and arguments go through `evaluateCommand`: from the cache if the text is there,
else parsed afresh the first time and cached from the second on (`seenBefore`, a table of hashes), so
action lists are kept while typed lines and `@dolist`'s commands don't push them out.

`parseBound(text, flags, token)` parses a text whose every `##` C replaces before evaluating it (a
search's `eval`) once for all replacements, with `token` in place of `##`. It returns `null` where the
text itself matters: `##` after a `%`, any `\` or `{`, in a `rawArgs` function's argument, with a
function name only known at evaluation, or near the LBUF limit. `ParseBoundTest` compares it with
replacing the text, on random texts too.

The parser (`MushcodeParser.parse`) is a single-pass character scanner handling: `\` escapes,
`{...}` literal grouping (flag-dependent, see `EvalFlags` above), `[...]` forced evaluation
(function-checking always forced on inside, regardless of ambient flags), `(...)` function calls
(with recursive comma-split parameter parsing via `getParameters`, capped like `eval.c`'s `NFARGS`
at `MAX_FUNCTION_ARGS` = 30: the 30th argument takes the rest of the span, commas included — so a
`switch()` with more than 14 case pairs folds the overflow into its default, oracle-verified), `%`
substitutions (`%%`, `%r`, `%n`/`%N`, `%b`, `%t`, `%#`, `%q0`-`%q9`, `%_x`/`%_<name>` (the
executor's x-variables, `expressions.VariableExpression`), `%c` (the current command line,
`CommandState.currentCommand`; with `ansi_subst_fix` a color instead), `%l` (the enactor's
location), `%|` (a pipe's output, see [Pipes](../commands/queue-and-control.md)), `%x`/`%X` (ANSI color, `AnsiExpression`; with no
letter after it nothing), the enactor's pronouns `%s`/`%o`/`%p`/`%a` (`ContextExpressions`, by
`Sex`'s first letter as `get_gender`), uppercase-first-letter convention for all of them), and space
compression (leading/trailing spaces fully removed, interior runs collapse to one — matches
`eval.c`'s `at_space` semantics exactly, including the trailing-space-deletion step).

## Where a span ends

Where a `(...)` call, `[...]`, `{...}` or an argument ends is `StringUtils.parseTo`, a port of
`eval.c`'s `parse_to` scan -- not plain bracket matching: `\`/`%` skip a character, `(`/`[` push
their closer on a 32-entry stack (more are forgotten), a closer unwinds only to a matching entry and
otherwise *is* the delimiter if it equals it (`cat([a)b]` calls `cat` with `[a`), `{` skips to its
matching `}`, and `,`/`}` count only with the stack empty (`parser-closers.json`). It allocates
nothing (the stack is a bitmask).

Parser nesting stops at `MAX_NESTING_DEPTH` (deeper is plain text), lock keys at `Boolexp.MAX_DEPTH`
parentheses, and `Regexp.exec` at a step budget -- listed divergences. An unterminated call to a
real function is a listed divergence: C mutates its buffer there.

## Dynamic function names

**Dynamic function names.** Real TinyMUSH resolves a function call's name from whatever text has
landed in its *output* buffer by the time it hits `(` (`eval.c`'s `oldp`/`hashfind` mechanism) — so
a substitution can supply the name, e.g. `[setq(0,add)]%q0(1,2)` evaluates to `3`. `MushcodeParser`
tracks a `nameBoundary` marker (mirroring `oldp`) into its pending-expressions list: everything
accumulated since the last successfully-dispatched call is a name candidate.

If that candidate is all-constant (the overwhelming common case — plain literal text), it's folded
to a string at parse time and resolved exactly as before (the fast path, unchanged). If it depends
on a substitution, parsing instead builds a `DynamicFunctionExpression` holding the name
sub-expression and the *raw, unparsed* argument text — because whether that text is "arguments"
(comma-split) or literal fallback text isn't decidable until the name resolves, which only happens
at evaluation time.

Known, deliberate divergence from the oracle: when a dynamic name fails to resolve, real TinyMUSH
continues scanning with a *contaminated* accumulator (the failed name's text carries forward), so a
nested, otherwise-valid call inside the failed call's "arguments" won't fire (e.g.
`unknownfunc(add(1,2),3)` stays fully literal); `DynamicFunctionExpression` instead evaluates such
nested calls independently. See its class javadoc.

See also: [Function registry](function-registry.md), [ANSI in softcode](ansi.md), [Queue and control commands](../commands/queue-and-control.md).

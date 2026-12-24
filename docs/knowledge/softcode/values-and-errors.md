---
type: Reference
title: "Values and errors"
description: "Value (immutable strings, number reading and formatting, truthiness) and the exceptions and constants behind #-1 results."
tags: [value, numbers]
---

# Values and errors

## Errors

- `MandatoryMatchException` — signals an `EV_FMAND` failure; thrown by
  `functions.FunctionCallResolver.resolve` for both `MushcodeParser.handleFunctionCall` (static
  names, parse time) and `DynamicFunctionExpression` (dynamic names, eval time), caught at every
  argument boundary the failure can propagate through and converted to the
  `#-1 FUNCTION (name) NOT FOUND` `Value` in place — scoped to the smallest enclosing argument, not
  the whole `[...]` block (oracle-verified). `expressions.MandatoryMatchExpression` is the
  evaluation-time half of that catch, wrapping a parsed `[...]` block.

- `MushValueException` — thrown by function bodies and their helpers (separator checks,
  `checkArgRange`, ...) for a `#-1 ...` failure; caught by `FunctionRegistry`'s wrapper and
  converted to a `#-1 ...` `Value` rather than propagating as a Java exception.
- `MushErrors` — named constants for `#-1 ...` messages shared across functions (each says whether
  it is oracle-verified).

## Value

- `Value` — immutable wrapper around mushcode's canonical string values, and also implements
  `Expression` directly (`evaluateExpression` returns itself; `isConstant()` is `true`) since a
  `Value` already *is* a constant expression — there's no separate literal-wrapper node type.
  Constructed only via `of`/`ofInt`/`ofDouble`/`ofDbRef`; consumed via `asString`, plus the C-style
  lenient readers `atoi()` and `aton()` (there are no strict numeric/dbref accessors: C reads every
  number leniently). `aton()` is a *non-throwing* `atof`-style parser matching `functions.c`'s
  `aton()` macro, over `CNumbers.atof` (call that directly on list elements rather than wrapping
  each in a `Value`) (many arithmetic functions coerce garbage input to `0` rather than erroring;
  also recognizes the `NaN`/`Infinity`/hex-float leading forms C99 `strtod` does, oracle-verified;
  `aton`/`atoi` are hand-written scanners, not regexes, since they're the hottest allocation path).
  `Value.of("")` and `ofInt` for -128..1024 return shared instances (as does `ofDbRef`, one per
  dbref number; `iter`, `list`, `map` and `filter` take their lists' dbrefs from there too, through
  `BuiltinSupport.splitValues` and `Value.ofElement`), so never compare `Value`s with `==`
  (`equals`/`hashCode` are by text; every node class is `final`, `Value` but for its one
  subclass `ListValue`, and each node's `toString()` is a source-like debugging form).
  `ofDouble`'s string formatting exactly replicates `fval()` (`%.6f`, strip trailing fractional
  zeros, normalize `-0`), with the `%.Nf` step done by `Value.formatFixed` — the double's exact
  binary value rounded half-even, like glibc, *not* `String.format` (which rounds the shortest
  decimal half-up: `round(2.5,0)`/`fdiv(1,2000000)` would come out `3`/`0.000001` instead of C's
  `2`/`0`). `isTruthy(ctx)` is a separate *third* boolean notion, matching `functions.c`'s `xlate()`
  (used by `ifelse()`; the context is for `booleans_oldstyle`): a non-numeric non-empty string is
  truthy here (unlike `atoi()` truncation, which `not()`/`and()`/`or()` use and treats it as falsy)
  — don't conflate the three.

- `ListValue` — what a listing function (`@MushFunction(returns = ResultKind.LIST)`: `lcon`, `lattr`, `lwho`, ...)
  returns when it succeeds: a `Value` whose text is cut at the LBUF by C's rule for that function
  (`ofDbRefs`/`ofNumbers` anywhere, `ofNames` by `safe_str`, `of` for a text joined otherwise), plus
  all its elements, uncut (`items()`), for scripts (`mush.fn`). Mushcode only ever sees the text;
  using `items()` there would need the text uncut and split on the same separator.

See also: [Built-in functions](builtin-functions.md).

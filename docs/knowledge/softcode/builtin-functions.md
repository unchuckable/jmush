---
type: Reference
title: "Built-in functions"
description: "The provider classes with the function bodies, their shared helpers, number reading, output limits, regexps, randomness, time, side-effect functions."
tags: [functions, functions.c]
---

# Built-in functions

`functions/builtin/` holds the provider classes with the actual function bodies, one class per
category mirroring `functions.c`.

Add a new provider class to `BuiltinFunctions.providers()`.

## Math

`MathFunctions`: arithmetic, rounding, transcendental, bitwise, comparison and boolean functions —
`floor`/`ceil`/`round` deliberately skip `fval()`'s zero-stripping (`round(1,2)` is `1.00`) via
`formatRounded`, and `atoi`-based ones compute in Java `int` so overflow wraps like C.

## Strings

`StringFunctions`: character-level functions —
`cat`/`strlen`/case/`left`/`right`/`mid`/`trim`/padding/`columns`/`before`/`after`/`repeat`/`space`
(`mid` is the first `MushFunction3` consumer); plus comparison/search (`comp`, `streq` —
`string_compare` with `space_compress`, `pos`, `lpos`, `alphamax`/`alphamin`), editing (`delete`,
`edit`, `strcat`, `strtrunc`, `chomp`, `translate`), escaping (`escape`, `secure`, `reverse`,
`html_escape`/`html_unescape`, `url_escape`/`url_unescape`, all `catenateArgs`), `encrypt`/`decrypt`
(`crypt_code`) and `beep` (`wizardOnly`, C's `CA_WIZARD`) and `isnum`/`isword`.

## Lists

`ListFunctions`: element-oriented functions —
`words`/`first`/`rest`/`last`/`match`/`extract`/`index`/`revwords`/`member`/`grab`/`wordpos`/`elements`/`remove`/`splice`/`squish`/`lnum`,
`matchall`, `ladd`/`lmax`/`lmin`/`land`/`lor`/`landbool`/`lorbool`, and `ldelete`/`replace`/`insert`
sharing a `do_itemfuns` port; `strmatch` also lives in `StringFunctions`.

## Attributes

`AttributeFunctions`: `get`/`xget`/`lattr`, plus the attribute-evaluating family
`u`/`ulocal`/`v`/`eval`/`get_eval`/`map`/`filter`/`filterbool`/`fold`/`foreach`/`default`/`edefault`/`udefault`
(each with C's exact executor/enactor/`%0`-`%9` frame and eval flags — e.g. `get_eval` and
two-argument `eval` use `EV_FIGNORE`, i.e. no function check: `add(1,2)` stays literal, only `[...]`
evaluates); all read as the executor through `AttributeAccess` (note C's `parse_attrib` drops
invisible attributes *before* any permission message, so `get` gives `""` for them and only
`#-1 TOO FAR AWAY TO SEE` is reachable; `lattr` lists own attributes in per-object order, built-ins
in mixed case — both oracle-verified).

A wildcard's matching names (`lattr`, `grep`, `@wipe`, ...) are remembered per object and pattern
(`mushcode.MatchingNames`, in `MushObject.nameCache`) until the object gains or loses an attribute or
`AttributeTable.version` changes; access is checked every time. An object whose access may depend on
a ControlLock is walked through as C does, access before name.

## Information

`InfoFunctions`: `version` (the oracle build's string for now, to come from config), `mudname`,
`doing` (`Connections.doing`), `config` (`MushConfig.display` = `cf_display`: honored value, else
the file's, else C's default; read permission from the catalog's `readAccess` column).

## Sorting and sets

`SetFunctions`: `sort`/`setunion`/`setinter`/`setdiff` — `autodetect_list` type detection; sorting
uses the stable `List.sort`, matching the oracle glibc's stable `qsort` for equal keys
(`1`/`01`/`+1` in numeric mode — not guaranteed across glibc versions, noted in the class javadoc),
with NaN sorted last as a deliberate divergence (C's comparator calls NaN equal to everything).

## Registers and control

`RegisterFunctions`: `setq`/`setr`/`r`; `ControlFunctions`:
`switch`/`switchall`/`case`/`ifelse`/`iter`/`list`/`parse`/`loop`/`lit`/`localize`/`objeval`
(`lazy = true`), plus `s`/`subeval`/`null` -- `switch`/`switchall` push their subject for `#$`
(`CommandState`'s switch stack; `#!` falls back to the switch depth outside loops), `list`/`loop`
notify the enactor per element, and `parse`/`loop`/`lit`/`objeval` are `rawArgs`: their arguments
are `expressions.RawArgument`s carrying the text C hands an `FN_NO_EVAL` function
(`MushcodeParser.noEvalText`, a port of `parse_to`'s pass), because `parse`/`loop` substitute
`##`/`#@` into the body *text* and evaluate that (uncached: the text differs per element); the
attribute-driven `while`/`step`/`mix`/`munge`/`sortby` live in `AttributeFunctions` (`sortby` sorts
stably -- a listed divergence -- with a merge sort that tolerates inconsistent comparisons).

## Locations and objects

`LocationFunctions`:
`loc`/`where`/`rloc`/`room`/`con`/`lcon`/`xcon`/`next`/`exit`/`lexits`/`home`/`nearby`/`locate`
(`locate` drives `ObjectMatching`'s steps from the looker's perspective; its looker goes through
`mushcode.Matching.matchControlled` unless See_All) (C's `locatable`/examinable/"you're in it"/"it
caused this" rules; `exit`/`lexits`/`next` filter exits through `exit_visible`, `lexits` over every
parent level; `room`/`rloc` follow at most `notify_recursion_limit` locations; a room's `home()` is
`#-1` even with a dropto, as C checks `Has_home` first); `ObjectFunctions`: location-free object
inspection —
`name`/`fullname`/`num`/`type`/`hastype`/`isdbref`/`owner`/`parent`/`lparent`/`children`/`flags`/`hasflag`/`andflags`/`orflags`/`haspower`/`hasattr`/`hasattrp`/`controls`/`visible`,
plus `pfind` (`ObjectMatching.lookupPlayer` = `lookup_player`), `pmatch`, `objmem`/`playmem` (C's
`mem_usage` arithmetic), `programmer` (`Connections.program`) and `lastcreate` (`NewObjs`); most use
the *noisy* `match_thing` (`mushcode.Matching.matchThing`), which notifies the executor "I don't see
that here." on failure.

## Shared helpers

Shared helpers live in package-private `BuiltinSupport`: `joinList` (`arr2list`) and `appendElement`
(a separator if anything is written, then the item -- not in `filter`, where C2 then allocates 12%
more), `sepArg`/`parseFillChar` (separator validation), `list2arr` (C's: trim, split, at least one
element; use it rather than spelling the steps out) and `splitList` (the same, but an empty list has
no elements -- the space-collapses vs. literal-split rule), `nextToken` (`next_token`), C's token
primitives `trimSpaceSep` (strips only spaces — never Java `trim()`, which also eats tabs/CR/LF;
oracle-verified `words(%t a)` is 2), `splitToken`/`splitTokens` (`split_token`; an empty string is *one*
empty token, as C's `do`/`while` loops see it — `member(,)` is 1),
`tokenEnd`/`tokenAfter` (the same tokens walked in place, for functions that only look at them:
`member`, `ladd`, `lmax`, `land` and the like), `parseOutputSeparator`/`osepArg`
(output separators: `@@` = none, `%r` = CRLF, empty = space; also used by `iter()`), `checkArgRange`
(`fn_range_check`, its message built by `FunctionRegistry.arityError` like the registry's own; C
predicates are `clib.CNumbers`/`clib.CLocale`, used directly), `appendSafeChar` (`safe_chr`), and
`pad` (padding output, silently truncated to `Lbuf.MAX_LENGTH` like the C server, never an error —
only `repeat()` errors `STRING TOO LONG`).

## Output limits

The LBUF size (`Lbuf.SIZE`/`Lbuf.MAX_LENGTH`; the `list2arr` bounds derive from it) and C's two cut
rules live in `mushcode.Lbuf`: `appendSafeStr`, a port of C `safe_str`'s overflow quirk (a string
that doesn't fit is truncated only if >7 chars of room remain, otherwise dropped), and
`appendTruncating`. `Value.atoi()` replicates C `(int) strtol` exactly, including 32-bit wraparound
of huge literals (`space(4294967298)` is 2 spaces) — oracle-verified.

Output that can outgrow its input stops at LBUF the way C's writer for each piece cuts:
`appendSafeStr` (`safe_str`'s more-than-7-characters rule), `appendTruncating`/`appendDbRef`
(`safe_chr`/`safe_ltos`/`safe_dbref`, cut anywhere), `appendSafeSep` (`print_sep`);
`output-limits.json` and `OutputLimitsTest`.

## Reading numbers

All C number reading goes through `clib.CNumbers`
(`strtol`/`atoi`/`is_integer`/`is_number`/`parse_dbref` over character ranges, allocation-free):
`Value.atoi`, `isTruthy` (an exact `xlate` port: a leading `#` is checked before trimming, values
wrap), `#n` matching, `isdbref`, lock keys, `convsecs` -- never `Integer.parseInt`/`Long.parseLong`,
which reject or clamp where C wraps.

## Glob matching

Glob matching for `switch()`/`match()`/`strmatch()` is `clib.WildcardMatcher`, an iterative
(non-exponential) equivalent of `wild.c`'s `quick_wild`: `*`, `?`, `\` escapes, a trailing `\` is
ignored, and case-folding is ASCII-only. `wildcard-matching.json` holds 320 oracle-recorded random
cases for it; `capture` (`wild()`) also returns what each wildcard matched.

## Vectors

`VectorFunctions`: `vadd`/`vsub`/`vmul`/`vdot`/`vmag`/`vunit`/`vdim` (`handle_vectors`: `aton` in,
`fval` out, `vmul` scalar form).

## Regular expressions

**Regular expressions** are `mushcode.Regexp`, a port of 3.0's `regexp.c` (Henry Spencer's V8
engine, *not* `java.util.regex`: backslash only quotes, braces are literal, nine groups, C's error
texts and bytecode, `regstart`/`regmust`/anchoring shortcuts); its matcher keeps C's backtracking
order on an explicit stack instead of recursion, so an LBUF-long subject can't overflow the Java
stack. `RegexpFunctions`: `regmatch` (`$n` into `%q` registers by position) and `regparse` (into
x-variables); `regexp-random.json` holds 300 seeded random patterns.

## Randomness and time

**Randomness and time** are services on the `Database`: `random()` (a Java `RandomGenerator`,
replaceable with `setRandom`) and `clock()` (a `java.time.Clock` whose zone is the server's local
time; `CommandState.now(clock)` reads it once per command, as C's `mudstate.now`), plus
`startTime`/`restartTime`/`restarts` (`setStartTimes`). `RandomFunctions`:
`rand`/`die`/`lrand`/`shuffle`/`scramble` -- Java's generator, C's observable contract (ranges,
argument handling, `lrand`'s unsigned wrap for negative results, digit-wise LBUF cuts); the corpus
checks only outcome-independent properties.

`TimeFunctions`: `secs`/`time`/`convsecs`/`convtime`/`starttime`/`restarttime`/`restarts` (`ctime`
text, `model.CTime`; `convtime` ports `do_convtime`'s parsing, `CTime.seconds`, which `@mail` uses
too, and reads local time like `mktime` -- the oracle build reads it as UTC, see DESIGN.md). Oracle
runs seed every case's generator with `OracleWorld.RANDOM_SEED`, so outcomes C draws at random too
(a queued command's `machine_command_cost` penny) repeat; they use `OracleWorld.ORACLE_ZONE`
(Europe/Berlin), which the recorder checks against the live oracle.

## Side-effect functions

**Side-effect functions** (`command.SideEffectFunctions`, `funceval.c`:
`link`/`tel`/`wipe`/`pemit`/`remit`/`force`/`trigger`/`wait`/`command`/`create`/`set`) call the
command bodies, so they live in `command` and join the registry via
`BuiltinCommands.functionProviders()` (`Game.assemble` and `TestParsers.BUILTINS` add them; a
registry from `BuiltinFunctions.providers()` alone lacks them); `check_command` checks type, the
command's current perms and the building switch, never interpret or hooks.
`functions-side-effects.json`, `SideEffectFunctionsTest`.

See also: [Function registry](function-registry.md), [Stacks, variables and structures](../model/transient-state.md), [Compatibility oracle](../testing/oracle.md).

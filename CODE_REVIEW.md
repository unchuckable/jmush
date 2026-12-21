# Code review — 2026-07-12

> **Status 2026-12-21:** every finding of both reviews is done (re-checked
> against the code on that date; line numbers in the findings are from when
> they were written and have drifted). What remains is 8.5's watch-list note,
> which is deliberately not acted on.

Full-project review covering correctness, clean-code rules, Google Java Style,
class design, comprehensibility, and extensibility. Each finding has a checkbox
so it can be tracked and checked off as it's addressed; the "What's good"
section documents deliberate decisions that should *not* be "cleaned up" later.

**Overall assessment:** the core interpreter is in genuinely good shape. The
parse-once/evaluate-many design is clean, the oracle-driven development
discipline shows, and the hard parts (parser quirks, deliberate divergences
from the C reference) are documented to an unusually high standard. The
findings below are mostly encapsulation leaks, consistency drift, a handful of
real bugs, and build hygiene — plus a few structural suggestions that get more
expensive to do the longer they wait.

---

## What's good (keep as-is)

- **The parse-once/evaluate-many architecture** (`Expression` /
  `ExecutionContext` / `Value`) is the right core design and shouldn't change.

- **`Value` implementing `Expression` directly.** A `Value` already *is* a
  constant expression, so there's no separate literal-wrapper node type. This
  kills a whole class and a layer of indirection with no downside.

- **`MushFunctionHandler` taking *unevaluated* expressions, with eager
  evaluation applied as a registry wrapper.** Laziness becomes opt-in per
  function instead of a parallel dispatch path — exactly the right Java mapping
  of `functions.c`'s `FN_NO_EVAL`. Most function bodies never think about
  laziness at all.

- **The `@MushFunction` + `LambdaMetafactory` registry.** It's more machinery
  than a hand-written map, but it buys real things: arity declared next to the
  body (or derived from the signature, so it can't drift), uniform
  `MushValueException` → `#-1 ...` conversion, natural per-arity signatures,
  and no per-call reflection cost.

- **`Value`'s several readers are the domain, not a smell.** Separate
  numeric/boolean interpretations (`atoi`, `aton`, `isTruthy`; the strict
  `asInt`/`asDouble`/`asDbRef` the first review saw are gone, see 12.10)
  look like a design problem, but C mushcode genuinely has three-plus
  incompatible coercion rules, and modeling each as a named method with
  oracle-verified javadoc is *better* design than any unified
  `toNumber(CoercionMode)` would be. Resist consolidating these. (The C
  parsing itself now lives in `clib.CNumbers`.)

- **Oracle-driven development discipline.** Recorded fixtures, offline corpus
  tests requiring no network, quirks documented with the exact snippet that
  proves them (e.g. the `rest()`/`extract()` non-collapse behavior, the
  trailing-escaped-space deletion). The "don't simplify this comment, spotless
  will mangle it" warnings are the kind of institutional knowledge that
  usually gets lost.

- **The `expressions/` vs `functions/` vs `functions/builtin/` package
  split** — tree-node types vs registration machinery vs function bodies is
  well-judged and scales.

- **`MushValueException` / `MandatoryMatchException` with stack-trace capture
  disabled** — expected-condition control flow done cheaply, with the
  throw-sites/catch-sites relationship documented.

---

## 1. Correctness bugs

- [x] **1.1 `Value.formatDouble` is locale-dependent — real output bug.** (done in `7316a41`)
  `Value.java:242` uses `String.format("%.6f", value)` with the default
  locale. On a German-locale JVM, `add(1,0.5)` formats as `1,500000` → after
  zero-stripping, `1,5` instead of `1.5`. Fix: `String.format(Locale.ROOT,
  ...)`.

  Same class of problem elsewhere: `FunctionRegistry.java:107/117`
  (`toLowerCase()` on function names at registration and lookup) and `:174`
  (`toUpperCase()` in the arity error message). Under a Turkish locale,
  `"IF".toLowerCase()` is `"ıf"` — lookup silently fails. Every case
  conversion touching protocol text should pass `Locale.ROOT`.

  Also decide (and oracle-verify) whether `lcstr`/`ucstr`/`capstr` should be
  locale-fixed / ASCII-only: the C reference is ASCII-only, and Java's
  `toUpperCase()` has surprising non-locale Unicode behavior too (e.g.
  `ß` → `SS`, which changes string length).

- [x] **1.2 Unbounded output allocation in `space()`, `ljust()`, `rjust()`,
  `center()`.** `repeat()` carefully enforces `LBUF_SIZE - 1`, but
  `space(999999999999)` (`StringFunctions.java:683`) loops toward
  `Long.MAX_VALUE` appending spaces, and `ljust(x,2000000000)` builds a ~2GB
  string. The C server cannot exceed LBUF by construction; here a single
  snippet can OOM the JVM. This is both an oracle divergence and a robustness
  hole. (Fixed: the first fix, in `ec8a9fb`, returned `STRING_TOO_LONG` by
  analogy with `repeat()` and recorded that in the fixtures without a live
  oracle. Re-recording against the real server on 2026-11-29 showed that was
  wrong: these four functions silently truncate to `LBUF_SIZE - 1`, and only
  `repeat()` errors. `BuiltinSupport.pad` now truncates, clamping each piece
  before appending so nothing allocates past LBUF, and `Value.atoi()` now
  wraps to 32 bits like C. The systemic per-evaluation
  budget is done too — C's per-command invocation/recursion limits in
  `CommandState`. The parser recursion-depth guard remains open; see
  DESIGN.md's `parse_to` nesting-limit note.)

  The systemic version of this finding: there is no equivalent of the server's
  global limits anywhere — no output-buffer cap, no function-invocation limit,
  no nesting limit. Deeply nested `[[[[...]]]]` will `StackOverflowError` the
  recursive parser. Recommended fix is a central budget on `ExecutionContext`
  (or a parse-depth counter in `ParseRun`) rather than per-function patches —
  see design item 8.1, which pairs with this.

- [x] **1.3 `MushObject.setDbRefString` fails ungracefully on bad input**
  (`MushObject.java:31`). An empty string throws
  `StringIndexOutOfBoundsException` from `charAt(0)` instead of the intended
  `IllegalArgumentException`; a non-numeric tail (`"#abc"`) leaks a raw
  `NumberFormatException`. Validate both paths and throw
  `IllegalArgumentException` consistently. (Done: `setDbRefString` is gone;
  `DbRef.parse` is the one parser and throws only `IllegalArgumentException`.)

- [x] **1.4 `FunctionRegistry.build()` silently overwrites duplicate function
  names** (done: throws `IllegalStateException`) (`FunctionRegistry.java:109`). Two `@MushFunction(name = "x")`
  methods across provider classes shadow each other nondeterministically —
  `getDeclaredMethods()` order is unspecified, so which one wins can change
  between JVM runs. Throw `IllegalStateException` on a duplicate registration
  so the collision is caught at startup, not by a flaky corpus test.

- [x] **1.5 `WildcardMatcher` has exponential worst-case backtracking.** The
  recursive `*` handling (`WildcardMatcher.java:26`) tries every split point
  and recurses — O(2^n)-ish for patterns like `*a*a*a*a*a*b` against a long
  non-matching subject. Both pattern and subject are attacker-controlled
  mushcode (`switch()`, `match()` arguments), so this is a denial-of-service
  vector. It's also recursive per character, so a very long subject can
  overflow the stack. Fix: the standard iterative two-pointer glob algorithm
  (remember the last `*` position and backtrack to it once) is linear, simpler
  to verify, and closer to what the C `quick_wild` actually does. (Done:
  iterative last-`*` backtracking. Comparing with `wild.c` also showed the old
  matcher ignored `\` escapes entirely; it got 70 of 320 oracle-recorded random
  cases wrong. The new one matches all of them, see `wildcard-matching.json`.)

## 2. Encapsulation and API design

- [x] **2.1 `ExecutionContext.getRegisters()` leaks the raw mutable array**
  (`ExecutionContext.java:35`). `RegisterExpression.java:18` and
  `RegisterFunctions.java:40-43` (and tests) index it directly, which couples
  every consumer to the array representation, its length, and its null-slot
  convention. Replace with `getRegister(int)` / `setRegister(int, Value)` so
  the bounds policy lives in one place. Also: make the field `final`, and name
  the register count (`10`) as a constant instead of a bare literal. (Done:
  `getRegister`/`setRegister`/`isValidRegister`, `REGISTER_COUNT`.)

- [x] **2.2 `MushObject.getFlags()`/`getPowers()` return the internal
  `EnumSet`s** while `setFlags`/`setPower` defensively `clone()` — an
  inconsistent boundary: callers can mutate internal state through the getter
  but not through the setter. Either return defensive copies/unmodifiable
  views, or drop the cloning pretense and document mutability. Minor extras:
  `setPower` should be `setPowers` (it takes the whole set), and `attributes`
  can be `final`. (Done: getters return unmodifiable views, bulk setters
  copy into `final` sets.)

- [x] **2.3 Unify the dbref representations.** There are two and a half:
  `DbRef` (a proper value type — but in the `mushcode` package), `MushObject`'s
  raw `int dbRef` with hand-rolled string conversion that duplicates
  `DbRef.toString()`/parsing, and ad-hoc `"#" + n` strings. `MushObject`
  should hold a `DbRef`; `Value.asDbRef` and `MushObject.setDbRefString`
  should share one parse. And `DbRef` probably belongs in `model` (or a shared
  package) — the game-object model depending on the interpreter package is
  inverted layering. (Done: `DbRef` lives in `model`; `MushObject` holds one;
  `DbRef.parse` is shared with `Value.asDbRef`.)

- [x] **2.4 `with*` means two different things.** `EvalFlags.withStrip`
  returns a modified *copy* (the conventional meaning); `MushObject.withName`
  and `ExecutionContext.withCaller` *mutate* `this` and return it. Having both
  semantics under one prefix in one codebase is a comprehension trap — a
  reader who has internalized `EvalFlags` will mis-read `MushObject`. Rename
  the mutating ones to plain setters returning `this`, or adopt a builder.
  (Done: `setX` mutates and returns `this`; `withX` now only means "copy".)

- [x] **2.5 Document `Expression`'s contract — it's load-bearing.**
  `MushcodeParser.handleFunctionCall` (`MushcodeParser.java:252`) calls
  `evaluateExpression(null)` on constant expressions, so
  `isConstant() == true` implicitly promises: *evaluable with a null context,
  no side effects, stable result*. That contract currently lives only in a
  parenthetical comment at the call site, while `Expression.java` — the single
  most important interface in the codebase — is 8 lines with zero javadoc.
  Document both methods on the interface itself. (Done: the null-context,
  no-side-effects, stable-result contract is now on `isConstant()`.)

- [x] **2.6 Constant folding is claimed but never happens.**
  `ConcatExpression` computes and exposes `isConstant`, and CLAUDE.md says the
  tracking exists "so results can be folded" — but nothing folds: the parser's
  `finish()` doesn't collapse an all-constant concat, and evaluation
  re-concatenates on every call. Either implement the fold (cheap: in
  `finish()` or a `ConcatExpression` factory method, evaluate once and return
  the `Value` when all children are constant) or trim the claim. (Still
  true 2026-12-21: `ParseRun.finish()` merges adjacent literal text but wraps
  any other all-constant run in a `ConcatExpression`.) Related:
  `UppercaseFirstExpression.isConstant()` delegates to `inner` but is only
  ever constructed over non-constant substitutions — harmless, but part of the
  same vestigial pattern. (Done 2026-12-21: `finish()` evaluates an
  all-constant `ConcatExpression` once -- through its own LBUF cut rules -- and
  returns the `Value`; `EvalBenchmark.mixed` allocates 216 B/op less.
  `UppercaseFirstExpression` is never constant now: it reads the database's
  text rules.)

- [x] **2.7 Narrow the parser's public surface.** The two public
  `MushcodeParser.getParameters` overloads are an internal parsing detail
  with no caller outside the parser — make them private. Conversely,
  `DynamicFunctionExpression` takes the *whole* `MushcodeParser` just to call
  `parseArguments` on its raw-arguments span; a narrower functional
  interface would shrink that coupling. (Both concerns largely dissolve if
  design item 8.2 is done.) (Done with 8.2: `getParameters` and
  `parseArguments` are private; the dynamic node reaches argument parsing
  through `FunctionCallResolver.ArgumentParser`.)

- [x] **2.8 Stateless expression nodes are re-allocated per parse.**
  `LoopTokenExpression` / `LoopIndexExpression` / `LoopDepthExpression` are
  immutable and stateless, yet `handleLoopToken` news one up per token.
  `ContextExpressions` already demonstrates the right pattern (enum
  singletons); the loop tokens could join that enum or expose `INSTANCE`
  constants — which would also collapse three near-identical 24-line files.
  Cosmetic, but free. (Done: one `LoopExpressions` enum, `TOKEN`/`INDEX`/`DEPTH`.)

- [x] **2.9 Migrate or delete `ObjectFunctions`.** It predates the registry:
  not `@MushFunction`-annotated, not registered, no private constructor, and
  functionally duplicates `ContextExpressions`. It's documented as known debt
  in CLAUDE.md, but it's now the only thing keeping a stale pattern visible as
  an example to copy. (See also test note 7.5 before deleting.) (Done: it's now
  the real object-inspection provider; the stubs are gone.)

- [x] **2.10 Make `Value` `final`; decide its equality semantics.** The
  immutability and memoization reasoning in `Value`'s javadoc assumes no
  subclass — enforce it. And `Value` doesn't override `equals`/`hashCode`, so
  two `Value.of("x")` are unequal; fine today, but it will surprise the first
  person who puts `Value`s in a set or writes
  `assertEquals(Value.of("a"), result)`. If identity semantics are deliberate,
  document that in the class javadoc. Same `final` consideration for the
  expression node classes and `MushcodeParser`. (2026-12-21: the newer nodes
  -- `AnsiExpression`, `ArgumentExpression`, `TraceExpression`,
  `VariableExpression` -- are `final`; `Value`, `MushcodeParser`,
  `ConcatExpression`, `FunctionExpression`, `DynamicFunctionExpression`,
  `MandatoryMatchExpression`, `AttributeExpression`, `RegisterExpression` and
  `UppercaseFirstExpression` still aren't.) (Done 2026-12-21: `Value`,
  `MushcodeParser` and every node class are `final`; `Value` has text
  equality -- `equals`/`hashCode` by its string, documented on the class --
  since mushcode has no other identity; the shared instances stay an
  allocation saving only.)

## 3. Duplication / simplification

- [x] **3.1 `checkListSepArity` and `checkSubstringArity` are byte-for-byte
  identical** (`StringFunctions.java:301` vs `:515`) apart from name and
  javadoc. Merge into one; the survivor's javadoc can cover both function
  families.

- [x] **3.2 The split-selection ternary repeats five times.**
  `sep == ' ' ? splitCompressed(list) : splitLiteral(list, sep)` appears in
  `words`, `first`, `match`, `revwords`, and `iter`. Extract
  `static String[] splitList(String list, char sep)` in `ControlFunctions`
  (or the shared home from 3.7). Note: the saved design decision was "no
  generic split mechanism until a 2nd consumer exists" — there are now five
  consumers; the bar is met.

- [x] **3.3 The separator-extraction idiom repeats eight times.**
  `args.size() > N ? parseFillChar(args.get(N), ' ') : ' '` — a small
  `static char sepArg(List<Value> args, int index)` helper removes all of
  them. (Done: `checkOneOrTwoArgs`, `splitList`, `sepArg` in `BuiltinSupport`.)

- [x] **3.4 Four hand-rolled append-char-N-times loops.** `ljust`, `rjust`,
  `space`, `center` each loop appending a fill char. Extract
  `appendRepeated(StringBuilder, char, long)` — which is also the natural
  single enforcement point for the LBUF cap from finding 1.2. (Done as
  `BuiltinSupport.pad(s, fill, lead, trail)`, which clamps each piece to
  LBUF before appending.)

- [x] **3.5 The uppercase-first transform is implemented twice** — `capstr`'s
  body and `UppercaseFirstExpression.evaluateExpression` are the same code.
  Extract to a shared utility. (Done: `StringUtils.capitalize`; moves with
  9.4.)

- [x] **3.6 `MathFunctions` variadic boilerplate.** `add`/`mul`/`and`/`or`/
  `xor` all open with the identical `args.size() < 2 → TOO_FEW_ARGUMENTS`
  guard, covered by one shared explanatory comment block. A
  `requireAtLeastTwo(args)` helper — or better, an explicit annotation-level
  representation of "variadic with C-style TOO FEW ARGUMENTS error" (see
  design item 8.3) — centralizes it. (Done with 8.3: `arityMessage =
  TOO_FEW_ARGUMENTS`; the bodies no longer check.)

- [x] **3.7 Split `StringFunctions` before it hits 1000+ lines.** It's 753
  lines and 9+ more functions are slated to port. It's already two categories:
  character/padding functions (`strlen` … `center`) and list functions
  (`words`, `first`, `rest`, `match`, `extract`, `index`, `revwords`).
  TinyMUSH 3.1 itself split `funstring.c`/`funlist.c`. Split `ListFunctions`
  out now, moving `splitCompressed`/`splitLiteral`/`parseFillChar` (and the
  3.2/3.3 helpers) to a shared home — cheaper before the next batch of ports
  than after. (Done: `ListFunctions` plus a package-private `BuiltinSupport`.
  `before`/`after` stay in `StringFunctions`.)

## 4. Google Java Style / style rules

Spotless with `googleJavaFormat` handles layout; these are the things the
formatter doesn't enforce.

- [x] **4.1 Missing `@Override`** (GJS 6.1 requires it whenever legal):
  `ConcatExpression.isConstant()` (`ConcatExpression.java:36`),
  `FunctionExpression.evaluateExpression`/`isConstant`
  (`FunctionExpression.java:19,23`).

- [x] **4.2 Javadoc coverage is feast-or-famine.** GJS 7.3 wants javadoc on
  every public class and member. `StringFunctions` has 100-line essays, while
  `Expression`, `MushcodeParser`, `ExecutionContext` (class-level),
  `ConcatExpression`, `FunctionExpression`, `MushObject`, `Flag`, `Power`, and
  `StringUtils` + its public methods have none. The undocumented ones are the
  core interfaces — exactly where a new contributor starts reading. (Done for
  every class listed.)

- [x] **4.3 Utility-class constructor convention is inconsistent.**
  `StringUtils`, `WildcardMatcher`, `RegisterFunctions`, `ControlFunctions`,
  `MushErrors` have private constructors; `MathFunctions`, `StringFunctions`,
  `ObjectFunctions` are instantiable. Pick the pattern (private ctor, arguably
  `final` class) and apply it to all providers — better yet, have
  `FunctionRegistry.build()` assert it so the convention is machine-checked.
  (Done: all providers are `final` with private constructors, and `build`
  rejects any that aren't.)

- [x] **4.4 Constants are scattered mid-class.** `ATON_PREFIX`/`NAN_PREFIX`/
  `INFINITY_PREFIX`/`HEX_FLOAT_PREFIX` sit between methods
  (`Value.java:108-119`), `ATOI_PREFIX` further down (`:172`),
  `LBUF_SIZE_MINUS_ONE` mid-file (`StringFunctions.java:105`). GJS only asks
  for "some logical order," but constants placed next to their first use reads
  as accretion — group them at the top of the class. (Done: `Value`'s patterns
  are at the top; `LBUF_SIZE_MINUS_ONE` already moved to the top of
  `BuiltinSupport`.)

- [x] **4.5 `StringUtils.CharPredicate` predates the language level.** On Java
  21, use `java.util.function.IntPredicate` (or keep the dedicated interface
  but name the method `test` to match platform convention). (Done:
  `IntPredicate`.)

- [x] **4.6 `Charset.forName("ISO-8859-1")`** (`OracleClient.java:18`) →
  `StandardCharsets.ISO_8859_1` (no exception path, no string lookup). (Done.)

- [x] **4.7 The `EvalFlags` boolean-trap constructor.** `EvalFlags` is now
  a record of six booleans, and `DEFAULT = new EvalFlags(true, false, true,
  false, true, false)` is unreadable (every wither restates all six too).
  Chained withers from a `NONE` base —
  `NONE.withFunctionCheck(true).withCompressSpaces(true)...` — would make
  `DEFAULT` self-documenting. (Done: `EvalFlags.NONE`, and `DEFAULT` is
  `NONE.withFunctionCheck(true).withSpaceCompression(true).withBracketEval(true)`.)

- [x] **4.8 `Flag.forSymbol` linear-scans `values()`** — allocating a fresh
  array per call — and returns `null`. Build a static
  `Map<Character, Flag>` once; consider `Optional<Flag>` or at least document
  the null return. (Done: static map built once, `Optional<Flag>`, and a
  duplicate-symbol check at class load.)

## 5. Build / tooling (`pom.xml`)

- [x] **5.1 `junit-jupiter` is missing `<scope>test</scope>`.** (already correct in `pom.xml`) JUnit is
  currently a *compile*-scope dependency — it leaks onto the production
  classpath of the artifact. (Gson correctly has test scope; JUnit doesn't.)
  Real dependency-hygiene bug.

- [x] **5.2 JUnit 5.5.2 is from 2019.** (bumped to 6.1.1 in `535616c`) Update to a current 5.x (5.11+); also
  brings better `@TestFactory` diagnostics.

- [x] **5.3 Drop Guava.** (done in `535616c`) It's pulled in (33.6.0, the whole library) for
  exactly one `ImmutableMap.builder()` in `StringUtils.java:14`. On Java 21,
  `Map.of('(', ')', '[', ']', '{', '}')` does the same. Removing it leaves the
  project with *zero* production dependencies — worth doing while it's cheap.

- [x] **5.4 Keep only `maven.compiler.release`** — `source`/`target` are
  redundant (and can silently disagree) when `release` is set.

- [x] **5.5 Pin the Surefire version.** It's currently inherited from the
  Maven default, which varies by Maven version — a reproducibility hazard,
  especially since CI depends on surefire report output.

- [x] **5.6 Git/workspace hygiene.** Add `.vscode/` to `.gitignore` (it's
  currently untracked noise). Optionally let spotless format the pom too —
  it currently mixes tabs and spaces. (`.vscode/` gitignored; pom formatting
  left as-is — not worth adding a new spotless config for)

## 6. Documentation drift

- [x] **6.1 CLAUDE.md says "Java target is 1.8 … avoid newer language
  features."** The pom says release 21 and the code uses records
  (`FunctionRegistry.java:76`). One of the two artifacts is wrong, and the doc
  actively misleads (it nearly derailed this review). Fix CLAUDE.md — or the
  pom, if 1.8 was ever a real requirement.

- [x] **6.2 Refresh CLAUDE.md's architecture section.** It's excellent but
  drifting: it names `FunctionRegistry.getFunction(String)` (now `lookup`),
  and doesn't mention `EvalFlags.fmand`, `MandatoryMatchException`,
  `MandatoryMatchExpression`, `AttributeExpression`, or `FunctionEntry`. Since
  this is the onboarding doc, drift here compounds.

- [x] **6.3 Rename "caller" to the correct MUSH term.** The codebase says
  "caller" everywhere (`ExecutionContext.getCaller`, `CALLER_REF`,
  `CALLER_NAME`), but `%#` is the *enactor* — CLAUDE.md itself says "enactor
  dbref". MUSH distinguishes enactor (`%#`), executor, and caller (`%@`); once
  those get implemented, a field named "caller" that means "enactor" becomes
  actively confusing. Renaming now, with one consumer, is cheap; later it
  isn't. (Done: `getEnactor`/`setEnactor`, `ENACTOR_REF`/`ENACTOR_NAME`.
  `%v` still reads the enactor though eval.c reads the executor; noted in
  `AttributeExpression` for when the split is modeled.)

## 7. Tests

- [x] **7.1 Direct unit tests for `WildcardMatcher`.** It currently has no
  test of its own; its backtracking edge cases (pairs with finding 1.5)
  deserve explicit coverage, including a wall-clock sanity bound on the
  pathological pattern. (Done: `WildcardMatcherTest`, including a timeout on
  the pathological pattern and a 1M-character subject.)

- [x] **7.2 JVM-level regression tests for oracle-invisible bugs.** The corpus
  strategy is sound, but it can't catch what the oracle can't express: the
  locale bug (1.1 — a test running the formatter under `Locale.GERMANY`
  breaks today) and the allocation bug (1.2 — a size-cap assertion). Add one
  targeted test per such finding. (Done differently: the locale class of bug
  is gone by construction -- `Value.formatFixed` formats without
  `String.format`, and protocol case-mapping goes through `clib.CLocale` --
  and the size caps are covered by `OutputLimitsTest`/`output-limits.json`.)

- [x] **7.3 Split/rename `MushcodeParserTest.testParser`** — a grab-bag name
  covering two unrelated assertions (substitution + space compression). (Done:
  `testEnactorAndTabSubstitution` and `testInteriorSpaceCompression`.)

- [x] **7.4 Assert via `.asString()` rather than `.toString()`** in tests —
  same value today, but `asString()` states intent; `toString()` is
  conventionally for debugging. (Done: the 34 such asserts in
  `MushcodeParserTest`, `ObjectFunctionsTest` and `FunctionRegistryTest`.)

- [x] **7.5 Note before doing 2.9:** `ObjectFunctionsTest` is currently the
  only test constructing a `FunctionExpression` from a bare lambda. Don't
  silently lose that coverage when `ObjectFunctions` is migrated/deleted.
  (Done: `ObjectFunctionsTest` keeps a lambda-built `FunctionExpression`.)

## 8. Class-design improvements (structural — discuss before implementing)

These are the "is the design sound?" items. Verdict: sound skeleton; two
structural moves worth making soon because they get more expensive with every
function ported (8.1, 8.2), one convention to formalize (8.3), and cheap
prophylactics (8.4).

- [x] **8.1 Split `ExecutionContext` into identity vs evaluation state.**
  It currently mixes three things with different lifetimes: *who* is
  evaluating (caller/enactor — changes per attribute-call once `u()`/`ufun`
  exist), *scratch state* (`%q` registers — deliberately shared across those
  same calls), and *control-flow state* (the `iter()` loop stack — strictly
  scoped). Implementing `u()` will require swapping the identity part per call
  frame while *sharing* the register part; with flat fields on one class that
  becomes copy-and-restore spaghetti. Suggested shape: an immutable identity
  record (enactor/executor/caller) composed with a mutable evaluation-state
  object (registers, loop stack — and the invocation/output budget from
  finding 1.2, which needs exactly this kind of evaluation-wide home).
  Cheap now, painful later. (Done: `ExecutionContext` is the immutable frame —
  executor, enactor, `%0`-`%9` arguments — and `withFrame` makes nested ones
  sharing one mutable `CommandState` (registers, loop stack; the invocation
  budget goes there next). Unlike C 3.1+, 3.0 has no caller, so none is
  modeled.)

- [x] **8.2 Extract a shared function-call resolver.** The trio *lookup →
  catenate-or-split decision → found/FMAND-error/literal-fallback* is
  implemented twice: `MushcodeParser.handleFunctionCall` (static names, parse
  time) and `DynamicFunctionExpression.evaluateExpression` (dynamic names,
  eval time), kept in sync today by javadoc cross-references. That trio is a
  concept without a home. A small `FunctionCallResolver` (or pushing it into
  `FunctionRegistry`) that both call sites delegate to means "what happens
  when a name resolves or doesn't" exists exactly once — which matters
  especially because the dynamic path carries a *documented deliberate
  divergence* from the oracle: one home makes that divergence one `if`, not
  two files. (Also subsumes 2.7.) (Done 2026-12-21:
  `functions.FunctionCallResolver` holds `functionName`, the lookup and the
  `EV_FMAND` error for both paths, and hands out argument parsing through a
  narrow `ArgumentParser`; the literal fallback -- where the divergence lives --
  stays with each caller, since the two fallbacks genuinely differ. Benchmarks:
  `parse` +24 B/op (static call nodes now carry their name for `toString`),
  times within noise.)

- [x] **8.3 Formalize per-function flags in `FunctionEntry`.** `catenateArgs`
  currently lives in three places — the annotation declares it, `FunctionEntry`
  carries it, parser + `DynamicFunctionExpression` interpret it. Tolerable at
  one flag, but `functions.c` has a dozen more coming, and one is already
  half-emulated by convention: `MathFunctions` leaves `minArgs = 0` *so that*
  the registry wrapper never intercepts, letting the body produce the C-style
  `#-1 TOO FEW ARGUMENTS` message. Using absence-of-validation as a feature
  switch — explained only by a comment block — is a smell; give
  "variadic with C-style min-args error" an explicit representation, and
  decide that `FunctionEntry` is the growth point for future flags before the
  next one arrives. (Done: `@MushFunction.arityMessage` makes the C-style
  message explicit and build-checked. It stays out of `FunctionEntry`, which
  carries only flags the *parser* consumes; flags consumed inside the handler
  wrapper live on the annotation alone. `FunctionEntry` remains the growth
  point for parser-facing flags.)

- [x] **8.4 Give every `Expression` node a `toString()` returning a
  source-ish form.** Today only `Value` and `ArgumentExpression` have one; a
  failing test on a nested tree prints an opaque object identity. Implementing
  `toString()` per node is immediately useful for debugging — without
  committing to a visitor now, which would be premature. (2026-12-21: the
  other motivations are gone -- TRACE quotes the raw source text and
  `@decompile` works from attribute text, so neither needs un-parsing; this
  is now a debugging nicety only.) (Done: every node prints a source-like
  form -- `%q0`, `##`, `[...]`, `name(args)`, `%xr`; not a faithful
  unparse, e.g. literal text isn't re-escaped.) If tree operations beyond evaluate/isConstant do arrive
  later, that's the moment to face the expression-problem choice, not before.

- **8.5 Watch-list (don't fix yet).**
  - ~~`MushObject` mixing mutable game state with builder-style `withX`~~
    Resolved: `MushObject` has plain `setX` setters (2.4), and persistence
    made them the mutation boundary -- every setter marks the object changed
    (`Database.markChanged`), checked after every oracle command case.
  - ~~`Value` drifting toward "C stdlib emulation"~~ Resolved: C number
    parsing lives in `clib.CNumbers`; `Value.atoi`/`aton` delegate to it.
  - `MandatoryMatchExpression` is applied unconditionally to every `[...]`
    block even when the inner tree can't throw (no dynamic calls inside).
    Constructing it conditionally would be a micro-optimization not worth the
    complexity today — noted so nobody "discovers" it later and over-engineers
    a fix. (Also not behavior-neutral: a `[...]` child of a concatenation
    follows C's nested-`exec()` LBUF cut rule, which `ConcatExpression` keys
    on the wrapper. Constant groups are folded away with 2.6 anyway.)

## 9. Package layout

The layout is fundamentally sound — tighten, don't reshuffle. `model` /
`mushcode` / `util` at the top with `mushcode.expressions` / `.functions` /
`.functions.builtin` below will survive the project growing: the future server
packages (`net`, `db`, `commands`, …) become siblings, and `mushcode` stays a
self-contained interpreter subsystem. (2026-12-21: that is how it went --
`util` is gone and the siblings are `clib`, `command`, `config`, `log`,
`module`, `net`, `persist` and `relay`, plus the separate Maven modules.) The nodes/machinery/bodies split under it
is the strongest part; don't touch it. The actual issues are dependency
*cycles* and one dishonest package name.

- [x] **9.1 Break the `mushcode` ↔ `mushcode.expressions` cycle** — the
  concrete bad edge is `DynamicFunctionExpression` depending back on
  `MushcodeParser`. This is *the same fix as 8.2*: once the shared
  function-call resolver exists in `functions`, both the parser and the
  dynamic node depend on it and the node no longer needs the parser. Don't do
  a separate layout-only fix; let 8.2 dissolve it. (Done with 8.2:
  `DynamicFunctionExpression` no longer imports `MushcodeParser`. The
  packages still reference each other -- nodes need `Expression`/`Value`/
  `ExecutionContext` from `mushcode`, and the parser builds nodes -- which is
  inherent, not the bad edge this item was about.)

- [x] **9.2 Break the `functions` ↔ `functions.builtin` cycle.**
  `FunctionRegistry.build()` hardcodes `PROVIDER_CLASSES`, so the machinery
  package depends on the bodies package, which depends back on the machinery
  (the annotation). Move the provider list into `builtin` (a tiny
  `BuiltinFunctions.providers()` holder) and have
  `FunctionRegistry.build(List<Class<?>>)` take it — or wire the list at the
  eventual server composition root. Side effects: the machinery becomes
  reusable/testable with no knowledge of any bodies, and adding a provider
  class no longer means editing `FunctionRegistry`. (Done:
  `BuiltinFunctions.providers()` + `FunctionRegistry.build(List)`.)

- [x] **9.3 Make `model` dependency-free: move `DbRef` there** (same item as
  2.3, listed here for the layout rationale). `mushcode → model`
  (`ExecutionContext` holds a `MushObject`) is the right direction; `DbRef`
  living in `mushcode` forces anything model-ish that wants dbrefs to import
  from the interpreter. After the move the arrow is strictly one-way. (Done.)

- [x] **9.4 Dissolve `util` — it's dishonest about its contents.**
  `StringUtils.findIndexOf*` (with `\`/`%`-escape awareness and
  `STD_NESTINGS`) is not a generic string utility; it's the mushcode
  tokenizer's delimiter-matching, oracle-verified semantics and all. Likewise
  `WildcardMatcher` is explicitly `quick_wild()` behavior. A newcomer scanning
  packages would never guess load-bearing interpreter semantics live in
  `util`. Preferred: move both into `mushcode` (possibly renamed to admit what
  they are, e.g. `MushcodeScanning` / `MushGlob`) and delete `util` entirely —
  honest, since there are no *actual* generic utilities yet, and it removes
  the dumping-ground attractor while it only has two files. (Partly done:
  `StringUtils` moved to `mushcode`; `WildcardMatcher` moved with the 1.5
  rewrite. Done: `util` is gone.)

- [x] **9.5 (Leave as-is)** `MushErrors` is consumed mostly by function bodies
  and could live in `functions`, but `Value`'s accessors use it too — the root
  `mushcode` package is defensible. Noted so it isn't re-litigated.

Target end state for the interpreter (mostly a byproduct of items already
above — only 9.3 and 9.4 were pure layout moves; all of it is in place now):

```
com.github.unchuckable.jmush
├── clib             C library rules (CNumbers, CLocale, WildcardMatcher, ...)
├── model            MushObject, Flag, Power, DbRef      (no dep on mushcode)
└── mushcode         parser, Expression, Value, ExecutionContext,
                     EvalFlags, errors/exceptions, scanning + glob helpers
    ├── expressions  nodes (no dep on parser once 8.2 lands)
    └── functions    registry, annotation, handler shapes, resolver
        └── builtin  bodies + the provider list
```

---

## Suggested priority order

(Historical: all of this has been worked through; see the status at the top
for what is left.)

1. **Locale fixes (1.1)** — small, real, user-visible; a one-sweep change.
2. **Output-size limits (1.2)** — decide the central-budget design once
   (pairs with 8.1), then apply to `space`/`ljust`/`rjust`/`center`.
3. **Build hygiene (5.1–5.6)** — ~30 minutes total, removes a real classpath
   bug and the only production dependency.
4. **CLAUDE.md Java-version fix (6.1)** — one line, prevents future confusion.
5. **Encapsulation pass (2.1–2.4)** — registers API, `MushObject` getters,
   dbref unification, `with*` semantics.
6. **Duplication pass + `StringFunctions` split (3.x)** — best done *before*
   porting the next batch of functions, not after.
7. **`WildcardMatcher` rewrite (1.5), duplicate-registration check (1.4),
   style sweep (4.x).**
8. **Pure layout moves (9.2, 9.4)** — provider list into `builtin`, dissolve
   `util`; mechanical, do alongside the encapsulation pass or whenever
   convenient. (9.1/9.3 happen automatically via 8.2/2.3.)
9. **Structural items (8.1–8.3)** — as design discussions when the triggering
   feature (`u()`, the next `functions.c` flag) gets scheduled.

---

# Follow-up review — 2026-12-03

Full-project review (five parallel passes: parser/evaluator core, string/list/
math functions, attribute/control functions, object model, config/build/
oracle harness), checked against `../tinymush/src`; most runtime claims
reproduced against `target/classes`. Items still open above are not repeated.
Permission checks (`u`/`get_eval`/`map`/`default`, attribute/object
access, zones, locks) were found to match C's `See_attr`/`check_read_perms`.

Each vulnerability says whether the oracle (C 3.0-p4) has it too.

## 10. Vulnerabilities (resource exhaustion from untrusted softcode)

- [x] **10.1 No central LBUF cap on output.** `ConcatExpression.java:40`,
  `setq`/`setr`, argument evaluation, `cat()` (`StringFunctions.java:484`,
  plain `append`). `[repeat(a,7999)][repeat(b,7999)]` is 15998 chars;
  doubling a register with `[setq(0,%q0%q0)]` 22 times (389-char snippet)
  OOMs a 512 MB heap in 0.6 s — one invocation per round, so the invocation
  limit doesn't help. **C: not present** — every buffer is an LBUF written
  through `safe_str`/`safe_chr`. Fix: stop appending at
  `LBUF_SIZE_MINUS_ONE` in `ConcatExpression`, register writes and `cat`.
- [x] **10.2 Notifications are unbounded.** `CommandState.java:41,85`;
  `list()`/`loop()` queue one per element.
  `iter(lnum(200),list(lnum(4000),<1000 x>##))` queued ~360 MB in 0.6 s.
  **C: not present** — output goes straight to the connection queue, capped at
  `output_limit` (default 16384 bytes, `netcommon.c:292`), excess dropped.
  Fix: cap stored bytes per target the same way (or stream to a sink).
- [x] **10.3 Regexp backtracking has no budget.** `Regexp.java:460,570`.
  `(a|aa)*[bc]` on ~40 `a`s takes minutes; `a*a*a*a*[bc]` on 200 `a`s took
  27 s. **C: present** — Spencer's engine has no step limit either, and since
  the C server is single-threaded a pathological `regmatch()` freezes the
  whole game. Fix: step budget, exhaustion = no match; list as a deliberate
  divergence.
- [x] **10.4 `StackOverflowError` on deep nesting within LBUF.** (Depth guard done: nesting past 200 levels reads as literal text, a listed divergence. The command-boundary backstop was decided against on 2026-12-20: there is no per-command catching, since a half-done command's state must not be kept. An `Error` out of `GameServer.run` is a crash -- `Main` writes `<file>.CRASH` and, behind a relay, restarts from the last checkpoint with players still connected; see CLAUDE.md's **Persistence**.)
  `MushcodeParser.java:363` (`handleLiteralGroup`), `:385`
  (`handleForcedEval`). 2600 nested `{` (5201 chars) or `"[{"×1500` overflow;
  alternating `[{` defeats the 32-entry `parse_to` stack because `{...}` is
  skipped by plain brace counting. `Error`s escape every catch.
  **C: effectively not present** — `exec()` recurses too, but input is capped
  at LBUF and the C stack (8 MB, small frames) holds that depth; Java's thread
  stack with deeper frames doesn't. Fix: depth counter in `ParseRun`, literal
  fallback past a fixed depth; plus a `StackOverflowError` guard at the command
  boundary as a backstop.
- [x] **10.5 Lock keys recurse the same way.** `Boolexp.java:194-299`,
  `Boolexp.unparse`, `Locks.eval`: 7990 `!` + `#1`, or `#1&(#1|(...` 1600
  deep, overflows. Latent until `@lock`/import exists. **C: effectively not
  present** (`parse_boolexp_F` recurses per `!`, but LBUF-bounded depth fits
  C's stack). Fix: depth cap returning `TRUE_BOOLEXP`/`null`.
- [x] **10.6 `parse()`/`loop()` substitute `##` with no length cap.**
  `ControlFunctions.java:256`. A 3000×`##` body with a 7999-char element
  builds and parses 24M chars (~120 ms per call, ×2500 calls). Also a
  behaviour divergence: `[parse(repeat(x,7990),##[setq(0,hit)])]%q0` runs the
  `setq` here; C cuts the text at LBUF so it never runs. **C: not present**
  (`replace_string` writes into one LBUF). Fix: port `replace_string`'s
  truncation.
- [x] **10.7 Parse cache bounded by entry count, not size.**
  `MushcodeParser.java:54,60`; `s()`/`subeval()` feed it user-built text.
  4096 distinct 8000-char texts ≈ 1 GB per flag set (and those two use
  different flag sets). **C: not present** (no parse cache). Fix: bound by total
  text length, or skip caching above a size threshold / for `s()`/`subeval()`.
- [x] **10.8 `stack_limit`/`variables_limit` cap nothing in practice.**
  `VariableFunctions.java:74,94,260`, `TransientState.java:63,163`. The
  counter drift is ported from C: default limit 50, yet
  `iter(lnum(2000),push(##))` leaves 1822 items; `xvars(a b … j,)`×30 drives
  the variable count negative. Persists across commands. **C: present** (same
  drift). Fix: keep the drifting counter for what softcode observes, add a hard
  cap on real size as a listed divergence (cf. "stability over C quirks").
- [x] **10.9 `*player` lookup scans the whole database.**
  `ObjectMatching.java:486-500`. Up to 2500 lookups per command × O(objects).
  **C: not present** (`player_htab`). Fix: lowercased name index on `Database`.
- [x] **10.10 Zone walk with `zone_recursion_limit` ≤ 0.**
  `AttributeAccess.java:344` tests `level + 1 == limit`; with a non-positive
  limit and a CONTROL_OK zone cycle it spins ~2³² times. **C: present** in a
  different form (same `==` test at `db.c:2977`; C recurses and crashes on
  stack overflow). Fix: `>=`, or reject non-positive limits in `MushConfig`.

## 11. Correctness bugs (undocumented C divergences)

- [x] **11.1 Name text before a static call is printed twice.**
  `MushcodeParser.java:438-476`: `[ad]d(1,2)` → `ad3` (C: `3`). The static
  found-branch clears `builder` but not `finishedExpressions` past
  `nameBoundary`; the dynamic path does.
- [x] **11.2 Trailing whitespace before `(` isn't stripped under `EV_FMAND`.**
  `MushcodeParser.java:445`, `DynamicFunctionExpression`: `[add (1,2)]`,
  `[add%t(1,2)]` → `#-1 FUNCTION (add ) NOT FOUND` (C, `eval.c` ~877 with
  `space_compress`: `3`).
- [x] **11.3 `setq`/`setr` parse the register strictly.**
  `RegisterFunctions.java:38` via `Value.asInt` (`Long.parseLong`, the only
  caller): `setq(1abc,x)`, `setq(,x)`, `setq(4294967297,x)` error; C uses
  `atoi`. The "letter-named register" notes in `register-functions.json`,
  `dynamic-function-names.json` and DESIGN.md are wrong — `setq(a,x)` is
  `%q0` in 3.0.
- [x] **11.4 `trim()` side argument.** `StringFunctions.java:619` compares the
  whole word; C switches on the first character: `trim(xxhixx,left,x)` →
  `hi` (C: `hixx`). Right-trim of an all-trim-char string should keep one
  char (`trim(xxx,r,x)` → `x` in C, `""` here).
- [x] **11.5 `switch()` with one argument evaluates it.**
  `ControlFunctions.java:50`; C returns on `nfargs < 2` first. Dead
  `args == null` check there.
- [x] **11.6 `udefault()` evaluates all arguments**
  (`AttributeFunctions.java:853`); C evaluates at most 12.
- [x] **11.7 `v()` doesn't cut `%`+arg to 63 chars** (`AttributeFunctions.java:316`,
  C's `safe_sb_str`).
- [x] **11.8 `sees()` evaluates `myopicExam` unconditionally**
  (`ObjectFunctions.java:619`), which can run zone ControlLock softcode and
  spend the function budget where C (`can_see`) doesn't.
- [x] **11.9 `valid(name,…)` accepts an ANSI-only name**
  (`ObjectFunctions.java:647`); C's `ok_name` rejects `strip_ansi`-empty names.
- [x] **11.10 Config value limits.** `tools/GenerateConfigDirectives.java` drops
  conftable's `extra` column, so `mud_name` isn't cut at 63 chars and
  `cf_int` caps aren't applied. `MushConfig.java:615` uses `Integer.parseInt`
  where C's `%d` wraps (`4294967298` → 2). A last line without newline is
  applied (C's `fgets`/`feof` loop skips it) — match or list as divergence.
- [x] **11.11 Alias diagnostics are appended repeatedly.** Each
  `FunctionRegistry.withAliases(config)` / `new Database(config)` appends the
  same problems to the shared mutable list (339 → 343 → 347). Check once at
  load, or return diagnostics instead of mutating the config.
- [x] **11.12 Latent:** `Regexp` maps chars ≥ 0x100 to NUL (breaks the future
  Unicode text mode); `AttributeTable.define` accepts built-in ids and
  shadowed names (import path); `Database.add` pads nulls up to any dbref
  (`#2000000000` from a corrupt import OOMs).

## 12. Duplication / smells

- [x] **12.1** `BuiltinSupport.checkOneOrTwoArgs` duplicates the
  `isEmpty` + `checkArgRange` pattern; the arity message is built in three
  places and `checkArgRange(…,2,2)` prints `BETWEEN 2 AND 2`.
- [x] **12.2** `landbool`/`lorbool` (`MathFunctions.java:439`) hand-spell
  `list2arr` and live apart from `land`/`lor`; `vdim` re-implements
  `splitList(...).size()`; `elements()` clamps by hand instead of
  `list2arr(list, sep, max)`.
- [x] **12.3** `AttributeFunctions`: `evaluate(ctx, text, LIST_FLAGS,
  ctx.withFrame(ctx.getExecutor(), …))` written out ~10×; `read`/`getEval`/
  `handleDefault` repeat parse → `NO_MATCH` → `checkRead`.
- [x] **12.4** `x != null && x.getType().isGood()` in 6+ places
  (`Locations.isGood` unused, `ObjectFunctions.isGoodDbref` allocates a
  `DbRef`). One helper.
- [x] **12.5** Space-separated dbref-list loop copied 5× (`children`,
  `scanZone`, `lcon`, `lexits`, `xcon`); three `ref`/`NOTHING` helpers.
- [x] **12.6** `getName() == null ? "" : …` 5×; `Boolexp.java:134` misses it
  (`*null`). Default the name to `""`.
- [x] **12.7** `ObjectFunctions.flagList` re-implements
  `AttributeAccess.hasVisibleFlag`.
- [x] **12.8** `StructureFunctions` (`z`/`unload`/`lstructures`/
  `linstances`) read via `getTransientState()`, creating state per object;
  use `findTransientState()`. `ObjectStructures` uses `put` despite promising
  first-add-wins; `removeInstance` NPEs on unknown keys.
- [x] **12.9** `MushConfig`: each honored directive listed in three places
  (`HONORED`, `valueOf`, `set`); `display()` uses a `"?"` sentinel and
  round-trips booleans through strings. One descriptor table.
- [x] **12.10** Dead code: `Value.asDouble`/`asDbRef` + their caches (tests
  only), `MushErrors.MUST_BE_NUMBER`/`NOT_A_DBREF`, `Database.objects()`.
- [x] **12.11** ~16 sites parse list elements via `Value.of(tok).atoi()/aton()`
  (also `Locks.wildMatch`, `TimeFunctions`); use `CNumbers` directly.
  `DynamicFunctionExpression` re-parses raw arguments per evaluation.
- [x] **12.12** `let()` restores variables without try/finally, unlike
  `ulocal`/`localize`.
- [x] **12.13 Stale javadoc:** `MushcodeParser` "stateless, share freely" (holds
  a non-thread-safe LRU); `(BADNAME)` vs actual lowercase; class javadocs of
  `AttributeFunctions`, `ControlFunctions` (says all lazy), `ZoneFunctions`,
  `ObjectMatching` (lock checks "not modeled"), `InfoFunctions`,
  `BuiltinSupport`, `StringFunctions`; `Regexp` "recursive like C's";
  misplaced `translate`/`url_escape` docs; `space` → nonexistent
  `#isStrictInteger`; `before` "plain String#trim"; `capstr`
  "Character#toUpperCase"; `match` "splitList"; orphaned blocks at
  `Locks.java:30`, `ObjectFunctions.java:352`, `AttributeFunctions.java:203`,
  `Database.java:193`; broken links `{@link #EvalFlags.FIGNORE}`,
  `{@link MushcodeParser}` in `FunctionRegistry`.
- [x] **12.14 Member order regressed (cf. 4.4):** constructors/static init
  mid-class in `StringFunctions`/`MathFunctions`, `MAX_LIST_ELEMENTS`
  declared after use, `CommandState` fields scattered between methods.

## 13. Un-Java-esque code

- [x] **13.1** `DbRef` → `record DbRef(int number)`; its `parse` uses
  `Integer.parseInt` (accepts `#+5`, non-ASCII digits) against the CNumbers
  rule.
- [x] **13.2** `ObjectMatching`'s public `int` bit flags → enum/`EnumSet`;
  `exitVisible(…, boolean, boolean, boolean)` boolean trap.
- [x] **13.3** `Boolexp.Parser` is public by accident (nested in an interface).
- [x] **13.4** `FunctionRegistry`: not `final`; `of(Map)` keeps key case but
  `lookup` lowercases (a stub `"Foo"` is unreachable); mutable `HashMap`;
  handler interfaces lack `@FunctionalInterface`.
- [x] **13.5** Old-style `switch` + `throw new AssertionError` in
  `SetFunctions.sortList`/`ListFunctions.itemFunction`; `SetFunctions`
  helpers package-private needlessly.
- [x] **13.6** `LBUF_SIZE_MINUS_ONE` is a `long` (forces casts); 4000/8000
  magic numbers in `ListFunctions`/`SetFunctions`/`RandomFunctions` should
  derive from one `int LBUF_SIZE`.
- [x] **13.7** `CommandState.saveRegisters()` exposes a raw `Value[]`; use an
  opaque snapshot record.
- [x] **13.8** `ExecutionContext.Builder.build()` accepts a missing executor
  (every `%#` then NPEs); `requireNonNull`.
- [x] **13.9** Inline fully-qualified names (`java.util.Comparator`,
  `Objects`, `Arrays`, `regex.Matcher`, `java.time.*`); `InfoFunctions.mayRead`
  switches on `"CA_*"` strings; tri-state `Boolean` in `parseBool`/`boolWord`;
  `BuiltinSupport.isInteger/isNumber/isSpace/appendRepeated` are pure
  forwarders.

## 14. Infrastructure

- [x] **14.1 Config include cycles.** `ConfigLoader.java:62`: depth-limited
  only; a file including itself twice → 2¹⁶ reads (4 s), three times hangs.
  `InvalidPathException` escapes `load()`; `load(Path.of("/"))` NPEs. Track the
  include chain, cap total includes.
- [x] **14.2 CI/build reproducibility.** `image: maven:latest` (JaCoCo 0.8.12
  breaks on newer JDKs; pin `maven:3.9-eclipse-temurin-21`, bump JaCoCo);
  core plugins pinned only in the `bench` profile; `sourceEncoding` unset;
  `MAVEN_CLI_OPTS` unused, stale `-Dhttps.protocols`.
- [x] **14.3 Oracle harness safety.** `OracleClient.sendLine` doesn't reject
  CR/LF (a fixture newline runs an extra command as God); no guard against a
  non-loopback `ORACLE_HOST` (hard-coded passwords, `@admin`/`@wipe`/`@dbck`).
- [x] **14.4 Oracle harness robustness.** Recorder doesn't validate the world
  like the test does (`OracleWorld.build`); `OracleWorldSession.close()` leaks
  the socket if `quit()` throws and drops later failures; no connect timeout;
  reset replies (`@wipe`, `@unlock`, …) unchecked despite the javadoc.
  `GenerateConfigDirectives` fails with a bare `StringIndexOutOfBounds` on
  missing markers.
- [x] **14.5 Tests.** Parser/registry setup copied into 5 test classes;
  `ConfigLoaderTest` lacks include-cycle/depth, `display()`, `text_mode` cases;
  `CompatibilityOracleTest:57` `Paths.get(uri)` breaks on a jar classpath;
  oracle config loaded twice.

## 15. Suggested priority order (follow-up)

**Status 2026-12-21:** everything in 10–14 is done; the 10.4 backstop was
superseded by the crash-and-roll-back decision.

**Status 2026-12-03:** everything in 10–14 is done except the 10.4 backstop. New deliberate
divergences (all in DESIGN.md): regexp step budget, parser and lock-key depth limits, notification
`output_limit` dropping, hard stack/variable caps, per-function-result LBUF cut, zone limit ≤ 0,
import checks in `AttributeTable.define`/`Database.add`, config include limits. The
`parseLoop` benchmark is ~15% slower (re-parse per element now pays for the depth guard and the
`replace_string` LBUF cut); every other `EvalBenchmark` case allocates the same or less.


1. **One resource-budget change** — LBUF cap (10.1, 10.6), notification cap
   (10.2), parse/lock depth guard (10.4, 10.5), regexp step budget (10.3),
   parse-cache size bound (10.7).
2. **Quick behaviour fixes with new corpus cases** — 11.1–11.7.
3. **Config include cycles and CI pinning** (14.1, 14.2).
4. Hard caps for stacks/variables (10.8), player index (10.9), 10.10.
5. Duplication, javadoc and style sweep (12.x, 13.x).

# jmush: Design Document & Implementation Plan

## Context

The user runs a TinyMUSH 3.0-p4-based server (with local "Denver" softcode mods, see
`denver-functions.txt`) that has been live for 27 years, holding ~30,000 objects. It carries a
large softcode base including SQL integration. The goal is a from-scratch Java
re-implementation (`jmush`) that is behaviorally compatible enough that the existing softcode
base keeps working unmodified, while giving the maintainer a modern codebase to fix and extend.
The client-visible experience — including the ability to `@restart` the server without
dropping existing player connections — must be preserved exactly.

Today jmush runs a full copy of the production game: every built-in command and function of vanilla
3.0 except those in "What's left" below and the Tcl ones, the queue, `@restart` behind the relay, saving,
the comsys, `@mail`, SQL and an HTTP API of its own. How the code works is described in
`docs/knowledge`; this file holds the decisions, the plans and the listed divergences from C.

**Verdict: this is a promising, well-scoped rewrite.** Java is a strong fit for the parser,
object model, command dispatch, and SQL layers. Restart-without-disconnecting is solved cleanly
by splitting responsibility between a thin always-up relay process and a freely-restartable
backend (see Decisions) — no low-level fd tricks required. The real cost is the long tail of
~230 commands and ~300 built-in functions (67.5K lines of C in `../tinymush`), many with
undocumented, history-encrusted edge-case behavior that the live softcode silently depends on.
That tail is de-risked by treating the running C server as a compatibility oracle and
differential-testing against it continuously, rather than by reading `eval.c` and hoping.

## Key facts from the reference source (`../tinymush`, 3.0-p4 baseline)

- **Restart mechanism**: `@restart` / `SIGUSR1` → `predicates.c:do_restart()` → dumps db,
  closes logs, shuts down SQL, kills the DNS "slave" helper process, calls
  `db.c:dump_restart_db()` which writes a small `restart.db` recording every connected
  `DESC`'s raw socket file descriptor number plus session metadata, without closing those
  sockets — then calls `execl()` on the same binary. Because the sockets aren't `FD_CLOEXEC`,
  they survive the `exec()`; the new process reattaches `DESC`s to the same fd numbers. Players
  never see a TCP disconnect. (We are not porting this mechanism literally — see Decisions.)
- **Networking**: single-threaded `select()` loop in `bsd.c` (`shovechars`), inline telnet IAC
  handling, `netcommon.c` for implementation-independent parts. A forked `slave` process
  handles blocking reverse-DNS/ident lookups so the main loop never blocks on them.
- **Database**: plain-text flatfile, one object per record, versioned via `F_*`/`V_*` bitflags
  for cross-format import (`db_rw.c`, `dbconvert.c`). TinyMUSH optionally backs attributes with
  GDBM instead of storing them inline — we are not adopting this (see Decisions).
- **SQL integration**: tiny backend-agnostic API (`sql_init`/`sql_query`/`sql_shutdown`) behind
  a compile-time MySQL or mSQL backend, exposed to softcode as a function.
- **Scale of the compatibility surface**: ~231 top-level commands (`command.c`'s
  `command_table[]`), ~300 built-in softcode functions across `functions.c` (6.5K lines) and
  `funceval.c` (5K lines).
- **Codebase variant**: production is 3.0-p4 plus extra local functions not present in
  `../tinymush` (Denver mods and possibly others) — to be identified and reimplemented later;
  `../tinymush` is otherwise a valid compatibility oracle for the base engine.

## Decisions

- **Java 21 LTS.** No reason to stay on Java 8 for a 2026 rewrite. Gives records, pattern
  matching and a modern NIO.

- **Restart = a thin, always-up relay process in front of a restartable backend process.**
  The relay is the only thing holding client TCP sockets: it accepts connections and forwards
  bytes to whichever backend instance is currently active over a local channel (loopback TCP or
  a Unix domain socket), buffering briefly across a backend restart. The backend (parser,
  object model, command dispatch, persistence, SQL) is a plain JVM process with no special
  exec/fd tricks. `@restart` becomes: backend flushes/dumps state and exits cleanly, relay
  detects the disconnect, waits for/launches the new backend, resumes forwarding — the client's
  TCP connection to the relay never drops. This avoids FFM/native syscalls entirely and mirrors
  the role TinyMUSH's own optional `concentrator` process already plays.
  - **Session reassociation**: surviving the TCP layer isn't enough — the new backend must also
    re-learn *who is logged in* on each connection, or players land back at a login prompt
    (C preserves this via `dump_restart_db`'s per-`DESC` metadata). The relay therefore speaks a
    small **framed protocol** on the local channel — not pure byte passthrough: a per-connection
    header (**session key**, client IP/hostname, connect timestamp) followed by framed data plus
    a few control messages. Control frames are needed because raw passthrough can't express the
    difference between "`@boot` this player → close their client TCP" and "backend restarting →
    hold everyone" — so at minimum: DATA, CLOSE (drop the client), RESTART-PENDING (hold and
    buffer). On `@restart`, the backend writes its per-session state (player dbref, connect
    time, command count — the `restart.db` analogue) keyed by session key; the new backend reads
    it and re-binds each session as the relay reconnects it.
  - **Crash semantics**: if the backend dies *without* writing the session-state file (crash,
    not clean `@restart`), the relay holds the TCP connections and reconnects them to the new
    backend as unauthenticated sessions — players land at the login prompt but never lose the
    TCP connection. Defined behavior, deliberately weaker than clean restart.
  - **Telnet IAC ownership**: the **backend** owns telnet protocol handling (IAC negotiation,
    GOAHEAD prompts) in both modes — it must implement it anyway for its direct-telnet dev port,
    and having exactly one implementation avoids drift. The relay stays telnet-agnostic: it
    frames and forwards opaque bytes. (Only exception if ever needed: MCCP compression, which
    would have to live relay-side since it wraps the client-facing stream — decide if/when
    MCCP turns out to be actually used.)
  - **The relay is optional**: the backend listens on **two ports** — a localhost-bound port
    speaking the relay protocol, and a plain-telnet port for development/testing without the
    relay. No sniffing/auto-detection; tests pick the layer they target. Direct connections
    simply don't survive `@restart`, which is correct (that's the relay's whole job).
  - **As built (2026-12-20)**, where it differs from the above: the relay and the server are
    connected by TCP, so they can run in different pods (decided with the user: TCP only, no Unix
    socket), one connection *per client* instead of multiplexing, so a slow client holds up only
    itself. Every connection starts with a handshake in which both sides prove they know a shared
    secret (HMAC-SHA256 over nonces, session key and client address; never optional, also not on
    127.0.0.1). It isn't encrypted: player passwords cross the network between them in plain text,
    as they do over telnet; restrict who can reach the port, and consider TLS if that's not enough.
    Then both sides send frames, DATA, CLOSE and PING. There is no RESTART-PENDING: a connection
    that ends or falls silent without CLOSE *is* the sign to keep the session and connect again,
    which covers restarts, crashes and network failures alike. Both sides count the DATA bytes of a
    session and, after reconnecting, send again what the other hasn't got, so a restart or a network
    failure loses nothing (but what `output_limit` drops for a client that doesn't read). Unlike C,
    unprocessed input and unsent output survive `@restart` too (`RestartState`); the queue and a
    running `@program` don't, as in C. After a crash, changes since the last dump and input already
    handed to the dead server are lost. `SIGTERM` to a server with relayed sessions is an
    `@restart` (C has `SIGUSR1` for that), so a new version can be deployed without disconnecting
    anyone; `@shutdown` is what ends the game. The relay can also run the server (exit status 75
    means start again).

- **Single game-logic thread for all game-state mutation.** Mushcode's semantics implicitly
  assume the original single-threaded execution model (a command/queued action runs to
  completion before another interleaves). Rather than fight this, one thread runs the whole
  game, network I/O included: a `java.nio` `Selector` loop porting `bsd.c`'s `shovechars`
  (decided 2026-12-04 over virtual-thread-per-connection I/O). Per-connection threads would
  only buy blocking-style code; they'd cost cross-thread reads of every piece of connection
  state game code consults (`WHO`, `idle()`, `conn()`, `lwho()`, `@boot`, quotas) and
  racy arrival order -- C's scheduling (per-connection input queues, one command per
  connection per round within its quota, the command queue, then output) would have to be
  rebuilt on the game thread anyway. A selector gives that order, deterministic tests, and a
  `select` timeout that is the next timer/queue event. Consequence: game-state structures
  (attribute cache, object graph, `$command` index, descriptors) are only ever touched by the
  one thread, so plain `HashMap`s are correct and sufficient. (The relay's backend port is one
  more channel on the selector; TLS, if needed, goes in front.)
  SQL calls run (initially) on this same thread, matching the original's blocking behavior
  rather than changing timing semantics softcode may depend on — but the SQL interface is
  defined async-capable from the start, since one slow query freezing every player is the
  single biggest availability wart worth being able to fix post-cutover.
  Note on dumps: the C server does **not** block during database dumps — `fork_and_dump`
  (`bsd.c`) forks so a copy-on-write child serializes while the parent keeps playing. The JVM
  can't fork, so jmush does **copy-then-dump** (since 2026-12-22; pause-and-dump before, whose
  pause of about a second on production-sized data was too long): the game thread copies what
  changed into immutable records, and a background thread writes them (see Persistence).

- **Persistence** (revised 2026-12-06): the in-memory object graph is the only live copy -- every
  read and write during play is in memory, as in C; storage is touched only to load everything
  at startup and at dumps (`dump_interval`, `@dump`, shutdown). No GDBM-style lazy loading
  (whole-database walks, blocking reads on the game thread), no command journal (replay
  ambiguity: side effects aren't safely re-executable).
  - **Behind an abstraction**: a `persist` package of storage-neutral records (objects with their
    attribute values, user attribute definitions, named module sections of typed tables), a
    converter between them and the live model, and a `Store` interface (`load()`, `save(all)`,
    `update(changes)`).
    Core classes and modules never see the storage. Stores: SQLite first (`sqlite-jdbc`), an
    in-memory one for tests; a text-file store or a delta-file store (a base plus per-dump change
    files, for history) can be added later behind the same interface, chosen by a directive.
  - **Change tracking**: every `MushObject` setter marks the object in its database (one bit per
    dbref), and the attribute table its definitions made, changed or deleted; a dump converts only
    what is marked, plus the module sections that differ from the last dump's, and marks it again
    if the dump fails. Deleting a definition also rewrites the objects with values of it: their
    saved values would otherwise be left without one (until 2026-12-22 such a dump couldn't be
    loaded). A test (run over the oracle corpus) checks that no change goes
    unmarked.
  - **No file changes in place**: a dump makes a new file and switches to it atomically. The SQLite
    store copies the last dump (`VACUUM INTO`), applies the changes to the copy, syncs it and
    renames it over the old one, which is kept as the previous generation (`.prev`). A dump
    without changes writes nothing.
  - **Written in the background** (2026-12-22): checkpoints and `@dump` make their records on the
    game thread and write them on another, as C's `fork_dump` child does; one still being
    written puts the next off ("Dumping. Please try again later."). `@restart`, shutdown and
    the crash dump wait for it.
  - **Snapshot format, import/export**: the server reads and writes only its own format. C
    flatfiles are handled by a separate tool (the `jmush-flatfile` Maven module, depending on
    `jmush-core`): import of C 3.0 flatfiles (flattened with C's own `db_unload`) is built in
    Phase 2 and tested on the oracle's database; export to TinyMUSH flatfiles (built 2026-12-20) is
    in the same tool, so the saved state must keep everything such an export needs (stable attribute
    ids: `attrs.h` numbers for built-ins, the flatfile's for imported user attributes).
  - **Module state** goes into named sections of the same dump (consistent across modules; a
    section of a module that isn't loaded is kept and written back unchanged), not C's separate
    `comsys.db`/`mail.db`. A module declares its tables (named, typed, optionally nullable
    columns) storage-neutrally and saves rows of them; it never sees SQL. The SQLite store gives
    each its own SQL table (`<module>_<table>`, e.g. `comsys_channel`), so a dump can be read and
    queried with ordinary SQLite tools; a text store could write one block per table.
- **Compatibility oracle**: a differential-testing harness running the same mushcode
  snippets/command sequences against both the compiled `../tinymush` binary and `jmush`,
  diffing observable output. First-class, early deliverable — reading `eval.c`/`functions.c`
  alone will not surface the undocumented quirks 27 years of live softcode depends on.
  **Nondeterminism handling is part of the harness from day one**, or it drowns in false
  diffs: a normalization layer (mask timestamps and other legitimately-varying output), a
  fixed-seed/shape-assertion convention for `rand`/`shuffle`/`pickrand`-style functions, and
  identical object-graph construction in both servers for tests of traversal functions.
  **List ordering is a compatibility surface, not an artifact**: the live softcode may depend
  on the order `lcon()`/`lexits()`/`lattr()` return (C's contents/exits are linked lists with
  specific insertion semantics), so jmush replicates C's ordering and the oracle compares
  these outputs exactly, not as sets.

- **Attribute compilation cache**: compiled `Expression` trees (and later, compiled Lua
  closures) cached per `(dbref, attribute name, version)`, invalidated on attribute write —
  avoids re-parsing mushcode on every trigger/command invocation. This is foundational
  infrastructure, not an optimization bolted on later, since it also anchors:
  - **`$command:` pattern index** — a per-object cache of compiled matchers for softcode-defined
    commands, built on attribute write, replacing the classic MUSH hot-path cost of re-scanning
    and re-matching raw `$pattern:` attribute text against every typed command.
  - **Built-in command lookup** as a hash map/trie (not linear scan) over the ~230 commands.
  - **Attribute invocation counters** — a `long` counter alongside each cache entry, incremented
    whenever that compiled form executes (via `u()`-call, `$command` match, or plain evaluation).
    Persisted cumulatively across restarts (piggybacking on the snapshot format), this gives
    real usage data — not just a static grep of softcode source — for deciding which
    frequently-invoked softcode attributes are worth promoting to native Java "intrinsic"
    functions. Feeds a future `@stats`-style wizard command and the future status/metrics page.

- **`Value` design**: stays fundamentally one canonical string (matching the C reference, where
  every function call parses string input and formats string output — there is no persistent
  typed value between calls in the real implementation). Construction only via static factories
  (`Value.of(String)`, `Value.ofInt(long)`, `Value.ofDouble(double)`, `Value.ofDbRef(DbRef)`);
  consumption only via accessors (`asString()`, the C-style `atoi()`/`aton()`), never a
  public constructor or exposed field. Because everything routes through this factory/accessor surface, the internal
  representation (single class vs. a future sealed-type union) is fully swappable later without
  touching any of the ~300 function implementations — no need to over-decide this now.
  (2026-12: the strict `asInt()`/`asDouble()`/`asDbRef()` accessors were removed as unused --
  C reads every number leniently.) Strict validation failures are thrown as a
  `MushValueException` and caught/converted to the returned `Value` by the same wrapper that
  already handles arg-count validation — needed because some functions return bespoke error
  text rather than the generic message, and exact error-string text is part of the
  compatibility surface. Error message strings that recur across many functions (e.g. the
  variadic functions' `#-1 TOO FEW ARGUMENTS`) are collected as named constants in one place (a
  small `MushErrors` holder), so there's exactly one spot to get each shared message right and
  verify against the oracle — not applied to genuinely one-off, function-specific messages.
  `MushValueException` disables stack-trace capture (`super(message, null, false, false)`)
  since it signals an expected mushcode-level error condition, not a Java-level bug — nothing
  ever inspects its stack trace, and skipping `fillInStackTrace()` removes the one part of
  Java exceptions that's actually expensive, leaving throw/catch here close to as cheap as a
  plain `return`.

- **Evaluator limits are compatibility surface, modeled in the core (Phase 1a), not bolted on.**
  Two families, both of which 27-year-old softcode can silently depend on:
  - **Output buffer truncation**: C truncates everywhere at `LBUF_SIZE` (8000 bytes —
    `alloc.h`, enforced in `eval.c`'s buffer accumulation and function output). Java's
    unbounded `String`s won't replicate this unless deliberate: jmush enforces the limit at
    the same points C does (function output, substitution expansion, concat accumulation),
    centrally (e.g. in `ConcatExpression`/function-return paths), not scattered ad hoc. The
    limit is **configurable, default 8000** — compatibility mode is the only mode until
    cutover succeeds, but raising it later must not require code changes.
  - **Invocation/recursion limits**: `func_invk_lim`/`func_nest_lim` with C's exact error
    strings (`#-1 FUNCTION RECURSION LIMIT EXCEEDED`, `#-1 FUNCTION INVOCATION LIMIT
    EXCEEDED`, per `eval.c`), checked in `FunctionExpression` evaluation. **Scoping matters
    and is per-command, not per-evaluation**: in C these are `mudstate.func_invk_ctr`/
    `func_nest_lev`, reset once per command in `process_command` and shared across every
    nested `u()`/`eval` within that command — a fresh budget per nested evaluation would
    diverge from softcode that relies on hitting/avoiding the limit. Likewise `%q0-9`
    registers are command-global (`mudstate.global_regs`), shared across nested evaluations
    and *snapshotted into queue entries* by `cque.c` for `@wait`-style delayed execution.
    Consequence for the design: one `ExecutionContext` (or a shared command-scope object it
    references) must be threaded through all nested evaluations of a command, with `%q`
    snapshot/restore semantics for queued entries. (The instruction-budget hook planned for
    future Lua is the same idea; mushcode needs it first.)

- **Built-in functions as annotated, self-registering providers.** A `@MushFunction(name=...,
  minArgs=..., maxArgs=...)` annotation on static methods in per-category provider classes
  (`StringFunctions`, `MathFunctions`, `ObjectFunctions`, ...), mirroring `functions.c`'s
  `FUNCTION()` macro table. A small `FunctionRegistry` reflects over an explicit, hand-maintained
  list of provider classes (not a full classpath scan — no new scanning-library dependency) and
  builds the `Map<String, MushFunction>` the parser already expects, wrapping each function with
  generic arg-count validation and `MushValueException` → mushcode-style `#-1 ...` error
  conversion, so individual function bodies stay free of that boilerplate. Adding function #301
  later means writing one annotated method — no central registration list to edit.
  Annotated methods may be written with **distinct, named `Value` parameters** instead of the
  raw `List<Value>` (e.g. `add(ExecutionContext ctx, Value a, Value b)`), for readability. A
  small family of arity-specific functional interfaces (`MushFunction1`, `MushFunction2`, ...,
  falling back to the list-based `MushFunction` for genuinely variadic functions) is adapted
  to the uniform interface the parser expects via `MethodHandle`/`LambdaMetafactory`-generated
  wrappers built once at registry-build time — not raw `Method.invoke` per call — so the
  natural-parameter style costs nothing at runtime (equivalent to a hand-written direct call
  once JIT-warmed, the same mechanism the JVM already uses for ordinary lambdas/method
  references). The adapter only unpacks positional `Value` arguments; numeric parsing and
  `MushValueException` handling stay inside the function body, keeping error semantics in one
  place.

- **No full application framework (Quarkus/Spring) for the core engine.** The game engine is a
  long-lived, stateful, connection-oriented simulation with a bespoke single-game-thread
  execution model — the opposite of what reactive/microservice frameworks optimize for, and
  telnet handling isn't something such a framework provides anyway. Keep the core as plain Java
  with minimal dependencies (matching the existing minimal `pom.xml`). If a lightweight embedded
  HTTP listener is needed later (REST layer, metrics, status page — see Future considerations),
  reach for something narrow (`com.sun.net.httpserver.HttpServer` or Javalin), not a full
  framework — Quarkus would only pay for itself narrowly, for OpenAPI-doc auto-generation, if
  that specific feature is ever built.

- **Attribute definitions as identity; numbers only for persistence.** C keys every stored
  attribute value by a global attribute *number* (`attrs.h` built-ins, user-defined names from 256
  upward). jmush keys values by the `AttributeDefinition` object itself (identity), with each
  object's values in an insertion-ordered map. That reproduces everything softcode can observe:
  per-object order is C's `al_add` append order (what `lattr()`/`examine` show), renaming a
  definition carries all values along, and deleting a name then re-creating it yields a new
  definition the old values don't belong to -- all as with C's numbers. Plain name-string keys were
  rejected: they diverge from C on rename and on delete-then-recreate. Each definition still
  carries a stable `int id` (`attrs.h`'s number for built-ins, the flatfile's for imported user
  attributes, then a plain counter -- *not* C's allocator, which skips multiples of 128;
  neither reuses numbers, and `@dbclean` only deletes unused names), used only as a persistence/import key (snapshots, the persisted
  invocation counters, future KV stores) and as a debugging bridge to the C server; nothing
  in-memory keys on it and softcode never sees it. Cost: a C-compatible flatfile *export* (wanted later, as an
  external tool) has to assign numbers for attributes created in jmush.

- **Performance: measured, targeted allocation work -- not garbage-free code throughout.** The
  JVM's young-generation GC makes short-lived garbage cheap, and softcode evaluation produces
  mostly that, so jmush keeps straightforward immutable `Value`s and only removes allocation
  where a profile shows it dominating. The JMH suite in `src/bench/java` (`EvalBenchmark`:
  arithmetic, string, `iter`, `u()`, `map`, recursion, `sort`, a mixed snippet and the
  parser; run with `mvn -Pbench test-compile exec:exec -Djmh.args="-prof gc"`) is the regression
  guard, and a JFR allocation profile (`-jvmArgsAppend -XX:StartFlightRecording=...`) finds the
  hotspots. The first pass (2026-11) found about 90% of all allocation in the regex `Matcher`s of
  `Value.aton()`/`atoi()`, which run on almost every number argument. It replaced them with
  hand-written scanners (zero mismatches against the regex versions over 2M random inputs). It
  also removed the capturing lambda and the per-call argument list from `FunctionRegistry`'s
  dispatch, and added shared `Value`s for `""` and the integers -128..1024. A second pass looked
  at the structural paths nearly all softcode goes through, which get special scrutiny because
  their cost multiplies across every command. It found object matching (`ObjectMatching.mungeSpace`, on every
  `u()`/`get()`) compiling a regex per call, now a scan that returns its input unchanged in the
  usual case (again differential-tested over 2M inputs). It also removed the key object from every
  `parseCached` lookup and sized `ConcatExpression`'s builder from its previous result. Results
  (the last column is after both passes):

  | Benchmark | ns/op before → after | bytes/op before → after |
  |---|---|---|
  | arithmetic | 3386 → 1015 | 10760 → 3112 |
  | strings | 240 → 105 | 1064 → 608 |
  | iter (100) | 50577 → 8059 | 169464 → 33360 |
  | ufun | 796 → 163 | 2960 → 640 |
  | map (100) | 7412 → 6966 | 24527 → 18112 |
  | recursion (20) | 9941 → 5400 | 32456 → 11752 |
  | sort (100) | 79084 → 18657 | 237560 → 45100 |
  | mixed | 12382 → 3559 | 31016 → 7920 |
  | parse | 2369 → ~2300 | 6880 → 7128 |

  Object matching by name (`ufunByName`, `u(lib/...)` with lib a neighbor, added with
  `match.c`'s port) costs about 48 B over the dbref form (768 vs 720 B): just the match state
  object, since the list walks are in place and results are objects, not dbrefs to look up again;
  `#n` and `me` skip it entirely. Timing differences at this scale are within run-to-run noise.

  Cases added in the second pass (no "before"): `switch` 26 ns and allocation-free, registers
  (`setq`/`setr`/`%q`) 139 ns / 528 B, `get` 156 ns / 336 B, `fold` over 100 elements
  10.5 µs / 35 KB, `filter` over 100 elements 6.0 µs / 21 KB.

  **Measuring allocation: JIT and forks (2026-12).** The development JDK is Oracle GraalVM 23,
  whose default JIT is Graal, not C2. Graal's partial escape analysis removes more short-lived
  objects than C2 (`map` over 100 elements: ~18-23 KB vs ~36 KB), but whether it removes a given
  per-call object can differ between JVM runs of the same code: `get` and `map` land on one of
  two allocation levels per fork, and unrelated changes shift the odds. C2
  (`-jvmArgsAppend -XX:-UseJVMCICompiler`) is steady across forks. So `EvalBenchmark` runs 3
  forks; compare per-fork figures, and check an allocation change under C2 too before calling it a
  win or a regression. async-profiler's `alloc` mode (`-prof async:libPath=...;event=alloc`)
  attributes allocations reliably where JFR's samples don't; under Graal a reported site can be
  where a virtual object was materialized, not where it was created. Which JIT production uses is
  still open. Removing `parseAttrib`'s `Optional`, duplicate `getInherited` and object-part
  substring, and `findVisibleCode`'s capturing lambda, gave under C2: `get` 648 -> 560 B,
  `ufun` 720 -> 704 B, `ufunByName` 912 -> 816 B, `map` 35880 -> 35720 B.

  **What the parse cache buys (2026-12-04).** Measured by bypassing `parseCached` (Graal, 3 forks,
  per-fork means): `ufun` 209 -> 608 ns (648 -> 1848 B), `ufunByName` 350 -> 849 ns, a 300-character
  formatting attribute (`ufunLarge`) 2.2 -> 9.1 us (2.4 -> 18.6 KB), `recursion` 6.0 -> 38.6 us,
  and the per-element callers worst: `filter` 9.1 -> 43.5 us, `fold` 13.6 -> 46.0 us (100 elements;
  `map`'s smaller attribute 12.8 -> 20.4 us). So parsing is about three quarters of an
  attribute call's cost without the cache; with it, a hit is one hash lookup on a string whose hash
  is cached. Holding the parse on the attribute value instead would save little more than that
  lookup and would multiply by flag sets and parsers -- revisit only with hit rates from real
  softcode (the `$command` index will hold its own parses).

  **Shared dbref values (2026-12-04).** `Value.ofDbRef` returns one shared `#n` per dbref number
  (a table grown by doubling to the highest dbref used); `%#`/`%!`/`%@` use it too. `dbrefs`
  (`num`, `%#`, `%!`, `loc`, `lcon`, `owner`): Graal 920 -> 664 B, about 370 -> 350 ns; C2
  1100 -> 784 B, 473 -> 459 ns; the other cases unchanged. Small, but every object function returns
  through it. Further candidates, for the command layer: parsed lock keys (`Boolexp.parse` per
  check) and compiled regexps (`regmatch` compiles per call).

  **Searches with an eval, wildcard `lattr` (2026-12-27).** A search put each object's dbref into its
  `eval` and parsed that through the parse cache: never a hit, and a search of the whole database
  pushed out all other code. It is now parsed once with `##` as a node (`MushcodeParser.parseBound`),
  or per object without the cache where the text matters. 10,000 objects (scratch program, Graal): one
  test 11-13 -> 1.0 ms, four tests 41 -> 5 ms. `searchEval` (1000 objects, whose texts all fitted the
  old cache): 242 -> 123 us, 307 -> 189 KB. `lattr` with a wildcard looks at the name before the
  access, except where a ControlLock might run softcode: `lattr` (20 of 1020 match) 13.9 -> 7.0 us; with
  100 of 2000 matching the difference was within noise.

  **Whole commands on production's data (2026-12-27).** Two dozen of production's commands, run in
  process on an imported dump and profiled. Warm, most take well under 0.5 ms; `+sheet` (6-13 ms) and
  `+testdice` (8-18 ms, 1000 simulated rolls) stand out. Two costs could be removed. Wildcard `lattr`
  scans were 31% of `+sheet` and 16% of the rest: `MatchingNames` remembers which names match. Parsing
  command text, always afresh until then, was 11% of the rest: `evaluateCommand` caches a text that
  comes again. Over several runs, `+sheet` takes 20-40% less, `+gmnotes` 20-50%, `+who`, `+map`, `+qlist`,
  `+roll` and `+listcash` 25-60%; with all names forgotten before each run (nobody asked lately)
  `+sheet` 10-35% less. JMH `lattr` 7.0 -> 0.6 us (a remembered pattern). Runs differ by 10-20%.
  `+testdice` stays about as it is: its profile is flat, no function above 17%.

  What remains is mostly the expected output itself: result strings, list splitting, `iter()`
  loop frames and the per-element `ExecutionContext` plus argument list of `map`/`fold`/`filter`.
  Those are small, short-lived objects the young generation handles well. Revisit with a profile once commands and
  networking exist, measuring whole commands, not micro-snippets.

- **Text: ISO-8859-1 at the boundaries, C-locale syntax, a configurable text mode (2026-12).**
  Java stores Latin-1-only strings one byte per character anyway (compact strings), so the
  question is semantics, not storage. MUSH *syntax* -- `%`-letters, digits and numbers,
  whitespace (`isspace`: space and codes 9-13), flag/attribute/function names -- is C-locale
  ASCII in every mode (`model.CLocale`); Java's Unicode-aware `Character`/`String` case and
  whitespace methods are not used for it (`"ß".toUpperCase()` is `"SS"`, which made `get(obj/ßx)`
  find an `SSX` attribute). *Text* -- case mapping (`ucstr`/`lcstr`/`capstr`, `%N`), name
  matching (`match.c`, `streq`), the encoding at connections and in the flatfile, and what of a
  typed line reaches the server -- goes through `model.TextRules`, one instance per server from
  the jmush-only `text_mode` directive (`Database.text()`). `compatible` (the default) is
  TinyMUSH: ISO-8859-1 (one byte, one character, lossless), ASCII-only case, and C's input filter
  -- `bsd.c`'s `process_input` keeps only printable ASCII (32-126) of what a connection sends,
  with backspace/DEL editing, so in vanilla 3.0 non-ASCII text can only come from the database
  file (oracle-verified, `text-input-filter.json`; 3.0 has no `chr()`). The oracle harness
  applies the same filter on the jmush side. `unicode` is planned but not built (the directive
  reports it and stays compatible); it still needs decisions on what length means (code points
  or grapheme clusters, and LBUF), case folding in `WildcardMatcher`, collation for
  `comp`/`sort`, and how a database moves between modes without breaking the rollback plan.

- **Optional subsystems are modules** (decided 2026-12-04; comsys is the prototype, later e.g. a
  bboard from a third-party jar). The build is multi-module: `jmush-core` holds the server and the
  module API, and each subsystem is a Maven module depending only on that API (plus core's
  test-jar for the oracle harness), so the compiler enforces the boundary a third party would
  have. A server loads module jars from a plugin directory, each in its own classloader, and
  enables them with `module <name>` lines in netmush.conf (TinyMUSH 3.1's directive; may be
  revisited) -- their order is the order their hooks run, so behaviour is deterministic. C 3.0's
  `have_comsys` stays answerable by `config()`: 0 unless the comsys module is enabled (it
  claims the directive), then the file's value, which can still switch the comsys off.
  A module's C files (`comsys.db`, `mail.db`) are the module's business too (decided
  2026-12-20): it ships a `ModuleFileConverter` (`jmush-flatfile`'s `api` package, a
  `provided` dependency, in a subpackage the server never loads), which the `jmush-flatfile`
  tool finds the way the server finds modules (`ModuleLoader.scan`: class path, then module
  directories' jars), so a third-party module can bring its C data along and the tool depends on
  no module.
  Hooks a module can register (commands, functions, config directives, line interception,
  connect/disconnect, object lifecycle) cost nothing on hot paths when no module uses them.
  Built 2026-12-04 (step 2 of 3): `module` package -- `MushModule`, `ModuleContext`, `Modules`,
  `ModuleLoader`; line, connection and player hooks, and object hooks (`ObjectListener`: destroy,
  a destroyed player's heir -- added with `@destroy`); modules claim config directives (`MushConfig.claim`); per-game state on
  the database. A module's functions can't use `LambdaMetafactory` from another class loader's
  module (no full-privilege lookup there), so they're adapted with `MethodHandleProxies` instead --
  slower per call, which module functions can afford; built-ins keep the fast adapters (EvalBenchmark
  unchanged: `arithmetic` 3168 B, `ufun` 768 B before and after). Not yet: a stable, versioned
  API surface -- modules use jmush's public classes directly for now; module-defined flags and powers
  (deferred until a module needs them -- comsys didn't; the plan: C's enums stay as they are, plus a registry of module definitions and a
  second, lazily created per-object set).
  Step 3 built 2026-12-04: comsys as `jmush-comsys` (`comsys.c`: every command, `cwho()`, the
  alias line handler, LOUD connect/disconnect announcements, new players joining `public_channel`
  / `guests_channel`; `mvn install` copies its jar into `game/modules`, and the dev
  netmush.conf enables it). Its oracle corpus runs with core's harness from the test-jar (a
  subclass naming its corpus directory and assembling games with the module); worlds gained
  `setup` commands (typed on both sides) and oracle-only `playerReset`/`godReset` for state
  outside the object database. Nothing is saved yet (`comsys_database` stays unhonored). With
  `@destroy`/`@dbck` (built 2026-12-04, with `@chown`/`@chownall`), a destroyed object leaves its
  channels and a destroyed player's channels go to its destroyer, through `ObjectListener`.
- **Server logs are jmush's own, not C's** (decided 2026-12-20). TinyMUSH compatibility covers
  what in-game code and players can observe; the log file is neither, so jmush doesn't port
  `log.c`'s format or its `STARTLOG` texts. Logging is SLF4J over Logback (rolling, routing and
  structured output would be a lot of code of our own; the dependency rule allows it). C's log
  classes (`logoptions_nametab`) are `log.LogCategory`s, each a logger `jmush.<name>`; the
  `log` directive still switches them, live (`@admin log`), and `@list logging`/`config()` show
  it as in C. What an entry is about (player, object, location, address) goes in as key-values
  (`GameLog.object`: `Name(#n)`), so `log_options` has no effect and `divert_log` stays unhonored:
  routing is Logback's configuration. `Main` uses the game directory's `logback.xml` if there is
  one, else the bundled `jmush-server-logback.xml`: everything at INFO into `logs/jmush.log`,
  rolled daily (gzipped, 90 days), errors also on the console; `RelayMain` logs to the console
  (`jmush-relay-logback.xml`), and everything else (tests, the flatfile tool) gets the bundled
  `logback.xml`'s console warnings. `@logrotate` answers as C does but leaves rolling to Logback.
  Entries: startup (database, modules, ports, config diagnostics), connections and logins (failed
  ones under `security`), accounting per session, player creation, wizard actions (`@boot`,
  `@toad`, `@newpassword`, `@quota`, `@fixdb`), security (password changes, player renames,
  forbidden sites, refused relays), config changes (`@admin`, `@enable`/`@disable`), shouts,
  kills, dumps, shutdown/restart, and the command categories (all/suspect/bad/keyboard, off by
  default as in C: hot paths check `GameLog.enabled` before building anything).

- **An unexpected failure rolls back to the last checkpoint** (decided 2026-12-20). An exception
  or `Error` escaping a command is a jmush bug, and the command may have stopped half done (an
  object out of one contents list and not yet in the other); keeping that state is the path to
  corrupt data, so nothing after the last checkpoint is kept -- the same choice C makes for a
  fatal signal under `signal_action default` (log and `report()`, broadcast, crash dump,
  restart with the previous database, connections kept). jmush: `Main` writes `<dump>.CRASH`
  for inspection only and logs the last command started; behind a relay the sessions go to the
  next server as after `@restart` (a session survives only if its dbref is still a player of the
  same name, since the rollback may have reused the number; otherwise it's disconnected, as C's
  `load_restart_db` closes it -- C checks only that the dbref is a player) and the process exits 1, so the
  relay restarts it with its back-off -- a failure that recurs at once doesn't spin. Without a
  relay, or with `signal_action exit`, everyone is disconnected. Commands aren't caught one by
  one. The broadcast names no signal ("GAME: Fatal error caught, restarting with previous
  database.").

## Known deliberate divergences

Where jmush intentionally doesn't reproduce the C server, each one documented at its code too.
Mostly these are places where C's behavior is random, a memory-aliasing accident, or global
state that leaks between checks; the rule of thumb is that being more deterministic (e.g. a
stable sort where C's is unstable) is safe to add, while removing determinism isn't.

- **No Tcl.** The `tclclear`, `tcleval`, `tclmodule`, `tclparams` and `tclregs` functions are
  not implemented, and that isn't a divergence: 3.0-p4 has only their declarations and table rows,
  behind a `TCL_INTERP_SUPPORT` that nothing defines (no bodies, no configure option), so no C
  build has them either -- they're `#-1 FUNCTION (...) NOT FOUND` on both. Not to be added
  (maintainer decision 2026-12-03); structured scripting is to come from another embedded
  language, likely Lua (see Future considerations).
- **`sortby()` is stable.** C's `sane_qsort` picks a random pivot, so how it orders elements
  the comparison calls equal varies from run to run; jmush's merge sort keeps their order. Like
  C's, it tolerates inconsistent comparisons (never fails).
- **Ties in object matching** (`no_ambiguous_match` on, and `locate()`'s `X`): C picks one of
  the equally good candidates at random; jmush takes the last one offered.
- **`@hashresize` and `@startslave`** only answer as C does: Java's hash tables grow by themselves,
  and jmush has no host name lookup process.
- **`@shutdown/abort`** writes the crash dump (`jmush.db.CRASH`) where C dumps core, and exits with
  status 1; as in C nothing is saved over the last dump and everyone is disconnected. A supervisor
  (the relay's, the container's) then starts a new server, as after any failure.
- **`flag_name` with too long a name** is refused; C goes on with the memory it has just freed.
- **`NOBLEED` near the end of the buffer**: C's `normal_to_white` leaves out the rest of a color code
  past `LBUF_SIZE`, having written its first two characters; jmush sends the text whole.
- **`@listcommands` lists alphabetically, and `@listcommands <name>` starts each line with
  the name.** C walks its command hash table (hash order) and, for a single command, prints an
  uninitialized pointer where the name goes (garbage or a crash). The corpus only lists single
  names, or nothing.
- **A cron step of 0** (`@cron obj/attr=*/0 * * * *`): C's `parse_cronlist` loops forever
  adding nothing (`i += 0`), hanging the server; jmush sets just the range's first value.
- **NaN in `sort()`** sorts last; C's comparator calls NaN equal to everything.
- **Site rules only see IPv4.** C's site lists are IPv4-only; jmush reads an IPv4-mapped IPv6
  address as its IPv4 address, and no rule matches any other IPv6 connection.
- **A guest prototype that isn't a good object** (`guest_char_num` pointing at garbage) means no
  guests; C would copy whatever memory it points at.
- **Help files are indexed when read.** jmush builds `mkindx`'s index itself when it loads a help
  file (no `.indx` files, no `mkindx` step) and keeps the text in memory; C reads the index at
  startup but the `.txt` at every lookup, so a file edited in between shows text from stale
  positions there. A wildcard `help` lists its matches alphabetically, not in hash order.
  `help` and `wizhelp` also have topics for what jmush adds (`HelpSupplements`: the core, the modules
  and the patches that are on), so wildcard searches list more; the game's own topics win. A
  `helpfile` line naming a built-in command is refused (C repoints the built-in to `do_help`
  with a meaningless file number).
- **TRACE quotes each scan's raw source.** C's trace lines show the text `exec()` was handed,
  after `parse_to` stripped escapes, braces and space runs; jmush shows the source as written
  (`TraceExpression`), so lines with escapes or extra spaces can read differently. Cosmetic by
  maintainer decision (2026-12-05): untraced evaluation stays untouched, as TRACE uses a parse
  of its own (`EvalFlags.trace`).
- **The zone-control depth** (`check_zone`) is counted per check, not in C's
  `mudstate.zone_nest_num`, which some failing paths don't reset. And the walk stops once the
  depth reaches *or passes* `zone_recursion_limit` (C: `==`), so a limit of 0 or less grants
  no zone control instead of recursing around a CONTROL_OK zone cycle until the stack overflows;
  positive limits behave as in C.
- **Imports are checked** where C trusts its own database: `AttributeTable.define` refuses a
  built-in's id, a taken id, and a built-in or alias name; `Database.add` refuses dbrefs above
  `Database.MAX_DBREF` (2^24 - 1) instead of growing the object array to any size.
- **`get()` keeps a readable value** when its permission check evaluates a zone ControlLock with
  an `attr/value` key; C's buffer for the value gets clobbered by the lock's own attribute
  fetch, so it returns `""`.
- **A dynamic function name that fails to resolve** doesn't contaminate the scan of its
  arguments: C carries the failed name's text forward, so `unknownfunc(add(1,2),3)` stays fully
  literal there.
- **`structure()` with an empty default list** gives instances empty defaults. C leaves its
  default array uninitialized there, so its instances start with stale stack memory (the
  oracle shows fragments of earlier hash keys).
- **Config `include`s are bounded.** C follows them without any limit, so a file including
  itself recurses until descriptors or stack run out. `ConfigLoader` refuses an include of a
  file already being read (by real path), nesting past 16 and more than 256 includes in all,
  each reported as `INCLUDE_FAILED`. (A last line without a newline is skipped as C's
  `fgets`/`feof` loop skips it, reported as `IGNORED_LINE` -- matched, not a divergence.)
- **`lvars()`, `lstructures()` and `linstances()` order** is a `HashMap`'s; C's is its hash
  table's bucket order, which changes as the table is resized. Neither is specified, so the
  corpus only checks them sorted.
- **A call to a real function whose arglist never closes** (`cat(a,b`) is left as text with
  its `(`. C evaluates the arguments anyway, and its `parse_to` passes -- the outer one's and
  those of calls inside the arguments -- cut the source text in place at commas, so it prints
  `cat(a` and drops the rest of the input (`cat(setq(0,hi),(x)|%q0` gives `cat(setq(0`).
  Reproducing that means simulating C's buffer mutation; the corpus leaves such cases out.
- **`convtime()` reads local time**, like C's `mktime`. The oracle build reads it as UTC: its
  autoconf `configure` detects no library function on a modern gcc (every `HAVE_*` function
  check fails -- `mktime`, `srandom`, `gettimeofday`, ...), so `timelocal` falls back to
  `compat.c`'s replacement, whose offset comes out 0 (`convtime(time())` there differs from
  `secs()` by the zone offset). Production, built in 2022, most likely has the real `mktime`.
  Rebuilding the oracle with the detected functions would settle it.
- **Resource guards against untrusted softcode** (C has none; its LBUF-bounded input fits its
  stack, Java's frames are bigger): parser nesting (`[...]`, `{...}`, function arguments) past
  `MushcodeParser.MAX_NESTING_DEPTH` (200) is plain text; a lock key nesting parentheses past
  `Boolexp.MAX_DEPTH` (256) doesn't parse (TRUE_BOOLEXP: a typed key is refused, an imported
  stored one would pass, as unparsable stored keys do in C), and a hand-built tree past
  `MAX_TREE_DEPTH` fails; one regexp `exec` gives up with no match after 1,000,000 steps plus 16
  per subject character (C can backtrack exponentially and freeze the game). Same-operator lock
  chains (`a|b|...`, `!!!a`) are handled in loops, so their length is unlimited as in C.
- **`convsecs()` past Java's year range** (about a billion years) is empty; C's `ctime` gives up
  later (past the `int` year range) and the server then crashes on the null result.
- **Notifications past `output_limit`** (per target, bytes) drop the oldest ones, as C's
  `queue_write` does for a connection that can't keep up. With no connection layer yet, all of a
  command's output is still queued when it ends, so jmush behaves like a C client that reads
  nothing during the command; a fast C client loses nothing.
- **Object stacks and x-variables have a hard size cap** (`TransientState.hardLimit`: the
  configured limit, at least 1000), on top of C's drifting `stack_limit`/`variables_limit`
  counters, which softcode still sees. C's drift lets them grow without bound and they outlive
  the command (`iter(lnum(2000),push(##))` leaves 1822 items in C, 1000 here).
- **The LBUF cut of a function's output written after other text** is applied to its finished
  result (cut anywhere, or `safe_str`'s rule for a `[...]` block once the buffer is past
  `LBUF_SIZE - SBUF_SIZE`), where C's function writes its pieces into the shared buffer with
  its own primitives: when the buffer fills inside such a function, the last piece can differ
  (`[repeat(a,7930)][lnum(100)]` ends `25 ` in C, `25 2` here). A constant `{...}` group
  near the end is cut as literal text, where C copies it back with `safe_str`.
- **`ansi()` measures from the start of its own result** (`AnsiFunctions.ansi`; user decision
  2026-12-03): C writes `ansi()`'s output straight into the buffer it's called in and counts its
  limits from that buffer's start -- it gives nothing once the buffer holds more than
  `LBUF_SIZE - 11` characters (name text included), and stops codes and text at `LBUF_SIZE - 5`
  from the buffer's start so its reset still fits. jmush applies `LBUF_SIZE - 5` to `ansi()`'s
  own result, as if it were called at the start of a fresh buffer, and leaves the rest to the
  enclosing output's LBUF cut. So near 8000 characters, after other text, C keeps the reset where
  jmush cuts it (`[repeat(y,10)][ansi(rh,repeat(x,7990))]`), and a padded name
  (`[ansi%q0(r,abc)]` with `%q0` 7986 spaces) gives nothing in C. Modeling it meant tracking C's
  write position through every nested evaluation and function call, which cost function-heavy
  code (`fold`, `iter`, `sort`, recursion) about 2-9%; the difference shows only with colored
  output within a few characters of 8000. The excluded cases are listed in `ansi.json`'s notes.
- **Channels are listed alphabetically** (comsys: `@clist`, and the order of connect and
  disconnect announcements across channels): C walks its channel hash table, whose order depends
  on the table size set at the last startup and on lookup history (an entry found more than 20
  times moves to the front of its bucket) -- deterministic, but arbitrary and liable to change
  on any restart. jmush sorts case-insensitively (ties case-sensitively) instead of porting the
  hash table (maintainer decision 2026-12-04).
- **The last member leaving a channel** (comsys): C's `remove_from_channel` frees the member
  list without rebuilding `connect_who`, which keeps pointing at the freed entry, so the next
  message to the channel reads freed memory (it crashed the oracle in testing). jmush empties
  both, so the channel is simply silent; like C, no "has left" message is sent.
- **`@dbck`'s forward-list cleanup** drops every `#n` word of a `@forwardlist` naming a GOING or
  bad object: jmush reads the list from its text, where C rewrites only the entries it accepted
  when the list was set (refused ones are already gone from C's copy). `@destroy home`, which C
  passes on as the HOME pseudo-dbref (reading memory before its object array), says "I don't see
  that here.".
- **`attr_access`** changes the built-in attribute table, which is one per process (as C's `attr[]`):
  databases sharing a JVM, as tests do, share the change. `flag_access`/`power_access` without a
  permission fail, where C crashes. A `privileged` power in C's second power word is looked up in
  the first one there; jmush checks the power itself.
- **`@program`'s undefined cases**: without a `/` in the attribute, or with an object that doesn't
  match, C tests an attribute number `parse_attrib` never set (the oracle answers "Attribute not
  present on object."); jmush says "No such attribute.". And a connection that LOGOUTs while
  the player has others still in the program keeps C's program pointer at the login screen; jmush
  takes the connection out of it.
- **A lost SQL connection is reconnected.** When the server goes away in the middle of a query,
  C's retry loop tests a pointer to the connection it has just freed: it never reconnects and then
  queries freed memory. jmush reconnects as the code means to (three tries a second apart) and runs
  the query once more, reporting the first error if that fails. Also jmush-only: `sql_timeout`
  (off by default) and `sql_options`; `sql_host` `localhost` is TCP, not libmysqlclient's Unix
  socket, and may carry a `:port`.

## Production patches

Production runs a patched 3.0 build whose source we don't have (see the Phase 0 checklist: 34
local `-D` flags). Its changes are modeled from their descriptions (`denver-functions.txt`), not
from a diff, and each one is switched separately (maintainer decision 2026-12-03):

- **One jmush-only boolean directive per production `-D` flag**, named after the flag in
  lowercase, **default off** -- off is vanilla 3.0, so the oracle (whose config doesn't set them)
  and the corpus run vanilla. They are rows of `MushConfig`'s `Setting` table with a jmush
  description instead of a C catalog entry, like `text_mode`: `describe()` lists them, and
  `config()` reports them (`0`/`1`, as a C `cf_bool`; user decision 2026-12-03), so softcode can
  tell which behaviour a server runs -- deliberately distinguishable from both C builds, where
  the flags are compile-time and `config()` answers `#-1 NO MATCH`. A switch costs nothing when off -- one config read where the patch acts.
- Which flag a described change belongs to is inferred from the names, so each entry says how sure
  that is. Should the patched source ever turn up, each entry gets checked against its diff.
- The switches are `config.ProductionPatch` (one constant per modeled flag; `MushConfig.patchEnabled`).
  A patch that adds functions marks them `@MushFunction(patch = ...)` (bodies in
  `PatchFunctions`); `FunctionRegistry.forConfig` includes them only with the switch on, so with
  it off the name doesn't resolve at all, as on vanilla (`posall(a,b)` stays literal text). A
  patch function may share a vanilla function's name and then replaces it (`BOOLFIX`'s lazy
  `andbool`/`orbool`).
- Where a description leaves a case open, the code's javadoc says *guess* and the entry below
  lists it; cases checked by hand on production (2026-12-03) say *production-verified*. Tests:
  `PatchFunctionsTest` (none of this is oracle-checkable).

Entries:

- **`fix_ansi` (`FIX_ANSI`)** -- `denver-functions.txt`'s "ANSI Function Fix":
  `[ansi(hg,green [ansi(hy,yellow)] green)]` keeps the second "green" green. Production-verified
  2026-12-27 (raw output compared): `ansi()` ends with `ESC[9m` (`Ansi.ANSI_END`) instead of
  `ESC[0m`, and puts its own codes in place of those in its text (nothing, if no letter has a
  code), so each level goes back to its own colors; a `%xn` in the text stays a reset. The code is
  stored in attributes as it is (production's database has 67,000 of them) and seen by softcode
  (`strmatch(ansi(r,x),*9m)`); `edit`, `left` and others that end their result with a reset unless
  the last code was one add it after `ESC[9m` too. It becomes `ESC[0m` when sent
  (`GameServer.queueString`), only as exactly those four characters: `ucstr()`'s `ESC[9M` goes out
  as it is. Guessed: that this comes before NOBLEED's white. Only the name of the flag is assumed.
  Tests: `AnsiTest` (production's answers), `GameServerTest`.
- **`boolfix` (`BOOLFIX`)** -- "Boolean Fix": `andbool`/`orbool` evaluate their arguments in
  order and stop at the deciding one (lazy, like C's `FN_NO_EVAL`; so, like every lazy function,
  they don't pass `[...]`'s `EV_FMAND` into their arguments). Production-verified 2026-12-03.
- **`anyof` (`ANYOF`)** -- `anyof(a,...)`: `or()` over `atoi`, but 0 if any argument is
  negative (the description also says -1: production gives 0). Production-verified: one argument
  and eleven are fine, `1.9` is true. Guess: no arguments is 0.
- **`andbinary`** is documented in `denver-functions.txt` but production doesn't have it (`#-1
  FUNCTION (andbinary) NOT FOUND`), so jmush doesn't either.
- **`strspn` (`STRSPN`)** -- `strspn(match,string[,start])`/`strnspn`: 0-based index of the
  first character in (not in) `match`, counted from the string's start, case-sensitive, else
  -1; a negative start is 0 (production-verified). Guess: ANSI codes count as characters.
- **`posall` (`POSALL`)** -- `posall(target,search[,start])`: every 0-based position,
  space-separated; matches don't overlap (`posall(aaa,aa)` is `0`), an empty search finds
  nothing, a negative start is 0 (production-verified). Guess: ANSI codes count as characters.
- **`matchdelim` (`MATCHDELIM`)** -- `matchdelim(string,open,close[,start[,osep]])`: 0-based
  positions of the first pair that closes (an opener from `open`, the `close` character at the
  same index; only that pair's own characters nest), `%`/`\` escaping. Production-verified: an
  opener that never closes is skipped and the search goes on (`matchdelim(<a<b>,<,>)` is `2 4`,
  while `a(b(c)d)e` finds the outer `1 7`); none closing gives the string's length and `#-1`
  (`a<bcd`: `5 #-1`), no opener at all `#-1 #-1`; escapes work; `open`/`close` of different
  lengths is `#-1 DELIMITER STRINGS MUST BE SAME LENGTH`, a wrong count is its own
  `#-1 FUNCTION (MATCHDELIM) EXPECTS FROM 3 TO 5 ARGUMENTS`. Guess: different kinds don't nest
  inside each other's matching.
- **`itersq` (`ITERSQ`)** -- `itersq(list,body[,sep])`: `iter()` with no output separator.
- **`invokctr` (`INVOKCTR`)** -- `invokctr()`/`recurctr()`: the command's invocation count and
  the nesting level (`func_invk_ctr`/`func_nest_lev`), each counting the call itself; arguments
  are evaluated before their function is entered, so `add(0,add(0,recurctr()))` is 1
  (production-verified).
- **`lattrlimit` (`LATTRLIMIT`)** -- `lattrlimit(obj[/pattern],start[,max])`: a slice of
  `lattr()` (0-based start, max 0 = all). Production-verified: negative start is 0, negative max
  lists nothing, an unmatched object answers as `lattr()`.
- **`crypt_function` (`CRYPT_FUNCTION`)** -- `crypt(string,salt)`: Unix `crypt(3)`, via
  commons-codec's `Crypt` (DES for a two-character salt, `$1$`/`$5$`/`$6$` as glibc).
  Production-verified: a salt under two characters is `#-1 SALT MUST BE TWO CHARACTERS`, one
  `crypt(3)` refuses gives libxcrypt's `*0` (`*1` if the salt starts with `*0`, by libxcrypt's
  rule -- that case untested).
- **`elockstr` (`ELOCKSTR`)** -- `elockstr(object,victim,key)`: `elock()` with the key given as
  text. Production-verified 2026-12-03: the key is read as a *stored* lock (what a lock attribute
  holds: `#n`, attribute keys, operators -- no names), so `me`, `!me`, `*player`, garbage and an
  empty key are all `TRUE_BOOLEXP` and pass everyone (only `#1` and `Sex:zzz*` gave 0); `#-1` if
  the executor doesn't control `object`; the victim is matched noisily; a wrong count is
  `#-1 FUNCTION (ELOCKSTR) EXPECTS 3 ARGUMENTS`. Guesses: an unmatched `object` is
  `#-1 NOT FOUND`, an unmatched victim fails any real key, `PASS_LOCKS` isn't honored.
- **`function_obju` (`FUNCTION_OBJU`)** -- `obju(evaluator,obj/attr,args...)`: the attribute is
  found and read-checked as the caller, then evaluated as `evaluator` under `objeval()`'s rules
  (same owner or a Wizard, never God, else the caller), enactor unchanged, `%q` registers restored
  as `ulocal()`. Production-verified 2026-12-03: all of that, one nesting level like `u()`,
  `#-1 TOO FEW ARGUMENTS` below two arguments, `""` for a missing object or attribute. Guess:
  `evaluator` is matched noisily, as `objeval()` does.
- **`ansi_subst_fix` (`ANSI_SUBST_FIX`)** -- "Modified Substitutions": `%c`/`%C` are color
  codes exactly like `%x`/`%X` (unknown letters and a bare `%c` included), decided at parse time
  (`MushcodeParser(registry, config)`). Production-verified 2026-12-03 -- including that the
  description's "moved to `%-`" didn't happen: `%-` is a plain `-` there, as on vanilla, so the
  current-command substitution is simply gone.
- **`save_invoker` (`SAVE_INVOKER`)** -- `%@`: `Database.invoker()`, one game-wide value. Production-
  verified 2026-12-03: `u()`, `ulocal()`, `get_eval()` and `eval(obj,attr)` set it to their
  caller (the executor making the call, not the enactor) once they've found an attribute they may
  read, before evaluating it, and nothing restores it (`before:#0 I:#51 after:#51`); `obju()`,
  `map()`, `fold()`, `filter()`, `foreach()`, `udefault()`, `edefault()` and `sortby()`
  don't. Calling an `@function` sets it too, after its arguments and before
  the body (production-verified 2026-12-25, for `/priv` ones: a mortal's call was refused by a
  check of `%@` that `#72` passes, with `%@` left at `#72` earlier in the line and by an argument);
  assumed for the others. Guess: it starts as `#0` (C's zeroed `mudstate`). One earlier probe showed `get_eval()`
  on a missing attribute setting it; repeated probes didn't, so that's treated as a fluke. Without
  the switch `%@` is `@`, as on vanilla.
- **`program_function` (`PROGRAM_FUNCTION`)** -- `program(player,obj/attr)`: `@program` with the
  executor as programmer, returning nothing (`SideEffectFunctions`). From the description only,
  not probed on production. Guesses: `#-1 PERMISSION DENIED` where the vanilla side-effect
  functions give it, the calling command's registers, and `:message` after the attribute as in the
  command.
- **The command-side patches** (built 2026-12-21 from the descriptions plus read-only probes of
  production through a mortal's and a wizard's client session -- `think`, `examine`, `@decompile`,
  `@list`, help -- nothing that changes the game; tests in `CommandPatchesTest`,
  `ComsysModuleTest`, `MailModuleTest`):
  - **Hook attributes**: production's `@list attributes` has `COMSYSHOOK MOVEBEFOREHOOK
    MOVEAFTERHOOK` right after `VZ`, each `private` (ODARK), decompiled as `@`-commands -- so
    they're built-ins there (`model.PatchAttributes`, a database's only with its patch on, plus
    their `@`-commands, `command.PatchCommands`). jmush's ids for them (222-224) are its own;
    production numbers them 231-233 (`PatchAttributes.cNumber`, found in production's database on
    2026-12-21: 231 on its `comsys_bug` object, 232/233 on its `movehook` object, each value
    calling the matching `REAL_COMSYSHOOK`/`F.MOVEBEFOREHOOK`/`F.MOVEAFTERHOOK`), which the flatfile
    tool reads and writes. Hooks evaluate the object's own attribute,
    the hook object as executor (production-verified: its `@startup` `setx(ME,%!)` is what its
    hooks read), the result dropped, `%q` restored (`mushcode.AttributeHooks`; the rest guesses).
  - **`movehook` (`MOVEHOOK`)** -- with `movehook_before`/`movehook_after` (jmush rows in the
    `Setting` table; production's `config()` shows both as 17): every `move_object` of a thing or
    player evaluates `MOVEBEFOREHOOK` (`%0` mover, `%1` from, `%2` to) first and
    `MOVEAFTERHOOK` (`%1` to, `%2` from) last, as described. Guesses: around the whole of
    `move_object` (the mover has looked when the after-hook runs), the mover as enactor, and a new
    player's or guest's placement (`Locations.move` directly) isn't hooked.
  - **`comsys_bug` (`COMSYS_BUG`)** -- no boolean switch: production's own directive has that name
    and holds the hook object (`config(comsys_bug)` is 1026 there), so the patch is on when it names
    one (default -1; `ProductionPatch.switched()` is false). Every `com_message` then evaluates
    `COMSYSHOOK` with `%0` the channel and `%1` the line as members get it (production-verified
    from its hook's stored lines: `[Spam] Zim says, "yay!"`, joins, leaves, connects). Production's
    own hook passes `%0`-`%3` on, so the patch may supply two more arguments -- unknown, not given.
    Guesses: after delivery, the speaker as enactor.
  - **`attrib_wildcards` (`ATTRIB_WILDCARDS`)** -- `@attribute/access <pattern>=...` with `*`/`?`
    (which names can't hold) keeps a wildcard attribute in the `AttributeTable` (never saved, as in
    production, where #1 sets them up after each restart); `mkattr` gives a new name matching one
    its flags instead of `user_attr_access`'s; `/setaccess` (a switch only with the patch) also
    gives them to existing matching attributes. Production-verified: `/info ST.*` is `ST.*
    (WILDCARD): hidden no_command wizard`, `/info` of an unused matching name is "No such
    user-named attribute.", existing `ST.` attributes carry exactly the wildcard's flags. Guesses: a
    new wildcard starts with no flags, the first one made wins, `/setaccess` replaces flags, and
    `/rename`/`/delete` don't take wildcards. Production's full list of wildcards couldn't be read
    (`@list user_attributes` is too long for the probe); only `ST.*` is known.
  - **`decompile_db` (`DECOMPILE_DB`)** -- `@decompile/db`: the object as `#n`, no
    `@create`/`@dig`/`@open` line, a given name ignored, attribute patterns as usual, combining with
    `/pretty` "Illegal combination of switches." -- all production-verified.
  - **`pemit_fix` (`PEMIT_FIX`)** -- with `pemit_any_object`, `@pemit/list` and `pemit()` reach
    objects anywhere (production-verified with `pemit_any_object` on: a remote thing, no "You cannot
    do that."; vanilla's `do_pemit_list` never reads `pemit_any`). Guesses: without
    `pemit_any_object` nothing changes, and a far player's page lock still refuses.
  - **`mail_separator` (`MAIL_SEPARATOR`)** -- `@mail/forward` ends the forwarded text with
    `%r` + the 75-dash line + `%r`. The format is a guess: no forwarded mail was at hand and
    sending one wasn't wanted.
  - **`telexit` (`TELEXIT`)** -- `telexit(exit,room)` moves an exit both are controlled (in
    `PatchFunctions`). Production-verified: two arguments exactly, `#-1 NOT FOUND` (no message)
    for `#-1`. Guesses: quiet matching, `#-1 NOT AN EXIT`, `#-1 NOT A ROOM`, `#-1 PERMISSION
    DENIED`, an empty result on success. Production has no help entry for it.
  - **`newbie_channel` (`NEWBIE_CHANNEL`)** -- no boolean switch: on when production's own
    directive `newbie_channel` names a channel (default empty), with `newbie_calias` the alias
    (default `new`, a guess); `config()` shows both to everyone. A new player joins it after
    the public channel, without a title. Production-verified 2026-12-22 with a player created at
    the connect screen (its `comlist`: `new`/Newbie, then `pub`/Public). Guesses: guests and
    robots don't join it, and a new game creates it like the public channel. The "just logged into
    the game for the first time" line on Newbie is not the patch but production's softcode (the
    login notifier on #999, through #438).
- **Not yet modeled**: flags with no description at all (`STRING_MODS`, `FIXVATTRFUCKER`,
  `INV_CONFORMAT`, `RAWSTRING_FIX`, ...).

Registers across typed commands (probed 2026-12-03, no patch): production printed `hi` for
`think [setq(0,hi)]` followed at once by `think %q0`. Vanilla does the same -- only `do_top`
(the queue runner) clears `%q`, so registers live from one typed command to the next until the
queue runs. The oracle harness's pace hides it. **Decided 2026-12-04:** jmush reproduces it by
default (typed commands load and store the queue's global registers; `QueueRunner`, like `do_top`,
clears them every loop); the jmush-only directive `isolated_registers` gives each typed command
fresh registers instead.

## What's left

As of 2026-12-22, checked against C's `command_table`, function table and directive catalog.

Vanilla 3.0:
- **Directives**: `lag_maximum`, `hostnames` (connections show addresses only: no DNS lookups). The
  others jmush ignores are about C's own storage, cache, compression and processes, or are fixed when
  C is built.

Production:
- The patches without a description (see "Production patches").
- The channels and mail (`comsys.db`, `mail.db`) of the live game: the imports are built, the files are
  still to be obtained.
- The cutover itself (Phase 5).

Decisions to make: the `unicode` text mode (what a character's length is, the encoding of the
production SQL database) and telnet extensions (which ones players' clients use).

Planned extensions of jmush's own are under "Future considerations".

## Implementation checklist

How each part was built, in the order of the plan. Notes on a step describe the state when it was
built; `docs/knowledge` describes the code as it is now.

### Phase 0 — Risk spikes (must precede all else)
- [x] (done 2026-12-20: `RestartTest`, and by hand with real processes -- 201 logged-in
      connections through two `@restart`s of about a second each, and a `kill -9`)
      Relay/backend restart spike — accept a client connection, forward to a backend over
      loopback TCP, kill and relaunch the backend, confirm the client TCP connection never
      drops and output resumes cleanly. Includes the framed session-key relay protocol
      (header + DATA/CLOSE/RESTART-PENDING frames) and a minimal session-reassociation
      round-trip, so the "player stays logged in" half of `@restart` is proven, not just the
      TCP half.
- [x] Compatibility oracle setup — get `../tinymush` building and runnable locally, **run
      under the production `netmush.conf`** (not defaults — config gates evaluator limits,
      space compression, and more), build a driver that sends raw command/mushcode input over
      telnet and captures output. Includes the nondeterminism layer from day one: output
      normalization (timestamps etc.), fixed-seed/shape-assertion conventions for random
      functions, identical object-graph setup on both sides for traversal-order tests.
- [x] **Validate that vanilla 3.0-p4 is actually the spec** — settled, and the answer is no.
      Production's in-game `version` (build #206, 2022-02-20) reports 34 local `-D` flags
      (besides the vanilla build options `USE_COMSYS`, `USE_MAIL`, `FLOATING_POINTS`): `ELOCKSTR`,
      `FUNCTION_OBJU`, `ANSI_SUBST_FIX`, `STRING_MODS`, `FIX_ANSI`, `ATTRIB_WILDCARDS`,
      `DECOMPILE_DB`, `SAVE_INVOKER`, `MATCHDELIM`, `INVOKCTR`, `CRYPT_FUNCTION`, `PEMIT_FIX`,
      `ITERSQ`, `COMSYS_BUG`, `MAIL_SEPARATOR`, `STRSPN`, `BOOLFIX`, `LATTRLIMIT`,
      `NEWBIE_CHANNEL`, `INV_CONFORMAT`, `MOVEHOOK`, `PROGRAM_FUNCTION`, `POSALL`, `ANYOF`,
      `FIXVATTRFUCKER`, `FATAL_LOGROTATE`, `LOGIPINFO`, `TELEXIT`, `DISABLE_BLINK`, `LOGTEXT`,
      `SQLRAMLEAKFIX`, `NOPLAYERFWDLIST`, `ACONNECTPORT`, `RAWSTRING_FIX`, `GETMAILMESSAGE_FIX`
      that **do not exist anywhere in our vanilla `../tinymush` checkout** — not inert, the
      `#ifdef`-guarded code itself is absent. This confirms real source patches beyond added
      functions, several touching core string/ANSI/evaluator behavior, not just
      `denver-functions.txt`'s documented additions. The patched source isn't available and isn't
      expected to be, so each patch is modeled from its description and from probes of production
      (see "Production patches"); vanilla `../tinymush` is the oracle for everything else.
- [x] `[...]` inline-eval + full substitution set gap check — done for the context/literal
      subset that's oracle-testable without any functions yet: `[...]` forced evaluation,
      `%n`/`%N` (was wrongly wired to newline; real semantics is invoker name, per
      `eval.c`'s `case 'N'/'n': safe_name(cause,...)`), and the general uppercase-first-letter
      rule (`%N` vs `%n` etc., `eval.c:855`) applied centrally in the parser rather than
      per-substitution. `%q0-9` wired to the existing register array (unit-tested only --
      no `setq()` yet to oracle-diff against). Found and fixed two pre-existing bugs along the
      way: `(`/`{` closing-delimiter handling was off-by-one and failed to advance the parse
      index past the delimiter, corrupting anything parsed after a function call or `{}` group
      (e.g. `f(a)REST` produced garbage); `%r` emitted bare `\r` instead of `\r\n`.
      **Gaps catalogued then** (infrastructure this spike didn't have; all closed since):
      - `%0-9` (command/function args, `cargs` in `eval.c`) is **not** the same thing as
        `%q0-9` (registers, `global_regs`) -- don't conflate them. `%0-9` needs a per-frame
        arg holder pushed by `u()`, which doesn't exist yet, so it's untestable until then.
      - `%#` (enactor/`cause`) and `%!` (executor/`player`) are distinct in C; jmush's single
        `caller` field conflates them (harmless in `think`, where they coincide). Needs an
        executor field once anything other than `think` exists.
      - `%v`/`%=<attr>` (attribute read), `%o/%p/%s/%a` (gender pronouns, need a `SEX`
        attribute), `%l` (location) all need the Phase 2 object/attribute model.
      - `%_` (x-variables) needs a `vars_htab`-equivalent (done: stacks-and-variables batch); `%c` (`curr_cmd`) needs Phase 3
        command dispatch; `%|` needs piped-command output tracking.
      - **`{...}` is not literal-with-braces-stripped-and-no-eval, as jmush currently
        implements it.** Oracle probe of `a{literal %# here}b` returned
        `a{literal #1 here}b` -- braces are *kept* in the output and substitutions still
        evaluate inside; only function-call parsing (the `(` handling) is suppressed
        (`eval.c:552-582`: recurses via `exec()` with `EV_FCHECK` cleared). Brace-stripping
        itself is conditional on the caller's `EV_STRIP` flag, which doesn't exist in jmush at
        all -- `{}` needs the eval-flags model (`EV_STRIP`/`EV_FCHECK`/`EV_NO_COMPRESS`/...)
        before it can be fixed correctly, which is real Phase 1a scope ("full `eval.c`
        semantics"), not this gap-check. The already-present-but-dormant `functionViable`
        field in `MushcodeParser` was evidently meant for exactly the FCHECK-suppression half
        of this.

### Phase 1a — Evaluator core + object-independent functions
- [x] Extend `MushcodeParser`/`Expression` to full `eval.c` semantics (substitutions, `[...]`,
      `%q0-9` registers, iteration state).
      **Progress so far**: added `EvalFlags` (`functionCheck`/`strip`/`compressSpaces`,
      modeling `EV_FCHECK`/`EV_STRIP`/absence-of-`EV_NO_COMPRESS`), threaded through
      `parse()`, replacing the old dead `functionViable` field. Fixed `{...}` to match real
      semantics (braces kept unless `EV_STRIP`, substitutions still evaluate inside, function
      calls suppressed -- oracle-verified) and fixed leading/trailing space handling: spaces
      at the very start/end of a parsed string are fully removed, not merely compressed to
      one (`eval.c:444` inits `at_space=1`; `eval.c:1123-1131` deletes the last written char
      if still `at_space` at the end) -- also oracle-verified, including combined with `[...]`
      substitutions. Also fixed a latent bug found along the way: `lastWasSpace` was only
      ever set `true`, never reset on non-space content, so a space immediately after a
      substitution/bracket was wrongly treated as a compression duplicate (e.g.
      `"a{literal %# here}b"` lost the space before "here"). Not modeled: `EV_FMAND` (needs
      the `Value` error-message system), `EV_NO_LOCATION` (needs `%l`), `EV_EVAL`/`EV_TOP`/
      `EV_NOTRACE`/`EV_STRIP_TS`/`EV_STRIP_LS`/`EV_STRIP_ESC`/`EV_STRIP_AROUND` (narrower
      call-site concerns, not general parse-time semantics, deferred until something needs
      them). Also left unverified: escaped-space interaction with the trailing-strip rule
      (`'a\ '` appeared to lose its escaped trailing space via the oracle, contradicting a
      literal reading of `eval.c`'s escape handling -- plausibly `think`-command-line
      trimming rather than evaluator behavior; not chased further, low real-world impact).
      Added `%v<A-Z>` (`AttributeExpression`, reads the caller's `V<letter>` attribute off
      `MushObject`'s existing flat attribute map, e.g. `%va` -> attribute `VA`) -- along the
      way, oracle-probing found `%v`/`%q` share an `eval.c` misfeature where the character
      right after the type letter is *always* consumed if present, even when it isn't a
      valid letter/digit (e.g. `"a%qzb"` -> `"ab"`, not `"azb"`); fixed `%q`'s existing
      implementation to match (previously it only consumed on a valid digit, a latent bug --
      no prior test exercised the invalid-char case). Both oracle-verified. Still not
      modeled: `%!` (executor dbref) and `%0`-`%9` (command-argument substitution) are
      parseable in principle but not usefully implementable yet -- jmush's `ExecutionContext`
      has no invoker/executor split and no command-dispatch/wildcard-match infrastructure to
      populate them, so either would just duplicate `%#` or always resolve empty; deferred
      until that infrastructure exists. `%x`/`%X` (ANSI color) turned out to be ambiguous to
      verify (since done, see the ANSI item: the harness now strips on delivery, and `ansi.json`
      records as a player with the `ANSI` flag): `eval.c` always emits raw escape codes when `mudconf.ansi_colors` is on, but the
      test oracle's connected player lacks the ANSI object flag, so the *delivered* output is
      stripped downstream in `notify()`, not in `exec()` -- can't oracle-diff the "on" case
      through the current `think`-based harness, and stripping arguably belongs to a future
      output/connection layer, not `Expression` evaluation; deferred. `%l`/`%L` (location),
      `%o`/`%p`/`%s`/`%a` (pronouns, need a `SEX`-attribute-driven gender lookup), `%=`
      (generic attribute get with permission checks), and `%_` (x-variables, need a global
      var table with no way to populate it yet -- since done, see Phase 1b) all need object-graph/attribute-model
      features DESIGN.md already schedules later (full attribute model, permissions) --
      deferred rather than building on a flat attribute map known to be replaced.
- [x] Add `Value.asInt()`/`asDouble()`/`asDbRef()` (each with a default and a
      custom-error-message overload, throwing `MushValueException`) and `ofInt`/`ofDouble`/
      `ofDbRef` factories, matching TinyMUSH's exact numeric formatting/error-string
      conventions. Collect frequently-recurring error strings as named constants
      (`MushErrors`). Added a minimal `DbRef` value type (none existed). `ofDouble`'s
      canonical-string formatting replicates `functions.c`'s `fval()` exactly (`%.6f`, strip
      trailing fractional zeros and a then-dangling `.`, normalize `-0`->`0`) --
      oracle-verified via `add(x,0)` for several values (`100`, `100.5`, `120`,
      `1.123456789`->`1.123457`, `-0.0000001`->`0`, `0.1+0.2`->`0.3`). Does *not* replicate
      `fp_check_weird()`'s bit-level denormal handling, only the observable NaN/Infinity/-0
      cases. **`MushErrors`'s three messages are unverified placeholders**: vanilla 3.0-p4's
      `add()`/`sub()` use `aton()` (plain `atoi`/`atof`), which silently coerces bad input to
      `0` rather than erroring -- there's no directly-observed canonical `#-1 ARGUMENT MUST
      BE ...`/`#-1 NO SUCH OBJECT`-style string in the reference source for strict
      validation. Confirm/replace once a real ported function actually validates strictly,
      oracle-tested.
- [x] **Nested evaluation (`u()` and friends)** -- agreed plan, in order, each step
      oracle-verified and committed separately:
      1. [x] Split evaluation state (review item 8.1): `ExecutionContext` is one evaluation
         (executor `%!`, enactor `%#`, arguments `%0`-`%9`, as `exec(player, cause, cargs)`),
         `CommandState` what's global to a command (registers, `iter()` loop stack); nested
         evaluations share it via `withFrame`. 3.0 has no caller (`%@`).
      2. [x] `func_invk_lim`/`func_nest_lim` (2500/50, exact messages) counted in
         `CommandState`, checked once in `FunctionRegistry`'s wrapper after the argument-count
         check; exceeding doesn't abort (every later call fails, text and partial loop output
         survive -- oracle-verified), and `iter()` stops looping at the limit as C's loops do.
         The recursion limit is JVM-tested only until `u()` exists: reaching 50 levels inline
         needs more than 33 nested parentheses, which hits `parse_to`'s limit (below) first.
      3. [x] Attribute model (pulled ahead of `u()` so it's built on the real lookup path; see
         the "attribute definitions as identity" decision): `BuiltinAttributes` generated from
         `db.c`/`attrs.h` (159 entries), `AttributeTable` (`atr_str`/`mkattr` name rules,
         31-char truncation, delete/rename semantics), `AttributeValue` (text, explicit owner,
         instance flags), objects with type/owner/parent and insertion-ordered values, a minimal
         `Database`, and `AttributeAccess` porting `atr_get`/`atr_pget` (10-level parent
         walk, `AF_PRIVATE` both ways, the inherited-value-takes-the-child's-owner quirk) and
         `See_attr`/`See_attr_explicit`/`check_read_perms`. `nearby()` and zone control locks
         are stubbed false, `read_rem_desc` fixed off. `%v<letter>` now reads with inheritance,
         as eval.c's `atr_pget` does. JVM-unit-tested; oracle coverage comes with step 4.
      4. [x] Oracle harness: corpus files declare a `world` (players/things with owners, flags,
         parents, attributes) built identically on both sides, cases run `as` a world player,
         and `<<key>>` placeholders replace run-dependent dbrefs in inputs and outputs. Oracle
         side: fresh things per file, cleaned up with `@destroy` + `@dbck`; persistent, reset
         test players; #1 untouched; every setup reply checked. First user: `%v` inheritance
         through a player's parent chain (`world-variable-attributes.json`). Oracle coverage
         of permissions and attribute order needs `get`/`xget`/`lattr`, first in step 5.
      5. [x] `get`, `xget`, `lattr` (with `ObjectMatching`: `me`, `#dbref`, `*player`), then
         `u`, `ulocal`, `v`, `eval`, `get_eval`, `map`, `filter`, `filterbool`, `fold`,
         `foreach`, `default`/`edefault`/`udefault`, all oracle-verified against worlds
         (`world-get-lattr.json`, `world-ufun.json`): permissions, inheritance, C's per-object
         attribute order (`lattr` gives `A C B` after setting B, A, C, clearing and re-setting
         B, then changing A), and the 50-level recursion limit (a self-calling attribute yields
         49 `x`s, then the error). Attribute text is parsed through `parseCached`. `sortby`, `objeval`,
         `subeval`, `@function` and name-based object matching came later.
- [ ] ANSI-aware string handling. **Step 1 done** (`ansi.json`, 201 cases, most of them run as
      a world player with the `ANSI` flag so the raw codes are recorded): `mushcode.Ansi` (C's
      `ansi_chartab`/`ansi_nchartab`, `strip_ansi`, an allocation-free visible length);
      `%x`/`%X` (`expressions.AnsiExpression`, reading `ansi_colors` at evaluation time:
      without a letter nothing, an unknown letter copied, uppercased by `%X`) and `exec()`'s
      closing reset, decided at parse time per scan (each `[...]`, `{...}`, function argument
      and evaluated attribute is its own scan; the reset follows the trailing-space deletion,
      and an `EV_FMAND` failure's error, which ends its scan); `ansi()`/`stripansi()`
      (`AnsiFunctions`); visible-length measuring in `strlen`, `ljust`, `rjust`, `center`,
      `pos` (only the haystack is stripped, positions count visible characters, a needle with
      codes is never found) and `lpos`; the `ansi_colors` directive; `parse_to`'s ESC-`[` rule
      (in `StringUtils.parseTo` since the parser-closers change, now oracle-verified: a register
      holding `[cat(<ESC>[31m,x)]` evaluated by `s()` splits at the comma). The oracle harness
      strips jmush's output the way `queue_string` does for a viewer without `ANSI`.
      `ansi()` stops codes and text at `LBUF_SIZE - 5` of its own result, so its reset always
      fits; C counts that from the enclosing buffer's start (a listed divergence).
      **Step 2 done** (`ansi-cutting.json`, 152 cases): `mid`, `left`, `right`, `delete`
      (`Ansi.copyVisible`: visible characters counted, every code met copied whole up to the
      next `m` -- `ANSI_END`, not `strip_ansi`'s next-letter rule -- even inside the removed
      part, a reset unless the last code was `ESC[0m`; codes after the last counted character
      are dropped), `strtrunc` and the new `columns` (`Ansi.truncate`: the next-letter rule, a
      reset after any code), `translate` (`ansi_numtab`, a literal port of `translate_string`
      including its in-place NUL writes, which can end the translation early) and `edit`
      (`edit_string`/`replace_string_ansi`: trailing resets cut off `from`/`to`, codes in
      `src` copied whole so a match can't start inside one unless `from` starts with an
      `ESC`). Every helper checks for an `ESC` first and keeps the plain path unchanged.
      Codes the two rules read differently are built with `before(ansi(r,x),\[)` (a bare
      `ESC`). Found on the way: `delete`'s range end is C's `int` sum, so
      `delete(abcdef,1,2147483647)` deletes nothing; `columns` evaluates its list (and a
      separator longer than one character) a second time. `NOBLEED`'s
      `normal_to_white` is applied on delivery (`GameServer.queueString`). Production's `FIX_ANSI`
      and `ANSI_SUBST_FIX` are switches (see Production patches).
- [x] Enforce the LBUF output-truncation limit (configurable, default 8000 bytes) centrally at
      the same points C enforces it (function output, substitution expansion, concat
      accumulation), verified against the oracle with over-limit softcode.
- [x] Implement `func_invk_lim`/`func_nest_lim` invocation/recursion limits with C's exact
      error strings — **per-command scope** shared across nested evaluations (see Decisions),
      with `%q0-9` registers likewise command-global and snapshot/restorable for queueing.
- [x] Port `wild.c` wildcard/regex matching semantics (case-insensitivity rules, `*`-group
      capture into `%0`-`%9`, regexp mode) with oracle tests — used by `switch()`, `match()`,
      `lattr()` patterns, and later by the Phase 3 `$command` index.
- [ ] **Started** (`config` package; see docs/knowledge/server/configuration.md): `ConfigLoader` reads `netmush.conf` with
      includes; `MushConfig` honors read_remote_name/desc, public_flags, lattr_default_oldstyle,
      the function/parent limits and flag/attr/function aliases, with per-value source
      locations; every other directive is classified against a generated catalog of all 225 C
      directives (NOT_HONORED vs. UNKNOWN), and `describe()` summarizes it. The oracle's own
      conf files are copied into test resources, so the corpus runs under the oracle's config.
      The directives still ignored are listed in "What's left".
      Configuration layer compatible with `netmush.conf` directives (`conf.c` equivalent) —
      hundreds of `mudconf` options gate behavior softcode depends on (limits, master room,
      zones, space compression, queue/money settings). At minimum: parse the production conf
      file and expose typed access; individual options get honored as their subsystems land.
- [ ] Invocation counters per attribute (the compiled-code cache is built: `MushcodeParser.parseCached`).
- [x] Stand up the `@MushFunction` annotation + `FunctionRegistry`, including the
      arity-specific functional interfaces (`MushFunction1`, `MushFunction2`, ...) and
      `MethodHandle`/`LambdaMetafactory`-based adapter generation for distinct-parameter
      function signatures. The pre-existing raw functional interface (previously named
      `MushFunction`) was renamed to `MushFunctionHandler` to free up `@MushFunction` for the
      annotation, per the spec's naming. `FunctionRegistry` handles two method shapes:
      `(ExecutionContext, Value, Value, ...)` for fixed-arity functions (adapted via
      `MushFunctionN` + `LambdaMetafactory`) and `(ExecutionContext, List<Value>)` for
      variadic ones (adapted directly to `MushFunctionHandler`, since the shapes already
      match). Wraps every function with generic min/max arg-count validation and
      `MushValueException` -> `Value` conversion. First three real functions ported as a
      proof of the whole pipeline: `add()` (variadic), `sub()` (2-arg), `abs()` (1-arg) --
      all use the new `Value.aton()` lenient parser (not the strict `asDouble()`), oracle
      -verified including the atof-style leniency (`add(12abc,3)` -> `15`,
      `add(abc,3)` -> `3`). For fixed-arity methods, `FunctionRegistry` derives `minArgs`/
      `maxArgs` from the parameter count instead of trusting the annotation to restate it
      (annotation's values are only consulted for the variadic shape) -- removes a spot
      where the two could silently drift out of sync. Also split the grab-bag
      `mushcode.expressions` package: it now holds only actual `Expression` tree-node
      types; the registration machinery (`MushFunction`, `MushFunctionHandler`,
      `MushFunctionN`, `FunctionRegistry`) moved to `mushcode.functions`, and the provider
      classes (`MathFunctions`, `ObjectFunctions`) moved to `mushcode.functions.builtin`,
      leaving room for it to grow to the ~300-function scale without conflating three
      different concerns in one package.
- [x] Port string/math/list functions that don't touch the object graph, each verified against
      the oracle.
      **Done so far** (all oracle-verified; see the corpus files and `functions/builtin/`):
      arithmetic/rounding/transcendental/bitwise -- `add`, `sub`, `mul`, `div`, `fdiv`,
      `mod`, `abs`, `inc`, `dec`, `sign`, `min`, `max`, `trunc`, `floor`, `ceil`, `round`,
      `sqrt`, `power`, `exp`, `ln`, `log`, `sin`/`cos`/`tan`/`asin`/`acos`/`atan`, `pi`,
      `e`, `dist2d`, `dist3d`, `shl`, `shr`, `band`, `bor`, `bnand`; comparisons -- `eq`,
      `neq`, `gt`, `gte`, `lt`, `lte`; boolean -- `and`/`or`/`xor`/`not` (`atoi`),
      `andbool`/`orbool`/`xorbool`/`notbool`/`t` (`xlate`); string -- `cat`, `strlen`,
      `lcstr`/`ucstr`/`capstr`, `left`/`right`/`mid`, `trim`, `ljust`/`rjust`/`center`,
      `before`/`after`, `repeat`, `space`, `strmatch`; list -- `words`, `first`, `rest`,
      `last`, `match`, `extract`, `index`, `revwords`, `member`, `grab`, `wordpos`, `elements`,
      `ldelete`, `replace`, `insert`, `remove`, `splice`, `squish`, `lnum`; sort/set -- `sort`,
      `setunion`, `setinter`, `setdiff`; more string -- `comp`, `streq`, `pos`, `lpos`,
      `alphamax`, `alphamin`, `delete`, `edit`, `strcat`, `strtrunc`, `chomp`, `translate`,
      `escape`, `secure`, `reverse`, `html_escape`, `url_escape`, `url_unescape`, `isnum`,
      `isword`; list arithmetic -- `ladd`, `lmax`, `lmin`, `land`, `lor`, `matchall`; info --
      `version` (hardcoded to the oracle build's string until the config layer exists); registers -- `setq`, `setr`; control --
      `switch`, `ifelse`, `iter`. The registry replicates `eval.c`'s dispatch order
      (evaluate arguments, collapse a lone empty argument for `nargs == 0` functions, then
      check the count) and both arity-message styles (`@MushFunction.arityMessage`); the
      `fval()`/`printf("%.Nf")` rounding is exact-binary half-even (`Value.formatFixed`).
      `left`/`right`/`mid` count visible characters since ANSI step 2 (see the ANSI item below).
      Function calls are capped at `eval.c`'s `NFARGS` (30)
      arguments, the 30th taking the rest of the span with its commas
      (`MushcodeParser.MAX_FUNCTION_ARGS`; oracle: `cat(1,...,33)` ends `... 29 30,31,32,33`,
      and a `switch()` with more than 14 case pairs silently turns the overflow into its
      default). ANSI handling in `pos`/`lpos` came with ANSI step 1; `delete`/`strtrunc`/`translate`/`edit`'s
      with step 2 of the ANSI item. **`parse_to` nesting limit** (modeled since the parser-closers change): C's argument
      scanner tracks nested `(`/`[` on a 32-entry stack and silently stops pushing past it, so
      more than ~33 nested calls get mis-split (`add(1,add(1,...))` 34 deep is `1)`);
      `StringUtils.parseTo` keeps the same stack. It bounds call/bracket nesting in the parser,
      though not `{...}` groups.
      **Sort order caveats** (see `SetFunctions`): equal keys
      (`1`/`01`/`+1` in numeric mode) keep input order via the stable `List.sort`, matching
      the oracle's glibc 2.39 `qsort` (a stable merge sort) -- but glibc doesn't guarantee
      stability across versions, so check against production's glibc. Float sorting puts NaN
      last, a **deliberate divergence**: C's comparator calls NaN equal to everything, so its
      output there is a merge-order artifact (oracle `sort(nan 2 1 nan 0,f)` is `nan 1 2 nan
      0`, jmush `0 1 2 nan nan`); that case is excluded from the corpus and noted in its file.
      The rest of `functions.c`'s table came with the later batches.

### Phase 2 — Object model & persistence
- [x] Extend `MushObject`/`Flag`/`Power` into a full object graph: rooms/exits/players,
      attribute inheritance (`@parent` chains), zones, locks (`boolexp.c` equivalent) — check
      `db.h`/`object.c` for exact structure. Contents/exits lists must replicate C's insertion
      -order semantics (softcode may depend on `lcon()`/`lexits()` ordering).
- [x] Full attribute model — richer than a name→string map: each attribute is a numbered
      entry carrying **(name/number, owner, `AF_*` flags, text)**, with the fixed built-in
      attribute table (`attrs.h`) plus the user-defined attribute name table (`vattr.c`
      equivalent). Attribute flags change real behavior (`AF_PRIVATE` alters `@parent`
      inheritance; `AF_REGEXP`/`AF_NOPROG` alter `$command` scanning) and owner/flags are
      encoded inline in the flatfile — required for both correct db import and correct
      inheritance/matching.
- [x] Persistence interface + in-memory graph + snapshot dump/load (built 2026-12-06, see the
      Persistence decision): `persist` records, `Store`, `SqliteStore` (new file + atomic rename,
      `.prev` kept), change marks on `MushObject`'s setters (checked over the whole command
      corpus), module sections, `@dump`/`@shutdown`, checkpoints (`dump_interval`), crash dumps.
      Written in the background since 2026-12-22: on production's dump (15,316 objects, 627,900
      values, 115,000 attribute names, 83 MB) a checkpoint had stopped the game for 0.7-1.2 s;
      now 200 changed objects stop it for 5-15 ms while the file takes 0.4-0.6 s.
- [x] `jmush-flatfile` import (built 2026-12-06): C 3.0 flatfiles (`db_read`'s `+T` format, as
      `dbconvert <gdbm> x` flattens a GDBM database) into a new jmush dump. Tested on the oracle's
      database: a jmush server on the import answered every object's fields, lock and attributes
      as the oracle did. `comsys.db` import into the comsys section (built 2026-12-06, checked
      against the oracle's channels, aliases, titles and locks). `mail.db` import into the mail
      section (built 2026-12-06: every version C's `load_mail` reads, plus the mail aliases;
      tested on the oracle's own `mail.db`). Export back to TinyMUSH 3.0 (built 2026-12-20):
      `db_write`'s flatfile, `save_comsys`'s `comsys.db`, `dump_mail`'s `mail.db`; the oracle's
      database round-trips byte for byte except `-R` (record players, not kept: 0) and `+N` (the
      next attribute number: jmush's own).
- [x] Live-database import path: the production server likely stores attributes in GDBM, not
      inline — the C server's own `dbconvert` flattens it to a pure flatfile first, so jmush
      never reads GDBM (done for the oracle's database).
- [ ] Confirm/handle live database text encoding (likely Latin-1 or 8-bit ASCII, not UTF-8):
      read and write the flatfile with `TextRules.charset()` (ISO-8859-1 in compatible mode).
      Check whether production's local patches let 8-bit input through (vanilla 3.0's
      `process_input` drops it, see the text decision).
- [ ] Invocation-counter persistence riding along with the snapshot.

### Milestone 0 — Walking skeleton (minimal connectable demo)
Goal: connect, create a character, log into a single Limbo room, `look`, `say`, quit — built on
the *real* evaluator (Phase 1a) and *real* object model/persistence (Phase 2), not a throwaway
stand-in, so nothing here gets rewritten later. Deliberately narrow on breadth: only the
handful of commands needed for a minimal experience, not the full command table.
- [x] Minimal backend connection handling (built 2026-12-04, before the relay and persistence,
      at the maintainer's request so commands can be tried by hand): `net.GameServer`, the
      selector loop (`shovechars`, `process_commands` with quotas, `do_command`,
      `check_connect`/`parse_connect`, `announce_connect`/`_disconnect`, `shutdownsock`,
      `dump_users`), `net.Descriptor` (`process_input`/`queue_write`/`process_output`),
      `net.TextFiles` (`fcache`), `model.Players` (`create_player`, `check_pass` with
      `crypt(pw, "XX")`, `db_make_minimal`), the logged-out commands (`QUIT`, `LOGOUT`, `WHO`,
      `DOING`, `SESSION`, `OUTPUTPREFIX`/`OUTPUTSUFFIX`, `PUEBLOCLIENT`) and their connected forms, and `Main`
      (`mvn -Prun compile exec:exec`, `game/`). The plain-telnet dev port: no relay yet; the
      database is saved since Phase 2's persistence (a new game is Wizard/`potrzebie`). Built later:
      `look` after connecting, `@aconnect`, the queue and timers (idle timeouts), guests, site
      lists, `Last connect was from...` (`record_login`), mail, `INFO`, `@doing`, Pueblo's markup in `look`. Pueblo (3.0's `PUEBLO_SUPPORT`, which the oracle build has): the greeting, `PUEBLOCLIENT` (`pueblo_message`, `html_connect_file`, the HTML flag while connected), `<pre>` around WHO, `raw_notify_html` without a line ending -- oracle-checked by hand.
- [x] A handful of hardcoded command handlers: `create <name> <password>`, `connect <name>
      <password>`, `look`, `say <message>`, `quit` — using the real `MushObject`/room/player
      model from Phase 2 and the real evaluator from Phase 1a for attribute text (e.g. `@desc`).
- [x] Outbound fan-out: `raw_notify` -- the server is the command processor's
      `CommandState.Sink`, queueing each message on the target's connections as it's made.
- [x] End-to-end manual test: telnet in, create a character, log in, `look`, `say`, see it from
      a second connection, `quit`.

### Phase 1b — Object-dependent functions
- [x] **Location-free part done** (`world-object-functions.json`, 131 cases): `name`, `fullname`,
      `num`, `type`, `hastype`, `isdbref`, `owner`, `parent`, `lparent`, `children`, `flags`,
      `hasflag`, `andflags`, `orflags`, `haspower`, `hasattr`, `hasattrp`, `controls`, `visible`,
      with C's noisy-match notifications, flag-table order/visibility, and `@chown`'s HALT side
      effect mirrored in test worlds.
- [x] **Locations and contents (batch E)**, in four steps:
  - [x] Step 1 (`world-locations.json`, 269 cases): C's location fields and linked lists on
        `MushObject`, `Locations` (`DOLIST`, `where_is`/`where_room`/`nearby`,
        `move_object`), `locatable`/`exit_visible`, the real `nearby()` (no longer stubbed),
        `notify_recursion_limit`, and `loc`/`where`/`rloc`/`room`/`con`/`lcon`/`next`/`home`/
        `nearby`. Test worlds gained rooms, `location` and `home`, with the oracle's real
        placement (Limbo, God's inventory) mirrored.
  - [x] Step 2 (`world-exits.json`, 280 cases): exits -- `exit`, `lexits` (parent levels,
        `exit_visible`'s `VE_LOC_XAM`/`VE_LOC_DARK`/`VE_BASE_DARK`), `next` along exits, exit
        homes. Test worlds gained `exits` (source, destination), opened with `@open` by God
        from inside each source (exits can't be teleported).
  - [x] Step 3 (`world-matching.json`, 175 cases): the rest of `match.c` -- `here`,
        neighbors, possessions, exits with `;` aliases (carried and through parents),
        `string_match` prefixes, confidence levels, `*player` connected-prefix lookup,
        ambiguity (`no_ambiguous_match`, deterministic where C is random); all world corpora
        re-verified unchanged. Test worlds can name objects. Player aliases (`@alias`) and lock
        checks (`init_match_check_keys`) are still to come.
  - [x] Step 4 (`world-locate.json`, 92 cases): `locate()` (looker under `match_controlled`
        unless See_All; all search letters and modifiers; `L` via `could_doit`'s KEY and
        PASS_LOCKS rules, set locks counted as passed until the boolexp evaluator) and `xcon()`.
- [x] Locks and zones, in two steps:
  - [x] Locks (`world-locks.json`, 124 cases): `boolexp.c` -- `model.Boolexp` (stored and typed
        parse modes, stored and function unparse), `mushcode.Locks` (`eval_boolexp` with
        `lock_recursion_limit` and register-preserving `attr/value` keys, `could_doit`),
        `lock()`/`elock()`, and real locks in `locate()`'s `L`. Test worlds can `@lock`.
  - [x] Zones (`world-zones.json`, 97 cases): `zone`, `inzone`, `zwho`, `zfun`, and zone
        control (`check_zone` in `Controls`/`Examinable`: CONTROL_OK plus the zone's
        ControlLock, up the zone chain), honoring `have_zones`/`zone_recursion_limit`.
        Permission checks take a `model.Perspective` (`ExecutionContext` is one), since a
        ControlLock can run softcode. Two deliberate divergences: the zone-depth counter is per
        check, not C's sometimes-unreset global; and C's `get()` loses a readable value when its
        permission check evaluates an `attr/value` zone lock (a buffer-aliasing bug), which
        jmush doesn't copy. `@chzone` in the harness.
- [x] **More functions (batch F)**, in three groups:
  - [x] Group A (`control-eval-functions.json`, 125 cases): `case`, `switchall` (and `#$`/`#!`
        for switches), `list`, `loop`, `parse` (C's textual `##`/`#@` substitution into the
        body: `rawArgs` functions see their arguments' `parse_to` text), `lit`, `localize`,
        `s`, `subeval` (`EV_NOFCHECK`: `[...]` not evaluated), `null`, `objeval`, `while`,
        `step`, `mix`, `munge`, `sortby` (stable, see divergences), `merge`.
  - [x] Group B (`vector-functions.json`, 48 cases): vector math (`vadd`, `vsub`, `vmul`,
        `vdot`, `vmag`, `vunit`, `vdim`) in `VectorFunctions`.
  - [x] Group C (`info-helper-functions.json`, 138 cases): `ncomp`, `nonzero`, `landbool`,
        `lorbool`, `art`, `subj`/`obj`/`poss`/`aposs` with the `%s`/`%o`/`%p`/`%a`
        substitutions, `findable`, `sees` (`can_see`, honoring `dark_sleepers` and
        `see_owned_dark`), `valid`, `grep`/`grepi` (sharing `find_wild_attrs` with `lattr`, which
        gained its `nearby` exception), `mudname` and `config` (`cf_display`, with the catalog's
        new read-permission column). `money` waits for currency.
- [x] **Stacks and variables** (`stack-variable-functions.json`, 144 cases): `push`, `pop`,
      `toss`, `popn`, `peek`, `dup`, `swap`, `empty`, `items`, `lstack`, `setx`, `x`, `xvars`,
      `let`, `lvars`, `clearvars`, and `%_x`/`%_<name>`, honoring `stack_limit` and
      `variables_limit`. The state is per object (`model.TransientState` on `MushObject`): it
      outlives commands, is never saved (C loses it on restart too), and is only cleared per
      object -- C has no global clear. C's drifting limit counters, `popn`'s separator-once
      output, `peek`'s `POP` arity message and `let`'s first-name-only lowercasing are kept.
      The recorder clears God's and the world objects' stacks and variables before each case.
- [x] **Structures** (`structure-functions.json`, 89 cases): `structure`, `unstructure`,
      `construct`, `load`, `z`, `modify`, `unload`, `destruct`, `lstructures`, `linstances`,
      honoring `structure_limit` and `instance_limit`, in `model.ObjectStructures` (part of
      the object's `TransientState`). The tables keep C's key strings and `hashadd`'s
      first-add-wins, so repeated component names and dotted instance names share data as in C.
      Kept: limits that refuse only past the count, untyped defaults, `construct`'s "Default
      value" message for given values, `modify` lowercasing only for typed structures.
- [x] **Regular expressions** (`regexp-functions.json`, 93 cases; `regexp-random.json`, 300
      seeded random patterns): `regmatch` and `regparse` on `mushcode.Regexp`, a port of
      3.0's `regexp.c` (Henry Spencer's V8 engine) -- same syntax, bytecode, error messages and
      backtracking order, with the matcher's recursion moved to an explicit stack. The engine is
      ready for `AF_REGEXP` `$`-commands (Phase 3).
- [x] **Random** (`random-functions.json`, 31 cases): `rand`, `die`, `lrand`, `shuffle`,
      `scramble` on `Database.random()`, a Java generator -- only ranges and uniformity are
      observable, so C's `random()`/`makerandom()` aren't ported. Kept: argument handling, `lrand`
      printing negative results as their unsigned 32-bit wrap (C adds an unsigned offset), digit-
      wise cuts at LBUF. Cases check only properties every outcome has (ranges over many draws,
      sorted results, counts).
- [x] **Time** (`time-functions.json`, 21 cases; `TimeFunctionsTest`): `secs`, `time`,
      `convsecs`, `convtime`, `starttime`, `restarttime`, `restarts` on `Database.clock()` (read
      once per command), in `ctime` format and the server's zone. `convtime` ports
      `do_convtime`'s parser and converts like `mktime` (local time); the oracle can only check
      its failures, see the divergence below.
- [x] **Number and output-limit fixes** (from the Java-idiom review; `number-edges.json`, 9 cases;
      `output-limits.json`, 15 cases; `OutputLimitsTest`): one `model.CNumbers` for C's number
      reading replaced four copies that clamped or failed where C's `atoi` wraps -- `#4294967297`
      is `#1` in matching and `isdbref`, `xlate` (now ported exactly) makes `4294967296` false and
      `#99999999999999999999` false; hex floats are rounded once like `strtod`; the list
      functions that can outgrow their input (`lcon`, `lexits`, `xcon`, `children`, `lparent`,
      `inzone`/`zwho`, `lattr`, `grep`, `iter`, `elements`, `splice`, `remove`, `revwords`,
      `ldelete`/`replace`/`insert`) stop at LBUF as C's writer for each piece cuts -- `iter`'s body
      text with `safe_str`'s rule, so a full `iter()` ends in a run of separators.
- [x] **Java-idiom refactor pass** (from a four-part read-only review; no behaviour change, full
      corpus unchanged): one `list2arr`/`splitList` for the 27 hand-written list splits and three
      splitters, `nextToken`, `CommandState.saveRegisters`, `RawArgument.textOf`,
      `EvalFlags.FIGNORE` and `EvalFlags` as a record, records instead of parallel arrays (lock
      names, attribute flags, structure components, `MushConfig`'s boolean words), JDK methods
      (`String.repeat`, `StringBuilder.repeat`, `HexFormat`, `Collections.shuffle`, switch
      expressions, `subList().clear()`), `convtime` on `LocalDateTime`, `Database.top()` scans
      instead of object-list copies, `Power.forName` by map. Allocation under C2 is the same or
      lower everywhere (`iter` 33496 to 33104 B/op, `sort` 47848 to 45000). Kept C-shaped on
      purpose: the `parse_to` scanner, number scanners, `Regexp`, `WildcardMatcher`, C-locale
      whitespace, `safe_str`'s cut rule, linked contents lists, drifting counters.
  Later batches: ANSI.
- [x] **Vanilla leftovers** (`world-misc-functions.json`, 60 cases): `html_unescape` (an unknown
      `&` is dropped), `encrypt`/`decrypt` (`crypt_code`), `r`, `beep` (`CA_WIZARD`), `pfind`
      (`lookup_player`, now `ObjectMatching.lookupPlayer` with a doer), `programmer` (real
      since `@program`, 2026-12-20) and `lastcreate` (`NewObjs`; the corpus only reaches its failure
      paths, `LastcreateTest` the rest). What vanilla functions remain need commands (`pemit`,
      `set`, `create`, `tel`, `force`, `trigger`, `wait`, `command`, `link`, `wipe`,
      `remit`), connections (`conn`, `idle`, `lwho`, `doing`, `ports`, `cwho`, `pmatch`),
      mail, SQL, or are `search`, `stats`, `money`, `objmem`/`playmem`; Tcl is out of scope.
      (All of these but SQL are built since.)
- [x] **Parser: C's `parse_to` closers** (`parser-closers.json`, 35 cases). A `)` or `]` that
      isn't on `parse_to`'s 32-entry nesting stack still ends the scan when it's the delimiter
      (C only unwinds to a closer it finds on the stack), so `regmatch(abc,[a)` calls `regmatch`
      with `[a`. `StringUtils.parseTo` ports the scan, stack limit included, and replaces the
      nesting-pair search for `(...)`, `[...]`, `{...}` and argument commas; parsing got faster
      (`EvalBenchmark.parse` 5.3 to 3.2 us, 7536 to 6992 B/op under C2) since it allocates nothing.
- [x] `@function` user-defined global functions: a mutable, softcode-managed resolution layer
      on top of the built-in `FunctionRegistry` (the registry must not be designed as
      immutable) — softcode-defined functions resolve alongside the ~300 built-ins.

### Phase 3 — Command dispatch & networking (full scope)
- [x] Command table modeled on `command.c`'s `CMDENT`, dispatched via hash map/trie, growing
      Milestone 0's five hardcoded handlers into the full ~230-command table.
      **Step 1a built 2026-12-04:** `command` package -- `CommandTable` (only ported commands,
      plus `__name` forms and the config's `alias` lines, `cmd/switch` aliases included),
      `CommandProcessor` (`process_command` up to the table, then evaluate-and-`Huh?`;
      `process_cmdent`'s type/permission/switch checks and argument shapes), `CommandAccess`
      (`check_access`), `mushcode.ParseTo` (`parse_to` with its cleanup), `mushcode.Notify`
      (`notify_check`: NOSPOOF, puppets, `@listen`, forward lists, audible exits with
      `@prefix`/`@filter`; `@ahear`/`^`-listens came with the queue), and
      `SpeechCommands` (`think`, `say`, `pose`, the lead-ins, `@emit`, `@pemit`/`@npemit`,
      `@oemit`, `whisper`); `%c`/`%l`; command cases in the oracle harness
      (`commands-speech.json`). **Step 1b** (setting: `&`, `@<attr>`, `@set`, `@wipe`,
      `@lock`/`@unlock`; `commands-setting.json`) committed 2026-12-04. **Step 1c built
      2026-12-04:** `BuildCommands` (`@create`, `@name`, `@parent`, `@link`, `@unlink`),
      money (`MushObject` pennies, `model.Money`'s `payfor`/`giveto`/`canpayfees` without
      quotas, `OBJECT_ENDOWMENT`, the money directives, `money()`), `commands-building.json`;
      the harness gives world players their money last in the setup and names created objects
      `<<newN>>`, destroying them afterwards. Left for later then: `@create`'s `did_it` on the creator
      (`@enter`/`@oenter`/`@aenter`, with movement), `@name`'s `[Suspect]` broadcast,
      quotas, `thing_flags`/`thing_parent`, the free list (new objects always go at the top).
      **Movement built 2026-12-04:** `mushcode.Verbs` (named `DidIt` until the queue; `did_it` messages; the action
      attribute is a listed gap until the queue, `Charges`/`Runout` bookkeeping done),
      `command.Movement` (`move_object`, `move_via_generic`/`_exit`/`_teleport`, leave/enter
      messages, `move_exit`, divesting, sticky droptos), `MoveCommands` (`goto`/`home`, `look`
      with possessives, `@teleport`), `command.Looking` (`look.c`), `process_command`'s
      `home`, exit and zone-exit steps, `commands-movement.json`. `@create` now moves through
      `move_via_generic`. `enter`/`leave`/`get`/`drop`/`give`/`inventory` came later.
      **Queue step 1 built 2026-12-04:** `model.CommandQueue` (`cque.c`'s four queues, `halt_que`,
      `add_to`, `que_next`, the per-owner count), `mushcode.Queue.waitQue` (`setup_que`: HALTED,
      `wait_cost` deposit plus `machine_command_cost`, `QueueMax`/runaway halt; `wait_que`),
      `command.QueueRunner` (`do_top`), `did_it` actions queued, `QueueCommands` (`@trigger`,
      `@wait` with times and semaphores, `@halt`, `@ps`), `GameServer` running `do_second` once a
      second, `que_next` as its select timeout and `queue_idle_chunk`/`queue_active_chunk` per
      loop. Harness: after each command the recorder polls `@ps/all` until nothing runs by
      itself and collects the queued output (`OracleClient` keeps output outside its sentinels
      for the next `drain`), `@halt/all` ends each case; jmush runs its queue with the clock
      moved to each due time. `commands-queue.json`, `QueueCommandsTest`.
      **Queue step 2 built 2026-12-04:** `@notify` (`/all`, `/first`, counts) and `@drain`
      (`nfy_que`/`do_notify`); `do_second` releases only one due `@wait` per second, as C's loop
      does (oracle-verified). C's due times use `time(NULL)` while `secs()` and `do_second` use
      the per-tick `mudstate.now`, so C's delays can run a second long; jmush has one clock. 
      **Queue step 3 built 2026-12-04:** queued listeners -- `@ahear`/`@amhear`/`@aahear` past the
      USE lock, MONITOR `^`-patterns through `mushcode.CommandPatterns` (`atr_match`, ready for
      `$commands`), `wild()`'s captures (`WildcardMatcher.capture`: C's shortest-first assignment
      without exponential backtracking; empty captures are C's NULL; C's garbage captures for
      escaped wildcards after the first are not reproduced -- C reads uninitialized buffers there),
      `@aconnect`/`@adisconnect` (with the reason), `@startup` before the loop.
      `commands-listen.json`, `WildcardCaptureTest`.
      **Pipes built 2026-12-04:** `cmd;|cmd` in queued command lists with `%|`, captured per
      `raw_notify` (CRLF per line), the piping object a hearer, chains up to
      `notify_recursion_limit`; cases in `commands-queue.json`.
      **`$`-commands built 2026-12-04:** `process_command`'s full search order (`UserCommands`) over a
      per-object pattern index (`CommandPatterns`): built on first search, dropped when one of that object's
      `$`/`^` values is written (other attribute writes keep it) and on attribute-table changes; locks, flags and parents live. Baseline
      (`CommandBenchmark`, 50 objects x 100 patterns, half wildcard-led, no match): ~190 us and
      ~1.3 KB per typed line, nothing allocated per pattern. A global index stays unbuilt unless a real
      database shows that search to matter.
      **Control commands built 2026-12-05:** `@force` and the `#` lead-in, `@dolist` (`/delimit`,
      `/notify`), `@switch` (`/first`, `/all`, `switch_default_all`), `@verb` (`did_it` with C's `-1`
      message attributes, which show their defaults), `@eval`, and `@function` (`/noeval`,
      `/privileged`, `/preserve`): user functions in the parser's `FunctionRegistry`, resolved
      after built-ins, the body evaluated with the call site's eval flags; a definition clears the
      parse cache. `commands-control.json` (85 cases; its `@function` names start with `jmctl_`,
      since the oracle can't undefine them), `ControlCommandsTest`.
      **Objects step 1 built 2026-12-05:** `get`/`take` (exits too), `drop` (droptos), `give` (things
      and money: `Cost`, change, `earn_limit`), `inventory`, `score`, `enter`/`leave` and
      `process_command`'s enter/leave aliases (now in C's place, between the table and
      `$`-commands). `commands-objects.json` (74 cases), `ItemCommandsTest`. The corpus runner now seeds
      each case's random generator (`OracleWorld.RANDOM_SEED`): money checks after queued commands
      were flaky, as C charges a `machine_command_cost` penny one time in 64. The oracle's
      persistent world players carry objects other corpus files left behind (`Safe`s, `Widget`s,
      a `Vault`): only `stranger`'s inventory is clean, so inventory cases run as `stranger`.
      **Objects step 2 built 2026-12-05:** `@dig`, `@open`, `@clone` (`create_obj` generalized to
      rooms and exits), `commands-digging.json` (64 cases).
      **Communication and identity built 2026-12-06:** `page` (full `page_check` with `page_cost` and
      `page_return`'s `@away`/`@reject`/`@idle`, now also behind `@pemit`'s far players), `@wall`
      (`raw_broadcast`), `@fsay`/`@fpose`/`@femit`, `kill`/`slay`, `use`, `@alias` (alias entries in
      the player index), `@doing` and `doing()`, `@last` (login records kept by the server), `@chzone`,
      `@sweep` and `@@`. `commands-communication.json` (91 cases), `SpeechCommandsTest`,
      `PlayerAliasTest`, `GameServerTest`.
      **Cron built 2026-12-06:** `@cron`/`@crondel`/`@crontab` over `model.CronTable`, `@daily` entries
      at `events_daily_hour` (inherited ones found at startup), `check_cron` every minute in
      `GameServer` (`eventchecking`). `commands-cron.json` (53 cases), `CronCommandsTest`.
      **Quotas built 2026-12-12:** `model.Quotas` (`quota.c`/`predicates.c`: `Quota`/`RQuota`, typed
      slots, `canpayquota`, `add_quota`), charged through `Money.payFees` at every `payfees` call site
      (creation, exit takeover, `@chown`, `chown_all`, destruction), `@quota` with all switches, the
      eleven quota directives, `fix_typed_quotas` in the flatfile import. The oracle runs with
      quotas off, so `commands-quota.json` (40 cases) covers display and setting; checks
      and charges are in `commands-quota-enforced.json` (7 cases, quotas switched on by `@admin` in
      its setup) and `QuotaCommandsTest`. (The config catalog generator now reads `cf_init`'s
      chained assignments: the `starting_*_quota` defaults are 20.)
      **`@admin` built 2026-12-12:** `cf_set` at runtime: exact names, conftable's set permissions
      (a new catalog column; `CA_STATIC` refuses even God; jmush's own directives are static but
      `isolated_registers`, God's), each handler's runtime messages (`cf_int`'s cap, `cf_string`'s
      truncation, `cf_site`'s complaints, with runtime rules put first), `access`/`alias` on the
      live command table, `flag_alias`/`attr_alias`/`function_alias` (the parse cache dropped),
      `config_access`/`config_read_access` (also as file lines; `config()` reads the changed read
      permissions). Listed divergences: a directive jmush doesn't honor only keeps its value for
      `config()` (an `OTHER` handler's checks aren't made, so it says "Set."); modules read their
      settings at install, so changing one has no effect until a restart; `access cmd/switch` changes that
      command's switch only, where C changes the switch table shared by every command using it.
      `commands-admin.json` (15 cases: refusals, messages, and sets each case undoes -- an alias
      can't be undone on the oracle, so those are `AdminCommandsTest`'s). The oracle harness now
      gives every case its own configuration and command table.
      **`@attribute` built 2026-12-12:** `/access` (`attraccess_nametab`, changing a user
      definition's flags in place -- `AttributeTable.setFlags`), `/rename`, `/delete`, `/info`
      (the number is the definition's persistence id, which counts from 256 like C's; the oracle's
      differ, so `/info` is `AttributeCommandsTest`'s). `commands-attribute.json` (7 cases, each
      deleting the attributes it defines -- they're global on the oracle).
      **`@kick` and `@timewarp` built 2026-12-12:** `do_queue`'s `QUEUE_KICK` (a nested `do_top`,
      dequeueing switched on for it with C's warning; the commands' messages join `@kick`'s) and
      `QUEUE_WARP` (C *sets* every wait's due time to `-secs`, so all are due and `do_second`
      releases one per second, in their old order; timed semaphores move), `/dump`, `/check`,
      `/events`, `/idle` through `Connections.warpTimer`.
      `commands-timewarp.json` (9 cases, nested `do_top` quirks included), `KickCommandsTest`.
      **`@list`, `@list_file`, `version`, `info` and `@timecheck` built 2026-12-12:** every
      `@list` option. The ones walking C's static tables (commands, switches, permissions,
      functions, attributes) follow C's order from generated files
      (`tools/GenerateTableOrder.java`: `command-order.txt`, `function-order.txt`,
      `attribute-order.txt`), skipping what jmush hasn't ported; jmush-only commands aren't
      listed. With them came three config pieces: the six flag sets (`player_flags` ...
      `stripped_flags`, `cf_set_flags`; `Database.defaultFlags`, used by `create_obj`,
      `create_player`, `@chown`, `@clone` and guests), `bad_name`/`good_name`
      (`badname_check` in player creation, `@name` and `@alias`), and `log`/`log_options`
      (`config.LogOptions`, kept for `@list logging`: jmush writes no log). The config catalog
      keeps C's escapes in help texts (`@list options` shows the real newline), and symbolic
      int defaults (`NOTHING`, the cache sizes) display as numbers. Listed divergences, where a
      list describes C internals: `db_stats` adds the counts of objects, attribute values (and
      their characters) and user-defined names, `cache` shows the parsed code kept (both since
      2026-12-20; `objmem()`/`playmem()` keep C's arithmetic), `allocations` only its header, `buffers` nothing, `hashstats`
      and `textfiles` jmush's tables with only the entry counts real, `process` the JVM's
      pid, CPU time and heap; `user_attributes` shows persistence ids; `interp_nametab`
      skips entries the player can't see (C loops forever there; no caller hits it).
      `version`'s build date and info come from a Maven-filtered `jmush-build.properties`
      (jmush's version and Java, where C shows its compiler and flags). `info` (logged-out,
      `dump_info`) answers with `InfoFunctions.SHORT_VERSION`. `@timecheck` counts the wall
      time of each queue entry for its object (`Database.addTimeUsed`; `/log` writes nothing).
      `commands-list.json` (15 cases; `options` depends on which modules are loaded, so it's
      `ListCommandsTest`'s, as are the lists of tables jmush hasn't fully ported, `version`
      and `@timecheck`). `WildcardMatcher` moved to `clib`, since `model` (bad names) uses it.
      The `commands-admin.json` case that changes `money_name_singular` now restores the
      oracle's own `Penny`; it had set `penny`, which other recordings then picked up.
      **Command-table batch built 2026-12-12** (`TableCommands`, `predicates.c`):
      `@addcommand`/`@delcommand`/`@listcommands` and `@hook`. An added command is a
      `CS_ADDED|CS_ONE_ARG` table entry (a lead-in stays one) whose handler, `AddedCommand`,
      holds C's `ADDENT` list (newest first); it takes the name over, the built-in's aliases
      follow it when the name was the built-in's own, and `__<name>` keeps the built-in
      (`@delcommand` gives the names back). `process_cmdent` matches it as C does: the line
      rebuilt from the command's own name, its switches and the rest, against each attribute's
      text past its *first character, whatever it is*, up to the first unescaped `:` (a text
      without one ends the search), no evaluation of the line, queued for the attribute's
      object with the player as enactor; `addcommands_match_blindly`/`_obey_stop`/
      `_obey_uselocks` honored. Hooks (`CommandHooks`: before, after, `CS_PRESERVE`) are kept by
      the `CommandTable` per entry (every name of a command shares them; `@admin access`'s
      replacement entry takes them over; a `cmd/switch` alias has none, C's "known problem";
      copies of the table copy them), evaluated by the hook's object with the player as enactor,
      the command's `%0`-`%9` and `EV_FIGNORE`, before the arguments are evaluated and after
      the handler -- never for added commands. Exits, zone exits and enter/leave aliases run the
      hooks of the *original* `goto`/`enter`/`leave` (C's `goto_cmdp` etc.; `CommandTable.builtin`
      = the `__` form), whose permissions they also check. `@list commands`/`switches`/
      `permissions` walk the built-ins (`__` forms) as C walks its static table. Nothing is
      saved, as in C. `commands-addcommand.json` (25 cases; most hooks observed through `%q` in
      the same command, since the oracle clears registers between typed commands; one with
      `pemit()`), `TableCommandsTest` (after hooks,
      `/preserve`, arguments, exits and aliases, the three directives, table copies). Never
      `@addcommand think` on the oracle: the harness frames every response with `think`, so
      every later login times out (repair it over a raw connection with `@delcommand think`).
      **Small config directives built 2026-12-20:** `booleans_oldstyle`, `exit_calls_move`,
      `find_money_chance`, `indent_desc`, `objeval_requires_control`, `safer_passwords`
      (`commands-options-on.json` runs with them on) and `examine_public_attrs`, which is only
      accepted: C tests it with a zero bit, so it does nothing there either. The `*_access` ones
      (`command.AccessDirectives`, from the file after the command table is built, or `@admin`):
      `attr_access`, `attr_cmd_access` (C's `strtok` leaves commands after the first only the
      first permission name), `flag_access`/`power_access` (who may set which), `function_access`
      (a restricted function gets a guarded entry, so others pay nothing; denied calls keep C's
      order: arguments, fixed count, limits, permission, and only then a body's own count check),
      `list_access`, `logout_cmd_access`, `user_attr_access`. `commands-access.json`,
      `sessions/access.json`, `AccessDirectivesTest`.
      **Side-effect functions built 2026-12-12** (`command.SideEffectFunctions`, `funceval.c`):
      `link`, `tel`, `wipe`, `pemit`, `remit`, `force`, `trigger`, `wait`, `command`, `create`,
      `set`. They call the commands' own bodies, so they live in the `command` package and reach the
      registry through `BuiltinCommands.functionProviders()` (`Game.assemble`, `TestParsers`).
      `check_command` is C's: invoker type, the command's current permissions (an `@addcommand`
      over the name has none) and the building switch -- not the interpret switch, no hooks;
      `wait()` checks nothing. `command()` runs a `CS_FUNCTION` built-in by its exact name with
      its key, switch bits removed. `set()` keeps `fun_set`'s slips (an empty attribute flag
      answers `#-1 UNSPECIFIED PARAMETER#-1 CAN NOT SET`; flags set silently; `_obj/attr`
      copying checks the destination definition, an unknown source copies `""`).
      `functions-side-effects.json` (15 cases), `SideEffectFunctionsTest` (switches, changed
      permissions). The JMH benchmarks still build their registries from the built-in functions
      only.
      **`@program`/`@quitprogram` built 2026-12-20** (`command.ProgramCommands`, `predicates.c`):
      the pending program is `Descriptor.program` (`Connections.Program`: programmer, registers) on
      each of the player's connections, its commands the player's `ProgCmd`. `GameServer` sends
      the next line to it (`handle_prog`: queued for the programmer with the line as `%0`; `|` runs
      a command instead), prompts with `> ` and telnet GOAHEAD, puts new connections of the player
      in it and drops it with the last. `programmer()` reads it. `commands-program.json` (22
      cases, refusals only), and `sessions/program.json`, the first **session corpus**: 135 lines
      typed over several real connections, recorded from the oracle and replayed against a
      `GameServer` by `SessionOracleTest`, comparing every byte each connection gets
      (programs by mortals, wizards, `prog` holders and objects, chained, inherited, pending,
      piped, across connections, with halted, destroyed, absent and poor programmers).
      `sessions/program-edge.json` adds the rare cases: the player or the programmer toaded,
      interpretation disabled, the exact `wait_cost` and the queue limit. It showed that an
      `@queuemax` somebody else set (or one with attribute flags) is 0 in C -- `pcache_reload1`
      runs `atoi` over the stored text, owner prefix included -- so nothing can be queued;
      `CommandQueue.queueMax` does the same.
      `sessions/login.json` covers logging in: the look at the location that ends it
      (`announce_connect`'s `look_in`, missing until then), TERSE, ANSI and Pueblo players, a DARK
      or locked room, being inside a thing, failed attempts, PAGE LOCK, `cd`, reconnecting, and
      the VACATION flag, which a login clears.
      **Idle timeouts and the functions about connections built 2026-12-20**: `check_idle`
      (`GameServer.checkIdle`, every `idle_interval` while `idlechecking` is enabled): players
      past their `Timeout` attribute or `idle_timeout` ("*** Inactivity Timeout ***") and
      connections not logged in past `conn_timeout` ("*** Login Timeout ***") are closed; those
      with the idle power stay, and go DARK with `idle_wiz_dark` until that connection types. A
      connection's limit is read at login and when the player's own `Timeout` changes, so a later
      `@admin idle_timeout` or a parent's change waits for the next login, as in C. `lwho`,
      `ports`, `conn`, `idle` (over `Connections.connected`), `pmatch`, `objmem`/`playmem`
      (C's arithmetic with the oracle build's 88-byte `OBJ`). `sessions/idle.json` (77 steps),
      `commands-memory.json`. The server now wakes at least once a second, as C's alarm does: with
      an empty queue it could sleep 999 seconds, and checkpoints, `@dbck` and `@cron` with it.
      What is left of `command_table` is in "What's left".
- [x] Replicate `process_command`'s exact match-precedence order, oracle-tested: prefix
      tokens → HOME → exits (`goto` perms) → master-room exits → built-in table → enter/leave
      aliases → `$commands` on self/contents/location/inventory → local-master and zone
      checks → master room → `huh`. Softcode that shadows a built-in name or an exit depends
      on this exact order.
- [x] `$command:` pattern index built on the attribute-compilation cache — including the
      **master-room global scan** and zone-object scopes, not just room contents/exits (huge
      swaths of softcode-defined commands live in the master room and won't fire without it).
- [x] Timer subsystem (`timer.c` equivalent) on the game-logic thread's scheduler: periodic
      dump trigger, idle-timeout check/booting, `do_dbck` consistency pass, the **`@cron`
      scheduler**, and **`A_STARTUP` attribute execution at boot** — `@cron` and `@startup`
      are confirmed heavily used on the production server, so these are core scope, not
      optional extras.
- [x] Connection input through `TextRules.filterInput` (compatible: `process_input`'s printable-ASCII
      filter, backspace/DEL editing and their echo) and output encoded with `TextRules.charset()`.
- [x] Full backend connection handling replacing `bsd.c`'s `select()` loop, owning all telnet
      IAC negotiation/GOAHEAD (see Decisions: the relay stays telnet-agnostic); connect
      screens/text file serving (`file_c.c` equivalent).
- [x] Login-flow semantics beyond the connect screen: guest logins (`make_guest`,
      `guest_prefix`, per-site guest bans), create-at-login, registration/badsite handling
      (`netcommon.c`), and indexed help/news file serving (`help.c`).
      **Help files built 2026-12-07:** `helpfile`/`raw_helpfile` (`add_helpfile`; `help` and
      `wizhelp` built in, both raw, `wizhelp` for wizards), `command.HelpFile` (`mkindx` and
      `helpindex_read` at load: fgets chunks, squeezed 30-character topics, prefixes first-come),
      `HelpCommands` (`help_write`: prefix lookup, wildcard lists, evaluated files with
      `EV_NO_COMPRESS | EV_FIGNORE`), `commands-help.json`, `HelpCommandsTest`.
      **Login flow built 2026-12-07:** guests (`command.Guests` = `mguests.c`: `guest_char_num`,
      `guest_prefix`, `number_guests`, `guest_nuker`, `guest_starting_room`; made at a `connect
      <prefix...>`, disconnected ones destroyed at the next guest's login, DARK on disconnect, the
      guest file instead of the MOTD), site rules (`config.SiteRule` = `cf_site`/`site_check`:
      `forbid_site` refuses with the badsite file, `register_site` shows `connect_reg_file` and
      answers `create` with `register_create_file`, `guest_site` refuses guests, `suspect_site`
      tells wizards, `permit_site`/`trust_site` end a search; WHO's site flags) and `@readcache`
      (help indexes and all twelve `fcache` files, C's size report -- format and counts checked
      against the oracle by hand). Tests: `GameServerTest`, `SiteRuleTest` (the oracle's config has
      neither guests nor site rules).
      **The help texts are TinyMUSH 3.0-p4's own, copied unchanged** (`game/text`, and the oracle's
      in `jmush-core/src/test/resources/oracle/text`). They may need adjusting before cutover: for
      jmush's deliberate divergences (e.g. no Tcl, see the list above) and for production's code,
      whose patches (see "Production patches") and local functions likely came with edited
      help/news files -- prefer production's own files once available, and keep the oracle's
      copies vanilla. The oracle's `man` (the MUSH Manual) was removed on 2026-12-20: its terms
      don't allow including it here.
- [x] Harden the relay (`@restart` goes through it since 2026-12-20) into the real always-up
      front door. Done 2026-12-21: limits on clients and on clients waiting for a server (told so
      and closed, refusals logged once a minute), a word to clients who wait for a server
      (configurable texts), `mvn -Prelay` with `game/relay.conf`, the secret created by a relay
      that runs its server. Replacing the relay itself still disconnects everyone. For Kubernetes
      (decided 2026-12-21): relay and server are separate workloads -- the relay a one-replica
      Deployment behind the public Service, the server a one-replica StatefulSet (or `Recreate`
      Deployment: never two servers on one SQLite file) with the dump and `restart.db` on a
      volume, reached through a ClusterIP Service; a new server image goes through SIGTERM (=
      `@restart` with relayed sessions; `terminationGracePeriodSeconds` above the dump time). In
      the server's container a small supervisor (`RelayMain`'s restart loop as a main of its own)
      restarts at once after `@restart` (exit 75), so Kubernetes' restart back-off only sees
      repeated failures. `@shutdown` in a cluster just means the pod restarts (everyone is
      disconnected); stopping the game is scaling the server to 0. The likely target is a
      one-machine k3s cluster: the relay's Service uses `externalTrafficPolicy: Local` for the
      clients' addresses (check once that WHO shows a real address); PROXY protocol is left out
      until a load balancer needs it. The server's supervisor (`relay.Supervisor`) and the images
      (one image: `Dockerfile`, `docker/`) and `docker/k8s-deploy.yml` done 2026-12-21, tried on the
      k3s machine (`@restart` and a new server pod with a player connected; the supervisor stops
      the server through its standard input, since containerd's AppArmor profile there forbids
      signals between a container's processes).
- [ ] Determine and implement telnet protocol extensions actually needed (MCCP/MXP/GMCP/NAWS/
      MSSP) based on real client usage.
- [x] Queued/scheduled command mechanism (`@wait`/semaphores): a direct `cque.c` port on the
      game thread, preserving TinyMUSH's queue-draining order. Built in steps (see the
      command table item). (Queue state is not preserved across `@restart` — the C
      server's `restart.db` doesn't preserve `cque` either, so this matches.)
- [x] Comsys/`@channel` system (`comsys.c` equivalent) — built 2026-12-04 as the
      `jmush-comsys` module (see the module decision); its state (`comsys.db`) is the module's
      section of the dump (2026-12-06).
- [x] `@mail` system (`mail.c` equivalent) — built 2026-12-06 as the `jmush-mail` module:
      `@mail` with all its switches, `@malias`, the `-`/`~` lead-ins, `mail()`/`mailfrom()`,
      the login/disconnect/destroy/dump hooks, its state (`mail.db`) as the module's section.

### Phase 4 — SQL integration
- [x] JDBC-backed `@sql`/softcode SQL functions replacing `db_mysql.c`/`db_msql.c` — blocking
      on the game thread initially (matching C's timing behavior), but behind an
      async-capable interface so non-blocking mode is possible post-cutover.
      **First implementation done 2026-12-21** as the `jmush-sql` module (see its CLAUDE.md): MariaDB
      Connector/J (LGPL; user decision, over Oracle's GPL driver), blocking like C, `sql_reconnect`,
      C's messages, `use_sql` through a new `@MushFunction(perms = ...)`; tested on H2 in MySQL
      mode (user decision), no oracle cases (the oracle isn't built with MySQL). Production (probed
      read-only 2026-12-21): MySQL 8.0, database `Denver`, 16 MyISAM latin1 tables behind a
      `utf8mb4` connection, `sql_reconnect 1`, connected as `root` (worth a dedicated account at
      cutover); softcode for the bboard, backgrounds, requests and documents lives there. Checked 2026-12-21 against
      MySQL 8.0.46 (`MySqlServerTest`: values compared with MySQL's own client, error texts,
      changed-row counts, `sql_timeout`, a killed connection) and on production (table-less
      `SELECT`s: a latin1 `é` reaches C as its two UTF-8 bytes, a `BIT` as its raw byte, as jmush
      now does). Open: `db_msql.c` (production doesn't use it), the async mode.

### Phase 5 — Local mods & cutover
- [ ] Reimplement extra local functions beyond vanilla 3.0-p4: the described patches are built (see
      "Production patches"), those without a description are left.
- [ ] Shadow-run against production traffic before cutover.
- [ ] Define and execute cutover plan (acceptable downtime, rollback plan keeping the C
      server's data directory untouched and ready to relaunch).
- [ ] Migrate the live database. Rehearsed 2026-12-21 with production's own flatfile and
      `netmush.conf` (15,316 objects, 627,871 attribute values): imported in 10 s with 3 warnings, and
      running since as a demo copy on the k3s cluster. Channels and mail weren't in it.

## Future considerations (not phases — revisit only after the core above is solid)

- **Lua scripting** (designed 2026-12-22/23; first version built 2026-12-23, see
  `jmush-lua/CLAUDE.md` and `docs/knowledge/server/scripts.md`). Decisions: every builder may
  write Lua; code runs with the permissions of the object holding it; a script attribute is a
  module; the engine is Cobalt, picked over LuaJ 3.0.1 after building the module on both (LuaJ was
  no faster, needs far more sandbox workarounds and prints numbers wrongly); `require` runs the
  code as the requirer and loads only from those who control it, or from `lua_library` objects;
  `lua()` is callable like `u()`; commands are queued; scripts are a
  value type whose text is an encoded form, with the language recorded, so other languages can
  follow. Takes the place of 3.0's Tcl integration. Open: script export/import over HTTP;
  round-trip through the C flatfile; non-ASCII strings (with the text modes); `grep()` over
  source; running code as a required module's holder (needs its own security design).
  - *The limit checks stay on every instruction* (measured 2026-12-24 on production's `+hotspot`
    scripts, which take 0.5-1.2 ms). Without any check they'd be about 20% faster; that is all
    there is to gain, and what it costs is running something before each instruction, not what
    it does. Cobalt's count hook on every instruction is no faster than the self-re-arming
    interrupt, and slower once it also arms the interrupt for pattern matching, which only that
    can stop. A timer thread that interrupts every millisecond gains the whole 20%, but in that
    time a script can double a string to 1 GB and read it (3.4 s and 1 GB, or out of memory; now
    stopped after 2 ms), and where an endless loop stops would depend on the machine's load. The
    hook only every few instructions gains about 11%, and would have to work out where each
    straight run of instructions ends (calls, metamethods, coroutines, concatenations) to be as
    strict: too much complexity in safety code for 0.05-0.1 ms a call.
- **HTTP API: webhooks run as the requesting player** (designed 2026-12-21; first implementation
  built 2026-12-21 as `jmush-http`, see its CLAUDE.md -- its simplifications: keys are per player,
  dying with the last connection, not per connection; the settings are read at startup, not
  `@admin`-able; the code runs as the player's typed commands (split at `;` like a queued
  command list), so request data is evaluated once, and `$`-commands it types queue their actions
  in the request; read-only contexts not built; replaces the
  earlier REST/OpenAPI sketch). An API request is the player typing commands -- run as the
  player, with the player's powers -- so it grants nothing the player couldn't do from a client.
  - *Packaging* (the listener and both `/health`s built 2026-12-21): the core server gets a small HTTP listener (`http_listen`, the JDK's
    `jdk.httpserver` on its own thread, handing everything to the game thread) with `/health`
    (the game loop answers within a second; for Kubernetes probes); the relay gets a `/health`
    port of its own, so it can be probed without a player login. The webhooks are a module
    (`jmush-http`) registering routes on the core listener; the core gains only what's generic:
    request contexts in the queue and output capture. TLS is the ingress's job.
  - *Keys*: `apikey()` returns a key for the executor, only when the executor is a connected
    player who is also the enactor (so `u(*player/attr)`, which evaluates as the attribute's
    holder, can't fetch another player's key; the player's own `@aconnect` or `$`-commands
    can). Bound to that connection (its relay session): survives `@restart`, dies on
    disconnect. Refused to wizards and royalty unless a directive allows privileged keys.
    Sent as `Authorization: Bearer`, never in the URL.
  - *Routes*: `@webhook/add <path>=<object>/<attribute>` (wizards; switches for POST), not saved
    (re-created by `@startup`, like `@addcommand`). The attribute is run as a command list with
    executor and enactor the requesting player. Request data never goes into the command text:
    `httparg(name)` (query parameters, form or JSON body fields) and `httpmethod()` read it.
  - *Context*: a request opens a context (the player, an output buffer, a count of its pending
    queue entries). Every queue entry made while a command of the context runs carries it --
    `@dolist`, `@trigger`, `@wait`, other objects' `@ahear`s reacting -- and messages to the
    requesting player made by those commands go into the buffer instead of the player's
    connections (diverted; copying may become an option later); messages to anyone else are
    delivered as usual. The response is complete when the count is 0 (kept on add, run and
    halt, never by scanning the queue): `text/plain`, the captured lines, ANSI stripped, CRLF
    between. Past `http_timeout` (default 10 s, `@admin`) the client gets an error (504) and
    the context closes: entries still carrying it behave as if they had none.
  - *Limits*: each request costs the player's command quota, plus a cap on open requests per
    key; requests don't count as activity (idle time, WHO's command count). Commands that need
    a connection (`QUIT`, `@program`, `@doing`) are refused in a context. CORS: allowed origins
    from a directive, none by default (preflights answered for them).
  - jmush-only, off unless configured; vanilla behavior unchanged.
  - *Planned extension: read-only contexts* (for giving language models access). Read-only means
    the game is unchanged afterwards and nobody but the requester noticed: no saved state (objects,
    attributes, flags, money, creation), no lasting runtime state (stacks, x-variables,
    structures, new attribute names, cron, `@doing`, control flags, config, modules' state), no
    messages to others (including side effects like `look`'s `@odesc`). A property of the key
    (`apikey(readonly)`), so a generic `POST /api/command` endpoint becomes reasonable for a model.
    Two layers: declared -- `@MushCommand`/`@MushFunction` say whether they change anything
    (side-effect functions are a short known list), unmarked ones are refused before they run, so
    reading `$`-commands work and writing ones fail cleanly; and a backstop -- a read-only check
    in `Database.markChanged` (every `MushObject` setter calls it; it must run before the change)
    and the other stores (transient state, attribute table, cron, queue accounting, modules
    through a guard in the module API), and `Notify` delivering only to the requester; checked
    before the first change, a refusal never leaves a half-done command. Queue deposits and
    costs (`wait_cost`, `search_cost`, the random penny) are skipped in read-only contexts.
    Verified by running the whole oracle corpus read-only and asserting no change marks and no
    messages to others (the `assertChangesMarked` machinery). Read-only bounds what a prompt
    injection in game text (descriptions, poses, mail) can do inside the game; the model can still
    read whatever the player can, and privileged keys stay behind their switch. An MCP server
    over the HTTP API, outside the game server, is the natural adapter.
  - *Planned extension: service keys* (agreed 2026-12-21, not built), so external services can
    provide or retrieve information without a connected player. Never keys for God or the
    administrators themselves: a key is a password that lives in a service's configuration, and a
    careless webhook that evaluates its arguments would make a leaked one remote code execution
    with their powers. Instead:
    - `@apikey/create <object>[=<webhook paths>]` (wizards) issues a key bound to a dedicated
      object -- a player or a thing set up for that one service -- and shows it once; `/list`
      (when made, when last used), `/revoke`. Saved as hashes, independent of connections and
      restarts; optional expiry.
    - The object is the service's identity: executor and enactor of the webhook's code, whose
      powers, flags, locks and zones bound what the service can do (request contexts already work
      for any object: what it's told is captured, what it queues carries the request). Objects
      with wizard or royalty powers need the same switch as `http_privileged_keys`; God never.
    - Scoped to the listed webhooks (none listed: all), which bounds a key better than its
      object's powers do.
    - A rate limit of their own (there is no connection quota to charge), and each request logged
      under its own log category (key, object, path, status).
    - Read-only service keys once read-only contexts exist: the natural kind for retrieval
      services and language models.
  - *Not covered: outbound webhooks* (the game notifying external services, e.g. a chat bridge):
    a separate feature -- softcode firing HTTP requests to an allowlist of URLs, asynchronously off
    the game thread, results (if any) coming back as queued commands.
- **Prometheus metrics + HTML status page**: via Micrometer (`micrometer-registry-prometheus`),
  exposing aggregate operational metrics (connections, commands/sec, latency, memory, object
  count, cache hit rate) — deliberately *not* one Prometheus series per attribute, since that's a
  cardinality explosion; per-attribute invocation hotspot data belongs on the HTML status page /
  `@stats` command instead. Shares one small embedded internal HTTP listener (bound to an
  internal interface, not the player-facing telnet port) with the REST layer above — one
  component gaining `/metrics`, `/status`, and API routes over time, not three separate builds.

## Open questions (revisit before/at the start of the relevant phase)

- *Settled:* production's softcode and `netmush.conf` were obtained 2026-12-21 (the import and
  the demo copy run on them); vanilla 3.0-p4 is not the whole spec, and the patched source isn't
  available (see "Production patches").
- When can the live game's `comsys.db` and `mail.db` be copied? They hold its channels, aliases and
  mail, which the flatfile doesn't.
- *Settled:* the deployment target is a one-machine k3s cluster (see the relay item in Phase 3 and
  `docker/README.md`).
- **ANSI color codes**: 3.0's own handling is done, and production's `FIX_ANSI` and `ANSI_SUBST_FIX`
  are modeled (`FIX_ANSI` compared with production); that each description belongs to that flag is
  assumed.
- **Telnet protocol extensions actually in use** by real player clients (MCCP, MXP, GMCP, NAWS,
  MSSP) — determines how much protocol surface Phase 3 needs. Backend owns all of these except
  MCCP, which — if actually used — would have to live relay-side (see Decisions).
- **Queued/scheduled command semantics** (`@wait`, semaphores, `cque.c`) — *resolved
  2026-12-04*: `cque.c` ported as is on the game thread (`do_second`/`que_next`/`do_top` in the
  selector loop), so its draining order holds.
- **Attribute/database text encoding** of the live flatfile (likely Latin-1 or 8-bit
  ASCII-with-high-bit, not UTF-8) — getting this wrong silently corrupts imported attribute text.
- **Cutover operational expectations**: acceptable downtime for the final switch, and the
  rollback plan (e.g. keep the C server's data directory untouched and ready to relaunch) if
  something breaks post-cutover.
- **Numeric formatting fidelity** -- *resolved*: `clib.CNumbers` and `Value` port C's rules, checked
  against the oracle.

## Verification approach

- Unit tests per ported function/command against known input/output pairs (start from
  `denver-functions.txt` and vanilla `functions.c` doc comments).
- The oracle-diff harness (Phase 0.2) run in CI as part of `mvn test`, comparing
  `jmush` output to answers recorded from the compiled `../tinymush` for a growing corpus of real softcode snippets.
- End-to-end tests over real connections: `RestartTest` (`@restart` without a disconnect) and the
  session corpora (`SessionOracleTest`), which compare every byte a connection gets with the oracle.

# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project overview

jmush is a Java re-implementation of TinyMUSH (a text-based multiplayer game/MOO server). It covers the server, commands, queue and persistence, with the comsys, `@mail`, the HTTP API, SQL and Lua scripting as modules; what softcode and players observe must match TinyMUSH 3.0.

## Commands

The build is multi-module (DESIGN.md's module decision): the parent `pom.xml` lists `jmush-core` (the server and the module API; its tests are also published as a test-jar, so modules can reuse the oracle harness), `jmush-comsys` (the comsys, the first module), `jmush-mail` (`@mail`), `jmush-http` (the HTTP API), `jmush-sql` (`@sql`/`sql()`), `jmush-lua` (Lua scripts) and `jmush-flatfile` (the offline TinyMUSH flatfile tool). Optional subsystems are modules of their own, depending only on `jmush-core`.

- Build and run tests: `mvn clean install`
- Run a jmush server behind a relay (players stay connected through `@restart`): `mvn -Prelay -pl jmush-core compile exec:exec` (see `docs/knowledge/server/relay-and-restart.md`)
- Build the container image (`jmush`: the server, or `relay`, by its command; the build runs in Docker, no host JDK needed): `docker/build.sh [--push] [<tag>]`, image name from `$JMUSH_IMAGE`; `docker/k8s-deploy.yml` runs it on Kubernetes (see `docker/README.md`)
- Run a jmush server: `mvn -Prun -pl jmush-core compile exec:exec` (`-Djmush.conf=...` for another config; `game/netmush.conf` listens on port 6260 and enables the comsys, mail, http (HTTP on 6262) sql (unconnected until `sql_database` is set) and lua modules, whose jars `mvn install` copies into the git-ignored `game/modules`; a new game is `Wizard`/`potrzebie`, saved to the git-ignored `game/data/jmush.db` at checkpoints, `@dump` and shutdown -- delete it to start over; its log is the git-ignored `game/logs/jmush.log`, see `docs/knowledge/server/logging.md`)
- Import a TinyMUSH 3.0 flatfile into a new jmush dump: `mvn -q -pl jmush-flatfile compile exec:exec -Dflatfile.args="import <flatfile> <jmush.db> [comsys=<comsys.db>] [mail=<mail.db>]"` (flatten a GDBM database first with C's own `dbconvert <gdbm> x < <structure db> > <flatfile>`; the tool never overwrites a dump; modules' files go through the converters in `game/modules`' jars, so `mvn install` first; `help` lists them)
- Export a jmush dump back to TinyMUSH 3.0 files: `-Dflatfile.args="export <jmush.db> <flatfile> [comsys=<comsys.db>] [mail=<mail.db>]"` (C's `dbconvert <gdbm> i < <flatfile>` loads it; never overwrites a file)
- Run tests only: `mvn test`
- Run a single test class: `mvn test -pl jmush-core -Dtest=MushcodeParserTest` (inside a module directory, without `-pl`)
- Run a single test method: `mvn test -pl jmush-core -Dtest=MushcodeParserTest#testInteriorSpaceCompression`
- Command tests build their game with `TestGames` (in the test-jar): a config from text, objects, players, a processor, and `told(ctx, who)`
- Coverage report (JaCoCo): generated per module, e.g. `jmush-core/target/site/jacoco/index.html` as part of `mvn test`/`mvn install`
- Benchmarks (JMH, `jmush-core/src/bench/java`, `bench` profile, not part of normal builds/CI): `mvn -Pbench -pl jmush-core test-compile exec:exec -Djmh.args="-prof gc"` (a subset: `-Djmh.args="EvalBenchmark.ufun -prof gc"`). `gc.alloc.rate.norm` is bytes allocated per evaluation. See DESIGN.md's performance decision for the baseline and for why allocation work stays targeted. Structural code nearly all softcode runs through (function dispatch, `iter`/`map`/`fold`/`filter`, `u()`, `switch`, registers, object matching, `ConcatExpression`, `Value`) gets special scrutiny: no per-call regexes, capturing lambdas or throwaway key objects there. Give it an `EvalBenchmark` case and check `gc.alloc.rate.norm` when changing it -- per fork (3 by default), and under C2 too (`-jvmArgsAppend -XX:-UseJVMCICompiler`): the dev JDK's Graal JIT makes allocation bimodal across forks (see DESIGN.md's performance decision).

CI (`.gitlab-ci.yml`) runs `mvn clean install -B`, publishes JUnit XML from surefire/failsafe reports, and converts JaCoCo output to Cobertura format for coverage reporting.

Java target is 21 (see `pom.xml`'s `maven.compiler.release`); the codebase already uses modern-language features (e.g. records in `FunctionRegistry`).

## Where the details are

`docs/knowledge/index.md` lists topic files on how the code works now (Open Knowledge Format: Markdown with a short header). Before changing an area, read its topic there; it names the C functions ported, the quirks kept on purpose, and the tests. `jmush-comsys`, `jmush-mail`, `jmush-http`, `jmush-sql`, `jmush-lua` and `jmush-flatfile` each have a `CLAUDE.md` of their own. `DESIGN.md` holds decisions, plans and the listed divergences from C.

When a change makes a topic wrong or incomplete, update it in the same commit. Describe the current state, not how it came about; a new topic file also gets a line in the index. Put something in this file only if it matters for every session.

## Rules that apply everywhere

- **Compatibility**: what softcode and players can observe must match C TinyMUSH 3.0, quirks included; the implementation need not. A deliberate divergence is listed in `DESIGN.md`.
- **One game thread**: all game state belongs to it. The HTTP listener's and the dump writer's threads never touch game state.
- **Evaluate text** through `MushcodeParser.evaluate` (or `evaluateUncached`), never `parseCached(...).evaluateExpression`, or TRACE misses it.
- **C's rules for syntax**: `clib.CLocale` for case, whitespace and digits, `clib.CNumbers` for numbers -- never Java's `trim`, `toUpperCase`, `Character` or `Integer.parseInt`. What players write (names, case mapping) goes through `model.TextRules`.
- **Values** are compared with `equals`, never `==`.
- **Saved state**: a new mutable field on `MushObject` needs a marking setter and a place in `ObjectRecord`, `Snapshots` and the stores.
- **Failures**: never catch an unexpected exception and carry on; the server rolls back to the last checkpoint.
- **Logging** goes through `GameLog`, never `System.err`.
- **Naming**: `setX` mutates, `withX` returns a copy; four or more constructor parameters get a builder with bare-name setters, except on hot paths.
- **New functions and commands**: list the provider class in `BuiltinFunctions.providers()` or `BuiltinCommands.all()`. What TinyMUSH doesn't have also needs a help topic: in the module's `help.txt`/`wizhelp.txt` or the core's (see the help files in `docs/knowledge/server/connections.md`).

## Handling the oracle and production

- Don't re-record the whole oracle corpus (`-Doracle.rerecord=true`): the oracle has drifted. Record new cases only, and don't run `./oracle` meanwhile.
- On the oracle, never `@addcommand think` (the test harness depends on it), and never let a channel lose its last member by leaving (it crashed the server).
- Never run unindexed queries on production through `sql()`: the game thread waits for them.

## Licensing

jmush's own code is MIT (`LICENSE`); what is copied, generated or ported from TinyMUSH and other works stays under its authors' terms, reproduced in `NOTICE`. Both go into every jar's `META-INF` (the parent `pom.xml`'s `maven-resources-plugin` executions). When porting from or copying a source with its own copyright notice (check the C file's header: some differ from `copyright.h`), add it to `NOTICE`. Third-party libraries (used unmodified, not part of the source) go into `licenses/THIRD-PARTY.txt` with their licence texts instead; the image ships them in `/opt/jmush/licenses` with the libraries' source jars (not sqlite-jdbc's, 15 MB), and its build fails for a shipped jar the file doesn't name -- update the entry when adding or upgrading a runtime dependency.

## Reference material

`denver-functions.txt` documents non-standard mushcode functions/behavior from a specific TinyMUSH codebase (Denver mods) — useful as a spec reference when implementing new built-in functions or mushcode semantics, not code to be imported directly. `../tinymush` (sibling directory, a locally-built vanilla 3.0-p4 checkout) is the compatibility oracle described above.

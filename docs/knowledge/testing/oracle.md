---
type: Reference
title: "Compatibility oracle"
description: "Recording and replaying cases against a real TinyMUSH: corpora, worlds, queue settling, sessions, rebuilding the oracle."
tags: [testing, oracle]
---

# Compatibility oracle

`jmush-core/src/test/java/.../oracle/` (see `DESIGN.md`'s Phase 0) differential-tests jmush's
behavior against a real, locally-built `../tinymush` server: `OracleClient` (connection settings
from the env vars, loopback-only unless `ORACLE_ALLOW_REMOTE=true`/`-Doracle.allowRemote=true`,
rejects CR/LF in a line; raw-byte-faithful ISO-8859-1, sentinel-marker response framing, telnet; the
server drops non-printable and non-ASCII input bytes, so `CompatibilityOracleTest` and `OracleWorld`
pass inputs, names and attribute text through `TextRules.filterInput` too; avoid byte 0xFF, telnet's
IAC), `OracleCli` (interactive probe, `./oracle '<snippet>' '<snippet2>' ...` — batches multiple
snippets over one connection; `-c '<command>'` sends a raw command such as `@dig` and prints its
reply), `OracleCorpus` (loads/saves the JSON fixture files), `CompatibilityOracleTest` (JUnit corpus
runner; finds every `*.json` corpus file automatically, so a new category needs no code), and
`OracleFixtureRecorder` (regenerates fixtures from a live oracle).

## ANSI

**ANSI.** With `ansi_colors` on, C strips codes on delivery to a player without the `ANSI` flag
(`queue_string`), so `CompatibilityOracleTest` strips jmush's output the same way for such a viewer
(God included); `ansi.json` runs its cases as a world player with `ANSI` to record raw codes (Gson
writes ESC as `\u001b`).

## Command cases

`CompatibilityOracleTest` does **not** connect to a live oracle — it reads recorded
snippet→expected-output pairs from JSON fixture files under
`jmush-core/src/test/resources/oracle/corpus/` (one file per test category) straight off the
classpath, so `mvn test`/`mvn clean install` run it with no network access and no external server. **Command
cases** carry `"commands"` (lines the `as` player types, in order) and optionally `"check"` (an
expression God thinks afterwards) instead of `"input"`; a file with any command case realizes its
world per case.

The recorded `expected` is a transcript (`OracleWorld.transcript`): `> command`, then `viewer| line`
for what each viewer received (the actor first, then the world players, then God;
`OracleClient.drain` collects the others' output), then `= line` for the check. Objects a command
case creates show as `<<new1>>`, `<<new2>>`, ... by first appearance (`@dig`'s bare `room number N`
too) (the oracle finds them with `search(type=...)` before and after, and destroys them; jmush takes
those numbered at or above the world's top), world players are reset between cases (Limbo, homed
there, the flags in `OracleWorldSession.RESET_FLAGS` cleared -- add a flag there when a case sets a
new one on a player), and world players have `money` pennies (default `OracleWorld.PLAYER_MONEY`, 150),
given last in the setup since `@chown` charges the new owner.

Every non-command case runs through jmush's real `think` command, as on the oracle. Avoid SLAVE or
VERBOSE world players: the harness's sentinel `think`s fail or echo for them (cover those in unit
tests).

## Recording

To add cases, write just their `"input"` (omit `"expected"` entirely — an empty string is a real
recorded result) and run `mvn test -pl jmush-core -Dtest=OracleFixtureRecorder`: by default it only
records cases with no `expected` key and leaves other files untouched; `-Doracle.rerecord=true`
would record every case again: don't, for the whole corpus -- the long-lived oracle has drifted
(leftover objects on world players, pruned attribute names), so it only produces junk diffs; keep
the committed fixtures. (`OracleClient.login` lifts the server's per-connection command quota via
`@admin`, which otherwise throttles a session to one command per second after the first 100.) An
unrecorded case fails `CompatibilityOracleTest` with a pointer to the recorder.

Don't run `./oracle` while the recorder is running (or log in as a world player): both log in as the
same player, and `think` output goes to every connection that player has, which contaminates the
recording. Run the recorder against a live oracle (same
`ORACLE_HOST`/`ORACLE_PORT`/`ORACLE_USER`/`ORACLE_PASS` env vars as before) to (re-)populate the
`expected` fields in place, then review the diff and commit the updated fixtures.

## Config

**Config.** jmush runs the corpus with the oracle's own configuration: copies of its
`netmush.conf`/`alias.conf`/`compat.conf` live in `jmush-core/src/test/resources/oracle/conf/`
(`OracleWorld.loadOracleConfig()`); re-copy them if the oracle's config changes, but leave out its
`raw_helpfile man text/mushman` line: the MUSH Manual's own terms don't allow shipping it in this
repository.

## Worlds

**Worlds.** A corpus file may declare a `"world"` (players, rooms and things by symbolic key, with
owners, flags, parents, `location`, `home` (a room's dropto) and attributes, an optional `name` for
non-players (default `JmushFixture_<key>`; an exit's may carry `;` aliases), `zone` (`@chzone` by
God right after ownership, before flags it would strip; world players are un-zoned on reset),
`locks` (lock-type name to a typed key, set by the owner with `@lock/<type>` after all attributes,
since keys can only name existing user attributes; world players are `@unlock`ed on reset, as
`@wipe` keeps locks), plus `exits` (`source`, optional `destination`; God `@open`s each from inside
its source, since exits can't be teleported, then returns to Limbo -- heading its contents), applied
in a fixed order; `<<key>>` placeholders in attribute text become dbrefs on both sides).

Both sides model the oracle's real placement: Limbo `#0` (a God-owned room) holds God and the world
players (teleported there in declaration order, so they head its contents; it also holds non-world
players on the oracle, so don't list Limbo's contents), everything is homed in Limbo, and things
start in God's inventory, newest first, as `create()` leaves them and cases may say
`"as": "<player key>"` (default God, #1). `OracleWorld` builds the same world in a jmush `Database`
per case (mirroring C's `atr_encode` owner rule via
`AttributeValue.builder().setterOwner(..).objectOwner(..)`); `OracleWorldSession` realizes it on the
oracle with real commands, one extra connection per world player, and checks every setup reply,
failing the recording on anything unexpected.

Cases never contain dbrefs: inputs use `<<key>>` and recorded/compared outputs have world objects'
dbrefs normalized back to `<<key>>` (God's `#1` stays).

Oracle side effects: things are created per file (`create(name,)`), rooms with `@dig`, placed with
`@tel` and homed with `@link` and removed afterwards with `@destroy` + `@dbck` (3.0's `@destroy`
only marks them GOING); world players (`JmushMortal` etc., password `jmushtest`) persist and are
reset (teleported to Limbo and homed there, `@wipe`, parent, flags) before and after each file; #1
is never modified. Instance flags use `AttributeFlag` names in fixtures and are translated to 3.0's
`@set` keywords (`PRIVATE` → `no_inherit`, `MDARK` → `hidden`, ...); only those 8 are settable.
`OracleClient.command` brackets each command between two sentinels, so leftover output can't leak
into a result; what arrives outside them (queued commands' output) is kept for the next `drain()`.

## Queue settling

**Queue settling:** after each command of a command case the recorder polls `@ps/all` as God until
no player/object/wait entries or timed semaphores remain, then appends what each viewer received;
`@halt/all` ends every case. jmush's side (`CompatibilityOracleTest.settleQueue`) runs its
`QueueRunner`, moving the database clock a second per tick (or straight to the next due time). A
case that leaves a timed semaphore waiting makes the recorder wait it out
(`@wait 0=@wait me/30=...;@notify me` keeps it in one line).

The world reset clears QUIET first, since it silences the confirmations the reset checks. World
things not owned by God start HALTED (`@chown` sets it): queue cases `@set` them `!halted` first;
HALTED is in `RESET_FLAGS`. `OracleFixtureRecorder` is deliberately not named
`*Test`/`*Tests`/`*TestCase`, so Surefire's default include globs skip it during normal runs.

## Session corpora

**Session corpora** (`src/test/resources/oracle/sessions`): for behavior that lives on connections,
a `SessionScript` types lines on several real sockets, on the oracle to record
(`mvn test -pl jmush-core -Dtest=SessionFixtureRecorder`; leave `expected` out of the steps; a
script with any unrecorded step is recorded as a whole) and on a jmush `GameServer` to replay
(`SessionOracleTest`), comparing what every connection receives after each line. `<<key>>` is the
dbref a setup step with `ref` found; `screen` steps (login, logout, quit) keep only the program
prompt (`<GA>` is telnet GOAHEAD) and the closing; a step with `wait` lets that many seconds pass
after its line (real ones on the oracle, the server clock moved in the replay); a login step with
`from` keeps the connection's output from that text on (after the text files), with `record_login`'s
site and time normalized (`login.json`); `MAIL:` notices are dropped; no step may use the `sync`
connection. The script makes its own players and destroys them.

## Module corpora

**Module corpora**: a module subclasses `CompatibilityOracleTest` (overriding `corpusDirectory()`
and `processor(built)`, e.g. `Game.assemble(built.database(), List.of(new ComsysModule()))`) and
`OracleFixtureRecorder` (`corpusDirectory()`) in package `oracle`, with its corpus in its own
directory. A world may list `setup` commands (`as` + `command`, typed on both sides before every
case; what they cause is discarded) and, for state outside the object database, oracle-only
`godReset` (typed by God first) and `playerReset` (each world player) commands, run when the world
is set up and torn down.

## Rebuilding the oracle

Building `../tinymush` on a modern toolchain needs a few patches (current
`config.guess`/`config.sub` for the bundled `gdbm-1.8.0`, `-fgnu89-inline`, `-lcrypt`,
`sys_errlist`→`strerror`) — see git history on the initial oracle-setup commit if rebuilding from
scratch. **Production is not vanilla 3.0-p4** — see `DESIGN.md`'s Decisions/Phase-0-checklist for
the 34 local `-D` flags found, and its "Production patches" for what jmush models of them. The
patched source isn't available: build those from their descriptions.

See also: [Queue and control commands](../commands/queue-and-control.md).

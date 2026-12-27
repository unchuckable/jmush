---
type: Reference
title: "Persistence"
description: "Saved records, change marks, background dumps, SqliteStore, module sections, crash handling."
tags: [persist]
---

# Persistence

`persist` (see DESIGN.md's Persistence decision): the in-memory model is the only live copy; storage
is read once at startup and written at dumps, behind a storage-neutral layer.
`ObjectRecord`/`AttributeRecord`/`DefinitionRecord`/`Section` are the saved forms (enums by Java
name, CONNECTED never saved, values of deleted attribute definitions left out); `Snapshots` is the
only converter between them and the model (`record`, `restore` -- which rebuilds the player alias
index and leaves `@daily` cron entries to the server's startup); `Store` (`load()`, `exists()`,
`save(Snapshot)` for everything, `update(Changes)` on top of the last dump) is all an implementation
provides, and it must never change the existing dump in place.

C flatfiles are the separate `jmush-flatfile` tool's business (`jmush-flatfile/CLAUDE.md`, the
modules' C file converters included). Tests: `PersistenceTest`, `ComsysModuleTest`,
`GameServerTest`.

## Change marks

**Change marks**: every `MushObject` setter calls `Database.markChanged` (one bit per dbref; `add`
marks too), and `AttributeTable` keeps the ids of definitions made, changed or deleted, so a dump
converts only what is marked; the marks are taken when the dump begins and set again if it fails.
Deleting a definition makes the dump rewrite every object with a value of it (else the next start
would find values without a definition; `Snapshots.restore` leaves such values out with a warning
and marks their objects). Module sections are built at each dump and written if they differ from the
last one's.

A new mutable field on `MushObject` must go through a marking setter and into
`ObjectRecord`/`Snapshots`/the stores; `CompatibilityOracleTest` checks after every command case
that each object whose record changed was marked (`assertChangesMarked`).

## Background writing

**Background writing**: `Persistence.start()` (checkpoints, `@dump`: `Dumps.start`) makes the
immutable records on the game thread and hands them to the store on a thread of its own;
`Dumps.running()` is C's `mudstate.dumping` ("Dumping. Please try again later.", for `@dump` and
`@restart`; a due checkpoint waits), `await()` waits and settles the marks, `dump()` does both
(`@restart`, shutdown), and `dumpAll` (the crash dump) waits first. Nothing outside the records may
be touched on that thread. A dump without changes writes nothing, unless the file is gone.

## SqliteStore

`SqliteStore` (sqlite-jdbc; `meta` table with `format` 2) copies the last dump with `VACUUM INTO` to
`<file>.new`, applies the changes there (unjournaled: it's scratch until renamed), fsyncs, keeps the
old file as `<file>.prev` and renames the new one over it atomically; `save` (nothing loaded, or no
file) writes everything into a new one. `MemoryStore` is for tests.

## Module sections

Modules save through `ModuleContext.persistent(SectionHandler)`: a section named after the module,
of typed tables the module declares
(`Table.of(name, Column.text(..), Column.integer(..).optional(), ..)`, rows by `table.row(..)`, read
back by column name -- `Row.text`/`integer`); `SqliteStore` makes each an SQL table
`<module>_<table>` (`_row` keeps the order; `section_table` lists them with their columns), loaded
right after installation (so `install` sets up a new game's state and a loaded game replaces it);
sections of modules that aren't loaded are kept and written back.

## Startup

`Main` loads `snapshot_database` (jmush-only directive, default `data/jmush.db` in the game
directory) or starts `db_make_minimal`, attaches the modules' sections, sets the database's `Dumps`
and dumps on the way out (a signal waits for it).

## Failures

**Failures** (C's fatal-signal handling, `signal_action`): an exception or `Error` out of
`GameServer.run` -- a jmush bug, which may have left a command half done -- never reaches the dump:
`Main` writes the state to `<file>.CRASH` for inspection and logs the last command started
(`CommandProcessor.lastCommand`, C's `report()`); with `signal_action default` (C's default) and a
relay, the server broadcasts "GAME: Fatal error caught, restarting with previous database.", hands
the sessions over as `@restart` does (`GameServer.crashed`) and exits 1, so the next server starts
from the last checkpoint with everyone still connected (a session survives only if its dbref is
still a player of the same name -- `RestartState.playerOf`; otherwise it's disconnected, as C's
`load_restart_db` closes a descriptor whose dbref isn't a player); `signal_action exit`, or no
relay, disconnects everyone. No per-command catching: a half-done command's state is never kept
(decided 2026-12-20). `RestartTest`; `MainTest` runs `Main` itself as a process (exit statuses, the
files it leaves, signals; `module crash` = the test class path's `CrashModule`).

## Commands

`DumpCommands`: `@dump` ("Dumping...", `dump_message`/`postdump_message` broadcasts; its
`/structure`, `/text`, `/flatfile` switches all make the one kind of dump), `@shutdown` ("GAME:
Shutdown by X", then `Connections.shutdown`: the server closes every connection with "Going down -
Bye" and `Main` dumps; `/abort` throws an `AbortedException` out of the loop: the crash dump, no
other, no hand-over of sessions), `@restart` (see [Relay](relay-and-restart.md)), `@dbclean` (God only, as C:
forgets user attribute names no object has a value of; numbers aren't reused; `commands-dump.json`,
`DumpCommandsTest`); `GameServer` checkpoints every `dump_interval` from `dump_offset` while
`checkpointing` is enabled.

See also: [Relay and @restart](relay-and-restart.md), [Module API](modules.md).

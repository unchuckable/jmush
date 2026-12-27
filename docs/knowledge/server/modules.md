---
type: Reference
title: "Module API"
description: "How optional subsystems are found, installed and hooked in."
tags: [modules]
---

# Module API

`module` is how optional subsystems (comsys first, later e.g. a bboard from a third-party jar) plug
in -- see DESIGN.md's module decision. A `MushModule` (`name()`, `install(ModuleContext)`) is found
by `ModuleLoader` on the class path or in the game's `module_directory` (default `modules`; each jar
in its own `URLClassLoader` under jmush's, scanned in file-name order, declared in
`META-INF/services/com.github.unchuckable.jmush.module.MushModule`) and enabled by a `module <name>`
config line; the lines' order is the hook order.

## install

A fresh instance per game: `install` reads settings (`ModuleContext.setting` = `MushConfig.claim`: a
catalog directive stops being NOT_HONORED and reads by C's handler rules, a module's own stops being
UNKNOWN_DIRECTIVE), keeps per-game state on the database (`state(type, value)` =
`Database.setExtension`; read back with `db.extension(type)` -- never static fields) and registers
commands (`commands(Class...)` for `@MushCommand` providers, `CommandEntry.builder()` for generated
ones; a built-in's name wins, reported), function providers (like `functions.builtin`'s; a duplicate
name fails the start) and hooks: `LineHandler` (in `CommandProcessor.run` after the lead-ins, before
`home` -- where C checks comsys aliases), `ConnectionListener` (`GameServer`: after "has connected",
before `@aconnect`; after CONNECTED is cleared, before `@adisconnect`), `PlayerListener` (after
`Players.create`).

`starting(Game)` (does nothing by default) is called by `Main` once the game is loaded, before any
command runs: for work better done then than when a player first needs it (Lua's warm-up). Tests that
only `Game.assemble` don't get it.

## Help

`MushModule.help(command)` is what the module adds to the game's `help` and `wizhelp`: by default the
resources `help.txt` and `wizhelp.txt` in the package of the module's class, in the format of
`game/text/help.txt`. `help modules` names the first topic as the one to start at. See the help files
in [Connections](connections.md); check a module's texts with `HelpChecks.assertDocumented`.

## Assembly

`Modules` holds the installed result (hook arrays: free without modules) on the `CommandProcessor`
(`modules()`), since `model` can't depend on it. `Game.assemble(db, modules)` builds config ->
modules -> function registry (module functions before `function_alias` resolution) -> parser ->
command table -> processor, for `Main` and tests alike. Problems are `MODULE_PROBLEM` diagnostics.

## Adapters and class loaders

`FunctionRegistry` adapts each provider through a lookup in the provider's own class
(`privateLookupIn`); for a class in another loader's module, where `LambdaMetafactory` can't get a
full-privilege lookup, it falls back to `MethodHandleProxies` (a little slower; module functions
aren't hot paths) -- so `FunctionAdapter.EagerFunctionHandler` is public. In a GraalVM native image,
which can't define classes at runtime, `ProviderSupport.adapt` builds each adapter as a compiled
lambda `invokeExact`ing the method's handle instead (`ProviderSupport.DIRECT_ADAPTERS`;
`-Djmush.directAdapters=true` forces that path on the JVM, for tests and for the native-image
agent). Resources load by absolute path (the native image's lookup doesn't resolve `..`).

## Tests, state and hooks

Tests: `ModuleLoaderTest` (a class-path `EchoModule`, and a module compiled at test time into a jar
in a temp module directory). A module's C file (`comsys.db`, `mail.db`) converts through its own
`flatfile.api.ModuleFileConverter` for the `jmush-flatfile` tool (see `jmush-flatfile/CLAUDE.md`).
`ModuleContext.persistent` (the module's saved state, see [Persistence](persistence.md)), `ObjectListener`
(`destroyed`: in `destroy_obj` where C calls `channel_clr`; `playerDestroyed`: `destroy_player`'s
`comsys_chown`); code without the processor at hand finds the hooks with `Modules.of(db)` (the
processor keeps them on the database). `Connections.boot` is `boot_off`. C's subsystem switches
(`have_comsys`, `have_mailer`) read 0 in `config()` until their module claims them
(`MushConfig.SUBSYSTEM_SWITCHES`).

See also: [Persistence](persistence.md), [Configuration](configuration.md).

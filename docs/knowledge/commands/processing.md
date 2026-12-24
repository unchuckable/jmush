---
type: Reference
title: "Command processing"
description: "process_command, the command table, declaring commands with @MushCommand, shared helpers, @addcommand and @hook."
tags: [commands]
---

# Command processing

`command`: `CommandProcessor.typed(player, line)` /
`process(player, cause, interactive, line, args)` runs one command line as one command (fresh
`CommandState`; returns the `ExecutionContext`, whose notifications are what was delivered to whom).
It ports `process_command` up to the built-in table: leading spaces dropped (that form is `%c`,
`CommandState.currentCommand`), `space_compress`, lead-ins (`CommandTable.prefix`), the table (first
word lowercased, `/switches`, `NOSQUISH`), else the line is evaluated (side effects stand),
enter/leave aliases are tried, then `$`-commands (a zone parent room's exits among them), and `Huh?`
answers.

Before the table come `home` and exit names (`MoveCommands.typedHome`/`typedExit`: the location's
exits with parents, then the master room's, for those who may `goto`). `processCmdent` ports
`process_cmdent`: invoker type ("Command incompatible with invoker type."), `CommandAccess.check`
(`check_access`), switches (`Switch.matches` = `minmatch`; unique vs. `MULTIPLE`, `NOEVAL`), and the
argument shapes of `CallSequence` (`ONE_ARG`/`TWO_ARG`/`ARGV`,
`INTERP`/`NOINTERP`/`UNPARSE`/`STRIP`/`STRIP_AROUND`; a TWO_ARG first argument is always evaluated;
a non-interactive command evaluates unless `NOINTERP`, so a queued `think` evaluates twice).

Unevaluated arguments go through `mushcode.ParseTo` (`parse_to` with its in-place transformation and
`parse_to_cleanup`, `arglist` = `parse_arglist`'s split; the parser's own `StringUtils.parseTo` only
finds ends). `CommandAccess.invalidObjectType`/`buildingRefused` are the checks `processCmdent` and
`check_command` share.

## Declaring a command

A command is a `CommandEntry` (name, switches, perms, key, call sequence, `CommandHandler`),
receiving a `CommandCall`. Declare one with `@MushCommand` (repeatable; `switches` as
`@CommandSwitch`es in `minmatch` order, `multiple` for `Switch.MULTIPLE`, or `switchTable` naming a
`static final List<Switch>` field for computed/shared tables) on a `static void` handler of a
provider class whose parameters are the parts of the call it uses, in any order --
`ExecutionContext`, `MushObject` (the player), `Database`, `int` (the key), up to two `String`s
(`arg1`, `arg2`, by position; as many as the calling sequence passes), `List<String>` (`ARGV` only),
or the whole `CommandCall` -- checked and bound by `CommandScanner` at startup (a method handle per
handler; a lone `CommandCall` gets a `LambdaMetafactory` lambda), so helpers take the
`ExecutionContext` (the player is its executor) rather than the call (final, private constructors --
`@MushFunction`'s convention, checked by the shared `functions.ProviderSupport`);
`CommandScanner.scan(classes)` adapts the handlers once at startup. List a new class in
`BuiltinCommands.all()`; only generated commands (the `@<attribute>` ones, the logged-out ones) are
built programmatically.

## The command table

`CommandTable.of(commands, config)` applies the config's `access` lines first (`cf_access`:
`MushConfig.commandAccess`, `CommandAccess.modifyBits` over `access_nametab` -- `dark` reads as
unknown, as C's `f > 0` test sees its sign bit; `cmd/switch` changes the switch's perms; whatever
doesn't resolve is reported as `INVALID_VALUE`), then adds `__name` forms and the config's `alias`
lines (`MushConfig.commandAliases`; `cmd/switch` aliases become their own entry; unresolvable ones
reported as `ALIAS_PROBLEM`).

## Shared helpers

`mushcode.Matching` holds the shared noisy `match_thing`/`match_controlled`,
`mushcode.Payment.payOrTell` is `payfor` with "You don't have enough Pennies.",
`MushcodeParser.evaluateKeepingRegisters` evaluates with the `%q`s put back, `model.Parents` is
`ITER_PARENTS` (`chain` to iterate; the hottest walks -- `getInherited`, `$`-commands, exits -- are
plain loops around `visits`, which allocate nothing; only `lparent()` has its own loop, for C's
order of checks), `AttributeTable.isCurrent` whether a value's definition still exists (a mark on user-defined ones,
kept by `delete`, `rename`, `addAlias` and `enablePatchAttribute`);
`noisyMatch`/`noisyResult` (`match_everything`/any `ObjectMatching` steps, then `match_status`'s
messages via `notify`; use them rather than spelling the failure messages out), `parse_attrib` and
`find_wild_attrs`; `mushcode.Hearing` is `Hearer`/`handle_ears` ("X is now listening.");
`MushObject` keeps the `HAS_STARTUP`/`HAS_DAILY`/`HAS_FORWARDLIST`/`HAS_LISTEN` flags with their
attributes; `commands-setting.json`.

## Changing the table at runtime

**Table changes** (`TableCommands`, `predicates.c`): `@addcommand` (an entry whose handler is
`AddedCommand`, C's `ADDENT` list, newest first; it takes the name over -- the built-in's aliases
follow if the name was its own -- and `__<name>` keeps the built-in, which
`CommandTable.builtin(name)` returns: use it where C uses `goto_cmdp`/`enter_cmdp`/`leave_cmdp` or
walks the static table), `@delcommand`, `@listcommands` (alphabetical, a listed divergence) and
`@hook` (`CommandHooks`, kept by the `CommandTable` per entry, so `access` and `copy` carry them;
evaluated by the hook's object, the player as enactor, `EV_FIGNORE`, around `processCmdent`'s
dispatch and around exits and enter/leave aliases; never for added commands).

Added commands match the rebuilt line (own name, switches, rest) against each attribute's text past
its first character; `addcommands_*` honored. Nothing saved. `commands-addcommand.json`,
`TableCommandsTest`. Never `@addcommand think` on the oracle (the harness's sentinels are `think`s).

See also: [$-commands and listeners](user-commands-and-listeners.md), [Messages and speech](messages-and-speech.md).

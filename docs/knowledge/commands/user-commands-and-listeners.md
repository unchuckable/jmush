---
type: Reference
title: "$-commands and listeners"
description: "Pattern matching on attributes, @startup and @aconnect, the $-command search order."
tags: [commands]
---

# $-commands and listeners

## Listeners

**Listeners**: `mushcode.CommandPatterns.match` is `atr_match` (`^`-listens and `$`-commands: the
USE lock first, attribute order, `NOPROG`, the first unescaped `:`, `REGEXP` via `Regexp` with `%0`
the whole match, `NOPARSE`; with parents, a child's attribute hides the parent's and `PRIVATE` ones
stay home); `WildcardMatcher.capture` is `wild()`: each wildcard's text (empty ones `null`, as C
frees them; the first 10), C's shortest-first assignment computed without its exponential
backtracking (`WildcardCaptureTest` fuzzes it against a brute-force statement of that rule, which
`wildcard-captures.json` checks on the oracle: 200 random patterns).

Queue entry arguments may be `null` (C's NULL), which `@ps/long` skips. `GameServer` queues
`@aconnect`/`@adisconnect` (with the reason as `%0`; the player's, the master room's and its
contents' with `use_global_aconn`/`global_aconn_uselocks`, the `$`-command ones
(`require_cmds_flag`, `match_own_commands`, `player_match_own_commands`, `local_master_rooms`), the
location's zone's) and runs `@startup`s before its loop (`process_preload`). `commands-listen.json`.

## $-commands

**`$`-commands**: `command.UserCommands` is `process_command`'s search after the table, with the
evaluated line (NOPARSE patterns get it as typed): own commands (`match_own_commands`), the
location's contents and the location, the inventory; then ZONE parent rooms' contents
(`local_master_rooms`), the location's zone (a zone room: its exits -- `MoveCommands.typedZoneExit` --
then its contents; a zone thing itself), the player's ZONE parents and zone; then the master room's
contents and the room; a matching STOP object ends it.

`CommandPatterns` keeps a per-object index of its `$`/`^` attributes (`MushObject.patternCache`,
dropped when a value whose old or new text starts with `$`/`^` is set or cleared, and on
`AttributeTable.version` changes -- a definition deleted, renamed, hidden by an alias or given other
flags, but not a new name, which softcode makes all the time; literal-prefix prefilter, compiled REGEXP), so a search allocates
nothing until a pattern matches; USE locks, HALTED, COMMANDS and parent shadowing are checked live
per search. `CommandBenchmark` (50 objects x 100 patterns, no match). `commands-user.json`,
`UserCommandsTest`.

See also: [Command processing](processing.md), [Queue and control commands](queue-and-control.md).

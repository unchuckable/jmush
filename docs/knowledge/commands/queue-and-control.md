---
type: Reference
title: "Queue and control commands"
description: "The command queue, semaphores, pipes, @force, @dolist, @switch, @cron."
tags: [commands, cque.c]
---

# Queue and control commands

## Queue

**Queue** (`cque.c`): `model.CommandQueue` on the `Database` (`db.queue()`) holds the player,
object, wait and semaphore queues (entries: player, cause, semaphore + attribute, `waitUntil` epoch
seconds, command text, args, register texts), `halt` (`halt_que` with its refunds), `second`
(`do_second`: only the *first* due `@wait` per second -- C's loop follows a link `give_que` has just
cleared, oracle-verified -- but every timed-out semaphore wait), `notify` (`nfy_que`, a
`CommandQueue.NotifyMode`: `FIRST`/`ALL`/`DRAIN`; released entries keep their semaphore, which `@ps`
shows), `nextTimeout` (`que_next`), `addTo` (`add_to`), the per-owner count and `queueMax`
(`QueueMax`: `A_QUEUEMAX` -- 0 if somebody else set it or it has attribute flags, as C reads its
owner prefix --, `player_queue_limit`, wizards `db_top+1`).

`mushcode.Queue.waitQue` is `setup_que` + `wait_que` (`Queue.add` without a delay or semaphore)
(HALTED players queue nothing; `wait_cost` paid, refunded when the entry runs or is halted, plus 1
per `machine_command_cost` chance; over the limit the owner's queue is halted and the object set
HALTED). `Verbs`' action attribute is queued for the thing.

`command.QueueRunner.runTop` is `do_top` (entries split on `;` with `ParseTo`, run through
`CommandProcessor.process` non-interactively, registers loaded from the entry; the queue's global
registers always cleared afterwards). Registers: like C, typed commands share the queue's global
`%q`s until the queue runner clears them; `isolated_registers` (jmush-only) isolates each typed
command. `GameServer`: `second()` once per epoch second, `que_next` bounds `select`, then
`runTop(queue_idle_chunk / queue_active_chunk)`.

## Queue commands

`QueueCommands`: `@trigger` (`parse_attrib`, arguments not evaluated), `@wait` (`<secs>` or
`<obj>[/<secs>|/<attr>]` semaphores; a failed match notifies twice, as C), `@notify` (`/all`,
`/first`, `=<count>`; counts the semaphore down by `count` even below zero, so later waits run at
once) and `@drain` (`do_notify`; an unknown attribute means `Semaphore`), `@halt` (`/all`,
`Can_Halt`), `@kick` (a nested `do_top` through the processor -- `CommandProcessor.of(db)`, or
`find` where code may run without one -- its commands' messages copied into its own), `@timewarp`
(`CommandQueue.warp`, `Connections.warpTimer`; `commands-timewarp.json`, `KickCommandsTest`), `@ps`
(`/all`/`/brief`/`/long`/`/summary`, `show_que` formats).

C computes due times from `time(NULL)` but compares them (and answers `secs()`) with `mudstate.now`,
refreshed once per alarm tick, so delays can come out a second longer there; jmush reads one clock --
don't put `secs()` differences in queue cases.

## Pipes

**Pipes**: in a queued command list, `cmd;|cmd` runs the first command with what its executor is
told captured (`CommandState.startPipe`/`pipeOutput`: `raw_notify`'s text plus CRLF per line,
LBUF-cut; a piping thing captures too, and counts as a hearer, `Hearing.isHearer(ctx, x)`) and hands
it to the next as `%|` (`ContextExpressions.PIPE_OUTPUT`, `CommandState.pipeInput`, empty outside
pipes), up to `notify_recursion_limit` pipes (`QueueRunner`,
`CommandProcessor.process(..., pipeInput, capture)`); typed commands never pipe.
`commands-queue.json`, `QueueCommandsTest`.

## Control commands

**Control commands** (`ControlCommands`): `@@` (nothing), `@force` and the `#<obj> <command>`
lead-in (`do_force_prefixed`: the whole line evaluated, then split at its first space), `@dolist`
(`##`/`#@` replaced textually -- `StringUtils.replaceString`, C's `replace_string`, shared with
`parse()`/`loop()` --, `/delimit`, `/notify` queues `@notify me`), `@switch` (cases evaluated and
`Locks.wildMatch`ed, `#$` replaced, `/first`/`/all`, else `switch_default_all`), `@verb`
(`Verbs.performVerb`: a missing message attribute is C's `-1`, so its default shows, unlike
`A_NULL`; unreadable messages fall back to defaults, no action without control of the victim -- and
new user attributes are ODARK), `@eval` (only its argument's evaluation) and `@function` (see
`functions.UserFunction`). Each queues with the command's `%0`-`%9` (`CS_CMDARG`) and current
registers. `commands-control.json`, `ControlCommandsTest`.

## Cron

**Cron** (`timer.c`): `model.CronTable` on the `Database` (`db.cron()`, C's `cron_head`: newest
first, not saved) parses `call_cron`/`parse_cronlist` time strings exactly (a parse error is
reported but the entry is still made; missing fields before the weekday are a syntax error) and
matches minutes like Vixie cron (restricted day-of-month and day-of-week: either). Setting `@daily`
replaces the object's entry with `0 <events_daily_hour> * * *` and clearing it drops it
(`Database.dailyChanged`, from `MushObject`); `GameServer` adds entries for inherited `@daily`s at
startup (`CronCommands.preloadDaily`) and runs `CronCommands.check` at every minute boundary while
`eventchecking` is enabled (it queues the attribute for its object, which is its own enactor);
`destroy_obj` drops an object's entries.

`CronCommands`: `@cron`, `@crondel` (only `obj/attr` or `#n` -- `@crondel me` fails as in C, so the
corpus resets with `@crondel [num(me)]`; an unknown attribute says "No match." and then clears all
of the object's entries), `@crontab`. `commands-cron.json`, `CronCommandsTest`.

See also: [$-commands and listeners](user-commands-and-listeners.md).

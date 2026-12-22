---
type: Reference
title: "Movement, looking and items"
description: "Verbs, moving, look, @teleport, get, drop, give, kill, use, enter and leave."
tags: [commands, move.c, look.c]
---

# Movement, looking and items

## Movement and looking

**Movement** (`move.c`/`look.c`): `mushcode.Verbs` is `did_it`
(`Verbs.didIt(ctx, player, thing).message(..).others(..).action(..).perform()`) (message to the
actor, other-message to its location prefixed with its name, `%q` registers saved around both;
`Charges`/`Runout` bookkeeping; the action attribute is queued). `command.Movement`: `move_object`
(list surgery, then the mover looks: `look_in`), `move_via_generic`/`_exit`/`_teleport` with
`process_leave_loc`/`_enter_loc` (dark/wizard quietness, `dark_actions`,
`terse_shows_move_messages`, "X has left."/"has arrived.", `@oxenter`/`@oxleave`, Pueblo VRML),
`move_exit` (variable exits' `ExitTo`), `divest_object` (KEY things), sticky droptos.

`MoveCommands`: `goto` (`do_move`, also `home`; `move_match_more`), `look` (`do_look`, possessive
`box's coin` = `match_possessed`, `/outside`; `look_obey_terse` on means `look` does *not* obey
TERSE, as in C) and `@teleport` (`do_teleport`: TeloutLock up to the room, JUMP_OK + TportLock,
`fascist_teleport`, through an exit).

`command.Looking`: `look_in`/`look_simple`/`show_desc` (`Idesc` from inside,
`HTDesc`)/`look_contents` (`can_see`, `ConFormat`)/`look_exits` (parents, `ExitFormat`, TRANSPARENT
"leads to" lines)/`unparse_object`/`look_atrs` (only with `quiet_look` off), with Pueblo links.
`@create` moves the new thing with `move_via_generic`. `commands-movement.json`, `MoveCommandsTest`.

## Carrying and entering

**Carrying and entering**: `ItemCommands` -- `get` (neighbors and exits, long fingers' dbrefs, else
`MoveCommands.matchPossessed`; an exit one controls joins one's exit list, `Locations.moveExit`),
`drop` (`DropLock`, then `Movement.droppedDropto`: a STICKY thing goes home, else the room's dropto
unless the room is STICKY), `give` (things past GiveLock/ReceiveLock, or money: a thing's `Cost`
with change, `earn_limit`, Steal's negative amounts, never to exits or guests), `inventory`,
`score`, `kill`/`slay` (`do_kill`: the cost clamped to `kill_min_cost`..`kill_max_cost`, success
when the database's random draw mod `kill_guarantee_cost` is below it -- drawn for `slay` too, as C;
a killed thing's queue halted, `Kill`/`OKill`/`AKill`, half the cost as insurance, the victim sent
home and divested; `[Suspect]` reports to wizards) and `use` (UseLock, `Use`/`OUse`/`AUse`);
`MoveCommands`' `enter`/`leave` (`do_enter_internal`, EnterLock/LeaveLock, `Efail`/`Lfail`) and
`typedAlias`, `process_command`'s enter/leave aliases (`LeaveAlias` on the location, then neighbors'
`EnterAlias`, with the evaluated line, after the table and before `$`-commands).
`commands-objects.json` (the oracle's world players carry leftovers of other files -- `Safe`s,
`Widget`s --, so its `inventory` cases run as `stranger`), `ItemCommandsTest`.

See also: [Locations, matching and names](../model/locations-and-matching.md), [Queue and control commands](queue-and-control.md).

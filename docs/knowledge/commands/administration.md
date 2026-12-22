---
type: Reference
title: "Administration commands"
description: "@enable and @disable, @boot, @toad, player creation, passwords, @power, repair commands."
tags: [commands, wiz.c]
---

# Administration commands

## Control flags

**Control flags** (`wiz.c`): `model.ControlFlag` is `control_flags` (`enable_names`; all on but
`god_monitoring`, not saved) on the `Database` (`isEnabled`/`setEnabled`), switched by
`WizardCommands`' `@enable`/`@disable`: `building` (GLOBAL_BUILD commands for non-`Builder`s),
`interpret` (GLOBAL_INTERP commands; `Queue.waitQue` queues nothing), `dequeueing`
(`CommandQueue.second`, `QueueRunner.runTop`), `cleaning` (the periodic `@dbck`) and `logins`
(`GameServer`: non-wizards get `down_file` + `down_motd_message`, as `failconn`; a full game shows
`full_file` + `full_motd_message` too; wizards hear "*** Logins are disabled."); `idlechecking` (the
idle check), `checkpointing` and `eventchecking`; `god_monitoring` is only remembered.
`commands-control-flags.json` (never disables logins or dequeueing -- the harness needs both;
`godReset` re-enables everything).

## Players

**Player administration**: `WizardCommands` also has `@boot` (`/port` by descriptor number =
`Connections.bootPort`, `/quiet`; BOOT power or wizard), `@toad` (a HALTED thing with one penny
named "a slimy toad named ...", `chown_all` to the toader or the given player unless `/no_chown`,
connections booted), `@newpassword`, `@poor` (God), `@cut` and `@motd`/`@listmotd`
(`MushConfig.setMotd` changes the four messages at runtime; the motd files go out through
`Connections.sendFile`, C's `fcache_send`); `PlayerCommands`: `@pcreate`, `@robot` (`Players.create`
with a robot owner: `robot_cost`, Inherits, the ROBOT flag, arriving in the creator's location),
`@password`, `@alias` (a player's goes into the player index too --
`Database.addPlayerAlias`/`removePlayerAlias`, `player_htab`'s alias entries, which `playerByName`
reads after names; one alias per player, dropped when the object stops being a player; any other
object's is an ordinary attribute, God-only by `Set_attr`), `@last` (`model.LoginData` = `LDATA` in
`Logindata`, which `GameServer` records at every login and failed password, `record_login`,
reporting failures and the previous login to the player, and `Lastsite`) and `@power` (`power_set`:
control_all, guest and use_sql are God's, the rest wizards').

`commands-players.json` (only refusals for world players and God: never toad, boot or re-password
them; `@password` changes the actor's back in the same case; jmush's world players have the oracle's
password), `GameServerTest` (booting, toading, MOTDs over real connections), `SearchCommandsTest`
(`@poor`, `@cut`).

## Repair commands

**Repair commands** (`RepairCommands`): `@fixdb` (`db.c`: sets
owner/location/contents/exits/next/pennies raw, a failed value match sets `#-1` after the message;
`/rename` by `ok_player_name` and `lookup_player` -- even a player's own name is "in use") and
`@freelist` (`object.c`: a clean garbage `#n` to the head of `Database.freelistHead`, its
predecessor relinked); `RepairCommandsTest` (no oracle cases: they'd damage its database).

See also: [Configuration](../server/configuration.md), [Connections](../server/connections.md).

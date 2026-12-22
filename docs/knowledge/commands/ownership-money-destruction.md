---
type: Reference
title: "Ownership, destruction, money and quotas"
description: "@chown, @chzone, @destroy and @dbck, pennies, quotas."
tags: [commands, object.c]
---

# Ownership, destruction, money and quotas

## Ownership

`ChownCommands` (`@chown` for objects and `obj/attr` values, `/nostrip` --
`strippedFlags`/`stripsPowers`, shared with `@chownall`, `@chzone` and `@clone`; `@chownall` =
`chown_all`, also used by player destruction; the flags stripped come from `stripped_flags`;
`commands-ownership.json`; `@chzone`, which strips non-players like `@chown` and may use
`AttributeAccess.checkZoneForPlayer`).

## Destruction

**Destruction** (`object.c`): `DestroyCommands`' `@destroy` (`/instant` via `Destruction.destroy`,
the per-type dispatch `purge_going` uses too, `/override`; `Safe`, `destroyable`, `instant_recycle`
for DESTROY_OK) only marks GOING; `Destruction.dbck` (`@dbck`, at server start, and every
`check_interval` from `check_offset` in `GameServer`) runs `make_freelist`, `check_dead_refs` (owner
messages: parent/zone cleared, home reset, dropto removed; exits to GOING places go too), the chain
checks' visible part (GOING exits and exits of GOING locations destroyed; what's inside a GOING
location sent home), `check_floating` ("You own a floating room") and `purge_going`
(`destroy_thing`/`_exit`/`_player`/`empty_obj`/`destroy_obj` with its refund messages; a player's
possessions `@chownall`ed to its `Destroyer`, connections booted).

`destroy_obj` leaves clean GARBAGE (GOING, God's, in no list), which `Database.newObjectRef` reuses
from the freelist `@dbck` builds, lowest dbref first (`create_obj`). `commands-destroy.json` (the
oracle's freelist holds earlier files' garbage, so reuse is in `DestroyCommandsTest`).

## Money

**Money**: `MushObject` pennies (C's internal `Money` attribute), `model.Money`
(`payfor`/`giveto`/`payfees`/`canpayfees` (whose free check ignores IMMORTAL); `deposit` =
`OBJECT_DEPOSIT`), `money()`.

## Quotas

**Quotas**: `model.Quotas` (`load_quota`/`save_quota` over the `Quota` limits and `RQuota` remaining
attributes, five slots: total, room, exit, thing, player; `canpayquota` -- whose typed check excuses
the *acting* player's freedom, as C --, `add_quota`/`pay_quota`, `Free_Quota`), checked by
`ChownCommands.canPayFees` (`canpayfees` with both messages) and charged by `Money.payFees` wherever
C does: `create_obj` (creator, and a new player its own `player_quota`; `@pcreate` and guests charge
the creator `starting_quota`), `link_exit`'s takeover, `@chown`, `chown_all`, `destroy_obj`'s
refund; only with `quotas` on.

`QuotaCommands`: `@quota` (all switches; C's log lines not written). Missing slots read 0 where C
reads uninitialized memory. The flatfile import runs `fix_typed_quotas` on files without
`V_TQUOTAS`. `commands-quota.json` (display and setting; `commands-quota-enforced.json` switches
quotas on with `@admin` in its world `setup` and off in `godReset`), `QuotaCommandsTest`.

See also: [Building and setting](building-and-setting.md), [Persistence](../server/persistence.md).

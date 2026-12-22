---
type: Reference
title: "Permissions, zones and locks"
description: "Perspective, zone control, Boolexp parsing and lock evaluation."
tags: [permissions, locks]
---

# Permissions, zones and locks

## Perspective

**Perspective**: permission checks that can involve zone control --
`AttributeAccess.examinable`/`controls`/`nearbyOrControl`/`exitVisible`/`locatable`/`seeAttr`/`readAttr`/`checkRead`,
`ObjectMatching`, typed `Boolexp` parsing -- take a `model.Perspective` (database + `couldDoit`),
because a zone's ControlLock can run softcode; `ExecutionContext` implements it, so function bodies
pass `ctx`. `Perspective.withoutLocks(db)` is for tests and tools (throws if a lock actually needs
evaluating).

## Zones

**Zones**: `MushObject` has C's `zone`; `AttributeAccess`'s `check_zone` grants control of a
CONTROL_OK object to whoever passes its zone's ControlLock, up the zone chain (`have_zones`,
`zone_recursion_limit`; per-check depth, not C's global counter); `ZoneFunctions`:
`zone`/`inzone`/`zwho`/`zfun`.

## Locks

**Locks**: `model.Boolexp` is `boolexp.c`'s parse tree (sealed records; `parse` in stored mode --
`(#123)` dbrefs only, what lock attributes hold -- or typed mode -- names matched as the locker, C's
messages; `null` is C's `TRUE_BOOLEXP`, which passes; `unparseStored`/`unparseFunction`).
`mushcode.Locks` evaluates (`eval`, `couldDoit` with KEY/PASS_LOCKS, `lockType` for `lock_sw` names,
`wildMatch` = `wild_match` with `>`/`<` compares); `@obj` nesting is counted in `CommandState`
against `lock_recursion_limit`; `attr/value` keys run softcode with registers restored.
`AttributeAccess.readAttr` is `Read_attr` (`seeAttr` minus the lock-attribute exclusion).
`LockFunctions`: `lock`/`elock`.

See also: [Attributes](attributes.md).

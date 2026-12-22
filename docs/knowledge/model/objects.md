---
type: Reference
title: "Game objects and the database"
description: "MushObject, DbRef, Flag, Power, naming and builder conventions, and the Database array and player index."
tags: [model]
---

# Game objects and the database

`model` has no dependencies on `mushcode`. `model/MushObject` is a mutable game object: a `DbRef`
(defaults to `DbRef.NOTHING`), name, `ObjectType` (C's `TYPE_*`, default `THING`), owner and parent
dbrefs, a set of `Flag`s, a set of `Power`s, and its own attribute values. Setters
(`setX`/`addFlag`/`addPower`) mutate and return `this` for chaining;
`getFlags`/`getPowers`/`getAttributes` return unmodifiable views.

## Conventions

Naming convention across the codebase: `setX` mutates (and may return `this`), `withX` returns a
modified copy (as in `EvalFlags`) — don't mix them. Types with many (≈4+) or unclear (nullable,
several same-typed) constructor parameters get a fluent builder with **bare-name** setters —
`Diagnostic.builder().kind(k).directive(d).build()`,
`ExecutionContext.builder().parser(p).database(db).player(x).build()`, `AttributeValue.builder()`,
`ConfigDirective.builder()` — except on hot paths (e.g. `ExecutionContext.withFrame`, per nested
evaluation), which keep direct constructors.

## Object fields

`model/DbRef` is the dbref value type, a `record DbRef(int number)` (`#123`, the C `dbref` `int`
typedef); `DbRef.parse` (canonical `#-?digits`, C `atoi` wrap) is for tools and the oracle harness --
softcode reads dbrefs via `CNumbers.parseDbref`. `MushObject.isGood(x)` is C's `Good_obj` on a
looked-up object (null-safe); names default to `""` and are never `null`.

## Flags, types and powers

`Flag` is `flags.c`'s `gen_flags` table (70 flags, with `PUEBLO_SUPPORT`'s `HTML`) in table order —
the order `flags()` displays — with C name, letter, flag word and listing `Visibility`
(`NOSPOOF`/`SUSPECT`/`SLAVE` wizard-only, `HAS_*` God-only); `forSymbol(char)` and `forName` (exact
C name; aliases come from config via `Database.flagByName`). Object types aren't flags
(`ObjectType`, with C's letters: `R`, space for THING, `E`, `P`). `Power` is `powers.c`'s
`gen_powers` table (constant = C name uppercased, `forName`).

## The database

`Database` holds the objects in an array indexed by dbref number, like C's `db[]`
(`get(DbRef)`/`get(int)` are index lookups with no key object; walk `0..top()-1` for every object;
`add` refuses dbrefs above `MAX_DBREF`), a player-name index like C's `player_htab` ( `PlayerIndex`;
`playerByName`, `connectedPlayers`; `MushObject` reports name/type/CONNECTED changes to the database
it was added to; `@alias` names come in through `addPlayerAlias`), plus one `AttributeTable`;
`Database.GOD` is `#1`.

See also: [Persistence](../server/persistence.md), [Attributes](attributes.md).

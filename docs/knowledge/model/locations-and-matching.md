---
type: Reference
title: "Locations, matching and names"
description: "Contents and exit lists, moving objects, match.c matching, name comparison."
tags: [model, match.c]
---

# Locations, matching and names

## Locations

**Locations** are C's own fields on `MushObject` (`location`, `contents`, `exits`, `next`, `link`,
each with C's per-type meaning: a room's `location` is its dropto, an exit's is its destination and
its `exits` its source). Contents and exit lists are C's singly linked lists through `next`, newest
first (`insert_first`), so `lcon()`/`next()` order comes out exactly. `ObjectType` carries
`object_types`' capabilities
(`hasContents`/`hasLocation`/`hasExits`/`hasHome`/`hasDropto`/`hasSiblings`).

`model/Locations` gives the typed views (`home`, `dropto`, `exitSource`, `exitDestination`), the
`DOLIST` walk (`list`/`contents`/`exits`, stopping at a self-linked member like C, and bounded so a
corrupt cycle can't hang), `whereIs`/`whereRoom`/`nearby`, and `move` (`move_object`'s list surgery
only; messages and triggers belong to commands).

`AttributeAccess` adds `locatable`, `exitVisible` (keyed by an `EnumSet<ExitKey>`, C's `VE_*` bits,
built by `exitKey`), `isDark` (C's `Dark`: only on a wizard or a non-`Alive` object) and `isLight`.

## Matching

`ObjectMatching` is `match.c`: an instance is C's match state (`init`/`initCheckKeys`, the `match_*`
steps, `matchEverything(Set<Option>)`, usually `ObjectMatching.EXIT_PARENTS` or `NO_OPTIONS`;
`initCheckKeys` adds the lock bonus, evaluated through the `Perspective`, since locks can run
softcode). Results are `MushObject`s, not dbrefs (an object carries its `DbRef`, and callers nearly
always need the object): `result()`/`lastResult()` return the object or `null`, with C's status
dbrefs as `isAmbiguous()`/`matchedHome()`.

The static `shortcut` decides a good `#n` or `me` (which no other step can beat) without the state;
the quiet static `match` (`parse_attrib`'s view) and the noisy `mushcode.Matching.matchThing` (C's
"I don't see that here."/"I don't know which one you mean!") use it first.

Confidence order: dbref > token (`me`, `here`, `*player`) > full name > word prefix; exits match
only whole `;`-names (darkness unchecked), carried exits then the location's, each up the parents;
then neighbors, then possessions. `*player`: exact name, else a unique connected-player prefix,
never a DARK one. Ties are `AMBIGUOUS` unless `no_ambiguous_match` (C then picks randomly, jmush the
last candidate -- deliberate). Name walks are in-place `DOLIST` loops, not list copies (hot path).

## Names

`NameMatching` holds `stringutil.c`'s `string_compare`/`string_prefix`/`string_match`
(`stringMatchAt` for its position)/`matches_exit_from_list`; `ObjectNames.firstName` is an exit's
displayed name (`streq()` uses it too).

See also: [Permissions, zones and locks](permissions-zones-locks.md), [Movement, looking and items](../commands/movement-and-items.md).

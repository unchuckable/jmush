---
type: Reference
title: "Building and setting"
description: "@set, attribute setting, @lock, @create, @dig, @open, @clone, @link."
tags: [commands, create.c, set.c]
---

# Building and setting

## Setting

`SetCommands` (`set.c`): `@set` (flags via `flag_set` and each `Flag`'s `Setter` = its `fh_*`
handler, attribute flags from `indiv_attraccess_nametab`, `attr:value` and `attr:_obj/attr` through
`set_attr_internal` -- inherited flags, `Set_attr` = `AttributeAccess.setAttr`, `fwdlist_ck`),
`&attr`, the generated `@<attribute>` commands (`attributeCommands()`, listed first in
`BuiltinCommands.all()` since C's win name clashes), `@wipe`, `@lock`/`@unlock` (`lock_sw` switches,
typed `Boolexp` keys, `obj/attr` locks the value);

## Building

`BuildCommands` (`create.c`): `@create` (`createObject` = `create_obj` for rooms/things/exits --
costs, `building_limit`, `autozone`, `Database.defaultParent` (`thing_parent` and the like: any
number, unchecked, as C; `commands-default-parents.json`), `NewObjs`, `ok_exit_name`;
`new_home`), `@dig` (exits both ways, `/teleport`), `@open` (`open_exit`: link and the back exit, `/inventory`), `@clone` (`atr_cpy`
with `Write_attr`, or `/parent`; `stripped_flags`, `/cost`, `/preserve`, `/nostrip`, `/inherit`;
rooms' droptos and exits' destinations re-linked through `link_exit`; `Aclone` if the owner stays,
else HALTED; `clone_copies_cost`), `@name`, `@parent`, `@link` (exit destination with takeover and
costs, home via `can_set_home`, room dropto, `Linkable`/`Passes_Linklock`) and `@unlink`;
`commands-building.json`.

See also: [Ownership, destruction, money and quotas](ownership-money-destruction.md).

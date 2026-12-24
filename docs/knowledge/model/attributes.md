---
type: Reference
title: "Attributes"
description: "Attribute definitions, the generated built-ins, the attribute table, values, inheritance and read checks."
tags: [attributes]
---

# Attributes

**Attributes** (see DESIGN.md's "attribute definitions as identity" decision): an
`AttributeDefinition` (name, definition `AttributeFlag`s) is compared by identity and plays the role
of C's attribute number; its `id` is a persistence/import key only, never used in-memory or visible
to softcode. `BuiltinAttributes` is **generated** from `db.c`'s `attr[]`/`attrs.h` (159 entries,
constants named after the C `A_*` macros, mixed-case display names like `Desc`) — regenerate with
`java tools/GenerateBuiltinAttributes.java ../tinymush/src > jmush-core/src/main/java/com/github/unchuckable/jmush/model/BuiltinAttributes.java`
then `mvn spotless:apply`, rather than hand-editing (it fails loudly on any entry it can't resolve).

## The table

`AttributeTable` is `atr_str`/`mkattr`: case-insensitive lookup with 31-character truncation,
built-ins first, new user attributes uppercased and `ODARK`, `ok_attr_name` rules, delete (old
values become orphaned) and rename (values follow). `lookup` remembers what it found by the name's
exact spelling (at most `MAX_FOUND`, never a miss), emptied whenever `version()` changes; anything
new that changes an existing definition must go through `namesChanged`. `@attribute` (`command.AttributeCommands`,
`do_attribute`: `/access` via `AttributeTable.setFlags` on user definitions only, `/rename`,
`/delete`, `/info`; `commands-attribute.json`, `AttributeCommandsTest`).

## Values and access

`MushObject` stores `AttributeValue`s (text, optional explicit owner, instance flags) in a
`LinkedHashMap` keyed by definition, reproducing C's per-object `al_add` order; setting empty text
clears. `AttributeAccess` also ports
`Controls`/`Control_All`/`nearby_or_control`/`Long_Fingers`/`See_Hidden`, flag visibility
(`flagVisible`, `hasVisibleFlag`) and `decode_flags` (`flagString`). It ports `atr_get`/`atr_pget`
(`getInherited`: 10-level `@parent` walk, `AF_PRIVATE` on instance and definition, a value without
explicit owner takes the *read* object's owner) and
`See_attr`/`See_attr_explicit`/`check_read_perms` (`checkRead` → `ReadCheck` with C's `#-1 ...`
messages), plus the `God`/`Wizard`/`Inherits`/`Royalty`/`See_All`/`Examinable` predicates. Zone
control goes through `check_zone` (see [Zones](permissions-zones-locks.md)); `read_remote_desc`/`parent_recursion_limit` come
from the database's config.

See also: [Building and setting](../commands/building-and-setting.md), [Permissions, zones and locks](permissions-zones-locks.md).

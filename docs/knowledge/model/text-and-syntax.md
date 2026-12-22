---
type: Reference
title: "Text versus syntax"
description: "When to use CLocale (MUSH syntax) and when TextRules (player text); C-locale helpers."
tags: [text, clib]
---

# Text versus syntax

**Text vs. syntax** (see DESIGN.md's text decision): MUSH syntax -- `%`-letters, digits, numbers,
`isspace` whitespace, flag/attribute/function names -- uses `clib.CLocale` (the `clib` package: C's
library rules, shared by `config` and `model`; also
`skipSpace`/`skipNonSpace`/`stripLeading`/`compressSpaces` -- use them rather than hand-written
whitespace loops -- and `minmatch`, the name-table prefix rule every switch, option and permission
name uses; `clib.ModifyBits` is `cf_modify_bits`' word loop and status, `clib.CBuffers` C's
SBUF/MBUF/LBUF sizes; `CommandAccess.searchNametab` is `search_nametab`) (C's ctype in the C locale:
ASCII-only case, `isspace` = space and 9-13); never Java's Unicode-aware
`Character`/`toUpperCase`/`equalsIgnoreCase`/`trim`/`strip` for it.

Text -- case mapping (`ucstr`/`lcstr`/`capstr`, `%N`), name matching (`NameMatching` takes a
`TextRules`), connection input (`filterInput`, C's printable-ASCII `process_input` filter) and
encoding -- goes through `model.TextRules`, from `Database.text()` (`text_mode`; only `COMPATIBLE`
exists yet).

See also: [Values and errors](../softcode/values-and-errors.md).

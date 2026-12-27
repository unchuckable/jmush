---
type: Reference
title: "ANSI in softcode"
description: "Color codes: letter tables, stripping, visible length, and how cutting functions keep codes."
tags: [ansi]
---

# ANSI in softcode

**ANSI** (`ansi.json`): `mushcode.Ansi` holds C's two letter tables, `strip` (`strip_ansi`: ESC up
to and including the next C-locale letter) and `visibleLength` (both allocation-free without an
ESC); `AnsiFunctions`: `ansi`/`stripansi` (`ansi` counts its `LBUF_SIZE - 5` limit from its own
result, not C's enclosing buffer -- a listed divergence: tracking C's write position slowed every
call); `strlen`/`ljust`/`rjust`/`center`/`pos`/`lpos` measure visible text (`pos` strips only its
haystack).

With `fix_ansi` on, `ansi()` ends with `ESC[9m` (`Ansi.ANSI_END`), which an outer `ansi()` replaces
with its own codes and `GameServer.queueString` sends as a reset. Attributes hold it, production's
imported ones too; a new way out for text must translate it (`Ansi.endsToNormal`) or strip it, or
terminals strike the text through.

Cutting (`ansi-cutting.json`): `mid`/`left`/`right`/`delete` copy codes through with
`Ansi.copyVisible` (codes run to the next `m`, C's `ANSI_END` -- not `strip`'s next-letter rule --
kept even inside the removed part, a reset unless the last code was `ESC[0m`), `strtrunc`/`columns`
cut with `Ansi.truncate` (next-letter rule, a reset after any code), `translate` ports
`translate_string`'s code conversion literally (`ansi_numtab`, in-place NUL writes included) and
`edit` ports `edit_string`/`replace_string_ansi`. Each checks for an ESC first and keeps the plain
path unchanged; build odd codes for cases with `before(ansi(r,x),\[)` (a bare ESC). `columns`
evaluates its list (and a separator longer than one character) a second time, as C does.

See also: [Built-in functions](builtin-functions.md), [Compatibility oracle](../testing/oracle.md).

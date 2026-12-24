---
type: Reference
title: "Scripts"
description: "Script attribute values, @script uploads, their display and storage (jmush-only)."
tags: [scripts, modules]
---

# Scripts

The core's side of scripting; the language is a module's ([jmush-lua](../../../jmush-lua/CLAUDE.md)).

**Value**: `AttributeValue.script()` is an `AttributeScript` (language, source; 8000 characters, printable ASCII and tabs). The value's `text()` is the encoded form, `lua:1:<base64 deflate>`, so `get()`, searches, `u()` and `$`/`^` matching see nothing to run. Code that rebuilds a value from text must carry `script` along (`Resolved.script()`, `Builder.script`), or the copy is plain text. Writing text over a script is refused (`&`, `set()`, `@edit`); clearing isn't.

**Storage**: the SQLite store ends the flags column with ` SCRIPT`; the dump format is unchanged. The flatfile tool exports the encoded text and imports it as plain text.

**Upload**: `@script obj/attr=<language>`, only as typed by a connected player (`Connections.isTyping`; not the queue, `@force` or the HTTP API). The connection's next lines go to a `Connections.LineCapture` up to `.` or `.abort`, without quota; a refused upload swallows them too. `Descriptor` therefore queues lines with tabs, 8-bit bytes and empty ones, and `printable` cuts them down for commands. Over `@restart` the capture hands over the lines that rebuild it. The language's `check` must pass for the script to be saved.

**Display**: `examine` shows `NAME [S lua]:` and the source; `@decompile` shows the upload. Neither gets past `output_limit` when several large scripts are shown at once.

**Module API**: `ModuleContext.scriptLanguage`; `CommandQueue.slot()` numbers the queue entry or typed line, for budgets.

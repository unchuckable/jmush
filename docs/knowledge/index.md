---
okf_version: "0.3"
title: jmush code knowledge
description: "How the jmush code works now, by topic. Read the topic for the area you are about to change."
---

# Softcode

* [Mushcode parser and evaluation](softcode/parser.md) - How mushcode text becomes an Expression tree and is evaluated: contexts, eval flags, TRACE, nodes, where spans end, dynamic function names.
* [Values and errors](softcode/values-and-errors.md) - Value (immutable strings, number reading and formatting, truthiness) and the exceptions and constants behind #-1 results.
* [Function registry](softcode/function-registry.md) - Declaring built-in functions with @MushFunction, argument evaluation and arity, adapters, @function user functions.
* [Built-in functions](softcode/builtin-functions.md) - The provider classes with the function bodies, their shared helpers, number reading, output limits, regexps, randomness, time, side-effect functions.
* [ANSI in softcode](softcode/ansi.md) - Color codes: letter tables, stripping, visible length, and how cutting functions keep codes.

# Object model

* [Game objects and the database](model/objects.md) - MushObject, DbRef, Flag, Power, naming and builder conventions, and the Database array and player index.
* [Locations, matching and names](model/locations-and-matching.md) - Contents and exit lists, moving objects, match.c matching, name comparison.
* [Text versus syntax](model/text-and-syntax.md) - When to use CLocale (MUSH syntax) and when TextRules (player text); C-locale helpers.
* [Permissions, zones and locks](model/permissions-zones-locks.md) - Perspective, zone control, Boolexp parsing and lock evaluation.
* [Stacks, variables and structures](model/transient-state.md) - Per-object runtime state that is never saved: stacks, x-variables, structures and instances.
* [Attributes](model/attributes.md) - Attribute definitions, the generated built-ins, the attribute table, values, inheritance and read checks.

# Commands

* [Command processing](commands/processing.md) - process_command, the command table, declaring commands with @MushCommand, shared helpers, @addcommand and @hook.
* [Messages and speech](commands/messages-and-speech.md) - Notify (puppets, @listen, forwarding), and say, pose, @pemit, whisper, page.
* [Building and setting](commands/building-and-setting.md) - @set, attribute setting, @lock, @create, @dig, @open, @clone, @link.
* [Ownership, destruction, money and quotas](commands/ownership-money-destruction.md) - @chown, @chzone, @destroy and @dbck, pennies, quotas.
* [Movement, looking and items](commands/movement-and-items.md) - Verbs, moving, look, @teleport, get, drop, give, kill, use, enter and leave.
* [Queue and control commands](commands/queue-and-control.md) - The command queue, semaphores, pipes, @force, @dolist, @switch, @cron.
* [$-commands and listeners](commands/user-commands-and-listeners.md) - Pattern matching on attributes, @startup and @aconnect, the $-command search order.
* [Inspection and search](commands/inspection-and-search.md) - examine, @decompile, @sweep, @search, @stats, @mark, @list.
* [Administration commands](commands/administration.md) - @enable and @disable, @boot, @toad, player creation, passwords, @power, repair commands.

# Server

* [Connections](server/connections.md) - The network loop, login, WHO, idle check, guests, site rules, help files, Pueblo, @program.
* [Relay and @restart](server/relay-and-restart.md) - The relay in front of the server, the supervisor and image, the relay protocol, handing sessions over.
* [HTTP listener and request contexts](server/http.md) - The core side of HTTP: the listener, its threads, and capturing a request's output.
* [Persistence](server/persistence.md) - Saved records, change marks, background dumps, SqliteStore, module sections, crash handling.
* [Logging](server/logging.md) - Log categories, GameLog and the Logback configurations.
* [Configuration](server/configuration.md) - Reading netmush.conf, honored directives, production patches, the directive catalog, @admin.
* [Module API](server/modules.md) - How optional subsystems are found, installed and hooked in.
* [Scripts](server/scripts.md) - Script attribute values, @script uploads, their display and storage.

# Testing

* [Compatibility oracle](testing/oracle.md) - Recording and replaying cases against a real TinyMUSH: corpora, worlds, queue settling, sessions, rebuilding the oracle.

# Modules

* `jmush-comsys/CLAUDE.md` - The channel system.
* `jmush-mail/CLAUDE.md` - `@mail` and mail aliases.
* `jmush-http/CLAUDE.md` - The HTTP API: `apikey()`, `@webhook`, `/api`.
* `jmush-sql/CLAUDE.md` - `@sql` and `sql()`.
* `jmush-lua/CLAUDE.md` - Lua scripting: `lua()`, `@lua`, `require`, limits.* `jmush-flatfile/CLAUDE.md` - Import and export of TinyMUSH files.

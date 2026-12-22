---
type: Reference
title: "Logging"
description: "Log categories, GameLog and the Logback configurations."
tags: [log]
---

# Logging

`log` (see DESIGN.md's logging decision: logs aren't compatibility surface, so entries are jmush's
own, not C's `STARTLOG` texts): SLF4J over Logback. `LogCategory` is C's `logoptions_nametab`, one
logger `jmush.<name>` each (`SERVER` = `LOG_ALWAYS`, never switched off);
`GameLog.at(config, category[, level])` returns an event builder -- a no-op if the `log` directive's
bit is off (read live, so `@admin log=...` applies at once) -- and subjects go in as key-values
(`GameLog.object(x)` = `Name(#n)`), never into the message.

On hot paths (every command, every typed line) check `GameLog.enabled` first. `log_options` has no
effect; `divert_log` is unhonored (routing is Logback's). Configuration: `Main.configureLogging`
sets `jmush.game` and picks the game directory's `logback.xml`, else the bundled
`jmush-server-logback.xml` (rolling `logs/jmush.log`, errors on the console); `RelayMain` picks
`jmush-relay-logback.xml` (console); anything else gets `logback.xml` (console warnings).

Only `Main`/`RelayMain` choose a configuration, so neither may touch a logger before that.
`logback-classic` is a runtime dependency: main code compiles against `slf4j-api` only (tests use
Logback's `ListAppender`, `GameLogTest`). `@logrotate` (in `DumpCommands`) only answers and logs. No
`System.err` in server code.

See also: [Configuration](configuration.md).

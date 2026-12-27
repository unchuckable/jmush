---
type: Reference
title: "Connections"
description: "The network loop, login, WHO, idle check, guests, site rules, help files, Pueblo, @program."
tags: [net, bsd.c]
---

# Connections

`net` is the game's network loop, on the one game thread (DESIGN.md: a selector, not
thread-per-connection). `GameServer` ports `shovechars` (refill quotas, `process_commands`
round-robin, then `select`), `do_command` (the logged-out table, exact case, before login;
`net.Logins` holds `check_connect`'s `co`/`cd`/`cr` prefixes, retries, `max_players`),
`announce_connect` (ends with `record_login` and a look at the location; clears
VACATION)/`_disconnect`, `shutdownsock` (QUIT shows the quit file, LOGOUT returns to the connect
screen) and `raw_notify`/`queue_string` (ANSI stripped for non-ANSI players, white after
every reset for NOBLEED ones); `WhoList` is
`dump_users` (its column header is `Database.doingHeader`, `mudstate.doing_hdr`; `@doing` -- in
`ConnectionCommands` -- sets each connection's text through `Connections.setDoing`, cut like
`sane_doing`, so without a server it's "Not connected."), `Descriptor` a `DESC` (`process_input`:
printable ASCII only, backspace/DEL echo, lines past an LBUF lost; `queue_write` drops the oldest
block past `output_limit`), `TextFiles` the `fcache` (all twelve of C's files, relative to the game
directory; `reload` is `fcache_load` with its size report, reached by `@readcache` through
`Connections.reloadTextFiles`).

`Connections.connected()` is the snapshot `lwho`/`ports`/`conn`/`idle` (`InfoFunctions`) read.
`sessions/idle.json`.

## Interactive input (@program)

**Interactive input** (`ProgramCommands`): `@program`/`@quitprogram`; the pending program
(`Connections.Program`) sits on each of the player's `Descriptor`s, its commands in `ProgCmd`, and
`GameServer.handleProgram` (`handle_prog`) queues them for the programmer with the next line as `%0`
(a `|` line is an ordinary command). `commands-program.json` holds refusals only -- a program that
starts on the oracle takes the harness's own input -- and `sessions/program.json` and
`program-edge.json` (see the oracle section) record real ones; `program()` is the `program_function`
patch's, in `SideEffectFunctions`.

## Daily pay

At the first login of a day (`connect_player`, `Logins.payDaily`) a player with less than
`earn_limit` gets its `Allowance` attribute's number (inherited too; it may be negative) or, without
one, the `paycheck`. The day is the first ten characters of `Last`, so a year isn't noticed. It is
paid before the login can still be refused (`max_players`, logins disabled), as in C; wizards and
others with free money get nothing. `sessions/paycheck.json`.

## Idle check

**Idle check** (`checkIdle`, C's `check_idle`, every `idle_interval`): `idle_timeout` or the
`Timeout` attribute (`Descriptor.timeout`, read at login and when the player's own attribute
changes), `conn_timeout` before login, `idle_wiz_dark` (`Descriptor.autoDark`, WHO's `d`); `select`
waits at most a second, so timers run on a quiet server.

## Guests

**Guests** (`command.Guests`, `mguests.c`): `connect <name starting with guest_prefix>` makes
`<prefix>N` from the `guest_char_num` prototype (flags less `stripped_flags`, pennies, zone, parent,
attributes; locked to itself), destroying disconnected guests first; guests get the guest file, turn
DARK on disconnect.

## Sites

**Sites** (`config.SiteRule`, `cf_site`/`site_check`): `MushConfig.accessSites()`/`suspectSites()`,
first match wins, IPv4 only; a `Descriptor`'s `hostInfo` decides the badsite refusal at accept, the
registration screens, guest refusal, the `[Suspect site: ...]` broadcasts and WHO's site flags.
Tests in `GameServerTest`, `SiteRuleTest`.

## Help files

**Help files** (`help.c`): `MushConfig.helpFiles()` (`help`/`wizhelp` raw by default, then
`helpfile`/`raw_helpfile` lines), one generated command each (`command.HelpCommands`, added by
`CommandTable.of(commands, config)`; `help_write` with prefix lookup and wildcard lists),
`command.HelpFile` indexing the `.txt` at load as `mkindx` + `helpindex_read` would (no `.indx`
files), `HelpFiles` on the database (`Main` loads them; `OracleWorld` attaches the oracle's copies
from `src/test/resources/oracle/text`). The texts are vanilla 3.0-p4's -- may need edits for jmush's
divergences (DESIGN.md). `commands-help.json`, `HelpCommandsTest`.

**What jmush adds** (`command.HelpSupplements`, `HelpFile.with`; jmush-only): `Main` merges texts of
jmush's own into `help` and `wizhelp`, never into other help files or the oracle's -- the core's
(resources `command/help/<help|wizhelp>.txt`), each switched-on production patch's
(`command/help/patch/<directive>.<help|wizhelp>.txt`) and each installed module's
(`MushModule.help`: by default the resource `help.txt`/`wizhelp.txt` next to the module's class) --
and two topics made up from what the game runs, `modules` and `patches`. A topic the game's file has
stays the game's (also one C's prefix rule hides), so a game can replace any of them; a new topic's
full name wins over an older topic's prefix, its own prefixes don't. `@readcache` reads the files
again and keeps the supplements. In these texts a blank line is a line with a space (empty ones
aren't shown). `HelpSupplementsTest`, and `HelpChecks` (test-jar): lines under 80 characters, no
topic the game's file has, a topic for every command and function.

## Pueblo

Pueblo as in the oracle's `PUEBLO_SUPPORT` build: the greeting, `PUEBLOCLIENT` (the connection gets
the HTML flag on its player), `<pre>`-wrapped WHO, and `CommandState.Sink.notifyHtml`
(`raw_notify_html`: HTML messages only to HTML players, no line ending).

## Delivery

The server attaches itself as the `CommandProcessor`'s `CommandState.Sink` (messages go to
connections as they're made, instead of being kept in `CommandState.notifications` as tests and the
oracle harness read them) and as the `Database`'s `model.Connections` (`logged_out`: the
`quit`/`who`/... commands in `command.ConnectionCommands` act on the typing connection).

## Players and startup

`model.Players`: `create_player` (with `create_obj`'s player part), `check_pass` (`crypt(pw, "XX")`
via commons-codec), `db_make_minimal`; new players get
`player_parent` (`sessions/player-parent.json`); `model.ObjectNames`:
`ok_name`/`ok_player_name`/`ok_password`. `Main [netmush.conf]` runs a server
(`mvn -Prun compile exec:exec`, default `game/netmush.conf`, port 6260 so the oracle's 6250 stays
free); it loads its dump (see [Persistence](persistence.md)), or a new game starts as the minimal database: Limbo #0
and Wizard #1, password `potrzebie`. Tests: `GameServerTest` (real sockets on port 0),
`PlayersTest`.

See also: [Relay and @restart](relay-and-restart.md), [HTTP listener and request contexts](http.md).

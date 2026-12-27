---
type: Reference
title: "Configuration"
description: "Reading netmush.conf, honored directives, production patches, the directive catalog, @admin."
tags: [config, conf.c]
---

# Configuration

`config` (no dependencies on the rest of jmush except `clib`) is the `netmush.conf` layer.
`ConfigLoader.load(path)` reads it like `conf.c`'s `cf_include` (`#` comment lines,
`directive value`, trailing `#` comments, `include` relative to the including file; ISO-8859-1;
`fgets` chunking, so a last line without newline is skipped like C's; include cycles/depth/total
bounded -- a listed divergence). Values follow C's handlers: `cf_int`'s cap (catalog `extra` column)
and 64-bit `sscanf` wrap, `cf_string`'s truncation to its buffer; `MushConfig`'s honored directives
are one `Setting` table driving set/`display`/`describe`, a value from the file and from `@admin`
goes through one `apply(Change)` (`Change` reads it by C's handlers and says problems as diagnostics
or messages), and `report()` drops duplicates so alias consumers can resolve repeatedly.

## Honored directives

`MushConfig` has typed getters, with C's defaults, for the directives jmush honors (`mud_name`,
`dark_sleepers`, `see_owned_dark`, `read_remote_name`/`_desc`, `public_flags`,
`lattr_default_oldstyle`, `function_invocation_limit`/`_recursion_limit`, `parent_recursion_limit`,
`notify_recursion_limit`, `stack_limit`, `variables_limit`, `structure_limit`, `instance_limit`,
`search_cost`, `trace_topdown`/`trace_output_limit`, `access` lines, `no_ambiguous_match`,
`ansi_colors`, `switch_default_all`, `addcommands_match_blindly`/`_obey_stop`/`_obey_uselocks`, the
speech ones (`space_compress`, `player_listen`, `pemit_any_object`, `pemit_far_players`,
`robot_speech`, `quiet_whisper`, `page_cost`, `page_requires_equals`), `booleans_oldstyle`,
`objeval_requires_control`, `safer_passwords`, `examine_public_attrs` (no effect, as in C;
`commands-options-on.json` covers these), `kill_min_cost`/`_max_cost`/`kill_guarantee_cost`,
`sweep_dark`, `events_daily_hour`, `dump_interval`/`dump_offset`/`dump_message`/`postdump_message`,
the network ones (`port`, `timeslice`, `command_quota_max`/`_increment`, `retry_limit`,
`max_players`, `site_chars`, `player_starting_room`/`_home`, `player_name_spaces`, the money ones
(`starting_money`, `paycheck`, `earn_limit`, `create_min_cost`/`_max_cost`, `sacrifice_factor`/`_adjust`,
`link_cost`, `open_cost`, `dig_cost`, `clone_copies_cost`, `money_name_plural`/`_singular`), the
quota ones (`quotas`, `typed_quotas`, `room_quota`/`exit_quota`/`thing_quota`/`player_quota`,
`starting_quota` and the four typed `starting_*_quota`s), the building ones (`building_limit`,
`autozone`, `default_home`, `wizard_obeys_linklock`, `room_parent`/`exit_parent`/`thing_parent`/
`player_parent`), the movement and looking ones
(`exit_calls_move`, `indent_desc`, `find_money_chance`, `quiet_look`, `look_obey_terse`,
`terse_shows_contents`/`_exits`/`_move_messages`, `format_contents`/`_exits`, `dark_actions`,
`fixed_home_message`/`fixed_tel_message`, `fascist_teleport`, `move_match_more`, `master_room`), the
`*_file` paths, `motd_message`, `wizard_motd_message`).

## jmush-only directives and production patches

The jmush-only directives are `Setting` rows with a jmush description instead of a catalog entry, so
they aren't reported as unknown: `text_mode` (`config()` doesn't know it -- no C build has it),
`module`/`module_directory` (see [Modules](modules.md)), `isolated_registers` (each typed command gets fresh
`%q` registers instead of C's queue-global ones), `snapshot_database` (see [Persistence](persistence.md)),
`relay_listen`/`relay_secret_file` (see [Relay](relay-and-restart.md)), `http_listen` (see [HTTP](http.md)), and one boolean
per production `-D` patch named after the flag in lowercase, default off = vanilla (DESIGN.md's
"Production patches", which lists every modeled patch and its guesses): `config.ProductionPatch`
(outside the `Setting` table; `patchEnabled`), e.g. `fix_ansi` (`AnsiFunctions.ansi` restarting its
codes after every reset in its text).

Functions a patch adds carry `@MushFunction(patch = ...)` and live in
`functions/builtin/PatchFunctions` (`boolfix`'s lazy `andbool`/`orbool` replace the vanilla ones;
`anyof`, `strspn`/`strnspn`, `posall`, `matchdelim`, `itersq`, `invokctr`/`recurctr`, `lattrlimit`,
`crypt` via commons-codec, `elockstr` (a stored-mode key), `obju`
(`AttributeFunctions.callAttribute` evaluated as `ControlFunctions.evaluator`)); the substitution
patches `ansi_subst_fix` (`%c` = `%x`) and `save_invoker` (`%@` = `Database.invoker()`, set by
`u`/`ulocal`/`get_eval`/`eval` and every `@function` call: Denver's softcode checks permissions
by it) are parse-time, so a server builds its parser with
`new MushcodeParser(registry.forConfig(config), config)`; `FunctionRegistry.build` keeps them aside
and only `forConfig` adds those whose switch is on, so with it off the name doesn't resolve, as on
vanilla.

Tests: `PatchFunctionsTest`; the command-side patches -- `attrib_wildcards` (wildcard attributes in
`AttributeTable`, `@attribute/setaccess`), `decompile_db`, `pemit_fix`, `movehook`
(`movehook_before`/`_after`), `comsys_bug` (production's own directive, no boolean: on when it names
an object, `ProductionPatch.switched()` false; `newbie_channel`/`newbie_calias` likewise),
`mail_separator`, `telexit()` -- add switches and the `@`-commands of their built-in hook attributes
through `command.PatchCommands` (in `CommandTable.of(commands, config)`), the attributes being
`model.PatchAttributes` (a database's only with the patch on; production numbers them 231-233,
`cNumber`, which the flatfile tool reads and writes), evaluated by `mushcode.AttributeHooks`;
`CommandPatchesTest`) and the raw `flag_alias`/`attr_alias`/`function_alias` tables (first
definition wins, as C's `hashadd`).

## Flag sets, names and log bits

The six flag sets (`player_flags`, `room_flags`, `exit_flags`, `thing_flags`, `robot_flags`,
`stripped_flags`) are kept line by line (`MushConfig.lines`) and resolved by the database, which
knows flag aliases (`Database.defaultFlags(model.DefaultFlags)`, `cf_set_flags`; `@admin` changes
them there): `create_obj`, `create_player`, `@chown`, `@clone` and guests read them.
`bad_name`/`good_name` keep `badNames()` (newest first; `Players.badNameCheck` = `badname_check`, a
`clib.WildcardMatcher` match, in player creation, player `@name` and `@alias`); `log`/`log_options`
are `config.LogOptions` bits (`cf_modify_bits`; `log` switches the log categories, see [Logging](logging.md);
`@list logging` shows both).

## The directive catalog

Every value remembers its `Source` (file:line). Every other directive is still classified via
`ConfigDirectives` — a catalog of all 225 C directives (a directive in both branches of an `#ifdef`
keeps the first, the oracle build's `USE_COMSYS`/`USE_MAIL` one) (handler, `mudconf` field, C
default, C's help text) **generated** by `tools/GenerateConfigDirectives.java` from `conf.c` into
`jmush-core/src/main/resources/.../config/tinymush-directives.tsv` — as `NOT_HONORED` (real, not
implemented yet) or `UNKNOWN_DIRECTIVE` (C wouldn't know it either: a typo).

Consumers report alias targets they can't resolve (`ALIAS_PROBLEM`, e.g. a function alias to a
function jmush hasn't ported). `describe()` renders all of it for debugging. `Database` carries the
config (`new Database(config)`, default `MushConfig.defaults()`), applies attribute aliases and
resolves flag aliases (`flagByName`); `FunctionRegistry.forConfig(config)` adds the switched-on
production patches' functions and the function aliases; `ExecutionContext.forCommand` takes its
limits from it.

## Honoring a new directive

Honor a new directive by adding a typed field + `set` case in `MushConfig` and reading it where C
reads `mudconf`.

## @admin

**`@admin`** (`command.AdminCommands`, `cf_set`): exact names (`MushConfig.isDirective`), set
permissions from the catalog's `set access` column (`MushConfig.setPermissions`; `CA_STATIC` refuses
even God; jmush's own directives static but `isolated_registers`), `MushConfig.setAtRuntime` (each
handler's runtime messages and C's status; runtime site rules go first; unhonored directives only
remembered for `config()`), and the tables outside the config: `access`/`alias` on the live
`CommandTable` (`db.extension(CommandTable.class)`, set by `CommandProcessor`), `flag_alias`
(`Database.addFlagAlias`), `attr_alias` (`AttributeTable.builtinOrAlias`), `function_alias`
(`FunctionRegistry.addAlias`, then `clearCache`), `config_access`/`config_read_access`
(`changePermissions`; file lines applied by `Game.assemble`; `config()` reads `readPermissions`),
and `AccessDirectives`' `*_access` ones (also as file lines, `MushConfig.tableAccess`):
`attr_access` (the built-in definitions, one table per process: undo it in tests),
`attr_cmd_access`, `flag_access`/`power_access` (`Database.setterOf`, never `Flag.setter()`
directly), `function_access` (`FunctionRegistry.setPermissions`: only restricted functions get a
guarded entry; `@MushFunction(wizardOnly = true)` starts as one, and so does one with `perms` -- C's
`CA_*` bits, e.g. `sql()`'s `SQL_OK` --, checked by `CommandAccess.check` once `Game.assemble`
installs it (`FunctionRegistry.declaredPermissions`; before that only God passes)), `list_access`,
`logout_cmd_access` (`mayUseLoggedOut`), `user_attr_access` (`AttributeTable.newFlags`);
`commands-access.json`, `sessions/access.json`, `AccessDirectivesTest`.

Values read once at startup (module settings, the port) don't change; `flag_name`
(`Database.nameFlag`; show a flag's name with `Database.nameOf`, not `Flag.name()`) and
`logout_cmd_alias` (`AccessDirectives`' logged-out table) do, and work in the file too.
Since `@admin` changes them, each oracle case builds its own config
(`OracleWorld.build`) and command table (`CommandTable.copy`). `commands-admin.json` (refusals and
self-undoing sets only: aliases can't be removed on the oracle), `AdminCommandsTest`.

See also: [Administration commands](../commands/administration.md), [Module API](modules.md).

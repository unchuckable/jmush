![jmush](docs/logo/terminal/header@2x.png)

# jmush

**A modern Java server for TinyMUSH 3.0 games.**

jmush is a from-scratch reimplementation of [TinyMUSH](https://en.wikipedia.org/wiki/TinyMUSH), the
text-based multiplayer game server that players program from the inside. It has two goals: run an
existing TinyMUSH 3.0 game, with decades of softcode, unchanged; and give that game what a server
from 2002 can't, such as Lua, an HTTP API and updates nobody is disconnected for.

- **Compatible:** 294 of TinyMUSH 3.0's 299 functions (all but Tcl's, which no TinyMUSH 3.0 build
  has either) and 145 of its 147 commands, checked against thousands of answers recorded from a real
  TinyMUSH server
- **Brings your game along:** imports TinyMUSH 3.0 flatfiles, channels and mail, and exports them
  again if you want to go back
- **More than TinyMUSH:** [Lua scripts](#lua-scripts), an [HTTP API](#http-api), a
  [relay](#restart-without-disconnecting) that keeps players connected, a database you can query,
  and modules you can add as jars

> [!NOTE]
> jmush is in development and hasn't replaced a production server yet. See [Status](#status) for
> what's missing.

## What jmush adds to TinyMUSH 3.0

| | TinyMUSH 3.0 | jmush |
|---|---|---|
| **Scripting** | Softcode | Softcode, plus [Lua](#lua-scripts) with typed values, libraries and limits on time and memory |
| **Web access** | None | [HTTP API](#http-api): webhooks that run softcode as the player who calls them |
| **Restarts** | `@restart` keeps players connected, on the same machine | They also stay connected when the server moves to a new container, or the network behind the [relay](#restart-without-disconnecting) fails briefly |
| **Storage** | GDBM, plus separate files for channels and mail | One SQLite file for everything, replaced atomically, with the previous one kept |
| **Optional parts** | Chosen when the server is compiled | [Modules](#writing-a-module): jars in a directory, switched on in `netmush.conf` |
| **Operations** | Shell scripts and log files | Container image, Kubernetes manifest, health checks, log files that rotate themselves |
| **Network** | IPv4 | IPv4 and IPv6 (site rules cover IPv4 only) |

Some smaller things:

- **Runaway code is contained.** A regular expression that would backtrack forever gives up,
  `sql_timeout` stops a slow query, and nesting is bounded. Several inputs that hang or crash
  TinyMUSH, such as `@cron` with a step of 0, are harmless.
- **Softcode is parsed once.** TinyMUSH reads code from its text each time it runs; jmush keeps the
  parsed form of code it sees repeatedly. `@list cache` shows how much is kept.
- **Local patches are switches.** 23 changes that one long-running game made to its TinyMUSH are
  modeled as directives in `netmush.conf`, all off by default. They include `itersq()`, `posall()`,
  `matchdelim()`, `lattrlimit()`, `obju()`, and `andbool()` and `orbool()` that stop at the deciding
  argument.
- **Clean registers, if you want them.** `isolated_registers 1` gives each typed command its own
  `%q` registers, which otherwise carry over from one command to the next.
- **Config mistakes are easy to find.** At startup, jmush logs unknown directives in `netmush.conf`
  with their file and line.

New features come as new names, or have to be switched on, so existing softcode keeps working. The
places where jmush behaves differently on purpose are
[listed with their reasons](DESIGN.md#known-deliberate-divergences).

## Quick start

You need Java 21 or newer and Maven.

```sh
git clone https://github.com/unchuckable/jmush.git
cd jmush
mvn clean install                                   # add -DskipTests for a faster first build
mvn -Prun -pl jmush-core compile exec:exec
```

Then connect with a MUD client or telnet:

```sh
telnet localhost 6260
```

```
connect Wizard potrzebie
```

> [!IMPORTANT]
> Every new game starts with this password, and the server accepts connections from other machines.
> Change it first: `@password potrzebie=<new password>`

The development game has all modules switched on. It is configured in `game/netmush.conf` and saved
to `game/data/jmush.db`. `@shutdown` saves and stops the server. To start over, delete the database
file.

## A taste of softcode

Commands start with `>`:

```
> think iter(lnum(1,5),mul(##,##))
1 4 9 16 25
> @create Greeter
Greeter created as object #2
> @set Greeter=commands
Set.
> &GREET Greeter=$greet *:@pemit %#=[name(me)] waves at [capstr(%0)].
Set.
> greet bob
Greeter waves at Bob.
> @dig/teleport Library=Library;lib,Out;o
Library created with room number 3.
Opened.
Linked.
Opened.
Linked.
Library(#3R)
Obvious exits:
Out
> @ccreate Gossip
Channel Gossip created.
> addcom g=Gossip
[Gossip] Wizard has joined this channel.
Channel 'Gossip' added with alias 'g'.
> g Anyone here?
[Gossip] Wizard says, "Anyone here?"
```

`help` and `wizhelp` in the game have the full TinyMUSH 3.0 documentation, and topics for what jmush
adds: start with `help jmush` and `help modules`.

## Lua scripts

With `module lua` in `netmush.conf`, an attribute can hold a Lua script instead of softcode. Upload
it line by line and end with a dot:

```
> @create Dice
> @script Dice/ROLLER=lua
Enter lua source; '.' on its own saves, '.abort' gives up.
local M = {}
function M.roll(count)
  local total = 0
  for i = 1, tonumber(count) do total = total + mush.fn.die(1, 6) end
  return total
end
return M
.
Script saved: 7 lines, 151 characters.
> think lua(Dice/ROLLER,roll,3)
9
```

- `lua()` works wherever a function does, and `@lua` queues a script like `@trigger`.
- `mush.fn` calls nearly all of the game's functions, including your own from `@function`. Results
  arrive as Lua values: numbers, booleans, tables for lists.
- Values passed to `mush.fn` stay data: what a player typed is never evaluated as softcode there.
- A script has the permissions of the object it's on, and `require` loads shared libraries.
- Instructions, time and memory are limited, by default to 200 ms and 32 MB per command.

In the game, `help lua` has the details; the full description is in [jmush-lua/CLAUDE.md](jmush-lua/CLAUDE.md).

## HTTP API

With `module http` and an `http_listen` address in `netmush.conf`, a wizard can publish an attribute
as a webhook:

```
> @create Who API
> &WHO Who API=think [name(me)] asked for [httparg(what)]: [words(lwho())] online
> @webhook/add who=Who API/WHO
Webhook added.
```

A connected player gets a personal key with `think apikey()`, and a client uses it:

```sh
curl -H "Authorization: Bearer $KEY" "http://localhost:6262/api/who?what=players"
```

```
Bob asked for players: 1 online
```

- The code runs as the player who owns the key, with that player's permissions and command quota.
  The answer is what the player would have seen, including output from queued commands.
- A key works until the player disconnects. Wizards and royalty get none unless you allow it.
- `@webhook/post` publishes an attribute for POST requests, with a form or JSON body.
- jmush speaks plain HTTP: put a web server with TLS in front of it before opening it to the
  internet. If `http_listen` is only a port, it can be reached from the same machine only.
- `GET /health` tells a monitor whether the game is responding.

Webhooks aren't saved, so add them from an `@startup`. More is in
[jmush-http/CLAUDE.md](jmush-http/CLAUDE.md).

## Bring your own game

Turn a TinyMUSH 3.0 flatfile into a jmush database, optionally with its channels and mail:

```sh
mkdir -p game/data
mvn -q -pl jmush-flatfile compile exec:exec \
    -Dflatfile.args="import /path/to/netmush.flat $PWD/game/data/jmush.db comsys=/path/to/comsys.db mail=/path/to/mail.db"
```

- Use absolute paths.
- If your game uses GDBM, flatten it first with TinyMUSH's own `dbconvert`.
- The tool never overwrites an existing database, and warns about anything it can't carry over.
- `netmush.conf` keeps its format. jmush reports lines it doesn't recognise when it starts.
- SQL data stays where it is: add `module sql` and keep your `sql_host`, `sql_database`,
  `sql_username` and `sql_password` lines. Optionally, `sql_timeout <seconds>` stops a query that would
  hold up the game for longer.

To go back, `export` writes a jmush database as TinyMUSH 3.0 files, which TinyMUSH's `dbconvert` loads:

```sh
mvn -q -pl jmush-flatfile compile exec:exec \
    -Dflatfile.args="export $PWD/game/data/jmush.db /path/to/netmush.flat comsys=/path/to/comsys.db mail=/path/to/mail.db"
```

Lua scripts have no TinyMUSH equivalent: they are exported as encoded text that TinyMUSH keeps but
can't run.

## Restart without disconnecting

A small relay process can hold the players' connections while the server behind it comes and goes:

```mermaid
flowchart LR
    P1[Player] -->|telnet| R
    P2[Player] -->|telnet| R
    R["Relay<br/>keeps running"] -->|"TCP, shared secret"| S["jmush server<br/>replaceable"]
    S --> D[(SQLite)]
```

| What happens | What players notice |
|---|---|
| `@restart`, or `SIGTERM` to deploy a new version | A short pause. They stay logged in, and nothing typed is lost. |
| The network between relay and server fails briefly | A pause |
| An internal error stops the server | They stay logged in. The game goes back to the last save. |
| The server is killed, or its machine fails | They stay connected but log in again. Changes since the last save are lost. |
| The relay stops | They are disconnected |

Without the relay, jmush runs too, but `@restart` isn't available.

The quickest way to try it is `mvn -Prelay -pl jmush-core compile exec:exec`: a relay on port 6260
running the development game (`game/relay.conf`) behind it, with a secret it creates itself. For
containers and Kubernetes, `docker/build.sh` builds an image that runs either, and
`docker/k8s-deploy.yml` deploys both; see [docker/README.md](docker/README.md).

By hand: create a secret that both sides share:

```sh
mkdir -p game/data
openssl rand -hex 32 > game/data/relay.secret
```

Add the relay to `game/netmush.conf`:

```
relay_listen       127.0.0.1:6272
relay_secret_file  data/relay.secret
```

Start the relay, which here also runs the server. Players connect to port 4201:

```sh
mvn -q -pl jmush-core dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
CP="jmush-core/target/classes:$(cat jmush-core/target/classpath.txt)"
java -cp "$CP" com.github.unchuckable.jmush.relay.RelayMain \
    4201 127.0.0.1:6272 game/data/relay.secret \
    java -cp "$CP" com.github.unchuckable.jmush.Main game/netmush.conf
```

Leave out the last line to run the server yourself, on the same machine or another one. The
connection between the two is authenticated but **not encrypted**, so keep it on a network you trust.

## How compatibility is tested

A real TinyMUSH 3.0-p4 server acts as the oracle. Expressions, command sequences and whole
multi-player sessions are run on it once, and its answers are recorded in this repository. Every build
replays them on jmush and compares the output: more than 5,800 cases, plus nearly 400 steps of live
sessions on several connections. No TinyMUSH server is needed to run the tests.

Where jmush differs on purpose, for example where the original reads uninitialised memory or loops
forever, [DESIGN.md](DESIGN.md#known-deliberate-divergences) lists it with the reason.

## Project layout

| Directory | Contents |
|---|---|
| `jmush-core` | The server: softcode interpreter, object model, commands, network, storage, relay and module API |
| `jmush-comsys` | Channels (`@ccreate`, `addcom`, ...), as a module |
| `jmush-mail` | `@mail`, as a module |
| `jmush-sql` | `@sql` and `sql()` over MySQL or MariaDB, as a module |
| `jmush-lua` | Lua scripts in attributes (`@script`, `lua()`, `@lua`), as a module |
| `jmush-http` | An HTTP API: webhooks that run softcode as the requesting player, as a module |
| `jmush-flatfile` | The import and export tool for TinyMUSH flatfiles |
| `game` | A ready-to-run development game |
| `tools` | Generators for tables taken from the TinyMUSH source |
| `licenses` | The licences of the libraries shipped with jmush's binaries |
| `docker` | The container image's configuration and a Kubernetes deployment |

### Writing a module

Implement
[`MushModule`](jmush-core/src/main/java/com/github/unchuckable/jmush/module/MushModule.java), name
the class in the jar's `META-INF/services`, put the jar into `game/modules` and add `module <name>`
to `netmush.conf`. Modules can add commands, functions, help topics, event hooks, HTTP routes and
script languages, and save their own tables with the game. `jmush-comsys` is a complete example. A
module that needs libraries names them in its jar manifest's `Class-Path` and puts them into
`game/modules/lib`, as `jmush-sql` does with its database driver.

## Development

```sh
mvn clean install                                             # build, test, install the modules
mvn test -pl jmush-core -Dtest=MushcodeParserTest             # one test class
mvn spotless:apply                                            # format the code; the build checks it
mvn -Pbench -pl jmush-core test-compile exec:exec             # benchmarks
```

- [DESIGN.md](DESIGN.md) has the decisions, deliberate differences and roadmap.
- [docs/knowledge](docs/knowledge/index.md) describes the code by topic, including how to record new oracle
  cases; [CLAUDE.md](CLAUDE.md) has the commands and the rules that apply everywhere.

## Status

**Working:** the softcode interpreter, building, movement, locks, zones, the command queue, `@cron`,
quotas, guests, site rules, help files, channels, mail, SQL, saving, importing and exporting,
`@restart`, log files and container images. Lua and the HTTP API work too, but are new and may still
change.

**Not there yet:**

- `@hashresize` and `@startslave`, which manage C's hash tables and its host name lookup process, and
  `@shutdown/abort`
- TinyMUSH's mSQL backend; SQL works with MySQL and MariaDB
- Host name lookups: `WHO` and site rules use IP addresses
- A few configuration directives, such as `flag_name` and `lag_maximum`
- The `NOBLEED` flag's color handling
- Text beyond ASCII from players, which TinyMUSH 3.0 doesn't accept either

The local patches are modeled on their documentation and on how the patched game behaves, not on its
source, so details may differ. [DESIGN.md](DESIGN.md#production-patches) says what is verified.

**Not planned:** TinyMUSH's Tcl functions. The `jmush-lua` module takes their place.

## Credits

jmush stands on the work of everyone who wrote TinyMUSH and its ancestors. TinyMUSH 3.0 is by Lydia
Leong, David Passmore and Robby Griffin, and derives from TinyMUSH 2.2, TinyMUX, TinyMUSH 2.0 and
TinyMUD. The in-game help texts are TinyMUSH 3.0's.

## License

jmush's own code is under the [MIT License](LICENSE). The parts that come from TinyMUSH and other
works, including ported code and the help texts, stay under their authors' terms, which are in
[NOTICE](NOTICE). The libraries distributed with jmush's binaries and container image keep their
own licences, listed in [licenses/THIRD-PARTY.txt](licenses/THIRD-PARTY.txt).

If you use or share jmush:

- Keep both files with every copy.
- You may run a commercial game, but TinyMUSH's terms let you charge only for access to it, not for
  the TinyMUSH software. They also ask you to acknowledge TinyMUSH and tell its authors.

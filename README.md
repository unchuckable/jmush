![jmush](docs/logo/terminal/header@2x.png)

# jmush

**A modern Java server for TinyMUSH 3.0 games.**

jmush is a from-scratch reimplementation of [TinyMUSH](https://en.wikipedia.org/wiki/TinyMUSH), the
text-based multiplayer game server that players program from the inside. The goal is simple to state
and hard to reach: take an existing TinyMUSH 3.0 game, with decades of softcode, and run it unchanged.

To get there, jmush isn't tested against a manual but against the original. Thousands of recorded
answers from a real TinyMUSH 3.0 server check its behaviour, quirks included.

- **Compatible:** 295 of TinyMUSH 3.0's 300 functions (all but Tcl's, which no TinyMUSH build has) and
  145 of its 147 commands
- **Restarts without disconnecting anyone:** players stay logged in through `@restart`, new versions
  and short network failures
- **Safe storage:** one SQLite file, replaced atomically, that you can query with ordinary tools
- **Brings your game along:** imports TinyMUSH 3.0 flatfiles, channels and mail, and talks to the
  same MySQL or MariaDB database through `@sql` and `sql()`
- **Extensible:** channels, mail, SQL and an HTTP API are modules, and yours can be a jar in a
  directory

> [!NOTE]
> jmush is in development and hasn't replaced a production server yet. See [Status](#status) for
> what's missing.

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

The game is configured in `game/netmush.conf` and saved to `game/data/jmush.db`. `@shutdown` saves
and stops the server. To start over, delete the database file.

## A taste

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

`help` and `wizhelp` in the game have the full TinyMUSH 3.0 documentation.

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
| `@restart`, or `SIGTERM` to deploy a new version | A pause of a second or two. They stay logged in, and nothing typed is lost. |
| The network between relay and server fails briefly | A pause |
| The server crashes | They stay connected but log in again. Changes since the last save are lost. |
| The relay stops | They are disconnected |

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
replays them on jmush and compares the output: more than 5,800 cases, plus over 300 steps of live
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
the class in the jar's `META-INF/services`, put the jar into `game/modules` and add `module <name>` to
`netmush.conf`. Modules can add commands, functions and event hooks, and save their own tables with
the game. `jmush-comsys` is a complete example. A module that needs libraries names them in its
jar manifest's `Class-Path` and puts them into `game/modules/lib`, as `jmush-sql` does with its
database driver.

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
`@restart`, log files and container images.

**Not there yet:**

- `@hashresize` and `@startslave`, which manage C's hash tables and its host name lookup process
- TinyMUSH's mSQL backend; SQL works with MySQL and MariaDB
- Local patches some games run on top of TinyMUSH 3.0: those jmush has are modelled from their
  documentation and switched on in `netmush.conf`, but not yet checked against a patched server
- Host name lookups: `WHO` and site rules use IP addresses
- Text beyond ASCII from players, which TinyMUSH 3.0 doesn't accept either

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

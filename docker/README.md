# jmush in containers

One image runs either of jmush's two processes: the **server** (the game) and the **relay**, which
holds the players' connections while servers come and go. Use both, so that players stay connected
through `@restart` and updates; the [main README](../README.md#restart-without-disconnecting) has the
idea behind it.

| File | What it is |
|---|---|
| `build.sh` | Builds the image from the repository's `Dockerfile` |
| `jmush` | The image's entry point |
| `netmush.conf`, `alias.conf`, `compat.conf` | The server's configuration in the image; the last two are TinyMUSH 3.0's |
| `logback.xml` | The server's logging: to standard output |
| `k8s-deploy.yml` | Server and relay on Kubernetes |
| `k8s-mysql.yml` | A MySQL beside them, for the sql module |

## Building the image

```sh
docker/build.sh                                                     # jmush:<git commit> and jmush:latest
JMUSH_IMAGE=registry.example.com/you/jmush docker/build.sh --push   # for a registry, and push it
```

An argument sets another tag; uncommitted changes add `-dirty` to the default one. You need neither
a JDK nor Maven: the build runs in a Maven container. It skips the tests, which run in CI. The image
is about 150 MB: Debian, a Java runtime with just the modules jmush uses (`jlink`), the server, all
of its modules and TinyMUSH's help texts.

## Trying it with Docker

This runs a new game on port 6250, with a secret that the two processes share:

```sh
mkdir -p secret
openssl rand -hex 32 > secret/relay-secret
chmod 644 secret/relay-secret          # the containers read it as user 10001
docker network create jmush

docker run -d --name jmush-server --network jmush \
    -v jmush-data:/opt/jmush/game/data \
    -v "$PWD/secret:/run/secrets/jmush:ro" \
    jmush

docker run -d --name jmush-relay --network jmush -p 127.0.0.1:6250:6250 \
    -v "$PWD/secret:/run/secrets/jmush:ro" \
    jmush relay 6250 jmush-server:6251 /run/secrets/jmush/relay-secret
```

Connect with `telnet localhost 6250` and `connect Wizard potrzebie`. Change that password
(`@password potrzebie=<new password>`) before you publish the port to other machines, by leaving out
`127.0.0.1:`.

To update the server, replace its container. Players stay logged in:

```sh
docker stop -t 90 jmush-server         # Docker's default of 10 seconds may be too short to save
docker rm jmush-server
docker run -d --name jmush-server ...  # as above, with the new image
```

## Running it on Kubernetes

`k8s-deploy.yml` is written for a one-machine k3s. Before the first `kubectl apply`:

1. Set `image` (twice) to yours, and `imagePullSecrets` to your registry's pull secret, or remove
   it. A fixed tag is better than `latest`: with `latest`, any new relay pod may bring a new version.
2. Set `TZ` to the game's time zone.
3. Create the namespace and the shared secret:

   ```sh
   kubectl create namespace jmush
   kubectl -n jmush create secret generic jmush-relay --from-literal=relay-secret=$(openssl rand -hex 32)
   ```

Without a registry, copy the image to k3s with
`docker save jmush:<tag> | ssh <host> sudo k3s ctr images import -`, and set `imagePullPolicy` to
`IfNotPresent` with that fixed tag.

Players can't connect from outside at first: the `jmush` Service is `ClusterIP`. Try the game and
change the password through `kubectl -n jmush port-forward svc/jmush 6250`, then open it with
`type: LoadBalancer`. Set `externalTrafficPolicy: Local` too, so that the relay sees the players' real
addresses. It passes them on for site rules, `WHO` and `Lastsite`, so check once that `WHO` shows them.

- **To update the server,** change its image tag and apply. Players stay connected.
- **Replacing the relay disconnects everyone,** so change its tag only on purpose.
- **To stop the game,** scale the server to 0. After `@shutdown`, Kubernetes just starts it again,
  and everyone has been disconnected.
- **Never run two servers on one volume.** Keep the StatefulSet at one replica; a Deployment would
  need `strategy: Recreate`.

## The two processes

| Command | Runs | Ports |
|---|---|---|
| `server [<netmush.conf>]` (the default) | `Main` under the `Supervisor`, with `/opt/jmush/game/netmush.conf` | 6251 for the relay, 6252 for HTTP, 6250 for direct connections |
| `relay [<option> ...] <port> <server host:port> <secret file>` | `RelayMain` | The given port (6250 in the examples), and the one in `--health` |

The server's own port 6250 bypasses the relay, and connections to it end at every restart. Don't
publish it. The connection between relay and server is authenticated but not encrypted, so keep it
on a network you trust.

### How the server restarts and stops

- **`@restart`:** the supervisor starts a new server at once, in the same container.
- **A failure:** it starts the server again after a pause, which grows from 1 to 8 seconds. After the
  fifth quick failure in a row it gives up and the container ends. A server that ran for a minute
  starts the count over.
- **`@shutdown`:** the container ends with status 0.
- **SIGTERM** (`docker stop`, a new image in Kubernetes): the server saves the game and its sessions,
  and the next server on the same volume takes them over. Input and output on the way aren't lost.
  The supervisor waits 60 seconds for this and then kills the server, so give the container a longer
  grace period than that; `k8s-deploy.yml` has 120 seconds.

### Relay options

Options come before the port:

| Option | Meaning | Default |
|---|---|---|
| `--health=[<address>:]<port>` | Answer `GET /health` there; without an address, on 127.0.0.1 only | Off |
| `--max-clients=<n>` | Refuse connections beyond this many | 4096 |
| `--max-waiting=<n>` | Refuse new ones while this many already wait for a server | 1024 |
| `--notice-after=<seconds>` | How long a player waits for the server before hearing why | 3 |
| `--full-message=<text>`, `--busy-message=<text>` | What refused players hear, for each of the two limits | "The game is full. ...", "The game is restarting. ..." |
| `--waiting-message=<text>` | What waiting players hear; empty for nothing | "The game is restarting. Please stay connected: ..." |

### Health checks

`GET /health` answers 200 while the process's main loop responds within a second, else 503. It is on
port 6252 of the server, and on the relay's `--health` port (6253 in `k8s-deploy.yml`). Use it for
readiness and liveness probes. Never probe the player port with TCP: the relay can't tell a probe
from a player, and opens a session in the game for it.

## Configuration

The game directory is `/opt/jmush/game`. To use your own `netmush.conf`, mount it over the one there
(in Kubernetes from a ConfigMap with `subPath`, or from a Secret if it holds a password). Start from
[netmush.conf](netmush.conf) and keep `relay_listen`, `relay_secret_file` and `http_listen`: without
them the relay and the health checks don't work. Changes apply after `@restart`; a `subPath` mount
only shows them to a new pod.

| Module | In the image's `netmush.conf` |
|---|---|
| `comsys`, `mail` | On |
| `http` | On; answers nothing until a wizard adds a webhook |
| `sql` | On; connects only when `sql_database` is set |
| `lua` | Off; uncomment `module lua` |

To add a module of your own, mount its jar into `/opt/jmush/game/modules`, and its libraries into
`modules/lib`. The texts players see, such as `connect.txt` and `motd.txt`, are in `text/`.

- **The secret** is expected at `/run/secrets/jmush/relay-secret` and needs at least 16 characters.
- **`TZ`** sets the game's local time (`time()`, `convtime()`). The default is UTC.
- **Memory:** the server's heap is limited to 75% of the container's memory. `JAVA_TOOL_OPTIONS`
  passes more options to the JVM.
- **Logs** go to standard output. Mount your own `logback.xml` to change that.

## The game's data

`/opt/jmush/game/data` is the volume. It holds:

- `jmush.db`, the last save, and `jmush.db.prev`, the one before
- `jmush.db.CRASH`, the state after an internal error, for inspection only
- `jmush.db.restart`, the sessions handed from one server to the next, for that moment

An empty volume starts a new game with `Wizard` and `potrzebie`. The server runs as user 10001, which
must be able to write there (in Kubernetes: `fsGroup: 10001`).

To bring an existing game, [import it](../README.md#bring-your-own-game) on a machine with a
checkout: the import tool isn't in the image. Then copy `jmush.db` into the volume **while no server
uses it**, because a running server overwrites it. With Docker, from the directory `jmush.db` is in:

```sh
docker run --rm --user 0 --entrypoint sh -v jmush-data:/data -v "$PWD:/from:ro" jmush \
    -c 'cp /from/jmush.db /data/ && chown 10001 /data/jmush.db'
```

With a **read-only root file system**, give the server a writable `/tmp` that allows executing files,
since the SQLite driver unpacks its native library there: an `emptyDir` in Kubernetes,
`--tmpfs /tmp:exec` with Docker.

## The HTTP API

The [HTTP API](../README.md#http-api) answers under `/api/` on port 6252, the same as `/health`. In
Kubernetes, the `jmush-server` Service has the port, and the commented-out Ingress at the end of
`k8s-deploy.yml` publishes `/api/` alone, with TLS. If browsers on other sites should use the API, list
those sites in `http_cors_origins`.

## SQL

`@sql` and `sql()` need a MySQL or MariaDB. `k8s-mysql.yml` runs MySQL 8.0 beside the game, with an
empty database named `game`; its header says how to set the password and load tables. In the
server's `netmush.conf`:

```
sql_host       mysql:3306
sql_database   game
sql_username   root
sql_password   <the password>
sql_reconnect  1
sql_timeout    5
```

`sql_reconnect` connects again after the database went away. `sql_timeout` is in seconds and stops
queries that would hold up the whole game for longer.

The connection uses TLS where the server offers it. Options for the MariaDB driver go into
`sql_options`, joined by `&`:

- `sslMode=trust` accepts MySQL's own self-signed certificate.
- `sslMode=disable&allowPublicKeyRetrieval=true` does without TLS, which MySQL 8's default login
  only allows with the second option.

## AppArmor

On Ubuntu, containerd's AppArmor profile forbids signals between a container's processes. jmush
doesn't need them: the supervisor stops the server by closing its standard input. MySQL does, and
hangs without them, so `k8s-mysql.yml` runs it with `appArmorProfile: Unconfined`.

If a pod got stuck this way, a corrected StatefulSet doesn't replace it, because it never became ready.
Delete the pod yourself, and its volume if the database was never set up.

## Licences

`/opt/jmush/licenses` in the image has jmush's `LICENSE` and `NOTICE`, the libraries' licences
(`THIRD-PARTY.txt` lists them) and, in `sources`, the libraries' source code. The MariaDB driver's LGPL
asks for it. SQLite JDBC's is left out: it is 15 MB, and its licence doesn't ask for it.

The build fails if a library has no entry in `licenses/THIRD-PARTY.txt`. When you add or upgrade one,
add its entry and licence text.

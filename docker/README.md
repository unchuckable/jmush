# jmush in containers

`docker/build.sh [--push] [<tag>]` builds one image, `$JMUSH_IMAGE` (default `jmush`), from the
repository's `Dockerfile`; the tag defaults to the git commit, and `latest` is set too. No JDK or
Maven is needed on the host: the build runs in a Maven container, and the image carries a Java
runtime of just the modules jmush uses (`jlink`).

The image runs either of jmush's two processes (its entry point is `docker/jmush`):

| command | runs | port |
|---------|------|------|
| `server` (the default) | `Supervisor` running `Main /opt/jmush/game/netmush.conf` | 6251, for the relay; 6252, `GET /health` |
| `relay --health=0.0.0.0:6253 6250 jmush-server:6251 /run/secrets/jmush/relay-secret` | `RelayMain` | 6250, for players; 6253, `GET /health` |

`/health` answers 200 while the process's loop runs a task within a second, else 503: use it for
readiness and liveness probes.

`k8s-deploy.yml` runs both on Kubernetes (written for a one-machine k3s); its header lists what to
create first.

## The relay

Players connect to it; it holds their connections while servers come and go. Its options
(`--max-clients`, `--max-waiting`, `--notice-after`, `--full-message`, `--busy-message`,
`--waiting-message`; see `RelayMain`) go before the port. Replacing it disconnects everyone, so
change its image tag only on purpose. Probe its `--health` port, never the player port with TCP:
it can't tell a probe from a player and would log in for it.

## The server

Its game directory is `/opt/jmush/game`: `netmush.conf` (`docker/netmush.conf`; replace it with your
own -- in Kubernetes a ConfigMap mounted over the file -- keeping the relay lines), TinyMUSH 3.0's
`alias.conf` and `compat.conf` it includes (the `e`/`i`/`l`/`he`... command aliases), the help and
connect texts in `text/`, the comsys and mail modules in `modules/`. Its logs go to standard output.

- `/opt/jmush/game/data` is the volume: the dump (`jmush.db`, plus `.prev` and any `.CRASH`) and
  the sessions `@restart` hands over. An empty volume starts a new game (`Wizard`/`potrzebie`:
  change the password). The server runs as uid 10001 (Kubernetes: `fsGroup: 10001`).
- `/run/secrets/jmush/relay-secret`: the secret both processes share, at least 16 characters
  (`kubectl -n jmush create secret generic jmush-relay --from-literal=relay-secret=$(openssl rand -hex 32)`).
- `TZ` sets the game's local time (`time()`, `convtime()`); the default is UTC.
- `JAVA_TOOL_OPTIONS` reaches the server's JVM; its heap defaults to 75% of the container's memory.
- The SQLite driver unpacks its native library into `/tmp`: with a read-only root file system,
  mount an `emptyDir` there.

The supervisor starts the server again at once after `@restart`, after a growing pause after a
failure, and gives up after five quick failures in a row, leaving the container's restart to
Kubernetes. `@shutdown` ends the container, which Kubernetes starts again (everyone is
disconnected); to stop the game, scale the server to 0. A new image goes through SIGTERM: the
supervisor tells the server by closing its standard input (a signal from one process to another
may be forbidden inside a container -- containerd's AppArmor profile on Ubuntu forbids it), the
server hands its sessions over as for `@restart` and the next pod takes them, so players stay
connected. Give it a `terminationGracePeriodSeconds` longer than a dump takes. Never run two
servers on one volume (a StatefulSet, or a Deployment with `strategy: Recreate`).

## Getting the image to a cluster

Through a registry: `JMUSH_IMAGE=registry.example.com/you/jmush docker/build.sh --push`, plus a pull
secret in the namespace. Without one, on k3s: `docker save jmush:<tag> | ssh <host> sudo k3s ctr
images import -`, and `imagePullPolicy: Never` (or `IfNotPresent` with a fixed tag).

## Players' addresses

The relay sees each player's address and passes it on (site rules, `WHO`, `Lastsite`). Give its
Service `type: LoadBalancer` with `externalTrafficPolicy: Local` so the address isn't replaced on
the way in, and check once that `WHO` shows real addresses.

## Licences

The image carries jmush's `LICENSE` and `NOTICE` and the third-party libraries' licences in
`/opt/jmush/licenses` (`THIRD-PARTY.txt` lists them), with the libraries' source jars in
`/opt/jmush/licenses/sources` (not SQLite JDBC's: 15 MB, and its Apache licence doesn't ask for it) (the MariaDB driver is LGPL-only, which wants its source alongside).
The build fails if a shipped jar has no entry in `licenses/THIRD-PARTY.txt`: add one, with its
licence text, when adding or upgrading a dependency.

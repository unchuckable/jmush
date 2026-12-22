---
type: Reference
title: "Relay and @restart"
description: "The relay in front of the server, the supervisor and image, the relay protocol, handing sessions over."
tags: [relay]
---

# Relay and @restart

**Relay** (`relay`, depends on nothing else in jmush; see DESIGN.md's relay decision):
`RelayMain [--option=value ...] <port> <server host:port> <secret file> [<server command> ...]`
holds the clients' TCP connections in front of a server that listens on `relay_listen` (jmush-only:
`address:port`, a bare port is on 127.0.0.1; empty: no relay, and `@restart` refuses) and shares the
secret in `relay_secret_file` (at least 16 characters; without it the server doesn't start). With a
command it runs the server through a `Supervisor` (never giving up), and creates a missing secret
file (mode 600).

## Supervisor and image

`Supervisor [--give-up-after=N] <command>` is also the server image's entry point: it restarts at
once after exit status 75 (`RESTART_STATUS`), with growing pauses after failures, gives up after N
quick ones (default 5) for Kubernetes to take over, ends on status 0, and passes a signal on as the
end of the server's standard input, a pipe (`Supervisor.SUPERVISED` makes `Main` watch it): never a
signal, which containerd's AppArmor profile on Ubuntu forbids between a container's processes
(`SupervisorTest`).

The `Dockerfile` (one image on a `jlink`ed runtime -- `jdeps`' modules plus `jdk.random` and
`jdk.crypto.ec` (TLS's elliptic-curve ciphers, which MySQL 8 needs), which only a service loader
finds; add any such module there; entry point `docker/jmush server|relay`) and `docker/` (the
server's `netmush.conf`/`logback.xml`, `build.sh`, `k8s-deploy.yml`, `README.md`) package both.

## Relay options

`--health=<address:port>` (`Relay.health`) answers `GET /health` through `relay.HealthCheck` (200 if
the loop runs a task within a second, else 503; shared with the server), so Kubernetes can probe the
relay without a TCP connect to the player port, which it would take for a player. `Relay.limits`
(`--max-clients`, `--max-waiting`: past either a new client is told so and closed; refusals logged
once a minute) and `Relay.messages`/`noticeAfter` (`--full-message`, `--busy-message`,
`--waiting-message`, `--notice-after`: a client that has waited that long for a server -- new, or
since its link was lost, not since each failed attempt -- hears the waiting message once per wait)
are its own front-door rules.

## Protocol

`Relay` is one selector thread (names resolved on another) and opens one connection per client:
`Handshake` (three lines, read by `readLine`, mutual HMAC proofs, each side's count of bytes
received in the session), then `Frames` both ways (taken apart by a `Frames.Reader` on each side;
`Frames.millis` is both sides' clock) -- `DATA`, `CLOSE` (the session is over), `PING` (the count;
also the heartbeat). A connection that ends or falls silent without `CLOSE` leaves the session
alone: the relay connects again under its key, and both sides resend what the other lacks
(`Relay.up`/`sent`; `Descriptor.sent`/`sentAcked`/`resume`). A block the relay has the start of is
never dropped by `output_limit`.

## The server's side

The server's side of it is `net.RelaySessions` (the listener, handshakes, endings, closed sessions,
the timers and the hand-over); a relayed `Descriptor` has a `session`; its `channel`/`key` are null
while the relay is away (`detach`), up to `sessionWait` (a minute), then it's disconnected.
`RelaySessions.check` runs the timers once a second, after reading (a server busy for long mustn't
take its own silence for the relay's); `endings` are connections waiting for the relay to close
after our `CLOSE`.

## @restart

`@restart` (`do_restart`): broadcast, `dbck`, dump, then `Connections.restart` ends `run()`,
`RelaySessions.handOver` records the sessions in a `net.RestartState` (`restart.db`: what C saves
per descriptor, plus unprocessed input and unsent output), which `Main` writes to
`<snapshot_database>.restart` (mode 600); the next `Main` takes it (the file is removed, and written
back if this server can't start), marks players CONNECTED before modules load, and
`GameServer.restore` rebuilds the descriptors (no announcements; "GAME: Restart finished." after the
startups). A signal (`GameServer.terminate`) does the same if there are relayed sessions, else it's
a shutdown. The messages are from C's source, not oracle-recorded.

## Tests and running it

All three listeners (server, relay port, relay) accept through `relay.Acceptor`: a failure (no file
descriptors left) is logged once a minute and the listener left alone for a second, instead of
ending the loop.

Tests: `RestartTest` (several servers behind one relay, a network between them that breaks or goes
silent, and two relays in front of one server -- each relay's session keys carry its own random
prefix, so they never collide; `Relay.disconnect` takes one relay away while the server runs on,
`stop` only ends a relay whose server has ended). `mvn -Prelay -pl jmush-core compile exec:exec`
runs a relay on 6260 with the development game behind it (`game/relay.conf`: `netmush.conf` plus
`relay_listen` 6261 and the secret in `game/data`; the server's own port is 6263). By hand:
`mvn -q -pl jmush-core dependency:build-classpath` for the class path, then
`java -cp <cp> com.github.unchuckable.jmush.relay.RelayMain <port> 127.0.0.1:<relay port> <secret file> java -cp <cp> com.github.unchuckable.jmush.Main <conf>`.

See also: [Persistence](persistence.md), [Connections](connections.md).

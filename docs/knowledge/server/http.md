---
type: Reference
title: "HTTP listener and request contexts"
description: "The core side of HTTP: the listener, its threads, and capturing a request's output."
tags: [http]
---

# HTTP listener and request contexts

## The listener

**HTTP** (`net.HttpListener`, `http_listen`, jmush-only: `address:port`, a bare port on 127.0.0.1):
the JDK's `jdk.httpserver` on virtual threads, which only parse requests and hand game work to the
game thread through `GameServer.execute` (an `Executor`: tasks run at the start of each loop round,
a task given while the loop doesn't run never runs); `GET /health` (`relay.HealthCheck`) and
`route(prefix, handler)` for more: `Main` adds the modules' `module.HttpRoute`s
(`ModuleContext.http(prefix, route)`, `Modules.httpRoutes`), handed the server as the game
`Executor`. `Main` starts it before `bind` and stops it when `run` ends. `HttpListenerTest`.

## Request contexts

**HTTP API** (`jmush-http`, package `http`; DESIGN.md's HTTP API decision; jmush-only). Core part, **request
contexts**: a `model.RequestContext` (the player, captured output up to `output_limit` characters, a
count of the queue entries carrying it) is set on a command's `CommandState`
(`setRequest`/`request()`, null once closed); `Queue.waitQue` gives it to every entry queued while
such a command runs, `CommandQueue` counts it on `add` and counts down where an entry runs
(`removeTop`) or is dropped (`halt`, drains) -- never by scanning --, `QueueRunner` hands it to
`CommandProcessor.process(..., request)`, and `CommandState.notify` captures the requester's
messages instead of delivering them (HTML messages are dropped; `raw_broadcast`s are delivered); at
zero entries it completes (`completed(output)`), and a closed one (timed out) captures nothing more,
its entries running as if they had none. `Notify.refusedInRequest`: `@doing` and `@program` say
"Sorry, that needs a connection." in a request. `Connections.spendQuota` takes a request's command
from a connection's quota (`GameServer`). The module itself: `jmush-http/CLAUDE.md`.

See also: [Connections](connections.md), [Queue and control commands](../commands/queue-and-control.md).

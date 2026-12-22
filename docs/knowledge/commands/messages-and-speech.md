---
type: Reference
title: "Messages and speech"
description: "Notify (puppets, @listen, forwarding), and say, pose, @pemit, whisper, page."
tags: [commands, speech.c]
---

# Messages and speech

## Notify

Messages go through `mushcode.Notify` (`notify_check` and its wrappers
`notify`/`notifyWithCause`/`notifyAllFromInside`/`notifyExcept`/`notifyExcept2`: NOSPOOF tags,
puppets, `@listen`, forward lists, audible exits with `@prefix`/`@filter`, `notify_recursion_limit`;
HTML messages only to HTML players; past the target's USE lock an `@listen` match queues
`@ahear`/`@amhear` (its own message) and `@aahear` with the captures as `%0`-`%9`, and a MONITOR
object's `^`-patterns are matched).

## Speech

`SpeechCommands`: `think`, `say`, `pose`, the `"`/`:`/`;`/`\` lead-ins, `@emit`, `@wall` (the
shouts: `Notify.rawBroadcast` = `raw_broadcast`, straight to connected players through
`CommandState.broadcast` -- no puppets, NOSPOOF or pipes), `@pemit`/`@npemit` (`pemit_far_players`
through `page_check`), `@oemit`, `whisper`, `@fsay`/`@fpose`/`@femit` (`match_controlled`), and
`page` (`page_check`: `page_cost` per recipient, guests free; `page_return`'s
`@away`/`@reject`/`@idle` replies, evaluated by the target, whose "[h:mm] ... message sent" line
carries the time -- unit-tested only; `Lastpage` holds the survivors' dbrefs, so a page that reaches
no one clears it; `page_requires_equals`). Tests: `CommandProcessorTest`, `ParseToTest`,
`SpeechCommandsTest`, `commands-speech.json`, `commands-communication.json`.

See also: [Connections](../server/connections.md).

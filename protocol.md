# Protocol

The plugin keeps one WebSocket open to the academy, `<api>/ws/ghidra/`
(`wss://api.lowlevel.academy/ws/ghidra/` in production). Every message is a
JSON object with a `type`.

## Connecting

The handshake carries the academy CLI's token:

```text
Authorization: Bearer lla_...
```

A missing, invalid or revoked token is accepted and then closed with code
**4401**; the plugin stops retrying and tells the learner to run
`academy login`. Any other close or error is retried with backoff (2 s,
doubling to 60 s).

```text
plugin -> server  {"type": "hello", "plugin": "0.1.0", "ghidra": "12.1.2", "program": null}
server -> plugin  {"type": "welcome", "username": "...", "course_binaries": ["<sha256>", ...],
                   "commands": ["function_at", "functions", "goto", "program_info"]}
plugin -> server  {"type": "program", "program": <program>}
```

`hello` always sends `program: null`: until the welcome arrives, the plugin
doesn't know which programs are course binaries, so it says nothing about the
open one. Right after the welcome, and whenever the learner switches program,
it sends a `program` message.

## The open program

`<program>` is one of:

| Value | Meaning |
|---|---|
| `null` | No program open |
| `{"course": false}` | A program that isn't a course binary. Nothing else about it is sent |
| `{"course": true, "name": "vault", "sha256": "..."}` | A course binary |

A **course binary** is a program whose SHA-256 (Ghidra's
`Program.getExecutableSHA256()`, the hash of the imported file) is in the
welcome's `course_binaries`: the files the academy publishes.

## Heartbeat

Every 30 s the plugin sends `{"type": "ping"}`; the server answers
`{"type": "pong"}` and marks the connection as live. The server treats a
connection it hasn't heard from in 90 s as gone.

## Requests

```text
server -> plugin  {"type": "request", "id": "<hex>", "command": "function_at", "args": {"offset": 4746}}
plugin -> server  {"type": "response", "id": "<hex>", "ok": true, "result": {...}}
plugin -> server  {"type": "response", "id": "<hex>", "ok": false,
                   "error": {"code": "not_course_binary", "message": "..."}}
```

Requests are answered one at a time, in order. Addresses are **offsets from
the image base** (numbers), so they don't depend on where the learner imported
the program; `function_at` with offset `0x128a` means address `0x10128a` in a
PIE imported at Ghidra's default base.

| Command | Args | Result |
|---|---|---|
| `program_info` | none | `name`, `sha256`, `image_base` (`"0x100000"`), `language` (`"x86:LE:64:default"`), `function_count` |
| `function_at` | `offset` | The function containing it: `entry` (offset), `name`, `user_named`, `signature` |
| `functions` | none | `functions`: `[{entry, name, user_named}]` in address order (at most 10 000), `truncated` |
| `goto` | `offset` | `moved: true` once the CodeBrowser's cursor is there |

`user_named` is true when the learner gave the function its name (Ghidra's
`SourceType.USER_DEFINED`), as opposed to a default `FUN_` name, an import or
analysis.

## Errors

| Code | When |
|---|---|
| `unknown_command` | A command this plugin version doesn't have |
| `no_program` | No program is open |
| `not_course_binary` | The open program isn't a course binary. Every command refuses these |
| `bad_args` | A missing, non-numeric or out-of-range `offset` |
| `no_function` | No function contains that offset |
| `no_ui` | `goto` with no listing to move (headless) |
| `internal` | The plugin failed; details are in Ghidra's log, not the reply |

The server adds `not_connected` (no live connection), `timeout` (no answer in
10 s) and `disconnected` (the plugin went away mid-request).

## Adding a command

1. Add it to `Commands.NAMES` and `Commands.handle` in the plugin, refusing
   non-course binaries like the others.
2. Add it to `COMMANDS` in the academy's `ghidra/bridge.py`.
3. Document it here, and bump `AcademyClient.VERSION`.

Commands only read the program or move the learner's view. Nothing that runs
code, reads files or changes the program without the learner doing it goes in
this list.

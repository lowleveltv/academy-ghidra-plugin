# Architecture

The Academy plugin connects a learner's Ghidra to Low Level Academy, so
lessons can work with the analysis they're doing: open an address in their
CodeBrowser, or check that they have found and named the function a lab is
about. Ghidra can't run in the academy's browser sandbox (it's a desktop
application that wants gigabytes of memory), so the analysis happens in the
learner's own Ghidra and the academy looks at it through this plugin.

```text
 learner's machine                              academy
┌──────────────────────────┐   WebSocket   ┌─────────────────────────────────┐
│ Ghidra                   │  (outbound)   │ ghidra.consumers.GhidraConsumer │
│  AcademyPlugin           │──────────────>│   group ghidra.<profile id>     │
│   AcademyClient ── Commands               │          ^                      │
│        reads ~/.config/academy/config.json│          │ channel layer        │
└──────────────────────────┘               │ ghidra.bridge.request()  <── lesson page,
                                           │                              grading checks
                                           └─────────────────────────────────┘
```

## Pieces

| Where | What |
|---|---|
| `AcademyPlugin` | The CodeBrowser plugin: starts the client, reports program changes, adds the **Academy** menu (Connect, Disconnect, Status) and moves the cursor for `goto` |
| `AcademyClient` | The WebSocket connection: authentication, hello/welcome, heartbeat, reconnects, and handing requests to `Commands` on a worker thread |
| `Commands` | The fixed command set and the course-binary rule |
| `AcademyConfig` | Finds and reads the academy CLI's config file |
| `ghidra_scripts/AcademyConnect.java` | The same client for headless Ghidra; used by the end-to-end test |
| academy `backend/ghidra/` | The server side: `consumers.py` (the socket), `bridge.py` (requests, connection status), `api.py` (`/api/ghidra/status/` and `/api/ghidra/request/` for the signed-in learner), `course_binaries.py` |

The message format is in [protocol.md](protocol.md).

## Decisions

**The plugin connects out.** The learner's Ghidra is behind their NAT and
firewall, so the academy can't connect to it. The alternative, a local server
in the plugin that the lesson page calls on `localhost`, is blocked more and
more by browsers (Private Network Access), can't be reached by server-side
grading, and opens a port on the learner's machine. An outbound WebSocket
works everywhere a browser works.

**One login for the CLI and the plugin.** The plugin reads the token that
`academy login` saves, so there is one device login, one kind of token on the
server (`cli.models.CLIToken`, revocable in the same list) and nothing new to
store. The socket is authenticated by that bearer token, not a cookie, so it
is routed outside the Origin check that protects the cookie-authenticated
sockets (`backend/asgi.py`).

**Only course binaries.** Learners also reverse their own and their
employers' programs in this Ghidra. The plugin answers only about programs
whose SHA-256 is on the list the server sends at connection, the files the
academy publishes, and for anything else sends only `{course: false}`. This
is enforced in the plugin (which the learner can read), not just on the
server.

**A closed set of commands.** The server can read a few things about the
program and move the cursor. It can't run scripts, read files or change the
program; adding a command means changing the plugin, which the learner
installs.

**Requests go through the channel layer.** Production runs several uvicorn
workers. A request is sent to the learner's group, so whichever worker holds
their socket forwards it; the answer comes back on a channel created for that
request. Which connections are live is kept in the cache with a last-seen
time, refreshed by the heartbeat, so a worker that dies without cleaning up
stops counting after 90 s.

## Building and testing

```bash
GHIDRA_INSTALL_DIR=~/ghidra_12.1.2_PUBLIC ./gradlew   # dist/<ghidra>_<date>_AcademyGhidra.zip
scripts/e2e.sh                                       # backend + headless Ghidra, end to end
```

The end-to-end test runs the academy backend on a scratch SQLite database,
installs the built extension into a throwaway Ghidra settings folder, analyses
the find-main lab's `vault` headless with `AcademyConnect.java`, and makes
requests through the academy's HTTP API: program info, a function by offset,
the function list, `goto` (refused headless), and then the same requests about
a freshly compiled program that isn't a course binary, which must all be
refused. The server side also has unit tests: `manage.py test ghidra` in the
academy repo.

The extension is built for one Ghidra version (Ghidra refuses extensions built
for another); build it against each version learners use.

## Next

- An install command, `academy ghidra install`, that finds the learner's
  Ghidra and installs the matching build.
- Sign in from Ghidra (the device-code flow from the CLI) for learners who
  haven't installed the CLI.
- More read commands for grading: decompiler output, data types and
  structures, comments, bookmarks.
- A lab check type that asks the learner's Ghidra (`ghidra:` checks in a
  course's YAML), and a "Ghidra connected" indicator and "Open in Ghidra"
  buttons on lesson pages.

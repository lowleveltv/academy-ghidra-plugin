# Low Level Academy for Ghidra

A Ghidra extension that connects Ghidra to [Low Level Academy](https://lowlevel.academy).
With it, lessons can open addresses in your CodeBrowser and check your
analysis of the course's binaries. Only programs the academy published are
ever reported on; your own work in Ghidra stays on your machine.

It's open source (Apache 2.0) so you can read exactly what runs in your
Ghidra, and build it yourself instead of using the download.

Design: [ARCHITECTURE.md](ARCHITECTURE.md). Messages: [protocol.md](protocol.md).

## What it does on your machine

- **Reads one file**: the academy CLI's login (`~/.config/academy/config.json`
  on Linux, `~/Library/Application Support/academy/config.json` on macOS,
  `%APPDATA%\academy\config.json` on Windows), for the API URL and token.
- **Opens one connection, outbound**: a WebSocket to
  `wss://api.lowlevel.academy/ws/ghidra/`. It listens on no port.
- **Answers four requests**, and only about a course binary (a program whose
  SHA-256 is on the list the academy sends when you connect): `program_info`,
  `function_at`, `functions` and `goto`. For any other program the academy is
  told `{"course": false}` and nothing else. The plugin can't run scripts,
  read files or change your program. The checks are in
  [`Commands.java`](src/main/java/academy/ghidra/Commands.java).

## Install

1. Sign in with the academy CLI: `academy login`. The plugin uses the same
   login.
2. Get the zip for your Ghidra version: from a lesson's download link, from
   this repository's releases, or by building it (below).
3. In Ghidra: **File → Install Extensions**, **+**, and choose the zip.
   Restart Ghidra.
4. Open the CodeBrowser. Ghidra offers to configure the new plugin; enable
   **AcademyPlugin** (or **File → Configure → Miscellaneous**).

The **Academy** menu connects, disconnects and shows what's shared. The status
bar shows the connection.

## Build

Needs a JDK 21 and a Ghidra install of the version you'll run it in:

```bash
GHIDRA_INSTALL_DIR=~/ghidra_12.1.2_PUBLIC ./gradlew
```

The zip is in `dist/`. Ghidra only loads extensions built for its own version.

## Test

```bash
scripts/e2e.sh
```

Runs the academy backend and a headless Ghidra with the built extension, end
to end (see ARCHITECTURE.md, "Building and testing"). It needs a checkout of
the academy's backend, which isn't public, so it's for the academy's
developers; the plugin builds and runs without it.

## Licence

[Apache License 2.0](LICENSE), the same as Ghidra.

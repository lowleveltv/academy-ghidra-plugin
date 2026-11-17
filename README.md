# Low Level Academy for Ghidra

A Ghidra extension that connects Ghidra to Low Level Academy. With it, lessons
can open addresses in your CodeBrowser and check your analysis of the course's
binaries. Only programs the academy published are ever reported on; your own
work in Ghidra stays on your machine.

Design: [ARCHITECTURE.md](ARCHITECTURE.md). Messages: [protocol.md](protocol.md).

## Install

1. Sign in with the academy CLI: `academy login`. The plugin uses the same
   login.
2. In Ghidra: **File → Install Extensions**, **+**, and choose the zip for
   your Ghidra version. Restart Ghidra.
3. Open the CodeBrowser. Ghidra offers to configure the new plugin; enable
   **AcademyPlugin** (or **File → Configure → Miscellaneous**).

The **Academy** menu connects, disconnects and shows what's shared. The status
bar shows the connection.

## Build

```bash
GHIDRA_INSTALL_DIR=~/ghidra_12.1.2_PUBLIC ./gradlew
```

The zip is in `dist/`. Ghidra only loads extensions built for its own version.

## Test

```bash
scripts/e2e.sh
```

Runs the academy backend and a headless Ghidra with the built extension, end
to end. See ARCHITECTURE.md, "Building and testing".

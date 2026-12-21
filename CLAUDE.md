# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Incari is a browser client for Minecraft: Java Edition. It compiles the decompiled, patched game to WebAssembly with TeaVM, over a WebGL2 backend, with a PvP/QoL module client on top. The repo holds only Incari's code and patch files; the game is downloaded and decompiled locally into the git-ignored `work/`.

## Hard rules

- Never commit Mojang content (jars, decompiled source, assets, language files, shaders, translated or not, data dumps) or any build output, and never publish or link to a build.
- Never copy game code into Incari modules, including the replacement classes in `client/src/main/java/com/mojang`. Write it fresh; `./incari copycheck` enforces this.
- Never edit files under `patches/*/` by hand; they are generated (see below).
- Commits need a DCO sign-off (`git commit -s`). Subjects are `<subsystem>: <summary>`.
- Shipped code doesn't hard-code the Minecraft version: use `IncariBuild.MINECRAFT_VERSION` or `SharedConstants`. The pin is in `incari.properties`.

## Commands

Needs JDK 25+, Node 24+, git. `./gradlew :client:*` and anything depending on it needs `./incari setup` first.

```sh
./incari setup                    # download, decompile, apply patches into work/client; installs the pre-commit hook
npm ci
./incari assets                   # once: sounds and languages, needed to run the game

# Checks (what CI runs)
./gradlew check                   # format, Error Prone, NullAway, module boundaries, tests, full client compile
npm run check                     # TypeScript types, lint, format, tests
./incari rebuild --check          # patches/ matches work/client's commits
./incari copycheck
./gradlew :app-web:shaders        # every shader translates to GLSL ES; uses glslang if installed
(cd rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test)
# CI also runs the guard scripts in tools/ci/

# Formatting
./gradlew spotlessApply
npm run format

# One module, one test
./gradlew :features:zoom:check
./gradlew :features:zoom:test --tests 'incari.features.zoom.ZoomTest'
node --test app-web/src/test/ts/<name>.test.ts
cargo test --manifest-path rust/Cargo.toml <filter>

# Run
./gradlew :app-desktop:run        # desktop JVM: the quick way to debug game logic
./gradlew :app-web:teavm          # browser build: 10-30 minutes, 20 GB heap. -Pteavm.fast = Fast (JSPI), -Pteavm.release = optimized
./gradlew :app-web:serve          # http://localhost:8080/
./gradlew :app-web:browserCheck   # headless Chromium until the game loop ticks; -Pbrowser.steps=... drives the page
./incari build                    # the release builds (Fast, Compatible, and Rust if its tools are installed) into dist/web/
```

- To test one TeaVM or class library behaviour, compile a probe (seconds) instead of the game: `app-web/probes/run.sh <Name> [-Pteavm.fast]`.
- Editing the loader page or its TypeScript needs no TeaVM recompile; `serve` picks it up.
- The desktop smoke tests (`:app-desktop:smokeModules`, `smokeLayout`, `smokeMesher`...; table in `app-desktop/README.md`) need a display and GPU. A task can end `BUILD SUCCESSFUL` with failed checks: read `report.txt` under `run/smoke-*/incari-smoke/`.

## Changing game code

`work/client` is its own git repo: the vendor commit, then `patches/classes.txt` applied, then one commit per patch.

```sh
cd work/client                    # edit, one change per commit
git commit -am "render: Route section compile to the mesher"   # prefix = folder under patches/
cd ../.. && ./incari rebuild      # regenerates patches/; then commit those files in this repo
```

- A patch is a one- or two-line hook into an Incari module, wrapped in `// Incari start: <reason>` and `// Incari end`. The logic goes in the module. Only decompile fixes (`patches/decompile/`) go unmarked.
- Never reformat vendor code; every changed line is rebase work on the next Minecraft update.
- Replacing or deleting a whole class goes in `patches/classes.txt`. `rebuild` rejects commits that delete a file or edit a class listed there.
- `patches/budget.properties` caps total patch size. Raise it only with a reason in the PR.
- `./incari apply --force` discards unsaved work in `work/client`.
- Moving to a new Minecraft release: `docs/updating.md`.

## Architecture

`ARCHITECTURE.md` has the layers and module table, and each module's `README.md` has its code map and invariants. Its rules are in its `AGENTS.md`, which Claude Code doesn't load by itself while this file exists: read it before changing that module. The parts that span modules:

- **The game reaches the machine only through `platform-api`** (window, input, audio, files, threads, networking). `platform-desktop` implements it with LWJGL and `platform-web` with TeaVM JSO and plain JavaScript workers. `app-desktop` and `app-web` each wire the same game to one platform.
- **Graphics plug in lower**, at Mojang's own `GpuDevice` API: the desktop keeps Mojang's OpenGL backend and the browser uses `render-webgl2`, with the game's shaders translated to GLSL ES at build time (`tools/shaders`).
- **`client` compiles the vendor tree and Incari's adapters together**, because calls go both ways. Vendor code compiles without lint; `strictCompile` rechecks Incari's half. Keep `client` a thin adapter and put logic in the strict modules (`net`, `mesher`, `framework`, `features/*`, `online`), which see no game types.
- **Features** (`features/<name>`) depend on `:framework` only and see the game through its `Game` interface; `incari.client.modules` in `client` fills that in and fires the events. Adding one touches `settings.gradle.kts`, `gradle/module-boundaries.txt`, `client/build.gradle.kts`, `incari.client.modules.Features` and the table in `features/README.md` (its Rust column is checked by CI). Module, setting and HUD element ids are saved in player profiles, so never rename one.
- **Module dependencies are an allowlist**, `gradle/module-boundaries.txt`. Changing it is an architecture change and needs an ADR. ArchUnit `BoundaryTest`s add package rules.
- **The browser build** is compiled by `tools/webbuild`. `web-classlib` supplies JDK classes TeaVM lacks, and `tools/teavm-patches` holds fixed copies of TeaVM's own classes.
- **`rust/` is a separate experimental client** (not a Gradle module): Incari ported to Horizon, a Rust rewrite of the game. `rust/mods` holds the client and one mod per feature, applied to a pinned Horizon commit. No Incari Java runs in it.

`docs/adr/` records why things are as they are. Read the ADRs for an area before changing it (index in `docs/adr/README.md`), and add one for a decision someone would otherwise have to rediscover.

## Browser constraints on Java code

Code that ends up in the browser build must work under TeaVM, not only on the desktop JVM:

- **Threads are cooperative on one core.** A blocking call on the render thread stalls the frame, and hangs forever if what it waits for needs the render thread. Make it async or move it to a worker (`docs/threading.md`).
- **Web Workers share no objects.** Each is its own WebAssembly instance; work crosses as flat data in buffers.
- **Closed world:** reflection must be declared or removed.
- **Files live in memory** and are written behind to browser storage by a worker.
- **Memory, download size and start-up are budgeted** (`app-web/download-budget.properties`, `docs/benchmark.md`). Renderer and networking changes need performance numbers in the PR.

## Code conventions the build enforces

- Java warnings are errors. NullAway runs in JSpecify mode: unannotated means non-null, so mark exceptions `@Nullable`.
- TypeScript in `app-web/src/main/ts` uses only syntax Node's type stripping can erase, because tests run straight from source.

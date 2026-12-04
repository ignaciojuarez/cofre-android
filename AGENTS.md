# Cofre for Android

- Minecraft 26.2, NeoForge and Vulkan only. Ask before adding another version or a GL translation layer. Keep layouts landscape-only (`scripts/check_repo.py`) and EGL/GL off the game's `ANativeWindow`.
- The game's files are the source of truth. Never log tokens, account data or other private information. API keys stay out of source.
- GPL-3.0. Never copy AGPL code. Ask before copying from Zalith Launcher 2. Attribute compatible code in `NOTICE` and record native source, version and SHA-256 in [NATIVES.md](runtime/NATIVES.md).
- Use T3 device tools and existing AVDs. Game and runtime changes need a device log marker. Treat the [iOS port source](https://github.com/ignaciojuarez/cofre) as read-only.
- Run `scripts/test.sh` before submitting. Use `scripts/gradle.sh` for focused tests.
- Decisions from 2026-12-02. Use [ROADMAP.md](ROADMAP.md) for direction, GitHub Issues for waiting or later work, and active threads and PRs for current work. Issues are public: never put owner questions or business, legal, money or personal items in them. Ask the owner privately through `kiwi-ask` from the thread that needs the answer. Record decisions in PRs as `Decision:` lines.
- Title commits and PRs `[TYPE] Imperative outcome`. Types are BUG, FEATURE, UI/UX, REFACTOR, PERF, SECURITY, CLEAN, DOCS, HOTFIX and REVERT.
- Releases require a GitHub Release, a device check and a live feed. Follow the [release runbook](docs/updates.md) and report the release URL and feed status.
- Own your paths. Re-read shared Gradle files before changing them and commit only your paths.

## Implementation

- Keep `core/kit` on the JVM and reuse its shared helpers. Use one small type per domain, skip forwarding layers and single-implementation interfaces, and remove superseded code.
- Verify kit changes with `scripts/gradle.sh :core:kit:test`. Refresh intended UI baselines with `scripts/gradle.sh recordRoborazziDebug`.

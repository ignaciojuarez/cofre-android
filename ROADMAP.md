# Roadmap

## What and why
A native Android launcher for **Minecraft Java 26.2 + NeoForge**. It renders with **Mojang's Vulkan backend on the device's own driver**, with no OpenGL translation layers. It's controller-first, built for the **AYN Odin 3 / Portal**, and carries Cofre iOS's look and mod features.

Why native: Android handhelds have capable GPUs and a built-in pad, and Minecraft 26.2 now ships a Vulkan renderer. Our own runtime, built from source, keeps the app small, 16 KB-aligned and license-clean (GPL-3.0).

## Scope
- Minecraft 26.2, NeoForge, Vulkan only. Landscape only.
- Distribution through GitHub Releases, in-app updates and Obtainium. Not Google Play.
- Rules and licenses: see `AGENTS.md`.

## Milestones
| # | Milestone | State |
|---|---|---|
| 1 | Launcher, design system, mod browser, accounts, instances, mod folders | ✅ built and emulator-tested |
| 2 | Runtime: Java 25, natives, GLFW shim, NeoForge install and launch | ✅ boots to Minecraft's Vulkan device check on the emulator |
| 3 | First frame and modded play on the Odin 3 | ⏳ waiting on the device |
| 4 | First signed release that updates itself | 🔜 signed alphas and feed published, real-device update still to verify. Before the first public release, decide on Google's developer verification for sideloaded apps (2027) |
| 5 | Handheld polish, then Controlify and Distant Horizons | 🔜 after milestone 3 |

Open work lives in [GitHub Issues](https://github.com/ignaciojuarez/cofre-android/issues), labelled `waiting` or `later`. Decisions and history live in PR descriptions.

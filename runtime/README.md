# runtime

The game side of Cofre: Vulkan check, JRE install, the `:game` process, the GLFW shim.

Debug builds: `RuntimeDebugActivity` has buttons for "Install NeoForge 26.2", "Launch vanilla 26.2" and "Launch NeoForge 26.2" (`--es action install|vanilla|neoforge`), using `DevAccount` (offline `Dev`, token `0`; debug source set only).

## JRE packaging
Builds bundle the pinned natives release's `jre25-android-arm64.tar.xz` (`scripts/natives/fetch.sh <tag>`); `-Pcofre.jre=<tar.xz>` overrides it. No tarball → no JRE asset; the build still works.

## Needs the real device (Odin 3)
The checklist of what to verify on hardware is in the GitHub issue "Verify the game on the AYN Odin 3" (label `waiting`).

Design notes it relies on:
- Minecraft makes its Vulkan surface once: the SurfaceView keeps it through Home and sleep (`FOLLOWS_ATTACHMENT`, Android 14+), and `onStop` sends a minimized 0×0 window so the game stops acquiring images until `onStart`.
- `libcofrevk.so` (`vk_rotate.c`) reports the IDENTITY transform and hides the SUBOPTIMAL that follows, so Android's compositor turns the picture.

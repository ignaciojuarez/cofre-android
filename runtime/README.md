# runtime

The game side of Cofre: Vulkan check, JRE install, the `:game` process, the GLFW shim.

## API for the app
| Call | What |
|---|---|
| `VulkanSupport.check(): VulkanReport` | Driver vs 26.2's needs: `suitable`, `missing`, per-extension/feature maps. Logs `[Cofre] vulkan check suitable=… missing=[…]` |
| `JreManager(context).install(): File` | Unpacks the bundled JRE into `filesDir/runtimes/jre-25` (atomic, version-stamped). `bundledVersion()`, `installedVersion()` |
| `LaunchSpec(...).write(file)` | javaHome, classpath, jvmArgs, mainClass, gameArgs, gameDir, logFile, exitFile. Never holds the access token: args carry `LaunchSpec.TOKEN` |
| `startActivity(GameActivity.intent(context, specFile, accessToken))` | Runs the game in `:game`. Puts the token in place of `LaunchSpec.TOKEN` in memory; adds the GLFW shim first on the classpath and the LWJGL/java.home properties |
| `ExitRecord.read(exitFile)` | `code` + `timeMillis` when the JVM ended; `null` after a crash or kill |
| `GameFiles(filesDir/minecraft)` | Shared store (`versions/`, `libraries/`, `assets/`). `install(id)` downloads client, libraries (Linux arm64 rules, no desktop natives) and assets through kit's queue, hash-checked; `progress: StateFlow<Progress>` |
| `NeoForgeInstaller(context, files).install("26.2.0.93")` | Installer jar (SHA-1 pinned for 26.2.0.93, Maven's `.sha1` for other versions), its libraries, client processors in the `:installer` process (`InstallerService`: a plain service promoted to foreground when Android allows; each step killed after `STEP_TIMEOUT_MILLIS`), output hashes, then `versions/neoforge-26.2.0.93/*.json`. Returns the version id |
| `GameLaunch(context).prepare(versionId, gameDir, GameAccount(name, uuid), heapMB, extraJvmArgs, extraGameArgs)` | The one place game files and the JRE get installed for a launch. Writes the spec and exit record to `noBackupFilesDir/launch/<instance>[.exit].json`, never into the instance; deletes an older build's `<instance>/.cofre` and old `hs_err_pid*` and `*.hprof` files (a native crash's `hs_err` and a heap dump go next to the exit record: they hold the token). Then writes `preferredGraphicsBackend:vulkan` and (NeoForge) `earlyWindowControl = false`, returns the spec file for `GameActivity.intent`. Adds `--graphicsBackend vulkan`, then `extraGameArgs` (Quick Play). `heapMB` defaults to `JavaHeap.autoMB` |
| `GameLaunch(context).exit(specFile): GameExit` | `ExitRecord`, game output, newest crash report or `hs_err`, kit's `GameExitReport`; `summary` is the line to show ("Vulkan device not suitable. This device's Vulkan driver is missing: …") |

Debug builds: `RuntimeDebugActivity` has buttons for "Install NeoForge 26.2", "Launch vanilla 26.2" and "Launch NeoForge 26.2" (`--es action install|vanilla|neoforge`), using `DevAccount` (offline `Dev`, token `0`; debug source set only).

## JRE packaging
Builds bundle the pinned natives release's `jre25-android-arm64.tar.xz` (`scripts/natives/fetch.sh <tag>`); `-Pcofre.jre=<tar.xz>` overrides it. No tarball → no JRE asset; the build still works.

## Needs the real device (Odin 3)
The checklist of what to verify on hardware is in the GitHub issue "Verify the game on the AYN Odin 3" (label `waiting`).

Design notes it relies on:
- Minecraft makes its Vulkan surface once: the SurfaceView keeps it through Home and sleep (`FOLLOWS_ATTACHMENT`, Android 14+), and `onStop` sends a minimized 0×0 window so the game stops acquiring images until `onStart`.
- `libcofrevk.so` (`vk_rotate.c`) reports the IDENTITY transform and hides the SUBOPTIMAL that follows, so Android's compositor turns the picture.

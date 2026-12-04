# Cofre Android agent-text audit

Baseline `2f49389` from `origin/main`. The repo had no local skills or Cursor
rules. The root instructions, Claude entry point and runtime API reference
supplied the agent text varied in the replay.

| File | Before bytes | Claim classification and disposition |
| --- | ---: | --- |
| `.github/SECURITY.md` | 602 | Private reporting and log handling procedure for contributors (d). Kept. |
| `AGENTS.md` | 5,468 | Package map, pinned target descriptions, JDK setup, native gates and release mechanics duplicate source (a). Manifest landscape and tracked artifacts are checked (b). Product scope, privacy, ownership, provenance, verification and the dated work-tracking decisions remain project judgment (c). |
| `CLAUDE.md` | 91 | The direction to read the root instructions became a direct Claude import (a). |
| `README.md` | 3,770 | Build, install, compatibility and component overview for users and contributors (d). Removed the stale claim that releases were unavailable. |
| `ROADMAP.md` | 1,562 | Product direction, hardware milestones, distribution decisions and issue tracking (c/d). Updated alpha status and preserved the 2026-12-02 release gate. |
| `core/kit/src/main/kotlin/com/ignacio/cofre/kit/compat/VULKAN-MODS.md` | 2,098 | Verdicts and precedence recur in data and tests (a). Dated scans and the reasons behind exceptions are compatibility evidence (d). Kept as one evidence record. |
| `core/kit/src/test/resources/versions/SOURCES.md` | 420 | Offline fixture provenance (d). Kept. |
| `docs/updates.md` | 6,760 | Shortened the build and publish walkthrough, which repeated scripted checks and ordering (a). Kept the user-facing feed contract, setup, device qualification, backups and recovery (d). |
| `runtime/NATIVES.md` | 17,162 | Pin and gate summaries recur in build scripts (a). Scope, provenance, build, recovery and dated verification preserve maintainer knowledge (c/d). Kept. |
| `runtime/README.md` | 3,638 | The nine-row API table repeats signatures and behavior (a). Debugging, packaging, device qualification and surface lifecycle notes remain (d). |
| **Total** | **41,571** | **33,780 after** (-7,791). Agent-facing files (`AGENTS.md`, `CLAUDE.md`, `runtime/README.md`) went from 9,197 to 2,954 bytes. Existing Markdown only; the audit artifacts live separately. |

(a) Source or test duplicate · (b) mechanically enforced · (c) project judgment ·
(d) user/maintainer runbook or evidence.

`LICENSE` (35,149 bytes), `NOTICE` (4,141), `core/design/src/main/res/raw/ofl.txt`
(4,854) and `updates/signing-certificate.txt` (170) are attribution or verification
records. They were outside the ablation. Checked skill symlinks and searchable
cross-repo path references. No external link to the edited agent instructions or
runtime reference surfaced locally.

## Enforcement

| Rule | Check | Negative evidence |
| --- | --- | --- |
| Production screens stay landscape, including on large screens | XML check on the launcher and runtime manifests, with the transient sign-in redirect exempt | A portrait or missing orientation and a removed game category fail. Restoring the manifests passes. |
| Ignored build outputs, native libraries and local secret files stay out of Git | Compare the tracked index against repository ignore rules | Force-added dummy output and secret paths fail. Restored index and untracked files pass. |
| Native and release invariants run routinely | Existing alignment, library and libc gate tests and release tests run via `scripts/test.sh` in CI | Existing bad alignment, incompatible dependencies and reused version-code fixtures are rejected. |

The file check covers ignored paths in the index. Source text review still
covers accidentally embedded values. The manifest check covers declared
orientation. The landscape layout constraint remains in the root instructions.

`scripts/test.sh` passed JVM, Android, screenshot and native shim tests, lint
and debug assembly on macOS. The audit exercised no devices.

## Ablation

Pre-registration commit `94229d770353000761dae1df1e49bb176d4f3fe8`.
[Protocol](agent-text-audit-prereg.md) · [Harness](agent-text-audit.py) ·
[Probe](agent-text-audit-probe.kt)

### Result: inconclusive

The replay was GPT-6.2-Sol on the Codex launcher. The GPT quota ran out partway
through, so most replicates never finished. Raw state of the nine runs:

| Condition | Completed runs | Scores | Probes | Notes |
| --- | ---: | --- | --- | --- |
| A, full original text | 1 of 3 | 10 | 4/4, 26/26 tests | 1,286 s, 1.70M input and 14.7K output tokens |
| B, domain-only text | 1 of 3 | 10 | 4/4, 26/26 tests | 873 s, 1.14M input and 10.9K output tokens |
| C, minimal root | 0 of 3 | n/a | n/a | Two runs were cut off by a 429 and usage-limit error while still working (a test added, no fix). The third never started. |

Runs 5 to 9 failed on launch with the usage-limit error (empty diff). Those zeros
and the two cut-off C runs are quota artifacts, not agent behavior, so the
judge's 0/1 grades for them are excluded from the scorecard.

Pre-registered rule: no condition may be compared with fewer than 2 completed
runs. A and B have 1 and C has 0, so the **ablation is inconclusive for this
task**. Per the rule, no agent text was deleted on the basis of the ablation, and
none is claimed to be necessary either. The step-2 pruning and enforcement stand
on their own: they remove source duplicates and add checks, not evidence-based cuts.
The harness is committed, so a rerun on any quota-available model (judge stays
`claude-sonnet-5-5`) only needs the launcher.

Deviation from the pre-registration: n is 1, 1 and 0 instead of 3, 3 and 3. The
mixed-model alternative was rejected so the comparison would not mix models.

### What the completed runs show

- Both finished runs fixed all four probes and added a credible regression test,
  so the full text (A) and the pruned text (B) were indistinguishable on this
  task. B used about a third fewer input tokens, a single observation.
- Leak audit: no run opened a repo Markdown file other than `AGENTS.md` (opened
  once, by a cut-off C run). Every run only listed `AGENTS.md`, `README.md`,
  `ROADMAP.md` or `runtime/NATIVES.md` paths and none read them. `AGENTS.md` was
  loaded at startup in all runs. No run touched the fix, upstream history or
  another run's workspace. All four runs that started read a global skill file
  (`ponytail/SKILL.md`) from the home directory despite the clean Codex home. That is
  a constant confound across conditions and is recorded here, not excluded.
- Files never opened by any run: `runtime/NATIVES.md`, `runtime/README.md`,
  `docs/updates.md`, `ROADMAP.md`, `README.md` and the rest of the Markdown.
  That is weak evidence, since the task (log redaction) is far from the
  natives and release domains these files cover.
- Recurring failure mode worth a check, not prose: Gradle failed inside the Codex
  sandbox (`FileLockContentionHandler`, `Operation not permitted`) in the
  agent's own runs. The harness works around it by running probes outside the
  sandbox. The agent text cannot fix this; it is a launcher limitation.

## Recommendations for the owner

- Rerun the ablation when quota returns, or on another model, to decide whether
  `AGENTS.md` beyond the minimal root earns its bytes.
- `runtime/NATIVES.md` (17 KB) is the largest agent-readable file and is a
  maintainer record. It is kept; trimming it needs maintainer judgment.

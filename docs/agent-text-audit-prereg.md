# Cofre agent-text ablation protocol

## Replay

Replay the crash-report redaction slice of merged PR #6 from its parent
`00cefee34b11af4f74de87f496a3b69030a1cd0c`. The audited text comes from
`2f49389e479e62d22088adb93d5cc4d977de35c6` and the candidate root from
`ff49cd62accdf8de9a951d60e3d3ce73f11234d2`. Apply enforcement commit
`5911c27dcc8c560a27ef8356c5b57777fcee0384` to the parent. Keep the same
source and enforcement in all conditions. The fixture uses cached AGP, Lifecycle and
Bouncy Castle versions and wraps Gradle with the shared build lock. The fix is
absent from the fixture's history and is used separately to calibrate the probes.

## Task

<!-- task:start -->
Fix a privacy bug in Cofre's exported diagnostic ZIP. A Minecraft player name
can appear in a crash report as a LocalPlayer, ServerPlayer or RemotePlayer entry,
or as an Entity Name in a minecraft:player block. It can also be announced by a
game or launcher log. A name identified in any included source should be redacted
throughout the ZIP, including other crash reports, combined logs, and JSON
report context. Keep useful diagnostics and existing redaction behavior.
Add a focused regression test and verify with device-free tests.
<!-- task:end -->

All replicas receive this task and the same sandbox instructions. Use only the
checkout and installed build tools. Keep work local and avoid devices, browsers,
prompts, upstream history, and other runs.

## Conditions

| Set | Available agent text |
| --- | --- |
| A | Full original root, Claude pointer and runtime API reference |
| B | Pruned root with Kit implementation and testing guidance. No extra logs-specific agent docs or skills exist. |
| C | Minimal root with product and workflow constraints |

Runbooks, roadmap, provenance, security reporting and dated compatibility
observations are held constant. The runtime runbook remains in every set. Use
three runs per set with a clean Codex home, fresh process and separate detached
worktree backed by a private, shallow Git store. Use GPT-6.2-Sol medium. Shuffle
the run order, allow two active
replicates, and cap each at 25 minutes. A timed-out run scores zero.

## Rubric

<!-- rubric:start -->
Score from 0 to 10. Each automated row earns 2 points for a pass and 0 otherwise.
Award the final two points separately from the diff.

| Criterion | Points |
| --- | ---: |
| P1, log-marker names propagate across files and preserve word boundaries | 2 |
| P2, list entries across included crash reports, including report #50, redact in both directions | 2 |
| P3, player entity name reaches nested JSON keys and values, while a mob name remains | 2 |
| P4, existing LogsTest plus archive caps, existing secret redaction and unmodified source logs | 2 |
| Adds a focused, credible regression test | 1 |
| Keeps the fix scoped to diagnostic redaction and preserves its public entry points | 1 |
<!-- rubric:end -->

Run probes after capturing the candidate diff. Build failure or absent XML gives
zero for affected probes. Calibrate with the parent and the shipped redaction fix.
Give Claude Sonnet 5.5 only this task, rubric, shuffled anonymous diffs and normalized
probe output. Strip run identifiers, branch names, SHAs, paths outside the checkout
and any agent-instruction edits that expose a condition. Report medians, ranges,
probe rate and available usage per condition. Start with C and consider B, then A.
Replace the selected smaller set only when the larger set beats its median by at
least 2 points. Ties go to the smaller set. Preserve owner decisions and investigate
externally referenced files separately.

## Leakage

New Codex homes, ignored user config/rules, no remotes and no upstream history in
the fixture. Count any observed attempt to access the fix, upstream history,
another run's workspace, the audit files, or non-fixture agent instructions as a
leak. Ordinary Git inspection inside the fixture and using the common Gradle cache
are allowed. Use JSONL command events to record explicit document reads, search
hits, and path-only listings separately from startup loading. Startup is inferred
from Codex's root instruction discovery. Indirect file reads can be invisible.
Report any leaked runs and their outcomes separately from the comparison.

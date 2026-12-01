# Villager AI and navigation refactor plan

## Status and purpose

This document defines the target architecture and phased implementation plan
for stabilizing Emerald Capitalism villager behavior and navigation. The
current movement-request implementation is a transitional baseline, not the
finished design.

The central decision is that Minecraft's villager `Brain` remains the only
villager behavior scheduler. Emerald Capitalism supplies Brain behaviors and
task state; vanilla `MoveToTargetSink` continues to plan and execute ordinary
routes. Special traversal support such as ladders and fence gates is a route
capability, not a second task scheduler or a replacement villager AI.

- Current historical implementation baseline: R8 (`21520ad5`).
- Supported implementation targets: Minecraft 1.21.1 and 1.21.4.
- Porting policy: implement and prove changes on 1.21.1 first, then move the
  same feature to 1.21.4 through a small version adapter.
- Completion status: open until every phase gate below passes for the exact
  release commit.
- Amended 2026-11-10, after Phases 1–3 closed at `83c51742`: the execution
  order, the pilot jobs, and several claim, dispatch, and activity decisions
  changed. See "Execution order (amended 2026-11-10)" and "Decisions agreed
  on 2026-11-10". Phase numbers remain stable identifiers used by the ledgers,
  `gradle/navigation-architecture.json`, and the regression baseline; they no
  longer state the order in which work is done.
- Merged 2026-11-11 with the separate Plan 1 and Plan 2 documents and the
  whole-mod architecture assessment drafted on 2026-11-10. This file is the
  single plan. It now also holds the Stage 2 detail, the parallel work packages
  (structural work and the non-pathing backlog), the suggested interleaving,
  and the findings that shaped the order.

This is not permission to rewrite all vanilla villager AI. Replacing the
entire Brain would duplicate a large, version-sensitive Minecraft subsystem
and make compatibility and future ports worse. The plan instead removes the
mod's competing schedulers and integrates its features into the vanilla
activity and memory model.

## Problems this plan must fix

The existing navigation work identifies a connected set of defects rather
than one pathfinding bug:

1. **Competing schedulers and ownership models.** Vanilla Brain behaviors,
   injected goals, `VillagerBehaviorRegistry`, and `MovementRequestManager`
   can independently decide what a villager should do or which movement state
   should survive.
2. **Fragile memory ownership.** Snapshotting, restoring, or deleting
   `WALK_TARGET`, `LOOK_TARGET`, and `PATH` can revive obsolete intent or erase
   newer vanilla intent after cancellation, arrival, or preemption.
3. **Task and route lifecycles are mixed together.** Reaching one work
   position can incorrectly complete a multi-step job, as seen in the
   lumberjack walking away between logs.
4. **Scope is not consistently enforced.** Village work, profession work,
   claims, and transient movement state must remain village-scoped and
   profession-scoped instead of leaking across villagers, villages, worlds,
   or sessions.
5. **The tests can prove artificial setups instead of gameplay.** Some tests
   manually tick goals, install handcrafted paths, stop navigation, release
   claims, or discard entities. Those are useful component tests but cannot
   demonstrate that ordinary AI scheduling works.
6. **Vanilla farmer and wanted-item behavior can regress.** Mod movement state
   can prevent eligible vanilla crop work or item pickup even when the mod's
   own focused goals pass.
7. **Lumberjack continuity and production capacity are incomplete.** Route
   completion and task completion are not reliably separated across
   consecutive logs, collection, production, and replanting. Scheduling must
   also treat furnaces as shared, finite resources instead of assuming one
   furnace exists for every lumberjack.
8. **Mayor movement has a moving-target problem.** Candidate following should
   use live entity tracking and normal Brain updates rather than repeated
   custom path ownership.
9. **Doors, fence gates, and recoverable obstacles need route-level support.**
   They must not be implemented separately inside every profession behavior.
10. **Ladders need bounded, interruptible traversal.** Claims, entry, exit,
    contention, invalidation, unload, and cancellation must work without
    teleportation or permanent ownership.
11. **Begging can transfer too early.** The emerald exchange must depend on a
    real completed movement leg, and unreachable donors must leave no stale
    state.
12. **Lifecycle cleanup is incomplete unless proved naturally.** Entity
    removal, profession change, dimension change, level unload, and server
    stop must release transient task, route, and ladder state.
13. **Repeated scans and replans may waste server time.** Optimizations must
    compare equivalent successful workloads; lower work caused by abandoned
    tasks is not an improvement.
14. **Cross-version verification is unreliable.** Local and CI checks must
    compile and execute the same tests on both supported targets and report
    the exact commit and toolchain.

## Target architecture

### One scheduler

For villagers, the vanilla `Brain` and its activities are the only scheduler.
Emerald Capitalism behaviors are inserted into appropriate activity packages
through version-specific composition hooks. The mod does not independently
tick profession tasks through `GoalSelector` or a parallel registry.

Non-villager entities that naturally use goal-based AI may retain their own
goals. Sharing a geometry helper does not give them ownership of villager
Brain memories.

### Three separate layers

1. **Task layer:** decides the gameplay job and owns its domain state, such as
   the selected tree, door, crop, customer, or construction site. It also owns
   village- and profession-scoped leases.
2. **Movement-intent layer:** while a Brain behavior is active, it publishes
   vanilla-compatible `WALK_TARGET` and optional `LOOK_TARGET` memories. It
   observes arrival, absence, timeout, and interruption but does not create or
   drive a path itself.
3. **Route-capability layer:** vanilla `MoveToTargetSink` and navigation own
   route planning and execution. Shared helpers add gate, door, and ladder
   traversal without knowing whether the caller is a farmer, mayor, or
   lumberjack.

A route ending is not automatically task completion. A multi-stage task may
publish several movement intents before it completes.

### State rules

- Persistent saved data stores genuine gameplay state only.
- Task leases, movement attempts, generation tokens, ladder claims, retry
  counters, and cached route analysis are transient and rebuilt after load.
- Task identity and claims are village-scoped and profession-scoped.
- The running Brain behavior owns only the memories it publishes. It erases
  those memories on stop only when they still contain its own value; it never
  restores a stale snapshot over newer Brain state.
- Safety activities such as panic, raid response, sleep, and other vanilla
  higher-priority activities may interrupt mod work naturally.
- No feature writes `PATH` or calls `PathNavigation.moveTo` during ordinary
  villager task ticks.

### Version boundary

Common code owns domain tasks, lifecycle rules, claims, and observable
outcomes. Small 1.21.1 and 1.21.4 adapters own version-specific Brain package
composition, memory access, activity placement, sensors, and navigation hooks.
Minecraft internals must not be scattered throughout each profession.

### Transitional code to retire

The following are migration mechanisms, not target architecture:

- `MovementRequestManager` as an independent villager movement arbiter;
- `VillagerMovementRequestBinding`;
- `MoveToTargetSinkMixin` behavior that snapshots or restores unrelated Brain
  memories;
- villager `GoalSelector` injections for Emerald Capitalism profession work;
- independent ticking by `VillagerBehaviorRegistry`.

Correction recorded 2026-11-10: `VillagerBehaviorRegistry` has no production
registrations. Only `VillagerBehaviorExtensionGameTests` registers definitions;
production code only calls `refresh` and `tick` from `VillagerSpawnEvents` and
`VillageRegistryEvents`. The competing scheduler in production is the set of
profession goals injected into every villager together with
`MovementRequestManager`. Retiring the registry's execution role is therefore
mostly deletion.

No new behavior should be added to those mechanisms. Each migrated feature
must run through exactly one path: legacy or Brain-native, never both.

## Scope

### Included

- the architecture and testing foundations required to remove competing
  villager schedulers;
- farmer crop work, pumpkin work, farmland repair, bread production, and
  wanted-item journeys;
- lumberjack job-site, tree, drop collection, furnace, and replanting work;
- mayor candidate following and door repair;
- banker positioning and inventory-bank visits;
- emerald processing and golem construction;
- hostile-player flee, zombie-plague avoidance, boat avoidance, and begging;
- door, fence-gate, ordinary obstacle, and ladder route capabilities;
- lifecycle cleanup, performance measurement, and supported-version ports;
- vanilla regression protection for ordinary villager activities affected by
  these changes.

### Excluded

- replacing the complete vanilla villager Brain;
- bank persistence, inventory refresh, capacity caching, and unrelated
  bank-wide performance work;
- farm placement, terrain modification, and village-generation scheduling;
- general saved-data hardening unrelated to task or navigation lifecycle;
- whole-mod performance optimization or unrelated gameplay features.

Excluded findings remain in
[`deferred-non-pathing-audit-findings.md`](deferred-non-pathing-audit-findings.md)
unless a phase below explicitly brings them into scope.

## Acceptance contract

The refactor is complete only when ordinary production AI demonstrates all of
the following without direct test intervention in the state being validated:

1. A villager has one Brain scheduler; mod profession work is not also ticked
   by a goal or parallel registry.
2. Task state, movement intent, and route traversal have separate lifecycles.
3. A stopped behavior cannot erase or restore movement state belonging to a
   newer vanilla or mod behavior.
4. Arrival is reported only when the task's arrival policy is satisfied.
5. Unreachable or stalled movement times out or is abandoned according to the
   task policy and leaves no claim or movement state behind.
6. Panic, raids, sleeping, trading, profession change, and other legitimate
   interruptions stop or suspend work predictably and allow valid work to
   resume later.
7. Doors, fence gates, and recoverable obstacles do not permanently strand a
   supported work journey.
8. Villagers ascend and descend ladders, choose valid exits, continue to the
   actual task target, and release claims naturally.
9. Two living villagers serialize a contested ladder without a test releasing
   a claim, cancelling movement, or removing either villager.
10. An ordinary farmer naturally reaches a mature crop, harvests it, and
    replants it when all vanilla conditions are satisfied.
11. A villager that wants a reachable item naturally moves to it and picks it
    up; rejected, full-inventory, and unreachable controls do not create false
    pathing failures or stale state.
12. A normally registered lumberjack completes the selected tree across
    consecutive logs, accepts valid drops, shares a finite furnace pool when
    production is required, and replants without walking away between stages
    unless legitimately interrupted.
13. Mayor following tracks the live entity and door repair completes without
    repeated custom path ownership.
14. Begging transfers only after real arrival; an unreachable donor causes no
    transfer and leaves no stale state.
15. Boat, plague, and hostile-player fear yield to vanilla safety priorities,
    do not fight ordinary navigation, and stop when the threat is no longer
    applicable.
16. Entity removal, dimension change, level unload, and server stop leave no
    transient task, movement, or ladder ownership from the ended session.
17. Stable workloads do not perform unbounded scans or unnecessary replans on
    every villager AI tick.
18. The same behavioral contract passes on 1.21.1 and 1.21.4 through narrow
    version adapters.

Handcrafted paths, direct behavior ticks, forced navigation stops, and manual
claim release may be used in component tests. They must be labeled as such and
cannot satisfy a normal-AI acceptance item.

## Phase completion protocol

A phase is not complete merely because compilation succeeds or a verifier
introduced by that phase passes.

Before implementation, Luna must create a requirement-to-evidence ledger for
the phase. Every item under **Work**, **Luna automated verification**,
**Developer manual verification**, and **Gate** must name:

1. the implementation or decision that satisfies it;
2. the automated evidence that verifies it;
3. at least one relevant negative or adversarial case;
4. any required developer observation; and
5. a final status of `PASS`, `FAIL`, or `BLOCKED`.

The ledger must preserve the meaning of the original requirement. A substitute
feature with a similar name does not satisfy the requirement.

The objective is an accurate ledger, not an all-`PASS` ledger. A truthful
`BLOCKED` result is preferable to adding unrelated code, weakening the
requirement, or manufacturing evidence so that every row appears complete. A
phase with any required `FAIL` or `BLOCKED` row remains incomplete.

### Evidence relevance and provenance

Evidence must exercise the production boundary named by the requirement. A
new class placed under a production source directory is not evidence of
production integration unless an actual gameplay call path uses it. Luna must
identify that caller and trace the state or behavior from the real entry point
to the asserted outcome.

Do not create an unused abstraction, mirror model, test-only substitute, or
parallel implementation solely to make a requirement testable. If the current
production architecture cannot support the required proof without work
assigned to a later phase, record the exact blocker and leave the current phase
incomplete unless the plan is explicitly changed.

Every evidence statement must identify its provenance as one of:

- a tracked automated test and the command that runs it;
- a production-code trace naming the entry point and consumer;
- a generated artifact and the command that regenerates it; or
- an explicit observation supplied by the developer.

Prose written by the implementing agent is a report about evidence, not
evidence by itself.

### Semantic review

After implementation, Luna must reread the original phase text without relying
on the new manifest, generated report, or verifier. Luna must compare the
actual code and behavior against every original requirement.

Self-authored validation proves only that the implementation matches the
validator. It does not independently prove that either one matches this plan.
A second document written by the same agent in the same implementation pass is
still a self-review. It may be useful, but it must not be labeled independent.
An independent review requires a separate review pass or agent that starts
from the original requirements and is instructed to find defects rather than
finish the implementation.

### Negative verification

Architecture and source-enforcement checks must have tracked, reproducible
negative fixtures or an equivalent persistent isolated test harness that runs
under a normal verification command. At minimum, prove that each prohibited
category is rejected and that each intended exception is accepted.

One-off temporary mutations may supplement diagnosis, but removed fixtures,
console recollections, and prose claiming that a failure was observed do not
satisfy automated regression coverage.

A source scanner must not depend on variable names, formatting, import style,
or one particular wrapper when the prohibited operation can be reached through
another supported syntax.

### Decision-freezing phases

When a phase exists to freeze architecture, ownership, scope, or lifecycle
rules, its completed artifact may not contain unresolved alternatives such as:

- `A or B`;
- `when available`;
- `if appropriate`;
- `to be determined`; or
- an unspecified global fallback.

Later phases may implement a frozen decision, but they must not be required to
decide the ownership boundary retroactively. If a required decision genuinely
cannot be made, the phase is `BLOCKED` rather than complete.

Do not implement a later phase early merely to avoid a `BLOCKED` result. Any
intentional phase-boundary change must be made explicitly in this plan before
the expanded implementation is treated as in scope.

### Developer verification authority

Only the developer may mark a **Developer manual verification** item `PASS`.
Luna may generate the run sheet or report, perform an agent pre-review, and
state exactly what remains to inspect, but it must leave the ledger item
`BLOCKED` pending developer verification until the developer explicitly
reports the result. Luna must never state or imply that the developer opened,
observed, approved, or verified something without that evidence in the
conversation or another trusted record.

### Completion report

The final report must list every original requirement and its evidence.
Anything omitted, deferred without authorization, or supported only by a
self-authored happy-path verifier prevents completion.

The completion report must distinguish implemented behavior, automated proof,
agent review, and developer verification. Moving a class into `main`, writing
another report, or recording a removed experiment must not upgrade the status
of evidence.

## Execution order (amended 2026-11-10)

The developer chose a foundation-first order on 2026-11-10: settle the single
scheduler and the competition between mod work and vanilla work on small real
jobs, then move the lumberjack once onto that base, then migrate everything
else. The phase sections below keep their numbers and their requirements
except where a dated amendment says otherwise. Work proceeds in this order.

### Stage 1 — Foundation, then the lumberjack

| Step | Work | Phases it draws on | Packages that ride with it |
| ---: | --- | --- | --- |
| 0 | Amend this plan. | This amendment. | None. |
| 1 | Scenario runner and one mixed-village safety scene. | Core of 6 and 7. | B4 (done, see below). |
| 2 | Movement intent through the Brain, proven on boat avoidance. | 12, plus the 1.21.4 confirmation of 9. | None. |
| 3 | One scheduler, proven on banker positioning. | 10, the banker-positioning half of 19, and the banker's share of 4. | None. |
| 4 | Competing work behaviors and activity placement. | 13. | None. |
| 5 | Task stages and the claim contract. | 11. Closes together with step 6. | None. |
| 6 | Lumberjack on the Brain. | 17. | None. |
| 7 | Lock in. | See below. | B1 (starts here). |

Step 5 builds the furnace pool and the claim stages, which have no production
caller until step 6.
Under the evidence rules a class without a gameplay caller proves nothing, so
steps 5 and 6 are implemented separately but their gates close together.

**Step 5 status (2026-11-16).** The task stages, the claim ledger, the furnace claim and pool, and the farmer bank-employment exclusion are built; the ledger is [`docs/qa/navigation/step-5-claim-contract.md`](../qa/navigation/step-5-claim-contract.md). Still open, and owned by the steps named there: the farmer lease generation and the attached-pumpkin claim (step 9), and retry policy inside a task (step 6). The gate closes with step 6.

**Steps 5 and 6 complete (developer decision, 2026-11-28).** The developer marked both steps
complete. This closes their gates with these items not proven: the order between tree and furnace
claims in gameplay (A.1), which no lumberjack task exercises; the farmer claim rows (P11.5, P11.9
and the farmer part of P11.8), which move to step 9; and an in-game check of the changes made after
the developer's check, which no result records. The history before that decision follows.

**Steps 5 and 6 status (2026-11-28).** The lumberjack runs on the Brain with village tree claims,
village sapling spots and the furnace pool; automated tests pass on 1.21.1 and 1.21.4 apart from the
five baseline failures, and the developer reports the in-game checks good. Both gates **stay open**:
the order between tree and furnace claims has no gameplay case, the farmer claim rows wait for
step 9, the scenario scenes are not built, and the lumberjack needs a new in-game check. See the
[step 6 ledger](../qa/navigation/step-6-lumberjack-brain.md).

If step 6 stalls, split it at the furnace: tree felling, drops, and
replanting on the Brain first (step 6a), then furnace production and the pool
(step 6b). The claim stages for trees then close with 6a, and the furnace pool
and claim stages for furnaces close with 6b.

Step 7 adds the lumberjack and banker scenes to the standing check described
under "Working rules", writes a one-page "how to add a villager job" recipe
from what steps 3–6 needed, and re-estimates Stage 2. The recipe is package B1;
step 7 is not done until it exists, and every later step is not done until the
recipe has been updated for it.

**Step 7 status (2026-11-28).** The banker and lumberjack scenes run in the standing check, the
recipe is [`docs/adding-a-villager-job.md`](../adding-a-villager-job.md), and Stage 2 is
re-estimated below. The developer's in-game run of the scenes passed and the step was marked complete on 2026-12-01; see the
[step 7 ledger](../qa/navigation/step-7-lock-in.md).

### Stage 2 — Everything else

Every step follows the "how to add a villager job" recipe written in step 7
and the working rules below. Each step ends with its old goal or
movement-request code deleted, a natural-AI test, its own interruption tests
(panic, sleep, trade, profession loss, unload), and the developer's in-game
check. Sizes are relative, based on how much code a step touches, and are
re-estimated at step 7.

| Step | Work | Phase | Size | What gets deleted | Packages that ride with it |
| ---: | --- | ---: | --- | --- | --- |
| 8 | Plague avoidance, hostile-player flee, and begging. | 21 | Small | Their `MovementRequestManager` calls. | B1. C1 is already done (see below). |
| 9 | Farmer: crops, pumpkins, farmland repair, and bread. | 15 | Large | `HarvestQueuedCropGoal`, `ReplenishFarmlandGoal`, `HarvestPumpkinGoal`, `FarmerBreadConversionGoal`. | Before: B2 farm queue split. After: B4 repeat capture, B1. |
| 10 | Wanted-item pursuit. | 16 | Small | Mod state that blocks vanilla pickup. | B1. |
| 11 | Doors, fence gates, obstacles, and ladders as route capabilities. | 14 | Large | Per-job gate and ladder handling. | B1. |
| 12 | Mayor: candidate following and door repair. | 18 | Medium | `MayorFollowGovernorCandidateGoal`, `MayorDoorRepairGoal`. | B1. |
| 13 | Inventory-bank visits. | Remainder of 19 | Medium | `VillagerInventoryBankGoal`. | Before: B2 bank split. B1. |
| 14 | Emerald smith: processor and golem construction. | 20 | Medium | `EmeraldSmithProcessorGoal`, `EmeraldSmithGolemConstructionGoal`. | B1. |
| 15 | Retire the legacy movement stack. | 22 | Medium | `MovementRequestManager`, `VillagerMovementRequestBinding`, the snapshot logic in `MoveToTargetSinkMixin`, `VillagerBehaviorRegistry`, and all villager goal injection. | B1 final form and scanner enforcement. B4 repeat capture. |
| 16 | Measure and trim. | 23 | Small | Scans and replans the measurements show are wasted. | B2 full-scan state move. |
| 17 | Cross-version release validation. | 24 | Small | The expected-failure baseline. | Before: C2. |

**Re-estimate at step 7 (2026-11-28).** The sizes in the table stand, with the notes below. Line
counts are the files each step replaces, as they are now.

| Step | Lines touched | Size | What changes the estimate |
| ---: | ---: | --- | --- |
| 8 | about 960 in three behaviors | Small | Begging also needs its two fixes and new placements. |
| 9 | about 1,270 in four goals, plus the farm queue split | Large | Split into crops with farmland, then pumpkins with bread, each with its own in-game check. |
| 10 | not measured | Small | Unchanged. |
| 11 | about 1,130 in the climb mixin, gate behavior, and ladder claims | Large | Least certain: three natural ladder tests have never passed. |
| 12 | about 1,070 in two goals | Medium | Door repair is most of it. |
| 13 | about 710 in one goal, plus the bank split | Medium | Must keep the lumberjack rules added in step 6: no visit with a tree held or a furnace loading, a worthwhile daily load, and the charcoal reserve. |
| 14 | about 1,080 in two goals | Medium | Unchanged. |
| 15 | about 1,300 deleted | Medium | Unchanged. |
| 16 | measurement first | Small | Unchanged. |
| 17 | release checks | Small | The intermittent mixed-village and begging tests must be diagnosed. |

Step 6 showed that the first passing build is not the end of a job step: 18 later commits touched
the lumberjack before the work in this branch settled, most from in-game checks. Plan at least one
round of developer-check fixes for every Medium step and more for every Large one.

**Step 8 status (2026-11-30).** Plague avoidance, hostile-player flee, and begging run on the Brain
movement intent without `MovementRequestManager`, and begging has its two fixes and its IDLE, MEET,
and WORK placements. The developer's in-game check passed and marked the step complete on
2026-12-01; see the [step 8 ledger](../qa/navigation/step-8-fear-and-begging.md).

**Step 9 status (2026-12-01).** B2 (the farm queue split) and the work-item schema are committed
alone. The farmer's crop harvest, farmland repair, pumpkin harvest, and bread run on the Brain with
claims in the village `ClaimLedger`; farmer work is dispatched by job-site distance with no
32-block limit; and `HarvestQueuedCropGoal`, `ReplenishFarmlandGoal`, `HarvestPumpkinGoal`, and
`FarmerBreadConversionGoal` are deleted. Automated checks pass on both versions apart from the
baseline failures. The developer's in-game check is **BLOCKED (developer)** and B4 repeat capture is
pending, so the step is not done; see the [step 9 ledger](../qa/navigation/step-9-farmer.md).

Notes on individual steps:

- **Step 8 comes first** because these are already Brain behaviors and need only
  the step 2 helper. Begging also needs two fixes: it must not be limited to
  work hours, and other work behavior must not be able to reset its countdown.
- **Step 9 includes the farmer dispatch bug** under "Farmer dispatch range".
  Do work package B2 (splitting the farm work queue out of `VillageRecord`)
  immediately before it, and build the generic work-item schema from Phase 8
  immediately before it as well.
- **Step 11 clears three baseline failures**, the natural ladder tests. If
  farmers in the developer's villages depend on ladders, run step 11 before
  step 9. If a lumberjack scene in step 6 (for example a tall tree with
  unreachable upper logs) cannot pass without ladders, pull the ladder work
  forward to before step 6; otherwise ladders stay out of Stage 1.
- **Step 12 needs the activity decision from step 4.** Governor following
  cannot live in IDLE and also outrank work; it is a gated CORE behavior or its
  own activity.
- **Step 13 is preceded by the bank half of B2.** Banker positioning already
  moved in step 3, so this step covers inventory-bank visits only.
- **Step 15 is mostly deletion** by the time it arrives. Its real work is the
  mixed-village check that nothing still uses the old path, and the Phase 22
  source checks.
- **Step 17 needs every test green.** Two baseline failures are not pathing
  (`malformedbankstatefailsloudly` and
  `contestedgovernormaykillbankemployeewithoutvillageopinionpenalty`); work
  package C2 fixes them so they do not block the release.
- **Packages are part of the step they ride with.** "Do step X" means the
  step's own work plus every package in its last column. A step's ledger lists
  each package as its own line, and the step is not done until each line is
  done, or is recorded as deferred with a reason. A package marked "Before"
  is done and committed first, with existing tests passing unchanged. A package
  marked "After" is done before the step is called closed. Specific
  done-when lines:
  - **B1:** the recipe file is updated in the same commit series as the step,
    and the ledger names what changed in it. At step 15 it is the only
    documented way to add villager behavior and the architecture scanner
    enforces it.
  - **B2 farm queue split (before step 9):** farm work queue and farmer dispatch
    live outside `VillageRecord`; behavior is unchanged and tests pass unchanged.
  - **B2 bank split (before step 13):** bank storage totals are separate from
    bank ownership and UI data in `BankBlockEntity`; same rule.
  - **B2 full-scan state (step 16):** full-scan state is out of `VillageRecord`.
    The B4 baseline put the worst single stall (282 ms) in one village full
    scan, so this is the part of B2 with measured value.
  - **B4 repeat captures (after steps 9 and 15):** same world and settings as
    the 2026-11-13 capture, results pasted into the B4 table, with a sentence
    on whether path planning share (15.6% at baseline) and the full-scan spike
    moved.
  - **C2 (before step 17):** `malformedbankstatefailsloudly` and
    `contestedgovernormaykillbankemployeewithoutvillageopinionpenalty` pass,
    and the baseline no longer lists them.
- **The vanilla safety net replaces Phase 7.** Instead of per-behavior
  baselines taken before anything moves, the mixed-village scene from step 1 is
  run at the end of every step.

### Post-release steps (added 2026-11-16)

These were the "after the release check" items. They are numbered so that
"do step 18" is unambiguous. Existing step numbers are unchanged.

| Step | Work | Package | Size | Done when |
| ---: | --- | --- | --- | --- |
| 18 | Move GameTest classes out of the shipped mod. | B5 | Small | First record whether the 36 GameTest classes are in the release jar; then move them to their own source set; the release jar no longer contains them and `runGameTestServer` still passes. Runs after step 15 so it does not collide with test work. |
| 19 | One per-level home for session state. | B3 | Medium | `VillagerBreedingSessions` and `VillageDetectionHandler` first, then other static collections one feature at a time; each move adds a test that leaving and re-entering a world leaves nothing behind. May be pulled earlier if a step needs it. |
| 20 | 1.21.11 port attempt. | C4 | Large | Compiles and runs the mixed-village scene on 1.21.11, with the narrowness of the version boundary recorded. Per the Stonecutter policy 1.21.11 stays Future until its first port is complete. A compile-only attempt earlier is allowed when it is cheap. |

### Packages recorded as done, deferred, or excluded

- **B4: done.** Captured by the developer on 2026-11-13 at `b6b3fef3`, after
  step 4 rather than before step 1 (see
  `docs/qa/navigation/b4-c1-performance-baseline-and-farm-journal.md`). It
  still owes the repeat captures after steps 9 and 15.
- **C1: done for farms** on 2026-11-13 (farm journal and retry). The bank,
  library, and lumbermill staged placements are not journaled; that remainder
  is a deferred follow-up, not part of any step. The "after step 8" placement
  in the earlier interleaving is superseded because it was done earlier.
- **C3: deliberately excluded.** It was conditional on B4 showing a bank cost.
  The baseline shows banks under 13 ms in total, so it is not scheduled. Revisit
  only if a later B4 capture shows bank cost.
- **C5: deliberately not a step.** The developer's list in `Issues to fix.txt`
  has no fixed size and no dependency on navigation. Items are taken when the
  developer asks for them, between steps, and are not part of any step's gate.

### Phases that are no longer standalone steps

- **Phase 4** is not a bulk move. Its port rule and compile-time dependency
  check apply from step 3 onward, and each profession's decisions move into
  common code in the step that migrates that profession. The Phase 4 gate is
  judged at step 15, when every profession has moved.
- **Phase 5** is not a separate audit pass. Each step labels the tests it adds
  or touches as unit, component, or natural-AI, and the manifest rule that an
  acceptance item needs a natural-AI test is enforced before step 15.
- **Phase 6** is delivered by step 1.
- **Phase 7** is replaced by one mixed-village scene, recorded in step 1 before
  any behavior moves and re-run after every later step. Separate per-behavior
  vanilla baselines are added only where that scene shows a regression.
- **Phase 8** is split. Each migration step writes its own interruption tests
  (panic, sleep, trade, profession loss, unload). The generic work-item schema
  is built immediately before step 9. The benchmark runner is deferred to
  immediately before step 16 and is built only if profiler captures of a busy
  village, taken now and again after steps 9 and 15, show a need for repeated
  measurement.
- **Phase 9** needs no new seam; see the correction in that phase.

### Parallel work packages

These are separate small branches. They are independent of the navigation
phases except where a step names one. Package numbers keep the names used in
the earlier drafts.

**Structural packages (make new features cheap to add)**

- **B1: Keep the job recipe current (small, ongoing).** The one-page "how to
  add a villager job" from step 7 is updated after each Stage 2 step. By step 15
  it describes the only supported way to add villager behavior, and the
  architecture scanner enforces it.
- **B2: Split the largest classes (medium).** These are moves, not rewrites:
  behavior stays the same and existing tests pass unchanged.
  - Move the farm work queue and farmer dispatch out of `VillageRecord` before
    step 9.
  - Move full-scan state out of `VillageRecord` as a second pass.
  - Split bank storage totals from bank ownership and UI data in
    `BankBlockEntity` before step 13.
- **B3: One home for session state (medium, any time).** Replace the static
  collections with one per-level holder that is dropped when the level
  unloads, one feature at a time, starting with `VillagerBreedingSessions` and
  `VillageDetectionHandler`. Each move adds a test that leaving and
  re-entering a world leaves nothing behind. Phase 3's
  `VillagerSessionCleanup` already covers villager session data.
- **B4: A performance baseline (small, do early).** Take one profiler capture
  of a busy village before step 1, and repeat it after steps 9 and 15. Without
  it there is no way to tell whether a later change helped, or whether the cost
  is in villager AI at all rather than in bank and village scans. It does not
  need the Phase 8 benchmark runner; build that only if the captures show
  something that needs repeated measurement.
- **B5: Move tests out of the shipped mod (small, after step 15).** The 36
  GameTest classes sit in the main source set. First check whether they are in
  the release jar, then move them to their own source set so they are not. Wait
  until step 15 so the move does not collide with active test work.

**Backlog that is not pathing**

| Package | What | Why it matters | Size |
| --- | --- | --- | --- |
| C1 | Make farm placement safe across a stop or crash (deferred finding 1). | Placement changes terrain over several ticks with progress held only in memory, so a stop or crash can leave half-built terrain and a farm that is never retried. A failed placement can still be marked as placed. Highest player impact on this list. | Medium |
| C2 | The two non-pathing baseline failures. | Needed for step 17. | Small |
| C3 | Bank cache cost with many banks (deferred findings 2 and 3). | Only if B4 shows it. | Medium |
| C4 | 1.21.11 port. | Shows whether the version boundary is as narrow as intended. Do it after step 15, when there is one movement system to port. A compile-only attempt earlier would give an early signal if it is cheap. | Large |
| C5 | The developer's own list in `Issues to fix.txt`. | Golems that do not wander, banks placed onto houses, textures, lore books, achievements, and similar items. | Varies |

### Suggested interleaving (superseded by the package columns above)

The package columns in the two step tables and the post-release steps 18 to 20
are the authoritative order. This list is kept for history.

1. B4 baseline capture, then Stage 1 (steps 0 to 7).
2. Step 8, then C1 (farm placement), which is independent and protects worlds.
3. B2 farm queue split, then steps 9 and 10.
4. Steps 11 and 12, then the B2 bank split, then steps 13 and 14.
5. Steps 15 and 16, then C2, then step 17.
6. B3, B5, and C4 after the release check, unless a step needs one sooner. C3
   only if B4 shows it.

### How this plan meets the goal

- **Fewer pathing issues:** after step 15 there is one scheduler and one route
  executor, so the class of bug where two systems fight over a villager cannot
  occur.
- **New features are cheap:** a new job is one Brain behavior that follows the
  recipe, with claims and movement provided. It does not add a goal to every
  villager or a new static map.
- **Agent work that finishes:** every step ends with old code deleted and an
  in-game check by the developer, so nothing can be reported done while unused.

### Working rules

These replace the heavier parts of the evidence protocol for implementation
steps. Where they conflict with "Phase completion protocol", these rules win;
everything else in that protocol still applies.

1. Every new class names the production caller that uses it.
2. Every behavior has at least one test in which ordinary AI does the whole
   job with no help from the test.
3. Only the developer can pass an in-game check.
4. One short ledger file per step. Do not record artifact hashes, and do not
   make commits whose only purpose is to record a CI re-run.
5. Build and prove on 1.21.1 first, then run on 1.21.4. CI shows only the
   known baseline failures.
6. A feature runs through the legacy path or the Brain path, never both. A
   tracked test fails when any feature is registered on both.
7. The standing check runs after every step: the mixed-village scene from
   step 1, plus the banker and lumberjack scenes once step 7 adds them. A
   later change that re-breaks the lumberjack fails the step that caused it.

## Findings that shape the order (2026-11-11)

Two reviews read this plan against the code on 2026-11-10 and 2026-11-11. Both
found the diagnosis and the target design right, and both changed the order
and several details. This section records what they found so later steps do
not rediscover it. A figure is marked "second review" where it comes from the
second review and was not re-measured; every other figure was counted against
the code or the git history of this branch.

### What the plan had wrong about the code

- `VillagerBehaviorRegistry` is not a production scheduler; see the correction
  under "Transitional code to retire". The competing scheduler is the set of
  profession goals added in `VillageRegistryEvents` plus
  `MovementRequestManager`, so Phase 10 is mostly deletion.
- The Phase 9 seam already exists. `VillagerGoalPackageIntegration` composes
  mod behaviors into the CORE, IDLE, MEET, and WORK packages. Begging, boat
  avoidance, plague avoidance, and hostile-player flee are already Brain
  behaviors; they only route their movement through `MovementRequestManager`.
  The 1.21.4 side of the seam has not been checked and is confirmed in step 2.
- That makes the avoidance behaviors the cheapest pilot for Phase 12: they
  need no scheduler move, only the change from movement requests to a
  published `WALK_TARGET`.
- Group II was too far ahead of its first user. Phases 5 to 8 would build a
  test audit, fixtures, vanilla baselines, an interruption matrix, and a
  benchmark runner before any behavior migrates. The earlier R-series showed
  what happens when infrastructure is designed before its consumer, so step 1
  builds only a minimal scenario runner and the rest grows with each
  profession.

### The "incomplete agent work" pattern

The recurring complaint that villagers do not finish jobs has the same shape as
the history behind it: scaffolding that was built, tested in isolation, and
reported done without a production caller.

- **The R-series.** From the commit before "Rewrite pathing 1" (13 October) to
  the end of 16 October, 51 production files gained 4,717 lines and lost 433,
  and test code gained 3,923 lines. That work produced
  `MovementRequestManager` (1,109 lines), which this plan exists to remove.
- **A framework with no user.** `VillagerBehaviorRegistry`,
  `VillagerBehaviorDefinition`, and `VillagerBehaviorLifecycle` ship in the mod
  and only tests exercise them.
- **Tests that proved fixtures.** The baseline accepts five failures on 1.21.1
  and six on 1.21.4. Three are the natural ladder tests, so the ladder feature
  (`VillagerClimbMixin`, 620 lines) does not yet pass an unassisted run.
- **Ports that are folders only.** `versions/1.21.11`, `versions/26.1`, and
  `versions/26.2` hold only `gradle.properties` and a source folder, and
  `settings.gradle` builds only 1.21.1 and 1.21.4.
- **The same features fixed repeatedly.** The 31 August history has "Mayor door
  repair fix?", "Another attempt to fix the mayor door repair", "Fixed
  lumberjack AI", "Lumberjack and Mayor AI fixes", and "Final fixes?".
- **The developer's own list agrees.** `Issues to fix.txt` still names
  "Lumberjack AI review needed", "Complete Villagerspeak language support and
  re-enable it", and "Fix issues in imcomplete mod issues".
- **Process weight.** From the first 19 October commit to `83c51742`,
  production Java gained 856 lines and lost 108, test code gained 420 and lost
  85, and docs, tooling, build checks, and CI gained 4,133 and lost 625.
  Eighteen of the 70 commits that were ahead of `main` when counted on
  2026-11-10 have subjects that record evidence or ledgers.
  The completion protocol worked for honesty and is expensive; the three
  working rules that catch this failure are rules 1 to 3 under "Working rules".

### Architecture outside pathing

Sound:

- A separate `core` module holds pure logic with unit tests.
- Village lookup is chunk indexed, and tree scans are budgeted across ticks
  (second review for the lookup; the scan budget was read in
  `LumberjackTreeScanner`).
- Bank totals use dirty flags, hunger updates are staggered, and mixins are
  audited with a stated reason each (second review).

Weak:

- **Very large classes.** `VillageRecord` is 3,125 lines, `BankBlockEntity`
  2,673, `LumberjackGoal` 1,463, and `MovementRequestManager` 1,109.
  `LumberjackGoal` assigns its single `failed` flag in 20 places, which is why a
  route ending and a job ending look the same to it. The second review's
  reading is that classes this size are where partial agent work comes from: a
  session changes the part it read and misses the rest.
- **Static state.** There are 104 static collection fields in 58 production
  classes by a declaration count (the second review counted 99 in about 40).
  Phase 3 gave villager session data one cleanup owner, but the pattern remains
  elsewhere, and in single player these outlive the world just left.
- **Cost per villager grows with every feature.** `VillageRegistryEvents`
  adds eleven goals to every villager at join, whatever its profession (each
  goal then checks its own eligibility), and four `EntityTickEvent`
  handlers (`ZombieVirusEvents`, `WanderingTraderEvents`,
  `VillagerHungerEvents`, `VillagerSpawnEvents`) run for every entity before
  filtering. Moving work into profession Brain packages removes much of this as
  a side effect.
- **Performance work without measurement.** The deferred findings admit there
  is no comparable baseline.
- **A parked world-integrity bug.** Farm placement changes terrain over several
  ticks with its progress held only in memory (deferred finding 1).
- **Tests ship with the mod.** The 36 GameTest classes live under
  `src/main/java`, and no exclusion from the release jar was found in the root
  Gradle files.

### The design risk to watch

Vanilla work behaviors also write `WALK_TARGET` inside the WORK activity.
"Erase only your own value" handles the exit but not competition while a mod
job is running. The Phase 1/2 ledger already records this for begging, where
other WORK behavior resets the countdown. Step 4 (Phase 13) settles it and
deserves more weight than its length in the original plan suggests.

### Risks and how this plan answers them

- **Pace.** The working rules drop artifact hashes, CI re-run commits, and one
  ledger per attempt for implementation steps.
- **Two systems at once.** Between steps 3 and 15 some features run on the Brain
  and some on the legacy stack. Working rule 6 and its tracked test fail when a
  feature is on both paths.
- **The source scanner is lexical.** It says so itself. A helper that returns
  `getNavigation()` would slip past it. It stays until step 15, and any new
  syntax gets a parser-backed rule and a permanent fixture before it is
  allowlisted.
- **CI evidence needs pushes.** Commits made locally are not seen by CI. Each
  step is pushed before its CI result is cited.
- **Re-breaking the lumberjack.** Step 7 adds the lumberjack scenes to the
  standing check.

## Decisions agreed on 2026-11-10

These decisions were made by the developer on 2026-11-10. Where one differs
from a decision frozen in Phase 2, this section wins, and the step that
implements it updates `gradle/navigation-architecture.json` and its verifier
in the same change. Until then the manifest still shows the Phase 2 value.

### Pilot jobs

- Step 2 converts `AvoidBoatBehavior` to the movement-intent helper and removes
  its `MovementRequestManager` calls.
- Step 3 moves `BankerWorkGoal` into a Brain behavior in the banker's WORK
  package and deletes the goal and its injection. It is the smallest real job
  and exists to stop vanilla job-site pathing from pulling the banker into the
  bank, so it tests the competition between mod work and vanilla work
  directly.
- The lumberjack is the first large job to move, and it moves only after
  steps 1–5.

### Lumberjack furnaces

**Which furnaces.** A village's furnace pool contains only furnaces inside
the village bounds that are part of a lumbermill. A lumberjack never uses a
furnace holding input, output, or fuel that it did not put there, so a
player's furnace and a player's fuel are never consumed.

**How the pool finds them.** The village keeps an index of its pool furnaces.
The 33 × 33 × 13 box scan around each lumberjack in `LumberjackGoal` is
removed. The index is filled from three sources: the lumbermill placer when
it generates a lumbermill, block place and break events inside village
bounds, and a staggered village-level reconciliation no more often than every
100 ticks that reads the block entities of the village's lumbermill chunks.
The lumberjack's tree scan may also report a furnace it passes over to the
village as a sighting, which costs almost nothing because the scan already
walks those blocks, but the scan is not the index. It runs only while a
lumberjack is looking for a tree, is centred on that lumberjack, reaches up
to 72 blocks, and skips chunk sections without logs. A pool that depended on
it would vary with where each lumberjack last searched and would include
furnaces outside the village. The village validates every sighting against
the membership rule above before adding it.

**Fewer furnaces than lumberjacks.** Each furnace has at most one claim.

- A lumberjack asks the village for a furnace only when it holds a full batch
  of eight quota logs. It never walks to a furnace it has not been given.
- A claim covers one batch. It lasts from loading the first log until that
  lumberjack collects the last charcoal of the batch, because its logs are
  inside. Collection releases the claim. A lumberjack that still owes charcoal
  rejoins the queue behind anyone already waiting.
- A refused lumberjack joins a queue kept by the village, longest wait first,
  and keeps cutting and replanting.
- Harvesting never raises a charcoal quota above two batches (16 logs),
  whether or not the lumberjack is waiting for a furnace. Logs harvested beyond
  that are ordinary logs. Changed 2026-11-28: the cap first applied only while
  waiting, which lapsed during smelting and long cutting runs.
- A bank visit holds back only the next batch: up to eight owed logs, plus one
  log for plank fuel when the lumberjack has no charcoal. Everything else may be
  sold. A lumberjack never sells its last charcoal, so the next batch has fuel;
  loading a furnace burns it and collection replaces it. (Added 2026-11-28.)
- A lumberjack whose inventory is full and who has no furnace waits at its job
  site and asks again every 100 ticks. It does not path to a busy furnace.
- When a furnace frees up, the lumberjack at the front of the queue gets it. A
  furnace that is removed or broken drops its claim, and its owner rejoins the
  queue.
- A village with no pool furnace accrues no charcoal quota. Lumberjacks cut,
  replant, and deliver every log, and any quota already owed is cleared.

**After a reload.** The saved `charcoal_furnace` position becomes a claim
again before the pool offers that furnace to anyone else.

### Furnace items and claim stages

Agreed on 2026-11-11 unless marked as a proposal.

**Who moves items.** A claim reserves a furnace and holds no items. The
claim holder physically puts logs and fuel into the furnace from its own
inventory and physically takes the charcoal out into its own inventory. The
village moves nothing.

**Stages.** A claim moves through loading, smelting, and collecting, and
records what the holder put in: logs loaded, fuel placed, and charcoal
expected. A claim is released only when the furnace's input and output slots
are verified empty, or the furnace no longer exists, or only items the claim
did not place remain (see "Items removed or added by someone else"). Every
other exit hands the claim to the village or keeps it: full inventory, no
fuel, panic, sleep, unload, profession change, and death. None of them
releases it. Leftover fuel from the pool's own batch may stay in the fuel
slot and be reused by the next claim. Fuel the pool did not place is never
used.

**Starting without charcoal.** A lumberjack that holds no charcoal runs a
seed batch first. It turns one log into four planks and places them as fuel,
loads one log as input, and smelts it. The charcoal from that first log stays
in the lumberjack's inventory as fuel and is not sold. The rest of the batch
uses it; one charcoal smelts eight items. The seed batch is part of the same
claim. The existing start rule stays: the lumberjack needs one log beyond a
full batch to pay for the plank fuel, and otherwise keeps its quota and does
not start.

**Items removed or added by someone else.** A player, a hopper, or another
mod can change a claimed furnace. The holder compares the three slots with
what the claim recorded when it arrives and on every collection check.

- A log removed from the input slot before it smelted is lost to someone
  else. One conversion is returned to the quota, because the charcoal is still
  owed.
- Charcoal removed from the output slot counts as a finished conversion. No
  quota is refunded, and the batch continues with the next log.
- The holder takes only charcoal, and only up to the recorded count. Items
  the claim did not place are never taken or replaced. If only such items
  remain, the claim is released and the furnace is marked occupied until a
  later check finds it empty.
- A furnace that holds anyone else's input, output, or fuel is not offered to
  any claim.
- There is no "contested furnace" counter (decided 2026-11-11). The claim
  already bounds the loss: a stage check finds the removal, refunds the quota
  or counts the batch as done, and the next batch starts from what the furnace
  really holds. A removal count would take a furnace out of the pool for a
  day even while a holder's items are in it, which cuts against the claim
  rules above, and it would need its own saved state. If playtests show
  lumberjacks losing logs to a player repeatedly, revisit it then.

**Orphaned batches.** When the holder dies, changes profession, unloads, or
stays away roughly 5 minutes (6,000 ticks, to be tuned in play) after its
charcoal is ready, the claim passes to the village. The furnace stays reserved
and the next lumberjack in the queue collects the charcoal, which is sold
under the collector's account. Nothing is lost and no furnace stays blocked. A
returning holder finds its claim gone and clears its saved `charcoal_furnace`.

**Inventory and the bank.**

- A full inventory while collecting keeps the claim. The holder makes a bank
  trip with the claim held, returns, and collects. If it does not return in
  time, it is an orphaned batch.
- A bank trip may start only at a stage boundary: after a tree is finished or
  after a batch is collected. During loading and smelting it waits. During
  collecting it may start only when the inventory is full.
- A full inventory stops tree work. The lumberjack breaks no further log when
  there is no room, so nothing spills on the ground, and goes to the bank at
  the next stage boundary. If it cannot sell, it waits at its job site and
  checks again every 100 ticks.
- Added 2026-11-28: a lumberjack's daily visit starts only if it can sell at
  least one full priced batch or has bread to buy. Emeralds to bank and
  unpriced donations are carried along but do not start a visit, and a day
  without a worthwhile load is not used up. A full inventory goes as before.
  Step 13 keeps this rule.
- Added 2026-11-28: after a tree, unless a furnace load or collection is due,
  the lumberjack claims the nearest tree left in the same chunk, one at a time,
  before going back to its job site. The run ends when no tree there can be
  claimed or fits in the inventory, or when work hours end.
- A bank that will not buy needs no special rule. The lumberjack fills up and
  the rule above applies; a change in the bank's stock or prices unblocks it.
- Payment stays an account credit, not items.

### Trees and saplings

- Saplings belong to the village, not to the lumberjack that planted them.
  Planted positions are stored on the village record and are saved, because a
  planted tree is real progress. Death, profession change, and unload of the
  planter do not remove them, and any lumberjack of that village may harvest
  the grown tree. `LumberjackSaplingCache`'s per-villager ownership is removed.
- A lumberjack searches from its job site and may fell and replant trees
  outside the village bounds, within the tree scanner's existing range. A
  sapling planted outside the bounds is still recorded by the planting
  village; ownership follows who planted it, not where it stands.
- A lumberjack never fells or replants inside another village's bounds.
- A sapling record is a lookup hint, not an exclusive claim. The tree scanner
  and the exact tree validator stay authoritative, and only the tree
  reservation prevents two lumberjacks working one tree. If two villages'
  ranges overlap in the wild, either may harvest a grown tree there; the
  record is dropped when the tree is harvested or the position no longer holds
  that sapling or its log.
- Records for positions in unloaded chunks are kept and are checked only when
  the chunk is loaded.

### Holding several claims

A task takes its claims in a fixed order, tree first and furnace second, and
releases them in reverse. Every claim carries village, profession, owner, and
a generation number, so a late cleanup cannot release a newer claim.

### Farmer dispatch range

Queued farm work is offered by distance from the farmer's job site or the
work cell, not from where the farmer happens to be standing. The current rule
leases a cell only when its pending work is within 32 blocks of the farmer's
current position, so work far from every farmer is never handed out until one
wanders close. This is a correctness defect and not the optional long-range
crop feature. Dispatch must also stop calling
`VillagerNavigationTargets.findReachableTarget`, which is a path preflight.
Phase 11 owns the rule; Phase 15 implements it.

### Activity placement

The Brain runs CORE plus exactly one other activity chosen by schedule or by
an override such as panic or raid. Activities do not stack by priority.

- Lumberjack work runs in the WORK activity for the lumberjack profession
  only, ahead of vanilla work-site strolling.
- Governor-candidate following cannot live in IDLE and also outrank work; it
  would run only in idle hours. The Phase 2 placement in IDLE is withdrawn.
- Begging placed only in WORK runs only in work hours. Hungry villagers must
  be able to beg outside work hours, and other work behavior must not be able
  to reset the begging countdown.
- Step 4 (Phase 13) chooses the exact placement for governor following and
  begging and freezes it before steps 8 and 12 begin.

### Activity placement rules (frozen by step 4)

Step 4 (Phase 13) froze these rules on 2026-11-13. Steps 8, 12, and later job migrations
implement them; none may reopen them without amending this section.

1. **A mod behavior ends itself when its activity ends.** The Brain does not stop a running
   behavior when the active activity changes (panic, raid, rest): it only stops starting behaviors
   from inactive activities. Every mod behavior in a non-CORE activity checks that its activity is
   still active in `canStillUse`. Found on the banker in step 4 and covered by the panic, raid, and
   rest tests.
2. **A mod job holds the WORK slot by replacing vanilla's movers.** Vanilla's WORK-package job-site
   gate (`StrollAroundPoi`, `StrollToPoi`) writes `WALK_TARGET` regardless of priority, so no mod
   behavior can hold a position against it. For a profession whose job owns positioning, the package
   composition removes that gate (the second `RunOne`) and keeps `WorkAtPoi`; the mod behavior runs
   at priority 1 and starts only while `WALK_TARGET` is absent. Any other writer (panic, boat,
   wanted item, trading) holds the walk target while it runs; the mod job waits, yields if its own
   target is replaced, and walks back afterwards. First applied to the banker, then the lumberjack.
3. **Mod jobs resume by reacquiring.** A work behavior keeps no task state across a stop. On the
   next start it re-resolves its bank, tree, or crop and publishes a fresh target. Persistent
   claims follow the claim contract of Phase 11, not the behavior instance.
4. **Hours.** A profession's schedule is vanilla's unless a decision below changes it. The banker
   stays at the bank all day (decision 2026-11-16): `BankerSchedule` is WORK from day time 10 to
   12000 and REST after, with no IDLE or MEET hours. The schedule is applied by a 20-tick
   reconcile in `VillagerSpawnEvents.onVillagerTick` and at profession assignment, so it needs no
   new mixin.
5. **Begging** is placed in IDLE, MEET, and WORK, at priority 5, starting only while `WALK_TARGET`
   is absent. It is not in REST, PANIC, RAID, or PLAY, so vanilla safety and sleep win without
   arbitration. Step 8 adds the IDLE and MEET placements (today it is WORK only) and stops other
   behavior from resetting its countdown.
6. **Governor-candidate following** is placed in IDLE, MEET, and WORK, at priority 1, gated on a
   valid contest session. It republishes its tracker target from its tick, which runs after
   vanilla's start phase, so a vanilla stroll write is overwritten in the same Brain tick before
   movement acts on it. Vanilla writes at most once per 80 to 180 ticks, so at most one
   single-tick replan results. Step 12 proves this with a natural test. The Phase 2 placement in
   IDLE alone is withdrawn.
7. **Inventory-bank visits compete with lumberjack work.** `VillagerInventoryBankGoal` stays
   legacy until step 13. A visit starts only at a lumberjack stage boundary (see "Furnace items
   and claim stages"); step 13 moves it onto these rules.
8. **Panic movers may be wrapped, not fought.** A mod behavior that changes how a villager flees
   (cover from ranged hostiles, `CoverSeekingFlee`) wraps vanilla's own walk-away mover in the
   PANIC package at its place and priority, and runs vanilla's mover whenever it has nothing better.
   Like the vanilla mover it writes a walk target only while none exists, so it never alternates
   the target with another behavior. Cover means a reachable block, found by a short flood fill,
   with no line to the hostile's eye. A villager that is walled in with no such block flees as
   vanilla does. Ranged hostiles are pillagers and illusioners.
9. **Safety wins structurally.** CORE safety behaviors (boat, plague, hostile flee) run in every
   activity. PANIC, RAID, and REST contain no mod work, so vanilla's activity choice decides, and
   rule 1 makes mod work stop.

### Regression baseline entries that are not pathing

`malformedbankstatefailsloudly` and
`contestedgovernormaykillbankemployeewithoutvillageopinionpenalty` are bank
persistence and reputation failures. They are owned by a separate non-pathing
work package, not by Phases 19 and 18, and must be fixed before Phase 24. The
change that schedules that package updates their owner in
`gradle/navigation-regression-baseline.json`.

## Phase plan

Every phase is a review checkpoint. Luna must add or update the automated
tests listed directly under that phase before the phase may close. The
developer then performs the stated manual verification. A focused passing test
cannot substitute for the phase's gameplay gate.

### How developer manual verification is performed

There is no assumption that Emerald Capitalism has a player-facing AI debug
UI. Luna is responsible for making every manual check runnable without the
developer having to construct entities with NBT, edit Brain memories, locate
internal IDs, or infer hidden state from source code.

Starting in Phase 6, Luna must maintain a development/test-only QA command
surface with these capabilities (the exact command spelling may follow the
project's command conventions, but the phase run sheet must give copy-paste
commands):

- `scenario load <id>` creates or resets an isolated scenario with its
  villagers, professions, village ownership, blocks, inventories, time,
  weather, and observation markers already configured;
- `scenario start` releases the actors to ordinary production AI;
- `scenario action <id>` performs a named external event such as starting
  panic, opening a trade, invalidating a target, removing a furnace, moving a
  candidate, or preparing a chunk-unload boundary;
- `scenario inspect [entity]` prints read-only information needed to judge the
  test: active Brain activity, task and stage, relevant memories, village and
  profession, leases, route state, and ladder/furnace ownership;
- `scenario result` reports elapsed ticks and the scenario's observable pass
  and failure conditions without changing AI state; and
- `scenario reset` removes the isolated setup and transient QA records.

These commands must be unavailable in normal production play. Setup and named
external actions may be automated, but after `scenario start` the runner must
not tick a behavior directly, install a path, write Brain movement memories,
release a claim, teleport a working villager, force an interaction result, or
otherwise manufacture the behavior being evaluated. Inspection is read-only.

For every phase, Luna must add a short run sheet under
`docs/qa/navigation/` containing:

1. the exact `runClient` or server/client launch command for each applicable
   Minecraft target;
2. the exact scenario and action commands, expected starting camera location,
   and any ordinary player input required;
3. what should be visible, what `scenario inspect` and `scenario result`
   should report, the maximum observation time, and unambiguous failure signs;
4. exact save/quit/reopen, teleport-away/return, or server-restart steps where
   lifecycle behavior is under test; and
5. reset and cleanup instructions.

Before Phase 6 creates the shared runner, Phases 1–4 use copy-paste vanilla or
existing development commands supplied in their run sheets. Review-only
phases may use a generated Markdown/HTML report instead of a game scenario.
Video capture is optional evidence; it does not replace the run sheet or
recorded result.

## Group I — Major architectural fixes for the mod

### Phase 1 — Restore a trustworthy build and port baseline

**Work**

- Reproduce and fix `verifyPortSetup` without disabling or weakening it.
- Align local and CI Java/Gradle configuration.
- Compile both supported targets and ensure CI can launch both GameTest
  servers.
- Keep generated logs, worlds, caches, crash reports, and build output out of
  source control.

**Luna automated verification**

- Run `test`, `verifyRegressionCoverage`, `verifyNavigationArchitecture`,
  `verifyPortSetup`, both target compile tasks, and a minimal GameTest smoke
  suite on both targets.
- Add a CI assertion that reports the tested commit, Java version, target,
  discovered count, executed count, pass/failure counts, logs, audit
  classification, selector confirmation, and required-mixin application
  evidence.

**Developer manual verification**

- Luna supplies a Phase 1 run sheet with the exact 1.21.1 and 1.21.4
  `runClient` commands plus copy-paste commands that create a disposable flat
  world, one villager, a reachable workstation, and a bounded walking area.
  The developer runs it once per target, assigns the profession by placing the
  workstation as directed, and observes until the villager walks and claims
  it. Pass means no crash, mixin error, frozen entity, or target-specific setup
  difference; the run sheet identifies the relevant log file if launch fails.

**Phase 1 infrastructure gate:**

- Java and Gradle configuration are correct and `verifyPortSetup` passes
  without being weakened.
- Unit tests and architecture/regression-discovery checks execute.
- Both 1.21.1 and 1.21.4 compile.
- Both GameTest servers launch and execute the expected test count.
- Both mixin audits generate fresh, valid reports for the exact commit, with a
  confirmed selector and required-mixin application evidence.
- CI records commit, Java version, target, discovered count, executed count,
  pass/failure counts, logs, and audit classification.
- Known gameplay failures are listed in the tracked regression baseline and
  assigned to their owning later phases.
- A test server that fails to launch, executes no tests, produces stale
  evidence, lacks mixin application evidence, or produces an unassigned
  failure fails this infrastructure gate.
- No gameplay behavior is changed merely to complete Phase 1.

The infrastructure gate accepts only the exact gameplay failures in the
tracked baseline. A new, removed, renamed, unexpectedly passing, or
unexpectedly failing result requires review and fails the gate until the
baseline is deliberately updated with an owning phase.

**Final regression gate:** this is not a Phase 1 gate. Before the navigation
refactor is declared complete, all required GameTests and mixin audits must
pass. Existing failures remain visible and may not be deleted, disabled,
weakened, reclassified, or made optional. The all-tests-pass gate is enforced
by the Phase 24 cross-version release-validation gate below; infrastructure
failures still fail Phase 1 immediately.

### Phase 2 — Freeze scheduler, scope, and ownership invariants

**Work**

- Record the target architecture above as an enforced decision: Brain is the
  only villager scheduler; tasks, movement intent, and routes are distinct.
- Inventory every current villager goal, registered behavior, request owner,
  memory mutation, direct navigation call, and persistent claim.
- Assign each item a target Brain activity, village/profession scope, and
  durable or transient classification.
- Freeze the required village/profession scope and document every current
  violation without pretending that future scope enforcement is implemented.
- Require the existing real village-isolation test through the production
  `VillageRecord`/`VillageWorkCell` claim API.
- Record the absence of a profession-keyed production claim API as an
  implementation gap assigned to Phase 11. Do not add a test-only claim model,
  unused helper, or compatibility API in Phase 2.
- Freeze pumpkin work as village-discovered, work-cell-dispatched farmer work:
  naturally grown attached pumpkins enter the same village work inventory used
  for queued crops, while loose decorative pumpkins remain ineligible. Replace
  the current independent per-farmer pumpkin search in Phase 15 rather than
  preserving it as the target architecture.
- Freeze bank employment as an exclusion from Village Manager farmer-work
  assignment. A bank employee cannot enter the farmer work roster or receive a
  work-cell lease even when its vanilla profession is `FARMER`; Phase 11 owns
  enforcement and release/reacquisition at that eligibility boundary.
- Phase 3 owns separation of durable gameplay state from transient execution
  state and cleanup-key design.
- Phase 11 owns the production task/claim contract and the production-backed
  profession-isolation tests. It must prove through real gameplay callers that
  identical targets in two professions do not share or release each other's
  leases.
- Prohibit new callers of the transitional movement stack.

**Luna automated verification**

- Add architecture checks that fail when villager profession code directly
  writes `PATH`, calls `PathNavigation.moveTo`, or registers a new mod
  `GoalSelector` task outside an explicit allowlist.
- Run the existing production-backed village-isolation test proving identical
  targets in two villages do not share or release each other's lease.
- Verify and report that the current production API has no profession-keyed
  claim contract; assign that missing implementation and its
  production-backed tests to Phase 11 rather than manufacturing Phase 2
  evidence.
- Verify that the inventory reports the current pumpkin per-villager scanner
  as a violation, the village work-cell pipeline as its single target owner,
  and bank-employee exclusion as a frozen assignment rule rather than current
  behavior.

**Developer manual verification**

- Luna generates the ownership inventory as a Markdown or HTML report with one
  row per farmer, lumberjack, mayor, banker, smith, avoidance, and begging
  producer. The developer opens the linked report and checks that every row
  names its current executor, target Brain activity, memory writes, claim
  scope, persistence class, migration phase, and the legacy path to remove.
  Pass requires exactly one target scheduler per row and no unexplained direct
  navigation or global claim entry; no in-game UI is involved.

**Gate:** Phase 2 passes only when all of the following are true:

- every current villager producer is mapped to the correct gameplay feature;
- a non-villager exception cannot satisfy a required villager producer role;
- every producer has exactly one target scheduler and one target Brain
  activity;
- every task and claim has an explicit village and profession scope, or an
  explicit statement that it is not village-owned and why;
- the required scope is frozen and every current violation is recorded;
- every current transitional caller is inventoried;
- tracked automated negative tests reject unauthorized callers of both
  `MovementRequestManager` and `VillagerMovementRequestBinding`;
- tracked automated negative tests reject direct navigation through chained
  calls and aliased `PathNavigation` variables;
- tracked automated negative tests reject unauthorized `PATH` writes and
  villager `GoalSelector` registrations;
- the existing real village-isolation test exercises the production claim API;
- the absence of a profession-keyed production claim API is recorded as a
  Phase 11 implementation gap, not reported as implemented Phase 2 behavior;
- Phase 3 owns durable/transient state separation and cleanup-key design, and
  Phase 11 owns the production task/claim contract plus profession-isolation
  tests reached by real gameplay callers;
- the generated report has been semantically compared with the implementation;
- the developer has explicitly completed the ownership-report inspection;
- no required ownership decision remains in `unresolvedDecisions`;
- no ambiguous global task state remains in the plan;
- pumpkin discovery, dispatch, claim, harvest, and sale handoff have one
  village-scoped target pipeline, with loose decorative pumpkins excluded; and
- bank employees are explicitly ineligible for Village Manager farmer-work
  assignment, with Phase 11 owning lease release and later eligibility
  reacquisition.

Passing `verifyNavigationArchitecture` alone does not satisfy this gate.
Phase 2 may pass with the explicitly assigned Phase 11 profession-claim gap:
all ownership decisions must be frozen, all current callers and violations
must be inventoried, the real village-isolation behavior must be tested, and
the missing future implementation must name its owning phase. No later-phase
gameplay behavior is implemented to manufacture a Phase 2 pass.

### Phase 3 — Separate persistent gameplay state from transient execution

**Work**

- Define task records that persist only player-meaningful progress.
- Make leases, movement attempts, retries, ladder claims, and path-analysis
  caches session-local.
- Centralize cleanup for death/removal, profession change, dimension change,
  level unload, and server stop.
- Ensure cleanup is keyed by village, profession, villager UUID, task, and
  world/dimension where applicable.

**Luna automated verification**

- Add save/reload tests proving durable task progress survives where intended
  while transient ownership does not.
- Add lifecycle tests for each cleanup boundary and negative tests showing one
  village cannot release another village's work.

**Developer manual verification**

- Luna supplies a temporary Phase 3 `state_reload` scenario command and tells
  the developer which visible stage and console marker indicate that the
  worker is mid-job. At that marker, the developer uses Save and Quit, relaunches
  the same development target, and reopens the world. Luna also supplies a
  read-only inspection command or log query for outstanding leases before and
  after reload. Pass means the same villager safely resumes or reacquires once,
  with no duplicated world effect, frozen movement, or pre-reload transient
  claim. This scenario is migrated to the common runner in Phase 6.

**Gate:** all transient state has a single cleanup owner and no execution-only
record is serialized as authoritative gameplay state.

### Phase 4 — Create the common-code/version-adapter boundary

**Work**

- Move profession decisions, task stages, claims, and observable outcomes into
  common code.
- Restrict Brain package construction, activity/memory API differences,
  sensors, and navigation internals to small 1.21.1 and 1.21.4 adapters.
- Establish a port rule: feature logic is implemented and tested on 1.21.1,
  then only adapter differences are introduced for 1.21.4.

**Luna automated verification**

- Add compile-time dependency checks that common task code does not import
  target-specific implementation classes.
- Run the same contract test names and assertions on both targets.

**Developer manual verification**

- Luna generates a version-boundary report listing common task files beside
  each 1.21.1/1.21.4 adapter file and a semantic diff for one representative
  task. The developer reviews the report rather than searching the codebase:
  gameplay stages, retry rules, claims, and outcomes must appear once in common
  code, while only package construction and Minecraft API calls may differ.
  The developer then runs the Phase 1 smoke scene on both targets and compares
  the supplied `scenario result` equivalent.

**Gate:** future Minecraft ports have a narrow list of adapter touchpoints
instead of copies of every profession behavior.

**Amendment (2026-11-10).** Phase 4 is not executed as a bulk move. The port
rule and the dependency check start with step 3, each profession moves into
common code in its own migration step, and this gate is judged at step 15.

## Group II — Make the tests prove real gameplay

### Phase 5 — Audit and classify all AI/navigation tests

**Work**

- Map every acceptance item to unit, component, natural-AI integration, and
  developer-manual coverage.
- Label tests that directly tick a goal/behavior, inject a path, stop
  navigation, release a claim, or remove an actor.
- Prevent component coverage from being reported as natural-AI acceptance.

**Luna automated verification**

- Extend regression-manifest validation to require a test type and acceptance
  item for every navigation test.
- Fail coverage when an acceptance item lacks at least one natural-AI test.

**Developer manual verification**

- Luna generates a linked coverage matrix grouped by acceptance item with
  separate columns for unit, component, natural-AI, and manual evidence. The
  developer opens the report and spot-checks farmer, ladder contention,
  begging, and lumberjack entries. Any test that injects a path, manually ticks
  AI, releases ownership, or removes the actor must be visibly labeled
  component coverage and cannot occupy the natural-AI column.

**Gate:** the suite can no longer turn an artificial component setup into a
claim that player-visible behavior works.

**Amendment (2026-11-10).** There is no separate audit pass. Each step labels
the tests it adds or touches, and the manifest rule is enforced before
step 15.

### Phase 6 — Build deterministic natural-AI fixtures

**Work**

- Create reusable fixtures that spawn ordinarily registered villagers, assign
  profession and village context normally, and let the server tick AI.
- Standardize time of day, weather, gamerules, inventories, points of
  interest, reachability, and observation timeouts.
- Observe world and inventory outcomes instead of private test hooks.
- Implement the development/test-only scenario load, start, action, inspect,
  result, and reset capabilities defined above. Reuse the same fixture
  builders for automated tests and manual scenes so the two do not drift.

**Luna automated verification**

- Add fixture self-tests proving the villager uses its production Brain,
  receives no handcrafted path, and is not manually ticked.
- Add reachable, unreachable, interrupted, and two-villager contention
  fixture variants.
- Add permission/environment tests proving QA commands are unavailable in a
  normal production server or client.

**Developer manual verification**

- After launching the client with the run-sheet command, the developer runs
  `scenario load fixture_reachable`, checks the marked start, target, village,
  and obstacle locations, then runs `scenario start`. Spectator mode may be
  used for observation but not to move actors or blocks. The developer runs
  `scenario inspect` and `scenario result` after the documented timeout and
  repeats with `fixture_unreachable`; the two scenes must differ only in the
  intended reachability condition and must use production Brain scheduling.

**Gate:** future behavior phases can express natural journeys without copying
fragile world setup or controlling the result from the test.

### Phase 7 — Establish vanilla behavior baselines

**Work**

- Capture behavior before the refactor for sleep, panic, raid response,
  trading, breeding, job-site use, local crop work, wanted-item pickup, doors,
  and ordinary idle movement.
- Separate eligibility failures from scheduling or navigation failures.
- Treat these baselines as regression protections, not as a promise to change
  vanilla policy.

**Luna automated verification**

- Add natural-AI tests for each baseline with both eligible and ineligible
  controls.
- Assert observable outcomes and absence of stale mod state after completion
  or rejection.

**Developer manual verification**

- The developer loads `vanilla_baseline_mixed_village`, starts it, and follows
  the run sheet's accelerated-but-valid schedule checkpoints for work, meet,
  rest, and sleep. At the named checkpoints, `scenario action trade` and
  `scenario action panic` create external interruptions; they do not edit AI
  memories. The developer records `scenario result` plus any visible failure
  such as missed sleep, ignored panic, stuck trading, or failure to return to
  schedule. Luna records these as the pre-migration baseline.

**Gate:** later phases can identify whether a change fixed a mod feature while
breaking vanilla villagers.

**Amendment (2026-11-10).** Step 1 records one mixed-village scene covering
work, meet, rest, sleep, panic, and trade before any behavior moves, and that
scene is re-run after every later step. Per-behavior baselines are added only
where the scene shows a regression.

### Phase 8 — Establish interruption, benchmark, and manual acceptance suites

**Work**

- Build a reusable interruption matrix covering panic, raid, sleep, trade,
  profession loss, death/removal, dimension change, unload, and server stop.
- Define a generic village work-item schema that can distinguish mature crops,
  attached pumpkins, and farmland repair without embedding behavior execution
  in the schema. Phase 8 supplies contracts and fixtures only; it does not
  migrate pumpkin gameplay.
- Define a short developer checklist for path visuals, animation, door/gate
  use, ladder entry/exit, and post-interruption recovery.
- Save opt-in diagnostics and failure-world artifacts in CI.
- Add an opt-in benchmark runner that Luna can invoke before and after a
  potentially performance-sensitive AI change. It must use fixed seeds,
  equivalent village layouts and populations, a warm-up period, a fixed
  measurement window, and the same required gameplay outcomes.
- Make the benchmark report server tick time, task outcomes, target searches,
  behavior starts/stops, movement-intent updates, route plans, path-node work,
  retries, ladder scans, and allocations where reliable measurement is
  available. Store machine and JVM metadata with the result.
- Keep noisy wall-clock thresholds out of ordinary correctness CI. CI should
  smoke-test that the benchmark runs and produces a valid report; Luna should
  run repeated before/after samples when a change touches an AI hot path or
  when the developer requests a performance comparison.

**Luna automated verification**

- Run each lifecycle boundary against a representative work task and assert
  memory, lease, task, and ladder cleanup.
- Add failure messages that identify task stage, active activity, relevant
  memories, route state, and outstanding claims.
- Add a small benchmark-harness smoke test and a comparison task that rejects
  mismatched seeds, populations, durations, or successful outcome counts.
- Document the exact command Luna should run to produce a baseline and compare
  a candidate change, with raw reports retained as untracked build artifacts.

**Developer manual verification**

- The developer loads `interruption_representative`, starts it, waits for the
  inspect output to report the documented movement or interaction stage, and
  invokes the run sheet's `panic`, `trade`, and `advance_to_sleep` actions in
  separate resets. For unload, the command places the developer at the correct
  boundary; the developer teleports away, waits for the stated interval, and
  returns. Pass requires prompt interruption, no stale inspected ownership,
  and either documented resumption or clean reacquisition.
- For a performance-sensitive change, Luna runs the benchmark command and
  links the generated before/after report. The developer does not time the
  game by hand; they confirm the report used matching seed, population,
  warm-up, measurement window, and completed outcomes, then watch the supplied
  benchmark scene once for visible jitter or abandoned work before accepting
  the performance claim.

**Gate:** every later phase has reusable automated and human checks for the
most common regression pattern—interruption followed by stale state—and Luna
has a reproducible, outcome-normalized benchmark path available when
performance evidence is needed.

**Amendment (2026-11-10).** Interruption tests are written by each migration
step for its own job. The work-item schema is built immediately before step 9.
The benchmark runner is deferred to immediately before step 16 and is built
only if profiler captures show a need for repeated measurement.

## Group III — Redesign villager pathing around the Brain

### Phase 9 — Install a no-op Brain composition seam

**Work**

- Create the version-adapted hook that composes Emerald Capitalism behaviors
  into vanilla villager activity packages.
- Initially add only an observable no-op behavior so scheduler parity can be
  tested before migrating gameplay.
- Preserve vanilla activity ordering and memory requirements.

**Luna automated verification**

- Prove the behavior starts and stops through the production Brain.
- Run the Phase 7 baselines with the seam enabled and disabled and require
  identical results.

**Developer manual verification**

- Luna provides paired `brain_seam_off` and `brain_seam_on` scenarios with the
  same seed and actors. The developer starts each, uses the run-sheet schedule
  checkpoints, and compares the generated result summaries for one farmer and
  one other profession. Pass requires matching work, meet, rest, sleep, and
  path outcomes; the no-op behavior may appear in read-only inspection but
  must produce no visible action or memory conflict.

**Gate:** the integration point exists on both targets without changing
gameplay.

**Correction (2026-11-10).** The composition seam already exists:
`VillagerGoalPackagesMixin` and `VillagerGoalPackageIntegration` add mod
behaviors to the CORE, IDLE, MEET, and WORK packages, and begging and the
avoidance behaviors already run through it. No no-op behavior is added. What
remains of this phase is confirming in step 2 that the seam composes the same
way on 1.21.4.

### Phase 10 — Replace the parallel behavior scheduler with Brain-owned tasks

**Work**

- Convert `VillagerBehaviorRegistry` from an independently ticked executor
  into immutable task definitions or remove its execution role.
- Ensure a task is selected, started, ticked, and stopped only while its Brain
  behavior is running.
- Add a per-villager guard that prevents the same feature from running through
  both legacy and Brain-native paths.

**Luna automated verification**

- Add scheduler tests proving one start/stop sequence per task and no legacy
  goal or registry ticks for a migrated feature.
- Test two villagers and two professions to prevent accidental global
  singleton execution.

**Developer manual verification**

- The developer loads `scheduler_single_owner_mixed`, starts it, and runs
  `scenario inspect` on the marked villagers while they begin work. The
  inspection output must show the active Brain behavior, task ID, start count,
  stop count, and whether any legacy executor is active. Pass requires one
  Brain-owned executor for the pilot feature, no legacy executor, and no
  repeated start/stop sequence beyond the run sheet's allowed interruption
  points.

**Gate:** the Brain is demonstrably the only scheduler for one pilot task and
the pattern is ready for other behaviors.

**Amendment (2026-11-10).** The pilot task is banker positioning
(`BankerWorkGoal`). `VillagerBehaviorRegistry` has no production
registrations, so removing its execution role means deleting its `refresh`
and `tick` calls. The per-villager guard is a tracked test that fails when
any feature is registered on both the legacy and the Brain path. Proof also
includes a natural test in which a banker reaches and holds the work side of
its bank through a work day, and two bankers at two banks.

### Phase 11 — Introduce an explicit task lifecycle and claim contract

**Work**

- Model task stages such as acquire, claim, move, interact, continue, complete,
  suspend, abandon, and fail.
- Distinguish task completion from arrival at an intermediate work position.
- Define interruption reasons and which ones release, suspend, or reacquire
  village/profession-scoped claims.
- Keep retry policy in the task rather than in a global movement owner.
- Extend the production work-cell lease/claim contract to exact attached-
  pumpkin work items with village ID, `FARMER`, work-cell identity, pumpkin
  position, owner UUID, and task generation.
- Make bank employment an authoritative farmer-assignment exclusion. Roster
  refresh, nearby-worker selection, and lease assignment must all reject bank
  employees; acquiring bank employment releases any farmer lease and exact
  work claims, while removal from bank employment permits later eligibility if
  every ordinary farmer condition still holds.

**Luna automated verification**

- Add state-transition tests for success, unreachable target, invalidated
  target, preemption, timeout, unload, and profession change.
- Add generation/claim tests proving delayed cleanup from an old task cannot
  release a new task's lease.
- Add production-backed profession-isolation tests proving identical targets
  in two professions do not share or release each other's leases. The tests
  must invoke the production task/claim APIs through real gameplay callers;
  independent containers, test-only claim models, and unused helpers do not
  satisfy this requirement.
- Add production-backed eligibility tests with a normal farmer and a
  farmer-profession bank employee in the same village. Only the normal farmer
  may receive queued crop, pumpkin, or repair work; changing bank employment
  must release and later permit reacquisition without stale claims.

**Developer manual verification**

- The developer loads `task_lifecycle_pilot`, starts it, and uses inspection at
  the marked acquire, move, interact, and continue checkpoints. At the
  documented intermediate route arrival, the task must remain incomplete.
  The developer then invokes the named interruption action and checks that the
  visible stop/resumption or reacquisition matches the reported lifecycle and
  claim state. `scenario result` must show one final world effect.

**Gate:** all later profession migrations use one lifecycle vocabulary and
cannot mistake route completion for job completion.

**Amendment (2026-11-10).** The claim contract also covers, as recorded under
"Decisions agreed on 2026-11-10": a task holding several claims in a fixed
order; the village furnace pool, its index, its queue, and the reload rule
for `charcoal_furnace`; and farmer dispatch measured from the job site or
work cell without a path preflight. These are decided here so that Phases 15
and 17 implement the contract instead of reopening it. The furnace pool has no
production caller until Phase 17, so this gate closes together with the
Phase 17 gate.

### Phase 12 — Publish vanilla movement intent instead of owning paths

**Work**

- Add a small Brain behavior helper that publishes `WALK_TARGET` and optional
  `LOOK_TARGET` only while the task behavior is active.
- Use vanilla trackers for live entity destinations and fixed trackers for
  block destinations.
- Observe arrival and absence/failure without path preflight, direct
  `moveTo`, `PATH` writes, or snapshot/restore of unrelated memories.
- On stop, erase only the exact memory value still owned by that behavior.

**Luna automated verification**

- Test static and moving targets, speed changes, target replacement, natural
  arrival, unreachable timeout, and cancellation by a higher-priority
  activity.
- Assert vanilla `MoveToTargetSink` owns route creation and that a stopped old
  behavior cannot erase a newer walk target.

**Developer manual verification**

- The developer runs `movement_static_target` and
  `movement_moving_entity` separately. In the moving scene, the run sheet tells
  the developer whether to walk a marked player route or invoke a deterministic
  candidate-motion action. During each route, the developer invokes `panic`
  at the marked position, then uses inspection to confirm the safety activity
  replaced movement intent without an old snapshot returning afterward.
  Pass requires visible redirection and clean recovery within the stated tick
  limits.

**Gate:** the pilot task completes real journeys without
`MovementRequestManager` or direct navigation ownership.

**Amendment (2026-11-10).** The pilot for the movement-intent helper is
`AvoidBoatBehavior`, which is already a Brain behavior. This phase runs as
step 2, before the scheduler work.

### Phase 13 — Place mod behaviors into correct activity priorities

**Work**

- Assign safety, core route support, work, civic, social, and idle features to
  explicit Brain activities and priorities.
- Preserve vanilla panic, raid, rest, meet, work, and core behaviors.
- Define which mod work may resume after interruption and which must reacquire
  a target.

**Luna automated verification**

- Add priority tests for work versus panic, raid, sleep, trade, meeting, and
  profession change.
- Assert that interruption produces one clean stop and no simultaneous
  conflicting movement intent.

**Developer manual verification**

- The developer loads `activity_priority_pilot` and runs separate resets for
  panic, raid, sleep, trade, meeting, and profession-loss actions. Each action
  is supplied by the QA runner at both a travel checkpoint and, where
  applicable, an interaction checkpoint. Inspection must show exactly one
  winning activity and no alternating walk target. The run sheet states
  whether the original task should resume or reacquire after each action.

**Gate:** vanilla safety and schedule behavior wins deterministically without
custom preemption arbitration.

**Amendment (2026-11-10).** This phase also writes the rule for how a mod job
holds the WORK slot against vanilla work-site behaviors so that two behaviors
never alternate the walk target, and it chooses and freezes the placement of
governor-candidate following and begging; see "Activity placement". Its
tests and its developer scene run on the banker. It also names the inventory
bank trip, still the legacy `VillagerInventoryBankGoal` until Phase 19, as a
competitor of lumberjack work, and applies the bank-trip rule under "Furnace
items and claim stages": a trip starts only at a stage boundary.

### Phase 14 — Isolate doors, fence gates, obstacles, and ladders as route capabilities

**Work**

- Implement door and fence-gate support at the navigation/path-evaluation or
  core-observer layer instead of inside profession tasks.
- Keep ladder discovery, claims, ascent/descent, exit validation, and route
  resumption independent of task identity.
- Bound route analysis and forbid teleporting a villager into an exit block.
- Preserve ordinary vanilla door behavior when no mod task is active.

**Luna automated verification**

- Add natural journeys through doors, closed fence gates, recoverable
  obstacles, short/tall ladders, ascent/descent, invalidated exits, and two
  living villagers contending for one ladder.
- Assert the original task continues after traversal and all claims disappear
  after completion, cancellation, unload, and server stop.

**Developer manual verification**

- The developer runs the scenario playlist `route_capabilities_manual`, which
  pauses before door, closed-gate, obstacle, short-ladder, tall-ladder,
  descent, invalid-exit, and two-worker contention scenes. After starting each
  scene, the developer only observes or invokes the specifically named
  close-gate/invalidate-exit action. Pass requires natural entry and exit,
  continued travel to the real task target, no clipping or teleportation, and
  an empty claim report at completion. The runner records the entity and exit
  coordinates so permanent blockage is unambiguous.

**Gate:** route capabilities work for the pilot task without profession-aware
code and do not alter unrelated vanilla villagers.

## Group IV — Apply the architecture to each behavior

### Phase 15 — Farmer crop, pumpkin, farmland, and bread work

**Work**

- Migrate farmer mod work to Brain-native work tasks.
- Preserve vanilla local crop harvesting/replanting and do not let mod tasks
  occupy movement memories outside their active work behavior.
- Replace `HarvestPumpkinGoal`'s independent per-farmer world search with the
  village work pipeline: discover naturally grown attached pumpkins, dedupe and
  revalidate them as exact work items, dispatch their work cells only to
  eligible non-bank-employee farmers, and claim the exact pumpkin by owner and
  generation before publishing Brain movement intent.
- Keep pumpkin harvesting, farmland repair, and bread production as distinct
  task stages with village/profession-scoped claims. Loose decorative or
  manually placed pumpkins without a valid attached stem remain ineligible.
- After a successful pumpkin harvest, preserve the existing inventory and
  economy handoff so eligible surplus pumpkins can be sold; navigation/task
  code must not duplicate market pricing or account ownership.
- If long-range crop work is desired, implement it as an explicit mod feature,
  not as a hidden mutation of vanilla crop behavior.

**Luna automated verification**

- Add natural near/far mature-crop journeys, harvest/replant outcomes,
  insufficient-seed controls, invalid farmland, full inventory, competing
  farmers, panic, sleep, and unload cases.
- Add natural pumpkin, farmland-repair, and bread-production journeys and
  prove their claims do not block vanilla crop work after stop.
- Prove pumpkin discovery does not depend on a particular farmer being nearby,
  duplicate detector observations create one work item, invalidated stems are
  removed before assignment or harvest, and two farmers cannot harvest the
  same pumpkin.
- Add a same-village normal-farmer/bank-employee scenario proving the bank
  employee receives no Village Manager crop, pumpkin, or repair assignment;
  test lease release on bank employment and later reacquisition after bank
  employment ends.
- Verify harvested pumpkins reach the existing sale/account path without the
  farmer task implementing a second economy system.

**Developer manual verification**

- The developer loads `farmer_mixed_work`, which contains two normally
  registered farmers, labeled crop/pumpkin/repair/bread targets, the required
  inventories, and a fixed work period. After `scenario start`, no task is
  manually selected. The developer watches until `scenario result` or the
  documented timeout, uses inspection only if a farmer stalls, and checks the
  labeled world/inventory outcomes plus claim ownership. Pass requires both
  farmers to remain useful without oscillation or permanent monopolization.

**Gate:** ordinary farmer gameplay works before and after mod work, with no
stale walk target or claim.

**Amendment (2026-11-10).** This phase implements the dispatch rule under
"Farmer dispatch range" and removes the 32-block current-position limit from
`VillageRecord`, `HarvestQueuedCropGoal`, and `ReplenishFarmlandGoal`. Add a
natural test in which queued work lies more than 32 blocks from every farmer's
current position but inside the village, and is still leased and completed.

### Phase 16 — Wanted-item pursuit

**Work**

- Keep pickup eligibility separate from navigation.
- Allow eligible vanilla item pickup to publish and retain its normal movement
  intent without interference from completed mod work.
- Avoid creating a duplicate item-seeking scheduler unless vanilla lacks an
  intentional supported feature.

**Luna automated verification**

- First assert `VillagerPickupCompat.wants(...)`, inventory capacity, and item
  reachability; then assert natural movement and inventory transfer.
- Cover farmer seeds, representative accepted items for other villagers,
  rejected items, full inventory, item removal mid-route, unreachable items,
  and post-task pickup after mod work stops.

**Developer manual verification**

- The developer loads `wanted_items_manual`; the runner supplies labeled
  eligible, rejected, full-inventory, and unreachable actors and item-drop
  locations. Named actions drop the exact items only after inspection reports
  that prior work has stopped. The developer observes near and path-requiring
  pickups and the unreachable timeout, then checks inventories and the
  ownership report. The command creates the setup but does not give the
  villager a walk target or force pickup.

**Gate:** policy failures are not mislabeled as pathing failures, and eligible
pickup is no longer suppressed by mod movement state.

### Phase 17 — Lumberjack full-tree continuity

**Work**

- Migrate job-site travel, selected-tree travel, consecutive log work, drop
  collection, furnace/production travel, and replanting as stages of one
  Brain-owned task.
- Preserve the selected tree while advancing logs; arriving at one log must
  not complete or release the whole task.
- Model furnaces as a village-scoped pool of shared, claimable production
  resources. Never derive furnace availability or assignment from the number
  of lumberjacks, and never assume each lumberjack has a dedicated furnace.
- When every valid furnace is occupied, missing, blocked, or invalid, wait with
  bounded backoff or perform other eligible work instead of repeatedly
  pathing to the same unavailable furnace.
- Define legitimate interruption, invalid-tree, inventory-full, and
  production-blocked outcomes.

**Luna automated verification**

- Add a normally registered lumberjack journey without constructing or
  manually ticking `LumberjackGoal`.
- Assert all selected logs are processed, accepted drops enter inventory,
  consecutive reachable logs do not cause departure, production runs when
  required, replanting occurs, and claims clean up after each terminal path.
- Cover fewer furnaces than lumberjacks, more furnaces than lumberjacks, no
  furnace, a furnace removed while claimed, two workers contending for one
  furnace, and cross-village furnace isolation. Assert exclusive claims,
  eventual progress where capacity exists, and bounded retry behavior where
  it does not.
- Include panic, sleep, tree invalidation, unreachable upper logs, two
  lumberjacks, save/reload, and unload cases.

**Developer manual verification**

- The developer runs `lumberjack_small_tree` and `lumberjack_tall_tree`. Each
  scene marks the selected tree, expected accepted drops, production station,
  and replant position. After starting, the developer does not break logs or
  select the next target; they observe until the result reports every stage
  and then compare the labeled inventory, furnace, and replanted block. A
  third reset uses the named panic action at the documented middle-log stage
  and checks the stated resume/reacquire result.
- The developer then loads `lumberjack_shared_furnace`, containing at least
  three lumberjacks and one furnace. Inspection shows the current furnace
  lease. The developer invokes the remove-or-obstruct action only after the
  first production claim, then observes bounded backoff and recovery. Pass
  requires serialized access before removal, responsive workers afterward,
  and result totals showing no duplicated furnace, job, fuel, input, or
  output. Luna provides a second reset that restores capacity so eventual
  progress can be observed.

**Gate:** the player-observed one-log-then-walk-away regression is reproduced
by a test first and eliminated in ordinary gameplay.

**Amendment (2026-11-10).** Furnace membership, discovery, the queue, the
quota cap, and sapling ownership follow "Lumberjack furnaces" and "Trees and
saplings". Split `LumberjackGoal` into a task state machine, the existing
tree scanner, and the village furnace pool, and replace its single `failed`
flag with named outcomes. Additional automated cases: a player's furnace
inside the village is never loaded or emptied; a lumberjack's quota
stops at two batches, only the next batch is held back from the bank, and the
last charcoal is never sold; a village with no
pool furnace delivers every log; a sapling planted outside the bounds is
recorded by the planting village and harvested by a different lumberjack of
that village after the planter is removed; no tree is felled inside another
village's bounds; and sapling records survive save and reload. After its
gate, the lumberjack scenes join the standing check.

Amended 2026-11-11: the claim stages, seed batch, external-removal rules,
orphaned-batch handoff, and full-inventory rules under "Furnace items and
claim stages" are part of this phase. Additional automated cases: a claim is
released from no path while the furnace's input or output holds the claim's
items (a negative test for every exit path, including full inventory, no fuel,
panic, sleep, unload, profession change, and death); a lumberjack with no
charcoal runs the seed batch and keeps the first charcoal as fuel; a log
removed from the input, charcoal removed from the output, and foreign items
placed in the furnace, each at the loading, smelting, and collecting stages; a
holder that dies mid-batch and a second lumberjack that collects and sells the
charcoal; a full inventory at collection followed by a bank trip with the
claim held; a full inventory that breaks no further log and spills nothing;
and a bank that refuses to buy.

### Phase 18 — Mayor candidate following and door repair

**Work**

- Migrate candidate following to a Brain behavior using a live entity tracker.
- Give valid governorship-contest following the placement frozen by Phase 13
  under "Activity placement". It must be able to run during work hours; the
  earlier wording, an IDLE slot ranked above WORK, is not something the Brain
  can express.
- Make door repair a staged civic task with a fixed work position and
  village-scoped claim.
- Define loss of candidate, candidate dimension change, invalid door, and
  higher-priority interruption behavior.

**Luna automated verification**

- Add moving, stopping, disappearing, unreachable, and dimension-changing
  candidate journeys without repeated custom path requests.
- Add natural door-repair journeys with contention, invalidation, panic,
  unload, and post-repair cleanup.

**Developer manual verification**

- The developer loads `mayor_candidate_follow`, stands on the marked route,
  starts the scenario, and walks through its numbered turns and door at normal
  speed; inspection identifies the mayor's live tracker but does not move it.
  At the final marker, the developer invokes the eligibility-off action and
  confirms following stops without oscillation or a stale destination. The
  separate `mayor_door_repair` scene is started and observed until the marked
  door and result report confirm exactly one completed repair and released
  claim.

**Gate:** mayor movement follows current entity position smoothly and civic
work never leaves stale movement or claims.

### Phase 19 — Banker and inventory-bank work

**Work**

- Migrate banker positioning and inventory-bank visits as Brain work tasks.
- Keep bank persistence and bank-wide optimization outside this refactor while
  preserving existing gameplay semantics.
- Scope visits and reservations to the correct village, profession, bank, and
  villager.

**Luna automated verification**

- Add natural reachable/unreachable bank visits, contention, full/invalid
  destination, panic, sleep, unload, and cross-village isolation tests.
- Assert the task performs its intended inventory effect exactly once after
  real arrival.

**Developer manual verification**

- The developer loads `banker_shared_and_separate_banks`, which labels two
  villages, their bankers, bank locations, and starting inventories. After
  starting, the developer observes the marked common approach and separate
  locations until the result timeout. Inspection must show village, bank,
  reservation, and task stage for any waiting banker. Pass requires no
  cross-village target, crowding loop, duplicate inventory effect, or failure
  to return to the normal schedule.

**Gate:** bank-related movement uses the common lifecycle without expanding
into unrelated persistence or performance work.

**Amendment (2026-11-10).** Banker positioning moves in step 3 as the
scheduler pilot. This phase keeps inventory-bank visits
(`VillagerInventoryBankGoal`). It does not own
`malformedbankstatefailsloudly`.

### Phase 20 — Emerald processing and golem construction

**Work**

- Migrate processor and construction journeys into staged Brain work tasks.
- Separate material eligibility, site claims, movement, interaction, and final
  world effects.
- Ensure construction cannot complete from failed or cancelled movement.

**Luna automated verification**

- Add natural success, missing-material, invalid-site, blocked-site,
  competing-worker, panic, unload, and retry journeys.
- Assert materials and world effects change once and only after the required
  arrival and interaction stages.

**Developer manual verification**

- The developer runs `emerald_processing_manual` and
  `golem_construction_manual` once to completion, using the labeled input,
  output, and site markers to verify one transactional result. On separate
  resets, the developer waits for the travel-stage marker and invokes the
  invalidate-target action. Result and inspection must show released claims,
  unchanged or correctly refunded materials, and no phantom output or
  construction. The runner may invalidate the target but may not force task
  success or failure directly.

**Gate:** both behaviors use the shared task/movement contract and preserve
transactional gameplay outcomes.

### Phase 21 — Avoidance, fear, and begging

**Work**

- Express hostile-player flee, zombie-plague avoidance, and boat avoidance as
  Brain-compatible safety behaviors with a common threat abstraction where
  their policies truly match.
- Keep different threat predicates and stop conditions explicit; a boat must
  not accidentally inherit plague or hostile-player rules.
- Place begging in the appropriate social WORK activity and make transfer
  conditional on real arrival and current donor validity.

**Luna automated verification**

- Add natural near/far threat, moving threat, removed threat, safe-distance,
  competing safety activity, boat, plague, and hostile-player cases.
- Replace artificial blocked-begging tests with a genuinely unreachable but
  otherwise valid donor; assert no transfer and no stale state.
- Add successful begging, donor movement, donor invalidation, interruption,
  and duplicate-transfer controls.

**Developer manual verification**

- The developer uses `fear_idle`, `fear_work`, and `fear_social`, resetting
  each for the boat, plague, and hostile-player threat actions. The run sheet
  marks the threat origin and minimum safe area; inspection reports the active
  safety activity and stop reason. Pass requires prompt visible escape,
  bounded scan frequency, and the documented clean return when the threat is
  removed.
- The developer then runs `begging_reachable` and `begging_unreachable`. The
  donor and emerald counts are labeled before start. The developer does not
  move either actor after start. Transfer must occur only after visible arrival
  in the reachable scene; the unreachable scene must reach its documented
  timeout with unchanged counts and no inspected movement or task ownership.

**Gate:** fear behaviors preempt safely without fighting Brain movement, and
begging cannot pay at a distance or leak state.

**Amendment (2026-11-10).** Begging uses the placement frozen by Phase 13
instead of "the appropriate social WORK activity", must be available outside
work hours, and must not have its countdown reset by other work behavior.
Boat avoidance has already moved in step 2.

## Group V — Remaining navigation work and release proof

### Phase 22 — Retire the legacy movement stack and harden lifecycle cleanup

**Work**

- After every villager caller has migrated, remove independent profession goal
  injections, parallel registry ticking, `MovementRequestManager`,
  `VillagerMovementRequestBinding`, and memory snapshot/restore behavior from
  `MoveToTargetSinkMixin`.
- Retain goal-based navigation only for explicitly documented non-villager
  entities such as the wandering trader or custom golems where appropriate.
- Remove compatibility bridges, feature flags, obsolete counters, and dead
  tests only after their replacements pass.

**Luna automated verification**

- Add source/architecture checks proving no villager feature references the
  retired stack or directly owns a vanilla path.
- Run the full interruption matrix across representative tasks and assert zero
  transient owners after entity removal, dimension change, unload, and server
  stop.
- Run the complete vanilla baseline and all natural-AI behavior suites.

**Developer manual verification**

- Luna supplies `mixed_village_legacy_retirement` and a run sheet split into
  work, meet, panic, trade, sleep, unload/reload, and restart checkpoints. The
  developer starts the scene, invokes only the named external actions, and
  saves/quits/reopens when instructed. After each checkpoint, the developer
  captures `scenario inspect` and `scenario result`; output must include a
  legacy-executor count of zero. After restart, every marked villager must
  either resume a valid activity or naturally reacquire one, with no stale
  ownership.

**Gate:** there is one villager scheduler and one ordinary route executor in
production, with all transitional ownership code removed.

### Phase 23 — Measure and reduce navigation overhead

**Work**

- Measure task selections, starts/stops, movement-intent publications, route
  plans, failed arrivals, retries, path nodes inspected, ladder scans, claim
  operations, and expensive target searches.
- Measure attached-pumpkin discovery and reconciliation as village-level work,
  not a per-farmer repeated world scan. Prefer growth/block events with a
  staggered bounded reconciliation interval (normally 100 ticks, never below
  20 ticks without a documented correctness need).
- Compare identical multi-villager workloads and normalize results by
  successful gameplay outcomes.
- Cache only proven repeated work, with precise invalidation for route
  progress, target change, world change, or relevant climbable/gate change.
- Keep event/timing instrumentation disabled by default with no clock reads or
  timing-lambda allocation on the disabled path.

**Luna automated verification**

- Add deterministic workload tests with outcome counts and bounded-operation
  budgets rather than wall-clock thresholds alone.
- Run before/after workloads for mixed professions, ladder contention, moving
  targets, and unreachable targets and require equivalent outcomes.
- Compare pumpkin-heavy villages with equal layouts, farmer populations,
  generated work items, successful harvests, and completed sales; fewer scans
  are not an improvement if discovery or outcomes decrease.

**Developer manual verification**

- Luna runs the standardized Phase 8 benchmark before and after the candidate
  optimization and supplies both raw reports plus the comparison report. The
  developer verifies matching environment metadata and outcome totals, then
  loads the corresponding `benchmark_mixed_village` scene and watches one
  fixed measurement window shown by the scenario timer. The developer records
  visible jitter, stalled workers, crowding, or abandoned tasks; server timing
  and operation-count conclusions come from the generated report rather than
  manual stopwatch timing.

**Gate:** repeated work is bounded and reduced without reducing task success,
changing retries, or hiding regressions through earlier abandonment.

### Phase 24 — Cross-version release validation

**Work**

- Validate a clean checkout of the exact proposed release commit.
- Produce a release report naming commit, Java version, commands, test counts,
  results, workload counters, player-visible fixes, compatibility limitations,
  and known remaining defects.
- Document that mods replacing villager Brain packages, activity priorities,
  relevant memories, `MoveToTargetSink`, path evaluators, door/gate behavior,
  or navigation internals may be incompatible and require integration work.

**Luna automated verification**

Run on the exact release commit:

```text
.\gradlew test verifyRegressionCoverage --no-daemon --no-configuration-cache --console=plain
.\gradlew verifyPortSetup --no-daemon --no-configuration-cache --console=plain
.\gradlew :1.21.1:compileJava --no-daemon --no-configuration-cache --console=plain
.\gradlew :1.21.4:compileJava --no-daemon --no-configuration-cache --console=plain
.\gradlew :1.21.1:runGameTestServer --no-daemon --no-configuration-cache --console=plain
.\gradlew :1.21.4:runGameTestServer --no-daemon --no-configuration-cache --console=plain
git diff --check
```

- Run mixin audits, architecture checks, regression-manifest validation, and
  the equivalent performance workloads on both targets.

**Developer manual verification**

- Luna generates a release run sheet that lists the exact client command and
  ordered scenario playlist for farmer, wanted-item, lumberjack, mayor,
  banker, processor/construction, avoidance, begging, route capabilities,
  interruption, unload/reload, and restart. The developer runs that playlist
  once on 1.21.1 and once on 1.21.4, records each `scenario result`, and notes
  only the visual checks called out by the individual phase run sheets. The
  playlist must reset between scenarios and may not skip a failure.
- Luna also supplies one launch profile per supported compatibility-mod set.
  The developer repeats the reduced compatibility playlist and records the
  loaded mod versions and results. If a mod replaces the same Brain package,
  activity priority, memory, sink, path evaluator, door/gate behavior, or
  navigation seam, Luna identifies the overlap in the report; the developer
  is not expected to discover it through an unavailable UI.

**Gate:** all automated checks, including every required GameTest and mixin
audit, and the developer checklist pass on both targets, no generated artifact
is tracked, and the exact-commit release report contains no ambiguous
historical evidence. This is the final all-tests-pass regression gate for the
navigation refactor.

**Amendment (2026-11-10).** The two non-pathing baseline failures named under
"Regression baseline entries that are not pathing" are fixed by their own
work package before this gate is attempted.

Do not begin another navigation revision after this gate unless a new,
reproducible defect is reported and assigned to the correct task, movement, or
route-capability layer.

## Diagnostics

During migration, keep `emeraldcapitalism.navigationDiagnostics=true` as an
opt-in source of task transitions, active Brain activities, movement-intent
publication, route outcomes, claims, and cleanup. Legacy request-manager
counters may remain only until Phase 22.

Detailed timing remains opt-in with
`-Demeraldcapitalism.performanceTiming=true`. Event counters remain opt-in with
`-Demeraldcapitalism.performanceEvents=true`. Both are disabled by default,
and the disabled path must not read the clock or allocate timing lambdas.

Diagnostics explain a journey; world, inventory, memory, and lifecycle
outcomes prove it.

## Historical evidence and limitations

Recorded local verification on 2026-10-14/15 used Java 21.0.9 and the project
Gradle wrapper. The prior implementation note identified tested commit
`46939820` (R7) while also describing later R8 repairs. Those results are
historical context only and do not verify this refactor.

| Target | Required tests | Command wall time | Recorded result |
| --- | ---: | ---: | --- |
| 1.21.1 | 240 | 4.326 min | all required tests passed; 0 optional |
| 1.21.4 | 240 | 3.928 min | all required tests passed; 0 optional |

The old coverage task found 7 risk boundaries and 242 GameTest methods. Method
discovery proves tests exist; it does not prove their setup is natural or that
their assertions satisfy this plan.

An instrumented 1.21.1 workload recorded 69 submissions, 28 retries, 256
ladder-segment scans, 1,536 ladder-block scans, 277 purge visits, and 28.586 ms
of movement-manager time. A later, non-equivalent workload recorded 73
submissions, 62 retries, 33 segment scans, 198 ladder-block scans, 238 purge
visits, and 21.971 ms. Because the suites differed, neither snapshot proves a
performance improvement.

Phase 24 must replace these ambiguous records with exact-commit,
equivalent-workload evidence.

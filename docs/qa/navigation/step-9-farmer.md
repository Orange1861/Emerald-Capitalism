# Step 9 ledger: farmer crops, pumpkins, farmland repair, and bread

Step 9 of the foundation-first order in
[`navigation-refactor-implementation.md`](../../plans/navigation-refactor-implementation.md)
(Phase 15, with packages B2 before it and B1 and B4 after it). The farmer's village work runs on the
Brain and `BrainMovementIntent`; the four farmer goals and their `MovementRequestManager` calls are
deleted. Agent review recorded here is a self-review.

**Status: built and checked by tests; the developer's in-game check (M9.1) is BLOCKED (developer).**
Nothing in this ledger claims the step is done until that check passes.

## What changed

Package lines. Each is its own commit or part of one, in this order:

- **B2, farm queue split (`a8a209b4`, done).** `VillageFarmWork` owns the repair and mature-crop
  queues, the chunk-aligned work cells, the farmer roster, the cell leases and position claims, and
  the dispatch pass. `VillageRecord` keeps its persisted fields and forwards every public farm
  method. Committed alone; the existing tests ran unchanged.
- **Generic work-item schema (`dc9c9021`, done).** `WorkItem` (kind and packed position) and
  `WorkItemInventory` in `core`, with `WorkItemTest`. No production caller until step 9 proper.
- **Phase 15 (a), crops and farmland repair (`b22ac661`, done in code).**
- **Phase 15 (b), pumpkins and bread (`516f9a8e`, done in code).**
- **B1, the job guide (`c36b22e2`, done).** `docs/adding-a-villager-job.md` gains the farmer worked
  example, the vanilla-yield rule, instant behaviors, village work items (section 5a), and four
  test notes that cost time in this step.
- **B4, repeat capture (pending).** It needs the developer's world and the developer's machine; see
  "Known limits".

What the code does now:

- `entity/ai/FarmerWorkBehavior` is one `Behavior<Villager>` in the farmer's WORK package at priority
  1, ahead of vanilla's job-site walker and gate. It works three kinds of item, each as one task of
  `TaskLifecycle`: harvest and replant a mature crop, restore trampled farmland, and harvest an
  attached pumpkin. It claims the exact item in the village `ClaimLedger` (village, FARMER, kind,
  target, owner, generation), publishes the walk through `BrainMovementIntent`, acts on arrival after
  revalidating the block, and takes the next item of its leased cell.
- Vanilla farming (`HarvestFarmland`, `UseBonemeal`) and the job-site walker stay in the package. The
  behavior yields while vanilla is working at the job site, so vanilla keeps the farmer's local work.
- `entity/ai/FarmerBreadBehavior` (WORK, priority 3) turns each complete set of three wheat into
  bread when the inventory has room. It is instant, needs no route, and checks every 20 ticks.
- Dispatch offers a work cell by the distance from the farmer's job site (or the cell), with no limit
  on where the farmer stands. It no longer calls `VillagerNavigationTargets.findReachableTarget`.
- Attached pumpkins are transient village work. A stem-growth event queues the pumpkin its stem now
  faces, and a sweep of one loaded chunk per village per pass finds pumpkins that grew while unloaded
  or were placed by a structure. Duplicates collapse to one item; each is revalidated before it is
  taken. A pumpkin with no attached stem is never work. The sweep is timed as `PUMPKIN_SEARCH`.
- The harvest goes into the villager inventory with `destroyBlock` and no loot; there is no second
  pricing path.
- Deleted: `HarvestQueuedCropGoal`, `ReplenishFarmlandGoal`, `HarvestPumpkinGoal`,
  `FarmerBreadConversionGoal`, and the farmer goal injection in `VillageRegistryEvents`.
- Scenes `farmer_crops`, `farmer_pumpkins`, and `farmer_mixed_work` in `/ecapscenario` and the
  standing check, each with an interrupted variant for the mixed scene and the crop scene.

## Behavior that differs from before

- **No 32-block limit.** Work anywhere in the village is handed out by job-site distance. Before,
  work more than 32 blocks from every farmer's current position waited until one wandered near.
- **Farmer work runs only in WORK hours.** The goals ran at any time of day, including at night and
  during meet and idle hours. The behaviors run in the WORK package, so a farmer harvests, repairs,
  collects pumpkins, and bakes between vanilla's work hours.
- **Pumpkin search is village-wide, not a 16-block cube around the farmer.** The village finds
  pumpkins and hands them to a farmer; a farmer far from the pumpkin walks to it.
- **Standing place.** A pumpkin is approached from an open neighbor block. If no neighbor can be
  stood on, the route ends within two blocks of the pumpkin, as the old goal did.
- **Failure handling.** An item that cannot be reached is held back for 100 ticks and the farmer
  takes another. A full inventory gives the pumpkin back with no hold.
- **Bread no longer needs a goal slot.** The recipe, the three-to-one ratio, and the capacity check
  are unchanged. A leftover of one or two wheat stays.
- **Stem-growth event.** The previous event code only looked at the stem before it grew. NeoForge
  posts the event with the live block, so a stem that has just grown fruit is already attached and
  faces its pumpkin; the handler now reads it that way. A test grows a real stem to prove it.

## Requirement ledger

Test names are in `FarmerWorkBehaviorGameTests`, `FarmerPumpkinGameTests`,
`FarmerBankEmploymentGameTests`, `FarmerWorkPhase8GameTests`, `FarmlandGameTests`,
`BankGameplayGameTests`, `VillagerGoalBehaviorGameTests`, `VillagerNavigationRegressionGameTests`,
`MovementRequestManagerRegressionGameTests`, and `ScenarioRunnerGameTests`. "Component" tests drive
one behavior directly; "natural" tests let the ordinary Brain do the whole job.

| ID | Requirement | Automated evidence | Negative case | Status |
| --- | --- | --- | --- | --- |
| F9.1 | B2: the farm queue split changes no behavior. | The existing farm tests ran unchanged on `a8a209b4`. | None added. | PASS (automated) |
| F9.2 | The work-item schema names exact items and dedupes them. | `WorkItemTest` (core). | See the test. | PASS (automated) |
| F9.3 | A farmer harvests and replants a mature crop through the Brain. | `queuedMatureCropUsesRealFarmerJourney`, `normalVillagerAiHarvestsQueuedCropAtAbsolutePosition`, `farmerCropSceneHarvestsReplantsAndRepairs` (natural) | `queuedCropHarvestWithoutSeedsDoesNotReplant` | PASS (automated) |
| F9.4 | A farmer restores queued trampled farmland through the Brain. | `farmerBrainRepairsQueuedFarmlandAfterARealJourney` (natural), the crop scene | The interruption tests of F9.7 use a repair item. | PASS (automated) |
| F9.5 | Work more than 32 blocks from every farmer, inside the village, is done. | `farmerWorkInsideTheVillageIsStartedFromAnyDistance` (component, 90 blocks); `aFieldBeyondThirtyTwoBlocksOfEveryFarmerIsWorkedByTheBrain` (natural, 44 blocks, force-loaded strip) | The architecture manifest lists no `findReachableTarget` caller in the farmer code. | PASS (automated) |
| F9.6 | Claims are ledger-backed, by owner and generation. | `aFarmerWorkClaimIsLedgerBackedAndAStaleClaimReleasesNothing` | A stale claim releases nothing; `aSecondFarmerCannotClaimWorkInAnotherFarmersCell`. | PASS (automated) |
| F9.7 | Interruptions end the task and give the item back. | `panicEnds…`, `sleepEnds…`, `tradingEnds…`, `losingTheProfessionEnds…`, `unloadingTheVillageEnds…`, `removingTheFarmerEnds…FarmerWorkAndGivesTheItemBack` | Each asserts the typed reason, no claim, no lease, the item still queued, and no walk target left. | PASS (automated) |
| F9.8 | Bank employment excludes farmer work and gives it back. | `acquiringBankEmploymentStopsRunningFarmerWorkAndGivesTheItemBack`, `aFarmerWhoLeavesBankEmploymentStartsFarmerWorkAgain`, and the four earlier roster and lease tests | An employee alone in the village is never leased work. | PASS (automated) |
| F9.9 | A naturally grown attached pumpkin becomes one exact item and is harvested into the inventory. | `aGrownStemQueuesItsPumpkinAndTheFarmerBrainHarvestsItIntoItsInventory` (natural; a real stem grown by random ticks), `normalVillagerAiHarvestsPumpkinAtAbsolutePosition` | One pumpkin is queued once. | PASS (automated) |
| F9.10 | Discovery dedupes, revalidates, and rejects loose pumpkins. | `discoveryQueuesAttachedPumpkinsOnceRevalidatesThemAndIgnoresLooseOnes`; scene check `loose` | A second sweep queues nothing; a removed stem drops the item. | PASS (automated) |
| F9.11 | Pumpkin work goes only to non-bank-employee farmers. | `aBankEmployeeFarmerIsNeverGivenAttachedPumpkinWork` | The employee gets none while the ordinary farmer does. | PASS (automated) |
| F9.12 | A full inventory is given no pumpkin and gives one back without a hold. | `aFarmerWithNoRoomIsNotGivenPumpkinWork`, `aPumpkinTaskClaimsTheExactItemAndAFullInventoryGivesItBackWithNoRetryHold` | The same farmer starts again after 40 ticks. | PASS (automated) |
| F9.13 | An unreachable pumpkin does not block a farther one. | `anEnclosedPumpkinDoesNotStopTheFarmerHarvestingAFartherOne` (natural) | The enclosed pumpkin is left standing. | PASS (automated) |
| F9.14 | Bread: three wheat make one bread, by capacity, in WORK. | `farmerConvertsOwnWheatIntoBread` (component), `farmerConvertsOwnWheatThroughTheRealBrain` (natural) | The remainder of two stays; a second start finds nothing. | PASS (automated) |
| F9.15 | The four goals are gone and no other package changed. | `packageContentsAreExactAndConstructionDoesNotDuplicate` (farmer WORK package of ten), `farmerWorkPackageHoldsTheFarmerWorkBehavior`, `farmerWorkBehaviorIsAbsentFromNonFarmerWorkPackages`; `verifyNavigationArchitecture` | No farmer goal registration is counted. | PASS (automated) |
| F9.16 | Scenes are in the standing check. | `farmerCropSceneHarvestsReplantsAndRepairs`, `interruptedFarmerCropSceneIsStillFinished`, `farmerPumpkinSceneHarvestsAttachedPumpkinsAndBakesBread`, `farmerMixedWorkSceneFinishesEveryKindOfWork`, `interruptedFarmerMixedWorkSceneIsStillFinished` | Each checkpoint fails after its limit; `loose` fails if the stemless pumpkin is taken. | PASS (automated) |
| F9.17 | A boat escape preempts a pumpkin journey and the work resumes. | `boatEscapePreemptsAndThenResumesARealPumpkinWorkJourney` (rewritten for the Brain) | The boat target does not outlive the boat. | PASS (automated) |
| F9.18 | B1: the job guide records what this step needed. | `docs/adding-a-villager-job.md` | Not applicable. | PASS (documented) |
| M9.1 | The developer runs the three farmer scenes in game. | None; only the developer can pass this. | Not applicable. | BLOCKED (developer) |
| B4 | Repeat capture of the performance baseline. | None. | Not applicable. | PENDING (developer's world) |

## Differences from the plan text

- **`HarvestPumpkinGoal`'s ladder tests.** Five natural ladder tests used the pumpkin goal as their
  work. They now use the farmer behavior with a registered village. Three of them are baseline
  failures (ladders belong to step 11) and stay failures, with changed failure text in places; the
  other two pass, except that the ascending-ladder test failed once on 1.21.4 in one of five runs
  and passed in the rest.
- **`inaccessiblePumpkinCooldownAllowsFartherTargetAndExpires` is replaced** by
  `anEnclosedPumpkinDoesNotStopTheFarmerHarvestingAFartherOne`. The old test drove goal-private
  cooldown fields; the new one proves the behavior (a farther pumpkin is taken) in a natural run.
  The expiry half of the old test is not repeated; the hold uses the same failure table as crops.
- **The farmer's vanilla work gate was kept.** The plan text allowed removing it for farmers. It is
  kept so that vanilla's own farming and bonemeal keep working; the village work behavior yields to it.
- **No separate bread scene.** Bread is checked in the pumpkin and mixed scenes, where it follows
  real harvests.

## Known limits

- **Ladders.** A farmer's pumpkin on another level needs the step 11 ladder work. Natural ladder
  tests that fail in the baseline still fail; the farmer behavior has no ladder code of its own.
- **Vanilla yield window.** While vanilla is working at the job site, village work waits. Vanilla's
  work near the composter is short, and the natural tests start village work promptly, but nothing
  bounds the delay if a farmer keeps finding vanilla work.
- **One cell lease per farmer.** A farmer works one chunk-aligned cell at a time; work in other cells
  waits for the lease to end or another farmer.
- **Pumpkin discovery rate.** One chunk per village per pass, so a village covering many chunks finds
  an unloaded-growth pumpkin only after a full cycle; stem growth in loaded chunks is immediate.
- **B4.** The repeat capture of the performance line needs the developer's world and is recorded as
  pending, not skipped.

## Recorded results

Run on the local machine at commit `c36b22e2` (the CI matrix of `.github/workflows/build.yml`, then
`tools/validate_phase1_evidence.py`). GitHub CI has not run: nothing was pushed.

- `verifyPortSetup`, `test verifyRegressionCoverage`, `:1.21.1:compileJava`, `:1.21.4:compileJava`,
  `build` and `git diff --check`: exit 0.
- `:1.21.1:runGameTestServer` and `:1.21.4:runGameTestServer`: 429 discovered, 427 executed on each.
  The five known baseline failures fail on both versions (three ladder tests of phase 14, the mayor
  test of phase 18, the bank-state test of phase 19). No farmer test fails.
- `gradle/navigation-regression-baseline.json` now records 429 discovered, 427 executed and the new
  identity hash (both versions share it). The five expected failures are unchanged.
- The validator still reports the intermittent ladder tests below on some runs, so a clean report
  depends on the draw of those tests. They are not farmer-specific.

Intermittent, not diagnosed, all in the ladder or full-village family (phase 14 owns the ladder
mechanics): `normalvillageraiascendsladderandcompletesupperwork` (the farmer climbs, never records an
active dismount; seen on 1.21.4 twice and 1.21.1 once, passes on most runs),
`normalvillagerunloadreloadreleasesladderclaim` (1.21.4 audit run once),
`normalvillagerblockedtopexitcancelsandreplanswithoutcollision` (baseline test; it sometimes passes,
which the validator flags), and, once each on 1.21.4, `queuedmaturecropusesrealfarmerjourney` and
the REST package of `mixedvillagekeepsvanillaworkmeetrestpanicandtrade`. Entity removal already
releases a farmer's lease and claims (`VillagerSessionCleanup`), so the unload/reload failure is
not a missing release.

The gametest runs rewrite `config/emeraldcapitalism-common.toml` and `config/fml.toml`. Both are
left uncommitted on purpose, and the generated `world/` directory was wiped.

## Developer run sheet for M9.1

1. `.\gradlew :1.21.1:runClient`; a creative superflat world with cheats, difficulty Easy or higher.
   Stand in an open spot outside any village. Load one scene at a time.
2. For each scene: `/ecapscenario load <id>`, `/ecapscenario start`, watch, then
   `/ecapscenario result`, then `/ecapscenario reset`. `/ecapscenario inspect` shows the farmer's task,
   seeds, wheat, bread, pumpkins, and the walk-target owner.
3. `farmer_crops`: six mature wheat and three trampled farmland tiles lie in the far corner of the pen
   from the composter. Expect `midway`, `harvested`, `replanted`, `repaired`, and `drained` PASS.
   Failure signs: the farmer standing at the composter while crops wait, walking in circles, or
   leaving a crop unharvested. Then `action panic` (a pillager appears) and `action calm`: the farmer
   must flee, then finish the field.
4. `farmer_pumpkins`: three pumpkins with attached stems, one stemless pumpkin, and nine wheat in the
   farmer's pack. Expect `pumpkins`, `bread`, `loose`, and `drained` PASS: the farmer collects the
   three pumpkins, bakes three bread, and never touches the stemless pumpkin.
5. `farmer_mixed_work`: all of the above at once. Expect every checkpoint PASS, with the farmer taking
   one item after another and no two farmers (there is one) ever sharing an item.
6. In a normal world, with a real village and a farmer: plant a pumpkin stem on farmland and wait.
   When it grows fruit, the farmer should walk to it and carry the pumpkin; a carved pumpkin or a
   pumpkin you placed should be left alone. Put a farmer more than 32 blocks from a mature field and
   confirm it still goes to the field in work hours.
7. Make a farmer a bank employee (put it at a bank's job): it must stop village farm work at once.
   Take it out again and it must return to the work.

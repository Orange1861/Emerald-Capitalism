# Step 6 ledger: lumberjack on the Brain

**Complete (developer decision, 2026-11-28).** The developer marked steps 5 and 6 complete. Rows
below keep the status the evidence supports. No result records an in-game check of the changes made
after the developer's check (the task lifecycle, inventory room, tree chaining, and bank rules). The
scenario scenes listed as missing below were built in step 7. Text that calls the gate open, or the
code uncompiled, is history.

Step 6 of the foundation-first order in
[`navigation-refactor-implementation.md`](../../plans/navigation-refactor-implementation.md)
delivers Phase 17: the lumberjack's whole job as one Brain-owned task, on the step 5 claim
contract and furnace pool. Its gate closes together with step 5. Agent review recorded here is a
self-review. **Everything below was written without a Gradle build; nothing is compiled or run
yet.** The first run is expected to show compile errors to fix.

## What changed

- `LumberjackWorkBehavior` (package `entity.ai`, so it can use the package-private tree scanner and
  reservations) replaces `LumberjackGoal`, which is deleted, along with its GoalSelector injection in
  `VillageRegistryEvents`. One instance per lumberjack Brain, added to the WORK package at priority 1.
- Composition (`VillagerGoalPackageIntegration`): for a lumberjack the package drops vanilla's
  job-site strolling gate and `SetWalkTargetFromBlockMemory` (the pull back to the job site, which
  would drag a working lumberjack home), keeps `WorkAtPoi`, and adds the behavior. The behavior starts
  only while `WALK_TARGET` is absent, publishes every journey through `BrainMovementIntent`, never
  creates a path, waits while another behavior owns the walk target, and yields if its own target is
  replaced. It returns to the sawmill itself when it has nothing else to do.
- Stages in one task: job-site return, tree search and selection (local probe, sapling hints, resumable
  scan), travel, consecutive log work, drops, leaf clearing, replanting, and furnace production.
  The single `failed` flag is replaced by named outcomes (`NO_REACHABLE_TREE`, `JOB_SITE_UNREACHABLE`,
  `PRODUCTION_BLOCKED`). A full inventory stops log breaking, so nothing spills.
- Furnaces come only from the village's `FurnacePool` (step 5). The 33 x 33 x 13 box scan is gone.
  A lumberjack asks every 100 ticks, only with a full batch of quota logs and fuel; a refusal keeps it
  cutting and queues it. After a grant it loads the batch (up to eight logs with one charcoal as fuel,
  or the one-log seed batch with four planks), leaves, and returns at a stage boundary to collect. The
  claim is released only when the furnace is verified empty or holds only items the pool did not place.
  Foreign items are never loaded over or taken. A saved `charcoal_furnace` is restored as a claim.
  The waiting quota stops at two batches; a village with no pool furnace accrues none and, once its
  pool has been read, owes none.
- Tests: `LumberjackGameTests` is rewritten as natural-AI tests (the old tests built and ticked the
  goal by hand); the `BankGameplayGameTests` lumberjack delivery test no longer injects the goal.
  `gradle/navigation-architecture.json` follows the rename and drops the deleted goal's caller entries.

## Not done in Step 6, and why

- **The scenario scenes** (`lumberjack_small_tree`, `lumberjack_tall_tree`, `lumberjack_shared_furnace`)
  are not built. The developer checked the behavior in an ordinary world instead. The standing-check
  additions belong to step 7.
- **Coverage gaps:** the two-batch quota cap and charcoal removed from a furnace output are tested in
  core only; the save and reload test saves and loads the villager, not the server; no game test has a
  bank refusing to buy from a full lumberjack.

Changed on 2026-11-28 after the developer's in-game check: the behavior runs its jobs through the
shared `TaskLifecycle`; a tree is taken only with room for all its logs outside the food slots; and
the bank visit never starts while a tree is claimed. If the room is lost partway through a tree (the
slots are filled by something else), the tree task is suspended, its claim is given up, and the
lumberjack visits the bank or waits at its sawmill, then claims the same tree again. Room was before
this counted in the food slots too, where logs are refused and fell on the ground.

Also added on 2026-11-28, from the developer's in-game run: neighbouring trees of one chunk are cut
in turn before the walk home (searched within eight blocks of the finished tree's height), and the
daily bank visit needs a full batch to sell or bread to buy.

Changed again on 2026-11-28, after lumberjacks queued for one furnace stopped selling: the quota
never grows past two batches, a bank visit holds back only the next batch (plus a fuel log when
there is no charcoal), and the last charcoal is never sold.

Done since the first pass: tree claims are on the village `ClaimLedger` (`LumberjackTreeClaims`),
sapling spots are saved on the village record and any lumberjack of the village may harvest them, and a
tree inside another village is left alone.

## Requirement ledger (summary)

| ID | Requirement (Phase 17) | Status |
| --- | --- | --- |
| P17.1 | Job-site travel, tree travel, consecutive log work, drops, furnace travel, replanting as stages of one Brain-owned task. | PASS (automated, 1.21.1) |
| P17.2 | The selected tree survives arrival at one log. | PASS (automated, 1.21.1: felling, tall, ten-block, two-lumberjack tests) |
| P17.3 | Furnaces are a village-scoped shared pool, never derived from the lumberjack count. | PASS (automated, 1.21.1: load and collect through the pool) |
| P17.4 | Bounded backoff instead of repeated pathing to an unavailable furnace. | PASS (automated: an unreachable furnace is not loaded and tree work continues) |
| P17.5 | Named interruption, invalid-tree, inventory-full, and production-blocked outcomes. | PASS (automated: interruption, changed tree, full inventory, furnace cases) |
| P17.6 | Natural lumberjack journey with no hand-ticked goal. | PASS (automated, 1.21.1) |
| P17.7 | Cases: fewer furnaces than lumberjacks, none, removed while claimed, contention, cross-village. | PASS (automated: no furnace, two furnaces for one lumberjack, one for two, removed while claimed, another village) |
| P17.8 | Panic, sleep, invalid tree, unreachable upper logs, two lumberjacks, save/reload, unload. | PASS (automated: panic, rest, raid, sleep, trade, unload, profession change, death, changed tree, full inventory, save and load of the villager, two lumberjacks, tall trees) |
| P17.9 | Amendment: no player furnace ever loaded or emptied; quota cap; no-furnace village delivers every log; sapling ownership on the village; no felling inside another village. | PASS (automated: foreign furnace, no furnace, village saplings, other village; quota cap in core only) |
| M6.1 | Developer observes `lumberjack_small_tree`, `lumberjack_tall_tree`, the panic reset, and `lumberjack_shared_furnace`. | PASS for the build the developer checked (2026-11-28); the lifecycle and inventory-room changes made afterwards need a new check |

## What the developer must run

```powershell
$env:GRADLE_OPTS='-Djava.net.preferIPv4Stack=true'; .\gradlew.bat compileJava verifyNavigationArchitecture verifyRegressionCoverage :core:test --no-daemon --no-configuration-cache --console=plain
```

Send the compile errors back. Then `.\gradlew.bat runGameTestServer --no-daemon --no-configuration-cache --console=plain`.

## In-game check once it compiles

1. `.\gradlew :1.21.1:runClient`. In a village with a lumberjack and trees, at work hours the lumberjack
   should walk to a tree, fell it log by log without wandering off after one log, collect the drops, and
   replant. Failure signs: it cuts one log and walks away; it stands at the sawmill and does nothing; it
   walks to the sawmill while a tree is half cut.
2. With a lumbermill furnace (a furnace inside the lumbermill building) and enough logs, it should load
   the furnace, go back to cutting, and return to collect charcoal. A furnace you filled yourself must
   never be loaded or emptied.
3. Panic: spawn a pillager near it. It should run; afterwards it goes back to its tree.

## Recorded results (2026-11-18, developer run, 1.21.1)

Compile passed. The first game-test run failed every tree-cutting lumberjack test; the debug lines showed vanilla's job-site walker still running (it is an anonymous `OneShot`, so removing it by class matched nothing and the package test passed vacuously) and a saved-furnace restore restarting the collect trip every other tick. Both were fixed (the walker is now removed by its priority-2 place in the package; the restore runs only when no claim exists). After that all lumberjack tests pass: felling and replanting, tall and ten-block trees, two lumberjacks, trees left alone, a shared furnace loaded and collected, a foreign furnace untouched, a no-furnace village owing no charcoal, and the package and Brain-only guards. The run showed 6 failures: the five baseline ones and `panicstopsthebankerwalkingtoworkandworkresumes`, a step 4 banker test that also failed once on 1.21.4 earlier. It is not in lumberjack code and looks flaky; it is not yet diagnosed.

## Recorded results (2026-11-18 evening, developer run, 1.21.1)

All 331 executed GameTests ran with exactly the five baseline failures. The remaining fixes after the first passing run were all test setup: furnace tests moved to their own batch (tests in one batch run side by side and a lumberjack searches 24 blocks, so it walked toward a neighbouring test's tree), each interruption test given its own batch, and the walk target cleared before each Brain tick when resuming with the AI off. The mixed-village and banker panic tests that failed in some earlier runs passed in this one; they remain intermittent and are not lumberjack code.

## Recorded results (2026-11-28, agent run of the uncommitted tree on 293a0bcb)

`:core:test` and `:1.21.1:test` pass, as do `verifyNavigationArchitecture` and
`verifyRegressionCoverage` (three expected reference counts in
`gradle/navigation-architecture.json` were out of date and are corrected). On both 1.21.1 and 1.21.4,
370 GameTests ran and exactly the five baseline tests failed. Before this run three more tests failed
on 1.21.4, on the committed code as well, and their setups were fixed:
`lumberjackCutsABranchAttachedOnlyAtACorner` and `normalFarmerHarvestsAndReplantsMatureWheat` ran
into the barrier ceiling that 1.21.4 puts three blocks up, and
`bankVisitYieldsToANewWorkstationAndResumes` laid no floor. Some banker panic tests failed in earlier
1.21.4 runs and passed in this one; they remain intermittent.

The new tests found one fault: logs removed from a furnace before smelting were owed again at only 80
percent. They are now owed in full. The developer reported on 2026-11-28 that the in-game checks look
good (M6.1). The report named no version, so no 1.21.4 manual check is recorded.

## Recorded results (2026-11-28, second agent run, with the lifecycle and inventory-room changes)

`:core:test`, `:1.21.1:test`, `verifyNavigationArchitecture` and `verifyRegressionCoverage` pass.
373 GameTests ran. On 1.21.4 and on a second 1.21.1 run exactly the five baseline tests failed. The
first 1.21.1 run also failed `panicStopsTheBankerAtTheWorksideAndWorkResumes`, an intermittent banker
test that passed when run again. New cases: a tree is not started without room for all its logs, a
partly cut tree is finished after trading suspends it, and a lumberjack with every slot used but
room for logs finishes its tree before the bank visit.

## Recorded results (2026-11-28, third agent run, with tree chaining and the daily-visit rule)

`:core:test`, `:1.21.1:test`, `verifyNavigationArchitecture` and `verifyRegressionCoverage` pass.
375 GameTests ran. On 1.21.4 and on the third 1.21.1 run exactly the five baseline tests failed. The
first two 1.21.1 runs each failed one further intermittent test (the mixed-village scene, then
`panicStopsTheBankerWalkingToWorkAndWorkResumes`); neither failed twice. New cases: a neighbouring
tree in the chunk is cut before the walk home, and a daily visit needs a batch to sell. These changes
have not been checked in game.

## After the in-game check (2026-12-01): lumberjack stalled at a building corner

A lumberjack whose sawmill had no complete route to any standing spot walked a partial route to
the nearest wall corner and, after twenty failed journeys, kept retrying the walk home forever
(`returningToJobSite` was never cleared), so it never searched for trees. After twenty failures it
now gives up the return, leaves the sawmill alone for 1,200 ticks, and searches for trees at once.
Test: `aLumberjackWhoCannotReachItsSawmillGivesUpTheReturnAndCutsTrees` (a sawmill walled in by
stone; it failed before the change). Work reach is distance only; no job requires line of sight to
its job site.

Line of sight to the sawmill (2026-12-01): a lumberjack counts as at its sawmill only within work
reach and with an unobstructed line from its eyes to the block, and the walk home picks standing
spots with that line. Logs are not covered: a trunk blocks the view to the log above it. Test:
`aLumberjackBehindAWallFromItsSawmillWalksToWhereItSeesIt`. Other jobs are unchanged.

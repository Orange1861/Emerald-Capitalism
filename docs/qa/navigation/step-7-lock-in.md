# Step 7 ledger: lock in

Step 7 of the foundation-first order in
[`navigation-refactor-implementation.md`](../../plans/navigation-refactor-implementation.md):
the banker and lumberjack scenes join the standing check, the job recipe is written (package B1),
and Stage 2 is re-estimated. Agent review recorded here is a self-review.

Steps 5 and 6 gates were still open when this step started. The developer marked both complete on
2026-11-28.

**Complete (developer decision, 2026-12-01).** The developer ran the banker and lumberjack scenes in game,
including the tall tree, and they passed. The step is marked complete.

## What changed

- `scenario/Scenario` is the interface `ScenarioRunner` drives. `scenario/PenScene` is the shared
  frame of the job scenes: a 20x20 glass pen that is its own village, held villagers, timed
  checkpoints judged from the world, rule violations, and cleanup.
- Four scenes, loaded by `/ecapscenario load <id>` and run by `ScenarioRunnerGameTests`:
  `banker_work`, `lumberjack_small_tree`, `lumberjack_tall_tree`, `lumberjack_shared_furnace`.
  The tall tree is a large oak: an 8-log trunk and four limbs of 2 to 3 logs that leave it at
  different heights and run east, west, south and north. The tree stands more than 14 blocks from the
  sawmill on one axis, because the lumberjack never cuts logs inside that radius of its job site.
- `reset` also removes the scene's bank link, lumbermill footprint, and dropped items, and
  restores the `mobGriefing` rule it turned on.
- [`docs/adding-a-villager-job.md`](../../adding-a-villager-job.md) is the recipe.
- The plan holds the Stage 2 re-estimate.

## Requirement ledger

| ID | Requirement | Automated evidence | Negative case | Status |
| --- | --- | --- | --- | --- |
| L7.1 | A banker scene is in the standing check. | `bankerSceneTakesTheJobHoldsItAndRests`: an unemployed villager takes the job unaided, holds the work side, panics, returns, sleeps. | Each checkpoint fails after its limit. | PASS (automated) |
| L7.2 | Lumberjack small and tall tree scenes are in the standing check. | `smallTreeScene...`, `tallTreeScene...`, `interruptedTreeSceneIsStillFinished` (panic at half height). | Going home with logs standing fails `felled`; no test provokes this. | PASS (automated) |
| L7.3 | A shared furnace scene is in the standing check. | `sharedFurnaceSceneServesEveryLumberjack`, `sharedFurnaceSceneRecoversFromARemovedFurnace`. | A second holder fails `claimed`; no test provokes this. | PASS (automated) |
| L7.4 | The job recipe exists. | Review only. | Not applicable. | Written; the developer has not reviewed it |
| L7.5 | Stage 2 is re-estimated. | Review only. | Not applicable. | Written; the developer has not reviewed it |
| M7.1 | The developer runs the scenes in game. | None; only the developer can pass this. | Not applicable. | PASS (developer, 2026-12-01) |

The scenes do not build everything the Phase 10, 17, and 19 manual texts describe: no labelled
markers, no behavior start and stop counts (`inspect` lists running behaviors and the task stage),
no obstruct action (only furnace removal), and no `banker_shared_and_separate_banks` scene, which
belongs with inventory-bank visits in step 13.

## Recorded results (2026-11-28, agent run)

`:core:test`, `:1.21.1:test`, `verifyNavigationArchitecture`, and `verifyRegressionCoverage`
passed. The last GameTest run had 383 tests per target and every new scene passed on both.

- Both targets failed the five baseline tests.
- 1.21.1 also failed `panicstopsthebankerattheworksideandworkresumes`.
- 1.21.4 also failed `panicstopsthebankerwalkingtoworkandworkresumes` and
  `mixedvillagekeepsvanillaworkmeetrestpanicandtrade` (the farmer claimed no bed before the rest
  checkpoint timed out).

All three had failed intermittently in earlier runs of this branch. Their causes are not diagnosed,
and two of them are in the standing check or the banker's tests.

`gradle/navigation-regression-baseline.json` was regenerated the same day from a local run of the
CI tasks: 385 discovered and 383 executed tests per target, and only the five baseline failures. Two
1.21.4 expected failures that now pass were removed (`normalfarmerharvestsandreplantsmaturewheat`
and `unemployedvillagerreachesthebankworksideandbecomesabankerunaided`). The validator then reported
only that `verify-port-setup` and `build` failed: `verifySharedSourceLayout` rejected three committed
1.21.4 resource files that were not allowlisted overrides. They are now listed in
`gradle/porting-overrides.json`.

A second run of all CI tasks passed every task that must exit 0, including `verify-port-setup` and
`build`. The validator still failed on two intermittent tests, which are not in the baseline:
`twobankersholdtheirownbanksworksides` (1.21.1, mixin audit) and
`panicstopsthebankerwalkingtoworkandworkresumes` (1.21.4, GameTest).

Both, and `panicstopsthebankerattheworksideandworkresumes`, were then traced to test setup and
fixed. The fleeing banker could leave the pillager's sensing range and calm down, so the pillager now
follows it. A test banker could stroll out of its village before its work schedule applied, so test
bankers now start in the work activity. A third run of all CI tasks then passed the validator with no
errors: both targets failed only the five baseline tests. Separately, one run during diagnosis saw
`starvingvillagerbegsandreceivesfood` fail once on 1.21.1; it is not diagnosed.

## Developer run sheet for M7.1

1. `.\gradlew :1.21.1:runClient`; a creative superflat world with cheats, difficulty Easy or
   higher. Stand in an open spot outside any village. Load one scene at a time.
2. For each scene: `/ecapscenario load <id>`, `/ecapscenario start`, watch in spectator, then
   `/ecapscenario result`, then `/ecapscenario reset`.
3. `banker_work`: wait for `employed` and `work` PASS. Then `action panic`, `action calm`,
   `action rest`, each after the previous one passes. Failure signs: the banker stands away from
   the bank's work side or never returns to it.
4. `lumberjack_small_tree`: wait for `felled`, `logs_kept`, `replanted`. Failure signs: logs left
   standing or on the ground, a walk to the sawmill mid-tree, no sapling.
5. `lumberjack_tall_tree`: once `midway` passes, `action panic`, then `action calm`. The tree must
   still be finished.
6. `lumberjack_shared_furnace`: after `claimed` passes, either watch for `all_batches` (about five
   minutes), or `action remove_furnace`, wait for `removed`, `action restore_furnace`, and wait for
   `recovered`. `result` prints the logs, charcoal, furnace slots, and dropped items.

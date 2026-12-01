# How to add a villager job

Use this for any new mod work a villager does, and for each job moved off the old goal system.
It records what steps 3 to 6 and 8 of the
[navigation plan](plans/navigation-refactor-implementation.md) needed. Update it after every later
step (package B1).

Worked examples: `BankerWorkSideBehavior` (small: walk to one spot and hold it) and
`LumberjackWorkBehavior` (large: claims, stages, furnaces, interruptions). For behavior that is
not a job, see `BegForFoodBehavior` (social, several activities) and `ThreatEscapeBehavior` with
its two subclasses (safety).

## 1. One Brain behavior

- Write one `Behavior<Villager>` that does the whole job. No goal, no tick handler, no static
  scheduler. A job runs on the Brain or the old path, never both.
- `canStillUse` must check its activity (`isActive(Activity.WORK)`). The Brain does not stop a
  running behavior when the activity changes.
- Check profession, adult, not sleeping, not trading.
- Retry after a failure with a delay. Never search every tick.
- Instances are per villager, so fields are that villager's transient state. Persist only what must
  survive a reload, in an attachment or on the village record.

## 2. Place it in the package

- Add it in `VillagerGoalPackageIntegration`, with `addIfMissing` and a named priority constant.
- Vanilla's job-site `RunOne` writes `WALK_TARGET` at any priority. A mod job that holds a position
  removes that gate (`removeJobSiteGate`) and adds plain `WorkAtPoi`.
- A job done away from the job site also removes vanilla's walk-to-job-site `OneShot`.
- Other professions' packages must not change. Update the package-contents test.
- Behavior allowed in several activities gets one instance per package. Each instance takes its
  activity and checks only that one. State they share (such as an attachment) must stop a second
  instance from starting before the first has stopped.
- Safety behavior goes in CORE and runs in every activity.

## 3. Move by publishing intent

- Own a `BrainMovementIntent` with a unique owner id and a journey time limit.
- Call `walkTo`; vanilla `MoveToTargetSink` walks. Never create a path, call `moveTo`, or use
  `MovementRequestManager`.
- Handle `UNREACHABLE`, `TIMED_OUT`, and `REPLACED`. If someone else owns `WALK_TARGET`, wait.
- Arrival is not completion: check the job's own reach rule before acting.
- Call `release` in `stop`. It erases only what this behavior published.
- Give the intent a rank. Jobs use `ORDINARY`. A higher rank is left alone by the legacy movement
  manager, and `mayPublishOver` is false for every lower rank. From lowest: ordinary work, begging,
  boat, plague, hostile player, ranged cover. Check `mayPublishOver` in start and continue
  conditions.
- Behavior that must not lose its target (a countdown, a flight) republishes it every tick. Vanilla
  walking to a potential job site writes every tick too, and boat avoidance, which yields, loses
  to it.
- Start only while `WALK_TARGET` is absent unless the behavior is allowed to interrupt work.

## 4. Stages and interruptions

For a job with more than one step, run each journey as one task of `TaskLifecycle`:

- `start` or `resume`, then advance through claim, move, and interact; `complete` only when the
  work is done.
- Report why it ended with `interrupt(TaskInterruption...)`. The reason decides suspend, abandon,
  or fail; do not keep a separate `failed` flag.
- A resumed task finds its target and claim again. Never trust a saved reference.

## 5. Claims

- Claim anything two villagers could take, through the village's `ClaimLedger` or a pool built on
  it. Key it by village, profession, kind, and target.
- Release on every end that gives the target up. Keep a claim only when the villager's items are
  inside the target, as with a loaded furnace.
- Death, unload, and profession change must hand claims back: add the call to
  `VillagerSessionCleanup` or `VillageRecord`.
- Never take from or write over a block that holds someone else's items.

## 6. Inventory and shared work

- Check room before starting. The last three slots are food only.
- Say what other jobs must not interrupt. The bank visit, for example, waits while a tree is held
  or a furnace is being loaded.

## 7. Show what the villager is doing

- Implement `VillagerTaskSource`; call `ActiveVillagerTasks.begin` in `start` and `end` in `stop`.
- Add the `VillagerTask` constant and its translation. Add new constants where their priority
  belongs; the ordinal is the network value.

## 8. Cost

- Prefilter scans with `LoadedChunkComposition`, scan only loaded chunks, and budget per tick.
- Time expensive work with `PerformanceTimingCounters`.

## 9. Tests and checks

- Rules without Minecraft types go in `core` with unit tests.
- At least one test in which ordinary AI does the whole job with no help.
- Interruption tests: panic, sleep, trade, profession loss, unload, and death where claims exist.
- Give each test that searches the world its own batch. Test areas sit side by side. On 1.21.4
  they have a barrier ceiling at relative height 3 and may have no floor.
- Inside `succeedWhen` a failed assertion is retried. Record rule violations in `onEachTick`.
- Add a scene: extend `PenScene`, register it in `ScenarioRunner`, and add a GameTest that runs it
  through `ScenarioRunnerGameTests.runJobScene`. The manual and automated scene are the same code.
  An action that needs the player (such as becoming hostile) overrides `performAsPlayer`.
- Scene checkpoints are sampled every 20 ticks. Judge a state that lasts, or remember that it
  happened; do not require a momentary position.
- A component test that drives one behavior over several server ticks calls
  `removeAllBehaviors` after `refreshBrain`, or the villager runs the same behavior by itself.
- A natural test that depends on an activity activates it at spawn. Otherwise the villager starts
  in IDLE and switches a few ticks later.
- Add the tests to `gradle/regression-coverage.json` and the behavior to
  `gradle/navigation-architecture.json`.
- Delete the old goal and its registration in the same step.
- Run `test`, `runGameTestServer` on 1.21.1 and 1.21.4, `verifyNavigationArchitecture`, and
  `verifyRegressionCoverage`. Then ask for the in-game check; only the developer can pass it.

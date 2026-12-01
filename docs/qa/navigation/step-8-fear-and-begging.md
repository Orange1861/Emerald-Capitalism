# Step 8 ledger: fear and begging

Step 8 of the foundation-first order in
[`navigation-refactor-implementation.md`](../../plans/navigation-refactor-implementation.md)
(Phase 21 with package B1): zombie-plague avoidance, hostile-player flee, and begging move off
`MovementRequestManager`. Agent review recorded here is a self-review.

The step 7 developer check (M7.1) was still open when this step was built.

**Complete (developer decision, 2026-12-01).** The developer ran the scenes in game, reported six
passes, and marked the step done. The in-game run also raised two follow-ups that this ledger does
not close: villagers flee faster than vanilla's panic, and a fleeing villager can run into a corner.
Both belong to the flight behaviors changed here; the section "After the in-game check" records
the changes made for them.

## What changed

- The three behaviors publish `WALK_TARGET` through `BrainMovementIntent`; vanilla
  `MoveToTargetSink` walks. Their `MovementRequestManager` calls, inventory entries, and allowlist
  entries are deleted. The manager itself stays until step 15.
- `behavior/ThreatEscapeBehavior` is the shared frame of the two living-threat flights. Detection,
  safe distance, speed, and escape choice stay in each subclass; boat avoidance stays separate.
- Intents have fixed ranks. From lowest: ordinary work, begging, boat, plague, hostile player,
  ranged cover. A lower rank neither starts nor continues over a higher one, and the legacy manager
  does not reclaim a target ranked above ordinary work.
- Begging has one instance in each of the IDLE, MEET, and WORK packages at priority 5.
- Two scene IDs for begging (`begging_reachable`, `begging_unreachable`) and one for fear
  (`villager_fear`), in `/ecapscenario` and the standing check.

## Behavior that differs from before

- **Precedence.** Boat avoidance and ranged cover already used intents, so they beat the plague and
  hostile-player flights, which were legacy requests. Now a hostile player and the plague both
  outrank a boat.
- **No route preflight.** A flight picks a standing position from block collision alone. While
  vanilla reports the target unreachable, the next pick is rotated away from the straight line.
- **A flight keeps its village** from its first threat until it ends.
- **Begging hours.** IDLE, MEET, and WORK; never REST, PANIC, RAID, or PLAY.
- **Countdown.** While counting, the behavior republishes its walk target every tick, and legacy
  work requests wait. Leaving reach or sight still resets the count. A change of activity ends the
  session, and a new one starts from zero.
- **Arrival** now also needs line of sight.
- **Donor** must share the beggar's village (or both be outside every village).
- **Session limit** is 400 ticks. A donor search with no result waits 20 ticks; an unreachable or
  timed-out session waits 200. The 600-tick cooldown still starts only after food moves.

## Requirement ledger

Test names are in `BeggingJourneyGameTests`, `FearIntentGameTests`, and
`ScenarioRunnerGameTests`. "Component" tests drive one behavior directly.

| ID | Requirement | Automated evidence | Negative case | Status |
| --- | --- | --- | --- | --- |
| F8.1 | Plague avoidance walks away with vanilla movement and leaves no intent. | `plagueAvoidanceNaturallyWalksAwayAndLeavesNoIntentBehind` (natural) | `plagueAvoidanceIgnoresDistantThreatsAndTheRotting` | PASS (automated) |
| F8.2 | Hostile-player flee happens only while hostile. | `hostilePlayerFleeNaturallyWalksAwayOnlyWhileHostile` (natural; a server fake player) | Same test: a friendly player is ignored, and forgiveness ends the flight. | PASS (automated) |
| F8.3 | Flights follow a moving threat and erase only their own target. | `plagueFlightFollowsItsThreatAndErasesOnlyItsOwnTarget` (component) | A newer foreign target survives stop. | PASS (automated) |
| F8.4 | Safety flights do not fight each other or legacy work. | `safetyFlightsDoNotFightEachOther` (component) | The lower rank cannot restart; legacy work cannot reclaim. | PASS (automated) |
| F8.5 | Begging works in IDLE, MEET, and WORK, once per cooldown. | `starvingVillagerBegsAndReceivesFood`, `...InIdleHours`, `...InMeetHours` (natural) | `starvingVillagerDoesNotBegInRestHours`; package test: none in core, rest, panic, raid, pre-raid, hide, play. | PASS (automated) |
| F8.6 | Other work cannot reset the countdown. | `competingWorkCannotResetTheBeggingCountdown` (natural AI; the test writes the competing targets and one legacy request) | Same test. | PASS (automated) |
| F8.7 | Only eligible pairs; donor in the same village. | `ineligibleBeggarsAndDonorsAreRefused`, `donorFromAnotherVillageIsRefused` (component) | Donor hunger 9, one item, baby, 17 blocks; fed or stocked beggar; cooldown; with positive controls. | PASS (automated) |
| F8.8 | No payment at a distance or out of sight. | `blockedDonorDoesNotTransferWithoutCompletedMovementLeg` (natural, fence ring) | `donorWithinReachButOutOfSightIsNotPaid` | PASS (automated) |
| F8.9 | Half the donor's food, at most five, most nourishing first. | `donorSharesHalfCappedAtFivePreferringNourishingFood` (component; seven items and twenty items) | No transfer before the countdown; no restart in cooldown. | PASS (automated) |
| F8.10 | Interruptions release the session without cost. | `interruptedBeggingReleasesItsSessionWithoutCooldown` (component): rest, panic, trade, sleep, fed, donor hungry, donor empty, donor removed, boat | Same test. | PASS (automated) |
| F8.11 | Profession loss and removal end a session or flight. | `professionLossAndRemovalEndTheBeggingSession`, `professionLossDropsTheFlightTargetAndTheFlightResumes` (natural) | No cooldown charged and no target left. | PASS (automated). Removal stands in for unload, which ends the entity the same way. |
| F8.12 | Scenes are in the standing check. | `fearSceneFleesEveryThreatAndSettles`, `beggingSceneSharesFoodOnce`, `beggingSceneNeverPaysAcrossTheFence` | Each checkpoint fails after its limit; the unreachable scene records any payment. | PASS (automated) |
| M8.1 | The developer runs the scenes in game. | None; only the developer can pass this. | Not applicable. | PASS (developer, 2026-12-01: six passes) |

Sleep and trade interrupt begging (F8.10). The flights run in every activity by design, so sleep
does not end them. Not covered by a new test: a villager boxed in on every side.

## Differences from the Phase 21 text

- One `villager_fear` scene with `idle`, `work`, and `meet` actions replaces `fear_idle`,
  `fear_work`, and `fear_social`.
- `inspect` shows the active safety intent and threat distances, not a stop reason or scan counts.
- The begging scenes count bread; there are no emeralds in a food transfer.

## Known limits

- Banker and lumberjack work runs at priority 1 and may take `WALK_TARGET` first, so a starving
  worker may beg mainly in IDLE and MEET.
- Boat avoidance still yields to any other writer. While a villager is walking to claim a job site,
  vanilla writes every tick and the boat is not avoided. This predates the step (step 2); the fear
  scene therefore has no job site.
- A farmer's legacy goals wait while a begging or safety intent owns the target.

## Recorded results

Agent run, 2026-11-30, on `40519cf7` plus this uncommitted step.

- The CI tasks in `.github/workflows/build.yml` and `verifyNavigationArchitecture` were run locally.
  `verifyPortSetup`, `test`, `verifyRegressionCoverage`, both compiles, `build`, and
  `git diff --check` passed. Both GameTest runs and both mixin audits failed only the five baseline
  tests. `tools/validate_phase1_evidence.py` reported no errors. GitHub CI has not run.
- `gradle/navigation-regression-baseline.json` was regenerated from that run: 404 discovered and
  402 executed tests per target. The expected failures are unchanged.
- Ten further GameTest runs per target followed the last change to the fear scene. Every step 8
  test passed in all of them. `lumberjackReachesLogsAboveItsHead` failed once on 1.21.1.
- Earlier runs the same day saw `connectorCutsARampIntoASteepBankInFrontOfTheDoor` and
  `mixedVillageKeepsVanillaWorkMeetRestPanicAndTrade` (the librarian claimed no bed) each fail once
  on 1.21.1. Neither these nor the lumberjack failure is diagnosed; none is in the baseline.
- `fearSceneFleesEveryThreatAndSettles` failed intermittently at its boat checkpoint while it was
  being written. A boat spawned 1.5 blocks away could take the villager aboard; it now appears 3
  blocks away.

## After the in-game check (2026-12-01)

- **Run speed.** The flights ran at 1.3 and 1.35, against 0.75 for vanilla's panic and 0.5 to 0.6
  for every walk in the mod. `ai.villagerAI.runSpeedMultiplier` (default 0.75, lowest 0.65) now sets
  the speed of the plague, hostile-player, boat, and ranged-cover flights. The lowest value stays
  above the fastest walk. The global movement-speed multiplier applies on top, as it does to walking.
  Vanilla's own panic mover keeps 0.75.
- **Cornered villagers.** A flight aimed at one spot straight away from the threat. In a corner that
  spot lay behind a wall, and with no safe spot found the villager stood still. A flight now scores
  a fan of directions, ignores a spot with no open straight run to it, and runs back past the threat
  to open ground when nothing ahead is open. It keeps to the side it chose, so it does not switch
  sides every repick. An open straight run is a block check only, not a path, so a route that needs a
  turn is not recognised; with no open run anywhere, the best block-state spot is used as before.
- **Village preference.** The hostile-player flight no longer clamps its aim onto the village's
  bounding box. A spot inside the village scores 3 higher, which is about 3 blocks of distance.
- **Tests.** `everyFlightRunsAtTheConfiguredSpeedAboveWalking`, `corneredFlightPicksOpenGroundBeyondTheThreat`,
  `corneredVillagerNaturallyRunsPastTheThreatToOpenGround`, and a `corner` action in `villager_fear`
  that the standing check runs. Not tested: the village preference, the ranged-cover speed, and a
  villager cornered by a hostile player.

## Developer run sheet for M8.1

1. `.\gradlew :1.21.1:runClient`; a creative superflat world with cheats, difficulty Easy or
   higher. Stand in an open spot outside any village. Load one scene at a time.
2. For each scene: `/ecapscenario load <id>`, `/ecapscenario start`, watch, then
   `/ecapscenario result`, then `/ecapscenario reset`. `/ecapscenario inspect` shows hunger, bread,
   the walk-target owner, and threat distances.
3. `villager_fear`: wait for `ready` PASS. Then:
   - `action boat`: the villager is moved to the middle, a boat appears 3 blocks east of it, and it
     walks away. `boat` passes at 4.5 blocks. A boat touching a villager takes it aboard, which is
     vanilla behavior and not a failure of avoidance.
   - `action plague`: it walks away from the rotting villager. `plague` passes at 6 blocks.
   - `action hostile`, in survival or creative, then walk up to the villager. `hostile` passes when it
     has fled you and is 8 blocks away. Spectators are ignored.
   - `action calm`: your village opinion is restored. `calm` passes once no safety intent remains.
   - Repeat a threat after `action idle`, `action work`, and `action meet`.
   - Failure signs: standing next to a threat, jittering between two directions, ignoring you while
     hostile, or still running after `calm`.
4. `begging_reachable`: do not move either villager. The farmer (starving) walks to the held donor
   (ten bread), waits about a second and a half, and receives five. Expect `tried`, `transferred`,
   `once` PASS. The first attempt can take 30 seconds in a new world (cooldown). Failure signs: food
   thrown from a distance or through a block, a second transfer, or the farmer walking off mid-wait.
   Repeat with `action idle`, `work`, `meet`; after `action rest` the farmer must not ask.
5. `begging_unreachable`: the donor stands inside a fence ring. Expect `tried`, `unpaid`,
   `settled` PASS, the donor still holding ten bread, and the farmer giving up between attempts.
6. In your own world, check that a starving villager still begs and that farmers keep working next
   to one.

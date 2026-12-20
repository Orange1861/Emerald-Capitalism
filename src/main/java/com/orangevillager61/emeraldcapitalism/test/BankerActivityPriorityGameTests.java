package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.behavior.BankerSchedule;
import com.orangevillager61.emeraldcapitalism.behavior.BankerWorkSideBehavior;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.block.BankBlock;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.test.BankerWorkSideGameTests.Site;
import com.orangevillager61.emeraldcapitalism.util.EntityCreation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.schedule.Schedule;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Step 4 (Phase 13) priority tests on the banker: a mod WORK behavior yields to vanilla's panic,
 * raid, rest and trading, stops exactly once with no movement intent left behind, resumes after,
 * and holds its place through the bell hours. Journey tests are natural AI after fixture setup;
 * component tests are labeled.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class BankerActivityPriorityGameTests {

    private static final String BANKER_INTENT = "emeraldcapitalism:banker_work_side";
    private static final long BELL_TIME = 9_200L;
    private static final long REST_TIME = 13_000L;
    private static final int ARRIVAL_LIMIT = 500;
    /** Inside the 15 blocks at which a villager still senses a pillager. */
    private static final double THREAT_LEASH = 12.0D;

    private BankerActivityPriorityGameTests() {
    }

    /** Component: the banker works all day and rests when vanilla villagers do. */
    @GameTest(template = "empty_3x3x3")
    public static void bankerScheduleWorksTheBellHoursAndKeepsTheRest(GameTestHelper helper) {
        Schedule vanilla = Schedule.VILLAGER_DEFAULT;
        for (int time : new int[] {10, 1_999, 2_000, 8_999, 9_000, 9_500, 10_999, 11_000, 11_999}) {
            helper.assertValueEqual(BankerSchedule.SCHEDULE.getActivityAt(time), Activity.WORK,
                    "the banker is not working at day time " + time);
        }
        for (int time : new int[] {12_000, 13_000, 23_000}) {
            helper.assertValueEqual(BankerSchedule.SCHEDULE.getActivityAt(time), vanilla.getActivityAt(time),
                    "banker rest hours differ from vanilla's: day time " + time);
        }
        helper.assertValueEqual(vanilla.getActivityAt(9_500), Activity.MEET,
                "control: vanilla's schedule no longer meets at 9500");
        helper.assertValueEqual(BankerSchedule.SCHEDULE.getActivityAt(9_500), Activity.WORK,
                "the banker is not working at the bell hours");
        helper.succeed();
    }

    /** Natural AI: through the bell hours the banker stays and works instead of walking to the bell. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity_bell", timeoutTicks = 1_400)
    public static void bankerHoldsTheWorkSideThroughTheBellHours(GameTestHelper helper) {
        Run run = new Run(helper, BELL_TIME);
        BankerWorkSideGameTests.installFloor(helper);
        helper.setBlock(new BlockPos(17, 1, 17), Blocks.BELL.defaultBlockState());
        Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(3, 1, 3), 0, 19);
        // Fixture: the village's meeting point, which would pull an ordinary villager to the bell.
        site.banker().getBrain().setMemory(MemoryModuleType.MEETING_POINT,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(17, 1, 17))));
        // The hold is judged once the banker has been working at the work side for 40 ticks in a row.
        int[] steady = {0};
        until(run, ARRIVAL_LIMIT, () -> {
            boolean working = atWorkSide(helper, site) && site.banker().getBrain().isActive(Activity.WORK);
            steady[0] = working ? steady[0] + 1 : 0;
            return steady[0] >= 40;
        }, "the banker did not settle at the work side as a worker",
                () -> during(run, 300, () -> {
                    if (!atWorkSide(helper, site)) {
                        return "the banker left the work side at the bell hours: " + site.banker().position();
                    }
                    if (site.banker().getBrain().isActive(Activity.MEET)) {
                        return "the banker was in the MEET activity";
                    }
                    return null;
                }, run::succeed));
    }

    /** Natural AI: panic while the banker is walking to the work side. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity_panic_walking", timeoutTicks = 1_500)
    public static void panicStopsTheBankerWalkingToWorkAndWorkResumes(GameTestHelper helper) {
        panicScenario(helper, false);
    }

    /** Natural AI: panic while the banker is standing at the work side. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity_panic_at_side", timeoutTicks = 1_500)
    public static void panicStopsTheBankerAtTheWorkSideAndWorkResumes(GameTestHelper helper) {
        panicScenario(helper, true);
    }

    private static void panicScenario(GameTestHelper helper, boolean atWorkSide) {
        Run run = new Run(helper, BankerWorkSideGameTests.WORK_DAY_TIME);
        if (helper.getLevel().getDifficulty() == Difficulty.PEACEFUL) {
            run.fail("panic needs difficulty easy or higher");
            return;
        }
        BankerWorkSideGameTests.installFloor(helper);
        Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(3, 1, 3), 0, 19);
        Runnable threat = () -> {
            Pillager pillager = EntityCreation.create(EntityType.PILLAGER, helper.getLevel());
            Villager banker = site.banker();
            pillager.moveTo(banker.getX() + 3.0D, banker.getY(), banker.getZ(), 0.0F, 0.0F);
            // Held and harmless: the banker reacts to it being there.
            pillager.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            pillager.setNoAi(true);
            pillager.setInvulnerable(true);
            pillager.setPersistenceRequired();
            helper.getLevel().addFreshEntity(pillager);
            until(run, 200, () -> banker.getBrain().isActive(Activity.PANIC),
                    "the banker did not panic at the hostile", () ->
                    afterActivityChange(run, () -> {
                        double startDistance = banker.distanceTo(pillager);
                        during(run, 60, () -> {
                            keepThreatSensed(banker, pillager);
                            return interruptionViolation(banker);
                        }, () -> {
                        if (banker.distanceTo(pillager) < startDistance + 1.5D) {
                            run.fail("the banker did not run from the hostile: distance " + startDistance + " -> "
                                    + banker.distanceTo(pillager) + ", walkTarget="
                                    + banker.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null)
                                    + ", activity=" + banker.getBrain().getActiveNonCoreActivity().orElse(null));
                            return;
                        }
                        pillager.discard();
                        until(run, 700, () -> atWorkSide(helper, site)
                                        && banker.getBrain().isActive(Activity.WORK),
                                "the banker did not return to the work side after the threat left",
                                run::succeed);
                        });
                    }));
        };
        BooleanSupplier checkpoint = atWorkSide
                ? () -> atWorkSide(helper, site)
                : () -> bankerOwnsWalkTarget(site.banker());
        until(run, ARRIVAL_LIMIT, checkpoint, "the banker never reached the panic checkpoint", threat);
    }

    /**
     * A fleeing banker can get far enough from the held pillager to calm down and rightly go back
     * to work. The pillager follows at {@link #THREAT_LEASH} so the interruption lasts for the
     * whole check.
     */
    private static void keepThreatSensed(Villager banker, Pillager pillager) {
        Vec3 away = pillager.position().subtract(banker.position());
        if (away.length() > THREAT_LEASH) {
            Vec3 follow = banker.position().add(away.normalize().scale(THREAT_LEASH));
            pillager.moveTo(follow.x, follow.y, follow.z, 0.0F, 0.0F);
        }
    }

    /**
     * Control experiment for a reported "banker does not flee": a banker and an ordinary villager
     * stand in identical walled one-by-three cells, each against a solid block at the far end (the
     * bank for the banker), with a pillager seen through a gap at the second layer of the near wall.
     * Neither can get away. The banker must react exactly as the control does.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity_trapped", timeoutTicks = 600)
    public static void trappedBankerReactsToAVisibleHostileLikeAnyTrappedVillager(GameTestHelper helper) {
        Run run = new Run(helper, BankerWorkSideGameTests.WORK_DAY_TIME);
        if (helper.getLevel().getDifficulty() == Difficulty.PEACEFUL) {
            run.fail("panic needs difficulty easy or higher");
            return;
        }
        BankerWorkSideGameTests.installFloor(helper);
        buildCell(helper, 10);
        buildCell(helper, 4);
        Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(9, 1, 10), 0, 19);
        helper.setBlock(new BlockPos(10, 2, 10), Blocks.STONE.defaultBlockState());
        Villager banker = site.banker();
        Villager control = helper.spawn(EntityType.VILLAGER, 9, 1, 4);
        control.setVillagerData(control.getVillagerData().setProfession(VillagerProfession.FARMER));
        control.setVillagerXp(1);
        control.refreshBrain(helper.getLevel());
        helper.setBlock(new BlockPos(10, 1, 4), Blocks.STONE.defaultBlockState());

        until(run, 120, () -> banker.getBrain().isActive(Activity.WORK), "the banker never started working", () -> {
            Pillager bankerThreat = heldPillager(helper, 4, 10);
            Pillager controlThreat = heldPillager(helper, 4, 4);
            Vec3 bankerStart = banker.position();
            Vec3 controlStart = control.position();
            boolean[] panicked = {false, false};
            during(run, 100, () -> {
                panicked[0] |= banker.getBrain().isActive(Activity.PANIC);
                panicked[1] |= control.getBrain().isActive(Activity.PANIC);
                return null;
            }, () -> {
                String report = "banker panicked=" + panicked[0] + " moved="
                        + banker.position().distanceTo(bankerStart) + " activity="
                        + banker.getBrain().getActiveNonCoreActivity().orElse(null) + " walkTarget="
                        + banker.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                        + " hostile=" + banker.getBrain().hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)
                        + " | control panicked=" + panicked[1] + " moved="
                        + control.position().distanceTo(controlStart) + " activity="
                        + control.getBrain().getActiveNonCoreActivity().orElse(null) + " walkTarget="
                        + control.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                        + " hostile=" + control.getBrain().hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE);
                com.orangevillager61.emeraldcapitalism.EmeraldCapitalism.LOGGER.info("[ECAP][TrappedBanker] {}", report);
                bankerThreat.discard();
                controlThreat.discard();
                if (panicked[0] != panicked[1]) {
                    run.fail("the banker and the control villager reacted differently: " + report);
                    return;
                }
                run.succeed();
            });
        });
    }

    /** A one-by-three cell along x at {@code z}: walls two high, a roof, and a gap at the second layer of the west wall. */
    private static void buildCell(GameTestHelper helper, int z) {
        for (int x = 6; x <= 10; x++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dz == 0 && x > 6 && x < 10) {
                    helper.setBlock(new BlockPos(x, 3, z), Blocks.STONE.defaultBlockState());
                    continue;
                }
                helper.setBlock(new BlockPos(x, 1, z + dz), Blocks.STONE.defaultBlockState());
                helper.setBlock(new BlockPos(x, 2, z + dz), Blocks.STONE.defaultBlockState());
                helper.setBlock(new BlockPos(x, 3, z + dz), Blocks.STONE.defaultBlockState());
            }
        }
        // The gap: the west wall's second layer is open, the first layer is solid.
        helper.setBlock(new BlockPos(6, 2, z), Blocks.AIR.defaultBlockState());
        helper.setBlock(new BlockPos(6, 1, z), Blocks.STONE.defaultBlockState());
    }

    private static Pillager heldPillager(GameTestHelper helper, int x, int z) {
        Pillager pillager = EntityCreation.create(EntityType.PILLAGER, helper.getLevel());
        BlockPos pos = helper.absolutePos(new BlockPos(x, 1, z));
        pillager.moveTo(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D, 0.0F, 0.0F);
        pillager.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
        pillager.setNoAi(true);
        pillager.setInvulnerable(true);
        pillager.setPersistenceRequired();
        helper.getLevel().addFreshEntity(pillager);
        return pillager;
    }

    /** Natural AI: a trade interrupts the work side and the banker goes back afterwards. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity", timeoutTicks = 1_400)
    public static void tradingStopsTheBankerWorkAndWorkResumes(GameTestHelper helper) {
        Run run = new Run(helper, BankerWorkSideGameTests.WORK_DAY_TIME);
        BankerWorkSideGameTests.installFloor(helper);
        Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(3, 1, 3), 0, 19);
        Villager banker = site.banker();
        until(run, ARRIVAL_LIMIT, () -> atWorkSide(helper, site), "the banker did not reach the work side", () -> {
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            player.moveTo(banker.getX() + 1.0D, banker.getY(), banker.getZ(), 0.0F, 0.0F);
            banker.setTradingPlayer(player);
            // One tick lets the running behavior notice the trade and stop.
            helper.runAfterDelay(1, () -> during(run, 60, () -> {
                if (bankerOwnsWalkTarget(banker) || bankerBehaviorRunning(banker)) {
                    return "the banker kept working during a trade";
                }
                return null;
            }, () -> {
                banker.setTradingPlayer(null);
                until(run, 400, () -> atWorkSide(helper, site) && bankerBehaviorRunning(banker),
                        "the banker did not return to work after the trade", run::succeed);
            }));
        });
    }

    /** Natural AI: at rest hours the banker's work behavior ends and leaves nothing behind. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity_rest", timeoutTicks = 1_400)
    public static void restHoursStopTheBankerWork(GameTestHelper helper) {
        Run run = new Run(helper, BankerWorkSideGameTests.WORK_DAY_TIME);
        BankerWorkSideGameTests.installFloor(helper);
        Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(3, 1, 3), 0, 19);
        Villager banker = site.banker();
        until(run, ARRIVAL_LIMIT, () -> atWorkSide(helper, site), "the banker did not reach the work side", () -> {
            helper.getLevel().setDayTime(REST_TIME);
            until(run, 60, () -> banker.getBrain().isActive(Activity.REST),
                    "the banker did not move to the REST activity", () ->
                    afterActivityChange(run, () -> during(run, 40, () -> interruptionViolation(banker), run::succeed)));
        });
    }

    /** Component: forcing the raid activity, as SetRaidStatus does, stops the banker's work once. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity")
    public static void raidActivityStopsTheBankerWorkAndWorkResumes(GameTestHelper helper) {
        BankerWorkSideGameTests.installFloor(helper);
        ServerLevel level = helper.getLevel();
        long previousDayTime = level.getDayTime();
        level.setDayTime(BankerWorkSideGameTests.WORK_DAY_TIME);
        try {
            Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(4, 1, 10), 0, 19);
            Villager banker = site.banker();
            banker.setNoAi(true);
            banker.moveTo(site.workPos().getX() + 0.5D, site.workPos().getY(), site.workPos().getZ() + 0.5D,
                    0.0F, 0.0F);
            BankerSchedule.apply(banker);
            banker.getBrain().setActiveActivityIfPossible(Activity.WORK);
            tick(banker, level, 3);
            helper.assertTrue(bankerBehaviorRunning(banker), "the banker's work behavior did not start");

            banker.getBrain().setActiveActivityIfPossible(Activity.RAID);
            tick(banker, level, 1);
            helper.assertFalse(bankerBehaviorRunning(banker),
                    "the banker's work behavior kept running in the RAID activity");
            helper.assertFalse(bankerOwnsWalkTarget(banker), "the banker left a walk target in the RAID activity");

            banker.getBrain().setActiveActivityIfPossible(Activity.WORK);
            tick(banker, level, 3);
            helper.assertTrue(bankerBehaviorRunning(banker), "the banker's work did not resume after the raid");
        } finally {
            level.setDayTime(previousDayTime);
        }
        helper.succeed();
    }

    /** Component: losing the profession stops the behavior and erases only its own walk target. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_banker_activity")
    public static void professionChangeEndsTheBankerWork(GameTestHelper helper) {
        BankerWorkSideGameTests.installFloor(helper);
        ServerLevel level = helper.getLevel();
        long previousDayTime = level.getDayTime();
        level.setDayTime(BankerWorkSideGameTests.WORK_DAY_TIME);
        try {
            Site site = BankerWorkSideGameTests.site(helper, new BlockPos(10, 1, 10), new BlockPos(4, 1, 10), 0, 19);
            Villager banker = site.banker();
            banker.setNoAi(true);
            // A grounded mob can plan; an airborne one makes the sink report the target unreachable.
            banker.setOnGround(true);
            BankerSchedule.apply(banker);
            banker.getBrain().setActiveActivityIfPossible(Activity.WORK);
            tick(banker, level, 3);
            helper.assertTrue(bankerOwnsWalkTarget(banker),
                    "the banker did not publish a walk target to the work side");

            banker.setVillagerData(banker.getVillagerData().setProfession(VillagerProfession.NONE));
            banker.refreshBrain(level);
            helper.assertFalse(bankerOwnsWalkTarget(banker),
                    "the banker's walk target outlived its profession");
            helper.assertFalse(bankerBehaviorRunning(banker),
                    "the banker's work behavior outlived its profession");
            helper.assertTrue(banker.getVillagerData().getProfession() != ECAPVillagerProfessions.BANKER.get(),
                    "fixture error: the profession did not change");
        } finally {
            level.setDayTime(previousDayTime);
        }
        helper.succeed();
    }

    /** What an interrupted banker must not be doing: running, or owning a walk target. */
    private static String interruptionViolation(Villager banker) {
        if (bankerBehaviorRunning(banker)) {
            return "the banker's work behavior was still running during the interruption";
        }
        if (bankerOwnsWalkTarget(banker)) {
            return "the banker still owned a walk target during the interruption";
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static boolean bankerBehaviorRunning(Villager banker) {
        return banker.getBrain().getRunningBehaviors().stream()
                .anyMatch(behavior -> behavior instanceof BankerWorkSideBehavior);
    }

    private static boolean bankerOwnsWalkTarget(Villager banker) {
        return BANKER_INTENT.equals(BrainMovementIntent.ownerOf(
                banker.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null)));
    }

    private static boolean atWorkSide(GameTestHelper helper, Site site) {
        ServerLevel level = helper.getLevel();
        return BankBlock.isAtBankerWorkPos(level.getBlockState(site.bankPos()), site.bankPos(),
                site.banker().position());
    }

    private static void tick(Villager banker, ServerLevel level, int times) {
        for (int index = 0; index < times; index++) {
            banker.getBrain().tick(level, banker);
        }
    }

    /** Polls each tick until {@code condition} holds, then runs {@code next}. */
    private static void until(Run run, int remaining, BooleanSupplier condition, String failure, Runnable next) {
        if (run.done) {
            return;
        }
        if (condition.getAsBoolean()) {
            next.run();
            return;
        }
        if (remaining <= 0) {
            run.fail(failure);
            return;
        }
        run.helper.runAfterDelay(1, () -> guarded(run, () -> until(run, remaining - 1, condition, failure, next)));
    }

    /**
     * The Brain changes the active activity after its own tick, so a behavior from the old
     * activity stops on the next Brain tick; interruption checks start two ticks later.
     */
    private static void afterActivityChange(Run run, Runnable next) {
        run.helper.runAfterDelay(2, () -> guarded(run, next));
    }

    /** Checks {@code violation} each tick for {@code ticks} ticks, then runs {@code next}. */
    private static void during(Run run, int ticks, Supplier<String> violation, Runnable next) {
        if (run.done) {
            return;
        }
        String problem = violation.get();
        if (problem != null) {
            run.fail(problem);
            return;
        }
        if (ticks <= 0) {
            next.run();
            return;
        }
        run.helper.runAfterDelay(1, () -> guarded(run, () -> during(run, ticks - 1, violation, next)));
    }

    private static void guarded(Run run, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | Error failure) {
            run.restoreTime();
            throw failure;
        }
    }

    /** Restores the day time however a scenario ends. */
    private static final class Run {
        private final GameTestHelper helper;
        private final long previousDayTime;
        private boolean done;

        private Run(GameTestHelper helper, long dayTime) {
            this.helper = helper;
            this.previousDayTime = helper.getLevel().getDayTime();
            helper.getLevel().setDayTime(dayTime);
        }

        private void restoreTime() {
            helper.getLevel().setDayTime(previousDayTime);
        }

        private void succeed() {
            done = true;
            restoreTime();
            helper.succeed();
        }

        private void fail(String message) {
            done = true;
            restoreTime();
            helper.fail(message);
        }
    }
}

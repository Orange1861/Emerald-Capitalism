package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.attachments.VillagerStatsAttachment;
import com.orangevillager61.emeraldcapitalism.behavior.AvoidBoatBehavior;
import com.orangevillager61.emeraldcapitalism.behavior.BegForFoodBehavior;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestHandle;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestManager;
import com.orangevillager61.emeraldcapitalism.entity.ai.MovementRequestSpec;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Step 8 coverage for begging.
 *
 * <p>The hour tests, the unreachable donor, and the competing-work test are natural AI: an
 * ordinary villager Brain does the whole job and the test only sets up the scene (the last also
 * plays the part of competing work). The remaining tests are component tests that drive one
 * {@link BegForFoodBehavior} directly, and are labeled so.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class BeggingJourneyGameTests {

    private static final String OWNER = "emeraldcapitalism:beg_for_food";
    private static final long IDLE_TIME = 500L;
    private static final long WORK_TIME = 5_000L;
    private static final long MEET_TIME = 9_500L;
    private static final long REST_TIME = 13_000L;
    /** The first game time at which a villager that never begged is off cooldown. */
    private static final long COOLDOWN_CLEAR = 601L;
    private static final int STARTING_BREAD = 10;

    private BeggingJourneyGameTests() {
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_work", timeoutTicks = 1_800)
    public static void starvingVillagerBegsAndReceivesFood(GameTestHelper helper) {
        awaitOneTransfer(helper, WORK_TIME, Activity.WORK);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_idle", timeoutTicks = 1_800)
    public static void starvingVillagerBegsInIdleHours(GameTestHelper helper) {
        awaitOneTransfer(helper, IDLE_TIME, Activity.IDLE);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_meet", timeoutTicks = 1_800)
    public static void starvingVillagerBegsInMeetHours(GameTestHelper helper) {
        awaitOneTransfer(helper, MEET_TIME, Activity.MEET);
    }

    /** Natural AI: asks once, is given five of ten, and does not ask again. */
    private static void awaitOneTransfer(GameTestHelper helper, long dayTime, Activity expected) {
        helper.getLevel().setDayTime(dayTime);
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(3, 1, 10), true);
        Villager donor = donor(helper, new BlockPos(12, 1, 10));
        long[] paidAt = {-1L};
        String[] violation = {null};
        helper.onEachTick(() -> {
            int bread = count(donor, Items.BREAD);
            if (paidAt[0] < 0L && bread != STARTING_BREAD) {
                paidAt[0] = helper.getLevel().getGameTime();
                if (beggar.distanceTo(donor) > 3.5F || !beggar.hasLineOfSight(donor)) {
                    violation[0] = "paid at " + beggar.distanceTo(donor) + " blocks";
                } else if (!beggar.getBrain().isActive(expected)) {
                    violation[0] = "paid outside " + expected.getName() + ": "
                            + beggar.getBrain().getActiveNonCoreActivity();
                }
            }
            if (bread != STARTING_BREAD && bread != STARTING_BREAD - 5) {
                violation[0] = "the donor was left with " + bread + " bread";
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(paidAt[0] >= 0L, "no food was shared yet; beggar=" + beggar.position()
                    + " activity=" + beggar.getBrain().getActiveNonCoreActivity());
            helper.assertTrue(helper.getLevel().getGameTime() - paidAt[0] >= 200L,
                    "watching for a second transfer");
            helper.assertTrue(violation[0] == null, String.valueOf(violation[0]));
            helper.assertTrue(stats(beggar).getBegDonorUUID() == null, "a begging session was left behind");
            helper.assertTrue(stats(beggar).getLastBegTime() == paidAt[0]
                            || stats(beggar).getLastBegTime() == paidAt[0] - 1L,
                    "the transfer did not start the cooldown: " + stats(beggar).getLastBegTime());
        });
    }

    /** Natural AI negative: a starving villager beside a donor does not beg at night. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_rest", timeoutTicks = 1_400)
    public static void starvingVillagerDoesNotBegInRestHours(GameTestHelper helper) {
        helper.getLevel().setDayTime(REST_TIME);
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(10, 1, 10), true);
        Villager donor = donor(helper, new BlockPos(12, 1, 10));
        boolean[] asked = {false};
        helper.onEachTick(() -> asked[0] |= stats(beggar).getBegDonorUUID() != null);
        afterCooldownWindow(helper, () -> helper.runAfterDelay(300, () -> {
            helper.assertTrue(beggar.getBrain().isActive(Activity.REST), "the beggar was not resting");
            helper.assertFalse(asked[0], "a resting villager started begging");
            helper.assertValueEqual(count(donor, Items.BREAD), STARTING_BREAD, "donor bread");
            helper.succeed();
        }));
    }

    /**
     * Natural AI negative: the donor is visible over a fence ring and otherwise qualifies, but no
     * spot outside the ring is within reach.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_blocked", timeoutTicks = 1_800)
    public static void blockedDonorDoesNotTransferWithoutCompletedMovementLeg(GameTestHelper helper) {
        helper.getLevel().setDayTime(WORK_TIME);
        pen(helper);
        fenceRing(helper, new BlockPos(13, 1, 10), 4);
        Villager beggar = beggar(helper, new BlockPos(3, 1, 10), true);
        Villager donor = donor(helper, new BlockPos(13, 1, 10));
        int[] sessions = {0};
        boolean[] inSession = {false};
        String[] violation = {null};
        helper.onEachTick(() -> {
            boolean now = stats(beggar).getBegDonorUUID() != null;
            if (now && !inSession[0]) {
                sessions[0]++;
            }
            inSession[0] = now;
            if (count(donor, Items.BREAD) != STARTING_BREAD || stats(beggar).getLastBegTime() != 0L) {
                violation[0] = "an unreachable donor paid";
            }
            if (!now && OWNER.equals(walkOwner(beggar))) {
                violation[0] = "a begging walk target outlived its session";
            }
        });
        afterCooldownWindow(helper, () -> helper.runAfterDelay(700, () -> {
            helper.assertTrue(violation[0] == null, String.valueOf(violation[0]));
            helper.assertTrue(sessions[0] >= 1, "the beggar never tried to reach the donor");
            // A failed journey waits before the next one instead of restarting at once.
            helper.assertTrue(sessions[0] <= 6, "begging restarted " + sessions[0] + " times");
            helper.assertTrue(count(beggar, Items.BREAD) == 0, "the beggar received food");
            helper.succeed();
        }));
    }

    /**
     * Natural AI with the test playing competing work: foreign walk targets and a legacy work
     * request during the countdown neither move the beggar away nor restart it.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_competing_work", timeoutTicks = 1_800)
    public static void competingWorkCannotResetTheBeggingCountdown(GameTestHelper helper) {
        helper.getLevel().setDayTime(WORK_TIME);
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(9, 1, 10), true);
        Villager donor = donor(helper, new BlockPos(11, 1, 10));
        // Start in work hours at once; a first session begun in IDLE would rightly end on the switch.
        beggar.getBrain().setActiveActivityIfPossible(Activity.WORK);
        BlockPos elsewhere = helper.absolutePos(new BlockPos(2, 1, 2));
        int[] highest = {0};
        int[] ticks = {0};
        String[] violation = {null};
        MovementRequestHandle[] legacy = {null};
        boolean[] paid = {false};
        helper.onEachTick(() -> {
            if (count(donor, Items.BREAD) != STARTING_BREAD) {
                paid[0] = true;
            }
            if (paid[0] || stats(beggar).getBegDonorUUID() == null) {
                if (!paid[0] && highest[0] > 0 && violation[0] == null) {
                    violation[0] = "the session ended during the countdown at " + highest[0] + " at distance "
                            + beggar.distanceTo(donor) + ", sight " + beggar.hasLineOfSight(donor) + ", activity "
                            + beggar.getBrain().getActiveNonCoreActivity() + ", cooldown from "
                            + stats(beggar).getLastBegTime() + ", walk owner " + walkOwner(beggar)
                            + ", donor hunger " + stats(donor).getHungerLevel() + " bread " + count(donor, Items.BREAD);
                }
                return;
            }
            int countdown = stats(beggar).getBegTime();
            if (countdown < highest[0] && violation[0] == null) {
                violation[0] = "the countdown fell from " + highest[0] + " to " + countdown + " at distance "
                        + beggar.distanceTo(donor) + ", sight " + beggar.hasLineOfSight(donor)
                        + ", walk owner " + walkOwner(beggar) + ", legacy " + (legacy[0] != null);
            }
            highest[0] = Math.max(highest[0], countdown);
            if (countdown > 0 && ticks[0]++ % 8 == 0) {
                beggar.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(elsewhere, 0.5F, 0));
            }
            if (countdown == 12 && legacy[0] == null) {
                legacy[0] = MovementRequestManager.submit(beggar, new MovementRequestSpec(
                        "emeraldcapitalism:test_legacy_work", "test-work", elsewhere, 0.5F, 0,
                        "test-v1", "ground-ladder-v1", MovementRequestManager.PRIORITY_WORK, null)).handle();
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(paid[0], "waiting for the transfer; countdown reached " + highest[0]);
            if (legacy[0] != null) {
                MovementRequestManager.cancel(beggar, legacy[0]);
            }
            helper.assertTrue(violation[0] == null, String.valueOf(violation[0]));
            helper.assertTrue(highest[0] >= 20 && legacy[0] != null,
                    "the competing writes never overlapped the countdown: " + highest[0]);
        });
    }

    /**
     * Natural AI: losing the profession rebuilds the Brain mid-countdown and ends the session;
     * removing the beggar mid-countdown does too.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_lifecycle", timeoutTicks = 1_800)
    public static void professionLossAndRemovalEndTheBeggingSession(GameTestHelper helper) {
        helper.getLevel().setDayTime(WORK_TIME);
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(9, 1, 10), true);
        Villager donor = donor(helper, new BlockPos(11, 1, 10));
        beggar.getBrain().setActiveActivityIfPossible(Activity.WORK);
        boolean[] professionLost = {false};
        boolean[] done = {false};
        helper.onEachTick(() -> {
            VillagerStatsAttachment stats = stats(beggar);
            if (done[0] || stats.getBegDonorUUID() == null || stats.getBegTime() < 5) {
                return;
            }
            if (!professionLost[0]) {
                professionLost[0] = true;
                beggar.setVillagerData(beggar.getVillagerData().setProfession(VillagerProfession.NONE));
                beggar.refreshBrain(helper.getLevel());
                helper.assertTrue(stats.getBegDonorUUID() == null && stats.getBegTime() == 0,
                        "profession loss left the session behind");
                helper.assertFalse(OWNER.equals(walkOwner(beggar)), "profession loss left the walk target");
                return;
            }
            beggar.discard();
            helper.assertTrue(stats.getBegDonorUUID() == null && stats.getBegTime() == 0,
                    "removal left the session behind");
            helper.assertValueEqual(stats.getLastBegTime(), 0L, "cooldown after two interruptions");
            helper.assertValueEqual(count(donor, Items.BREAD), STARTING_BREAD, "donor bread");
            done[0] = true;
        });
        helper.succeedWhen(() -> helper.assertTrue(done[0],
                "waiting for two countdowns; profession lost " + professionLost[0]));
    }

    /** Component: eligibility of the beggar and the donor, with a positive control. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_component", timeoutTicks = 800)
    public static void ineligibleBeggarsAndDonorsAreRefused(GameTestHelper helper) {
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(1, 1, 10), false);
        Villager donor = donor(helper, new BlockPos(3, 1, 10));
        see(helper, beggar, donor);
        afterCooldownWindow(helper, () -> {
            stats(donor).setHungerLevel(9);
            refused(helper, beggar, "a donor with 9 hunger");
            stats(donor).setHungerLevel(20);

            donor.getInventory().clearContent();
            donor.getInventory().addItem(new ItemStack(Items.BREAD, 1));
            refused(helper, beggar, "a donor with one food item");
            donor.getInventory().addItem(new ItemStack(Items.BREAD, STARTING_BREAD - 1));

            stats(beggar).setHungerLevel(20);
            refused(helper, beggar, "a fed villager");
            stats(beggar).setHungerLevel(0);

            beggar.getInventory().addItem(new ItemStack(Items.CARROT));
            refused(helper, beggar, "a villager holding food");
            beggar.getInventory().clearContent();

            donor.setBaby(true);
            refused(helper, beggar, "a baby donor");
            donor.setBaby(false);

            BlockPos near = donor.blockPosition();
            BlockPos far = helper.absolutePos(new BlockPos(18, 1, 10));
            donor.moveTo(far.getX() + 0.5D, far.getY(), far.getZ() + 0.5D, 0.0F, 0.0F);
            see(helper, beggar, donor);
            refused(helper, beggar, "a donor 17 blocks away");
            donor.moveTo(near.getX() + 0.5D, near.getY(), near.getZ() + 0.5D, 0.0F, 0.0F);
            see(helper, beggar, donor);

            stats(beggar).setLastBegTime(helper.getLevel().getGameTime() - 599L);
            refused(helper, beggar, "a villager on cooldown");
            stats(beggar).setLastBegTime(0L);

            Behavior<Villager> control = new BegForFoodBehavior(Activity.IDLE);
            helper.assertTrue(control.tryStart(helper.getLevel(), beggar, helper.getLevel().getGameTime()),
                    "the eligible pair was refused");
            control.doStop(helper.getLevel(), beggar, helper.getLevel().getGameTime());
            helper.succeed();
        });
    }

    /** Component: a donor in another village is refused. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_other_village", timeoutTicks = 800)
    public static void donorFromAnotherVillageIsRefused(GameTestHelper helper) {
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(7, 1, 10), false);
        Villager donor = donor(helper, new BlockPos(10, 1, 10));
        see(helper, beggar, donor);
        VillageRegistryData registry = VillageRegistryData.get(helper.getLevel());
        BlockPos low = helper.absolutePos(new BlockPos(9, 0, 8));
        BlockPos high = helper.absolutePos(new BlockPos(13, 4, 13));
        VillageRecord other = registry.getOrCreateVillage(UUID.randomUUID(), donor.blockPosition(),
                new AABB(low.getX(), low.getY(), low.getZ(), high.getX(), high.getY(), high.getZ()));
        afterCooldownWindow(helper, () -> {
            try {
                refused(helper, beggar, "a donor from another village");
            } finally {
                registry.removeScenarioVillage(other.getVillageId());
            }
            helper.runAfterDelay(1, () -> {
                Behavior<Villager> control = new BegForFoodBehavior(Activity.IDLE);
                see(helper, beggar, donor);
                helper.assertTrue(control.tryStart(helper.getLevel(), beggar, helper.getLevel().getGameTime()),
                        "the pair was still refused once the other village was gone");
                control.doStop(helper.getLevel(), beggar, helper.getLevel().getGameTime());
                helper.succeed();
            });
        });
    }

    /** Component: standing within reach behind a wall is not arrival. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_component", timeoutTicks = 800)
    public static void donorWithinReachButOutOfSightIsNotPaid(GameTestHelper helper) {
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(9, 1, 10), false);
        Villager donor = donor(helper, new BlockPos(11, 1, 10));
        see(helper, beggar, donor);
        afterCooldownWindow(helper, () -> {
            Behavior<Villager> behavior = new BegForFoodBehavior(Activity.IDLE);
            long now = helper.getLevel().getGameTime();
            helper.assertTrue(behavior.tryStart(helper.getLevel(), beggar, now), "begging did not start");
            // The donor was in sight when chosen; a wall then hides them at the same distance.
            for (int z = 8; z <= 12; z++) {
                helper.setBlock(new BlockPos(10, 1, z), Blocks.STONE);
                helper.setBlock(new BlockPos(10, 2, z), Blocks.STONE);
            }
            for (int tick = 1; tick <= 60 && behavior.getStatus() == Behavior.Status.RUNNING; tick++) {
                behavior.tickOrStop(helper.getLevel(), beggar, now + tick);
            }
            helper.assertValueEqual(stats(beggar).getBegTime(), 0, "countdown behind a wall");
            helper.assertValueEqual(count(donor, Items.BREAD), STARTING_BREAD, "donor bread");
            behavior.doStop(helper.getLevel(), beggar, now + 61);
            helper.succeed();
        });
    }

    /** Component: at most five or half of the food, the most nourishing first. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_component", timeoutTicks = 800)
    public static void donorSharesHalfCappedAtFivePreferringNourishingFood(GameTestHelper helper) {
        pen(helper);
        Villager beggar = beggar(helper, new BlockPos(9, 1, 10), false);
        Villager donor = donor(helper, new BlockPos(11, 1, 10));
        donor.getInventory().clearContent();
        donor.getInventory().addItem(new ItemStack(Items.CARROT, 5));
        donor.getInventory().addItem(new ItemStack(Items.COOKED_BEEF, 2));
        see(helper, beggar, donor);
        afterCooldownWindow(helper, () -> {
            Behavior<Villager> behavior = new BegForFoodBehavior(Activity.IDLE);
            long now = helper.getLevel().getGameTime();
            helper.assertTrue(behavior.tryStart(helper.getLevel(), beggar, now), "begging did not start");
            for (int tick = 1; tick <= 29; tick++) {
                behavior.tickOrStop(helper.getLevel(), beggar, now + tick);
            }
            helper.assertValueEqual(count(donor, Items.COOKED_BEEF), 2, "food moved before the countdown");
            behavior.tickOrStop(helper.getLevel(), beggar, now + 30);
            behavior.tickOrStop(helper.getLevel(), beggar, now + 31);
            // Seven items: half rounds down to three.
            helper.assertValueEqual(count(donor, Items.COOKED_BEEF), 0, "beef left");
            helper.assertValueEqual(count(donor, Items.CARROT), 4, "carrots left");
            helper.assertTrue(behavior.getStatus() == Behavior.Status.STOPPED, "begging kept running");
            helper.assertFalse(behavior.tryStart(helper.getLevel(), beggar, now + 32),
                    "begging started again during its cooldown");
            beggar.discard();
            donor.discard();

            Villager second = beggar(helper, new BlockPos(9, 1, 10), false);
            Villager rich = donor(helper, new BlockPos(11, 1, 10));
            rich.getInventory().addItem(new ItemStack(Items.BREAD, 10));
            see(helper, second, rich);
            Behavior<Villager> capped = new BegForFoodBehavior(Activity.IDLE);
            helper.assertTrue(capped.tryStart(helper.getLevel(), second, now), "begging did not start");
            for (int tick = 1; tick <= 31; tick++) {
                capped.tickOrStop(helper.getLevel(), second, now + tick);
            }
            helper.assertValueEqual(count(rich, Items.BREAD), 15, "bread left of twenty");
            helper.succeed();
        });
    }

    /** Component: every interruption ends the session, leaves nothing behind, and costs no cooldown. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_begging_component", timeoutTicks = 800)
    public static void interruptedBeggingReleasesItsSessionWithoutCooldown(GameTestHelper helper) {
        pen(helper);
        afterCooldownWindow(helper, () -> {
            interrupted(helper, "rest", pair -> pair[0].getBrain().setActiveActivityIfPossible(Activity.REST));
            interrupted(helper, "panic", pair -> pair[0].getBrain().setActiveActivityIfPossible(Activity.PANIC));
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            interrupted(helper, "trade", pair -> pair[0].setTradingPlayer(player));
            interrupted(helper, "sleep", pair -> pair[0].startSleeping(pair[0].blockPosition()));
            interrupted(helper, "fed", pair -> stats(pair[0]).setHungerLevel(20));
            interrupted(helper, "donor hungry", pair -> stats(pair[1]).setHungerLevel(9));
            interrupted(helper, "donor out of food", pair -> pair[1].getInventory().clearContent());
            interrupted(helper, "donor removed", pair -> pair[1].discard());
            boolean previous = Config.enableBoatAvoidance;
            Config.enableBoatAvoidance = true;
            try {
                interrupted(helper, "boat", pair -> {
//? if >=1.21.4 {
                    /*var boat = helper.spawn(EntityType.OAK_BOAT, 8, 1, 10);
*///?} else {
                    var boat = helper.spawn(EntityType.BOAT, 8, 1, 10);
                    //?}
                    helper.assertTrue(new AvoidBoatBehavior().tryStart(helper.getLevel(), pair[0],
                            helper.getLevel().getGameTime()), "boat avoidance did not outrank begging");
                    boat.discard();
                });
            } finally {
                Config.enableBoatAvoidance = previous;
            }
            helper.succeed();
        });
    }

    private static void interrupted(GameTestHelper helper, String name, Consumer<Villager[]> interruption) {
        Villager beggar = beggar(helper, new BlockPos(9, 1, 10), false);
        Villager donor = donor(helper, new BlockPos(11, 1, 10));
        see(helper, beggar, donor);
        Behavior<Villager> behavior = new BegForFoodBehavior(Activity.IDLE);
        long now = helper.getLevel().getGameTime();
        helper.assertTrue(behavior.tryStart(helper.getLevel(), beggar, now), name + ": begging did not start");
        behavior.tickOrStop(helper.getLevel(), beggar, now + 1L);
        helper.assertTrue(stats(beggar).getBegTime() == 1 && OWNER.equals(walkOwner(beggar)),
                name + ": the countdown was not running before the interruption");

        interruption.accept(new Villager[] {beggar, donor});
        behavior.tickOrStop(helper.getLevel(), beggar, now + 2L);

        helper.assertTrue(behavior.getStatus() == Behavior.Status.STOPPED, name + ": begging kept running");
        helper.assertTrue(stats(beggar).getBegDonorUUID() == null && stats(beggar).getBegTime() == 0,
                name + ": the session was left behind");
        helper.assertValueEqual(stats(beggar).getLastBegTime(), 0L, name + ": cooldown was charged");
        helper.assertFalse(OWNER.equals(walkOwner(beggar)), name + ": the walk target was left behind");
        helper.assertTrue(donor.getBrain().getMemory(MemoryModuleType.LOOK_TARGET).isEmpty(),
                name + ": the donor kept the session's look target");
        helper.assertValueEqual(count(beggar, Items.BREAD), 0, name + ": the beggar received food");
        beggar.discard();
        donor.discard();
    }

    private static void refused(GameTestHelper helper, Villager beggar, String what) {
        helper.assertFalse(new BegForFoodBehavior(Activity.IDLE).tryStart(helper.getLevel(), beggar,
                helper.getLevel().getGameTime()), "begging started for " + what);
    }

    private static void afterCooldownWindow(GameTestHelper helper, Runnable action) {
        long wait = Math.max(1L, COOLDOWN_CLEAR - helper.getLevel().getGameTime());
        helper.runAfterDelay(wait, action);
    }

    /** A floor with glass walls, so ordinary strolls stay inside the test area. */
    private static void pen(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
                if (x == 0 || z == 0 || x == 19 || z == 19) {
                    helper.setBlock(new BlockPos(x, 1, z), Blocks.GLASS);
                    helper.setBlock(new BlockPos(x, 2, z), Blocks.GLASS);
                }
            }
        }
    }

    private static void fenceRing(GameTestHelper helper, BlockPos centre, int radius) {
        for (int offset = -radius; offset <= radius; offset++) {
            for (BlockPos pos : List.of(centre.offset(offset, 0, -radius), centre.offset(offset, 0, radius),
                    centre.offset(-radius, 0, offset), centre.offset(radius, 0, offset))) {
                helper.setBlock(pos, Blocks.OAK_FENCE);
            }
        }
        for (BlockPos local : BlockPos.betweenClosed(centre.offset(-radius, 0, -radius),
                centre.offset(radius, 0, radius))) {
            BlockPos pos = helper.absolutePos(local);
            if (helper.getLevel().getBlockState(pos).is(Blocks.OAK_FENCE)) {
                helper.getLevel().setBlock(pos, Block.updateFromNeighbourShapes(
                        helper.getLevel().getBlockState(pos), helper.getLevel(), pos), Block.UPDATE_ALL);
            }
        }
    }

    /** A starving farmer with a job site and a meeting point; its Brain is live when {@code natural}. */
    private static Villager beggar(GameTestHelper helper, BlockPos local, boolean natural) {
        BlockPos jobSite = new BlockPos(2, 1, 2);
        BlockPos bell = new BlockPos(2, 1, 17);
        helper.setBlock(jobSite, Blocks.COMPOSTER);
        helper.setBlock(bell, Blocks.BELL);
        Villager villager = natural
                ? helper.spawn(EntityType.VILLAGER, local.getX(), local.getY(), local.getZ())
                : helper.spawnWithNoFreeWill(EntityType.VILLAGER, local.getX(), local.getY(), local.getZ());
        villager.setVillagerData(villager.getVillagerData().setProfession(VillagerProfession.FARMER));
        villager.refreshBrain(helper.getLevel());
        villager.setVillagerXp(1);
        villager.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(jobSite)));
        villager.getBrain().setMemory(MemoryModuleType.MEETING_POINT,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(bell)));
        if (!natural) {
            // The profession Brain would otherwise beg on its own while a component test waits.
            villager.getBrain().removeAllBehaviors();
            villager.getBrain().setActiveActivityIfPossible(Activity.IDLE);
        }
        stats(villager).setHungerLevel(0);
        return villager;
    }

    /** A held, fed donor with ten bread. */
    private static Villager donor(GameTestHelper helper, BlockPos local) {
        Villager donor = helper.spawnWithNoFreeWill(EntityType.VILLAGER,
                local.getX(), local.getY(), local.getZ());
        stats(donor).setHungerLevel(20);
        donor.getInventory().addItem(new ItemStack(Items.BREAD, STARTING_BREAD));
        return donor;
    }

    private static void see(GameTestHelper helper, Villager beggar, Villager donor) {
        beggar.getBrain().setMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES,
//? if >=1.21.4 {
                /*new NearestVisibleLivingEntities(helper.getLevel(), beggar, List.<LivingEntity>of(donor)));
*///?} else {
                new NearestVisibleLivingEntities(beggar, List.<LivingEntity>of(donor)));
        //?}
    }

    private static String walkOwner(Villager villager) {
        return BrainMovementIntent.ownerOf(
                villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null));
    }

    private static VillagerStatsAttachment stats(Villager villager) {
        return villager.getData(EmeraldCapitalismAttachments.VILLAGER_STATS);
    }

    private static int count(Villager villager, Item item) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }
}

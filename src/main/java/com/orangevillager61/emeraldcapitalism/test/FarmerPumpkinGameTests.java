package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerWorkBehavior;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItem;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/**
 * Farmer pumpkin work: a naturally grown attached pumpkin is discovered as an exact work item,
 * deduplicated, revalidated against the world, claimed by owner and generation, and harvested into
 * the villager's inventory; a loose pumpkin is never work.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class FarmerPumpkinGameTests {

    private FarmerPumpkinGameTests() {
    }

    // ------------------------------------------------------------------ discovery

    @GameTest(template = "empty_20x3x20")
    public static void discoveryQueuesAttachedPumpkinsOnceRevalidatesThemAndIgnoresLooseOnes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        BlockPos attached = helper.absolutePos(new BlockPos(6, 1, 6));
        BlockPos loose = helper.absolutePos(new BlockPos(12, 1, 6));
        installAttachedPumpkin(helper, new BlockPos(6, 1, 6));
        helper.setBlock(new BlockPos(12, 1, 6), Blocks.PUMPKIN.defaultBlockState());

        helper.assertValueEqual(village.farmWork().discoverAttachedPumpkins(level, 64, level.getGameTime()), 1,
                "the sweep did not queue exactly the attached pumpkin");
        helper.assertTrue(village.farmWork().getAttachedPumpkinWork().contains(attached),
                "the attached pumpkin is not work");
        helper.assertFalse(village.farmWork().getAttachedPumpkinWork().contains(loose),
                "a loose pumpkin was queued");
        helper.assertValueEqual(village.farmWork().discoverAttachedPumpkins(level, 64, level.getGameTime()), 0,
                "a second sweep queued the same pumpkin again");
        helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 1,
                "the pumpkin was not deduplicated");

        // The stem goes away: the next revalidation drops the item.
        helper.setBlock(new BlockPos(6, 1, 7), Blocks.AIR.defaultBlockState());
        helper.assertTrue(village.farmWork().verifyAttachedPumpkinWork(level, 4),
                "revalidation did not notice the detached pumpkin");
        helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 0,
                "a pumpkin with no attached stem is still work");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_farmer_pumpkin_growth", timeoutTicks = 900)
    public static void aGrownStemQueuesItsPumpkinAndTheFarmerBrainHarvestsItIntoItsInventory(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        helper.setBlock(new BlockPos(2, 1, 2), Blocks.COMPOSTER.defaultBlockState());
        // Fruit grows only on dirt or farmland: the east side is the one valid direction.
        BlockPos stemLocal = new BlockPos(8, 1, 8);
        helper.setBlock(stemLocal.below(), Blocks.FARMLAND.defaultBlockState());
        helper.setBlock(stemLocal.east().below(), Blocks.DIRT.defaultBlockState());
        BlockPos stem = helper.absolutePos(stemLocal);
        level.setBlock(stem, Blocks.PUMPKIN_STEM.defaultBlockState().setValue(StemBlock.AGE, StemBlock.MAX_AGE), 3);
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 0,
                "the village held pumpkin work before anything grew");

        for (int attempt = 0; attempt < 5_000
                && !level.getBlockState(stem).is(Blocks.ATTACHED_PUMPKIN_STEM); attempt++) {
            BlockState state = level.getBlockState(stem);
            state.randomTick(level, stem, level.getRandom());
        }
        BlockPos pumpkin = stem.east();
        helper.assertTrue(level.getBlockState(stem).is(Blocks.ATTACHED_PUMPKIN_STEM)
                        && level.getBlockState(pumpkin).is(Blocks.PUMPKIN),
                "the stem did not grow its fruit: " + level.getBlockState(stem) + " / " + level.getBlockState(pumpkin));
        helper.assertTrue(village.farmWork().getAttachedPumpkinWork().contains(pumpkin),
                "the growth event did not queue the new pumpkin as exact work");
        helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 1,
                "the growth event queued the pumpkin more than once");

        Villager farmer = ordinaryFarmer(helper, village, new BlockPos(3, 1, 2), new BlockPos(2, 1, 2));
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(pumpkin).isAir(), "the farmer has not harvested the pumpkin yet");
            helper.assertValueEqual(farmer.getInventory().countItem(Items.PUMPKIN), 1,
                    "the harvested pumpkin did not go into the farmer's inventory");
            helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 0,
                    "the harvested pumpkin is still work");
            helper.assertTrue(village.farmWork().getClaimedPumpkinPositions().isEmpty(),
                    "the finished task kept its pumpkin claim");
        });
    }

    /** A pumpkin takes time: the farmer stays put while working, and nothing is taken early. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_farmer_pumpkin_breaking")
    public static void aFarmerTakesTimeToBreakAPumpkin(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        BlockPos local = new BlockPos(6, 1, 4);
        installAttachedPumpkin(helper, local);
        BlockPos pumpkin = helper.absolutePos(local);
        village.farmWork().addAttachedPumpkinWork(pumpkin, level.getGameTime());
        Villager farmer = FarmerWorkBehaviorGameTests.farmer(helper, village, local.west());
        FarmerWorkBehaviorGameTests.workableNow(helper, farmer);
        FarmerWorkBehavior behavior = new FarmerWorkBehavior();
        long now = level.getGameTime();
        helper.assertTrue(behavior.tryStart(level, farmer, now), "the pumpkin work did not start");

        for (int tick = 1; tick <= FarmerWorkBehavior.PUMPKIN_BREAK_TICKS; tick++) {
            behavior.tickOrStop(level, farmer, now + tick);
            helper.assertTrue(level.getBlockState(pumpkin).is(Blocks.PUMPKIN), "broken after " + tick + " ticks");
            helper.assertFalse(farmer.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
                    "the farmer was sent elsewhere while breaking");
            // What vanilla's job-site stroll writes.
            farmer.getBrain().setMemory(MemoryModuleType.WALK_TARGET,
                    new WalkTarget(farmer.blockPosition().west(3), 0.5F, 1));
        }
        behavior.tickOrStop(level, farmer, now + FarmerWorkBehavior.PUMPKIN_BREAK_TICKS + 1);
        helper.assertTrue(level.getBlockState(pumpkin).isAir(), "the pumpkin was never broken");
        helper.assertValueEqual(farmer.getInventory().countItem(Items.PUMPKIN), 1, "the pumpkin was not collected");
        helper.succeed();
    }

    // ------------------------------------------------------------------ claims and inventory

    @GameTest(template = "empty_20x3x20")
    public static void aFarmerWithNoRoomIsNotGivenPumpkinWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        BlockPos pumpkin = helper.absolutePos(new BlockPos(16, 1, 16));
        installAttachedPumpkin(helper, new BlockPos(16, 1, 16));
        village.farmWork().addAttachedPumpkinWork(pumpkin, level.getGameTime());
        Villager farmer = FarmerWorkBehaviorGameTests.farmer(helper, village, new BlockPos(2, 1, 2));
        FarmerWorkBehaviorGameTests.workableNow(helper, farmer);
        for (int slot = 0; slot < farmer.getInventory().getContainerSize(); slot++) {
            farmer.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
        }

        helper.assertFalse(new FarmerWorkBehavior().tryStart(level, farmer, level.getGameTime()),
                "a farmer with no room started pumpkin work");
        helper.assertTrue(village.farmWork().getClaimedPumpkinPositions().isEmpty(), "a refused start kept a claim");
        helper.assertTrue(village.getWorkCellLeasedTo(farmer.getUUID()) == null, "a refused start kept the lease");
        helper.assertTrue(village.farmWork().getAttachedPumpkinWork().contains(pumpkin),
                "the pumpkin was lost instead of left for a farmer with room");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void aPumpkinTaskClaimsTheExactItemAndAFullInventoryGivesItBackWithNoRetryHold(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        BlockPos pumpkin = helper.absolutePos(new BlockPos(16, 1, 16));
        installAttachedPumpkin(helper, new BlockPos(16, 1, 16));
        village.farmWork().addAttachedPumpkinWork(pumpkin, level.getGameTime());
        Villager farmer = FarmerWorkBehaviorGameTests.farmer(helper, village, new BlockPos(2, 1, 2));
        FarmerWorkBehaviorGameTests.workableNow(helper, farmer);

        FarmerWorkBehavior behavior = new FarmerWorkBehavior();
        helper.assertTrue(behavior.tryStart(level, farmer, level.getGameTime()),
                "the farmer with room did not start pumpkin work");
        helper.assertTrue(behavior.currentItem() != null
                        && behavior.currentItem().kind() == WorkItem.Kind.ATTACHED_PUMPKIN
                        && behavior.currentItem().target() == pumpkin.asLong(),
                "the task does not hold the exact pumpkin item");
        helper.assertTrue(village.farmWork().getClaimedPumpkinPositions().contains(pumpkin),
                "the running task holds no ledger claim on the pumpkin");

        // The inventory fills while the farmer walks: the pumpkin is given back with no retry hold.
        farmer.getInventory().setItem(0, new ItemStack(Items.STICK, 64));
        for (int slot = 1; slot < farmer.getInventory().getContainerSize(); slot++) {
            farmer.getInventory().setItem(slot, new ItemStack(Items.STICK, 64));
        }
        long now = level.getGameTime();
        behavior.tickOrStop(level, farmer, now + 1);
        behavior.tickOrStop(level, farmer, now + 2);
        helper.assertTrue(behavior.getStatus() == Behavior.Status.STOPPED, "the task kept running with no room");
        helper.assertTrue(behavior.lastInterruption() == TaskInterruption.FULL_INVENTORY,
                "the task recorded " + behavior.lastInterruption() + " instead of FULL_INVENTORY");
        helper.assertTrue(village.farmWork().getClaimedPumpkinPositions().isEmpty(), "the stopped task kept its claim");
        helper.assertTrue(village.farmWork().getAttachedPumpkinWork().contains(pumpkin),
                "the pumpkin was lost instead of given back");
        farmer.getInventory().setItem(0, ItemStack.EMPTY);
        // A failure would hold the item for 100 ticks; a full inventory holds it for none.
        helper.runAfterDelay(40, () -> {
            helper.assertTrue(behavior.tryStart(level, farmer, level.getGameTime()),
                    "a full inventory left a retry hold on the pumpkin");
            helper.succeed();
        });
    }

    // ------------------------------------------------------------------ an unreachable pumpkin

    @GameTest(template = "empty_20x3x20", batch = "ecap_farmer_pumpkin_unreachable", timeoutTicks = 1_200)
    public static void anEnclosedPumpkinDoesNotStopTheFarmerHarvestingAFartherOne(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        helper.setBlock(new BlockPos(1, 1, 10), Blocks.COMPOSTER.defaultBlockState());
        BlockPos nearLocal = new BlockPos(6, 1, 4);
        BlockPos farLocal = new BlockPos(14, 1, 4);
        installAttachedPumpkin(helper, nearLocal);
        installAttachedPumpkin(helper, farLocal);
        // Every standing cell around the near plant is solid, and its stem has a block on top.
        for (int x = 4; x <= 8; x++) {
            for (int z = 2; z <= 6; z++) {
                BlockPos cell = new BlockPos(x, 1, z);
                if (cell.equals(nearLocal) || cell.equals(nearLocal.south())) {
                    continue;
                }
                helper.setBlock(cell, Blocks.STONE.defaultBlockState());
                helper.setBlock(cell.above(), Blocks.STONE.defaultBlockState());
            }
        }
        helper.setBlock(nearLocal.south().above(), Blocks.STONE.defaultBlockState());
        BlockPos near = helper.absolutePos(nearLocal);
        BlockPos far = helper.absolutePos(farLocal);
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        village.farmWork().discoverAttachedPumpkins(level, 64, level.getGameTime());
        helper.assertValueEqual(village.farmWork().getPendingPumpkinCount(), 2, "both pumpkins should be work");

        Villager farmer = ordinaryFarmer(helper, village, new BlockPos(2, 1, 10), new BlockPos(1, 1, 10));
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(far).isAir(), "the farther pumpkin has not been harvested yet: "
                    + FarmerWorkBehaviorGameTests.snapshot(level, farmer, village));
            helper.assertValueEqual(farmer.getInventory().countItem(Items.PUMPKIN), 1,
                    "the farmer did not collect the farther pumpkin");
            helper.assertTrue(level.getBlockState(near).is(Blocks.PUMPKIN),
                    "the enclosed pumpkin was taken");
        });
    }

    @GameTest(template = "empty_20x3x20")
    public static void aFailedPumpkinIsRankedBehindUntriedWorkForThatFarmerOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        BlockPos nearLocal = new BlockPos(6, 1, 4);
        BlockPos farLocal = new BlockPos(14, 1, 4);
        installAttachedPumpkin(helper, nearLocal);
        installAttachedPumpkin(helper, farLocal);
        WorkItem near = new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, helper.absolutePos(nearLocal).asLong());
        WorkItem far = new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, helper.absolutePos(farLocal).asLong());
        VillageRecord village = FarmerWorkBehaviorGameTests.village(helper);
        village.farmWork().discoverAttachedPumpkins(level, 64, level.getGameTime());
        Villager farmer = FarmerWorkBehaviorGameTests.farmer(helper, village, new BlockPos(2, 1, 4));
        UUID farmerId = farmer.getUUID();
        long now = level.getGameTime();

        village.farmWork().holdWorkItem(farmerId, near, now);
        long held = village.farmWork().workItemHeldUntil(farmerId, near);
        helper.assertTrue(village.farmWork().isWorkItemHeld(farmerId, near, now), "the failed item was not held");
        helper.assertFalse(village.farmWork().isWorkItemHeld(UUID.randomUUID(), near, now),
                "one farmer's failure held the item from another farmer");

        // After the hold the nearer item is offered again, but behind the one never failed. The two
        // pumpkins may share a work cell or not, so dispatch and selection must both rank them.
        helper.assertValueEqual(village.dispatchFarmerWork(level, held), 1, "no cell was offered");
        helper.assertTrue(far.equals(village.farmWork().nextWorkItem(farmerId, farmer.blockPosition(),
                        java.util.List.of(WorkItem.Kind.ATTACHED_PUMPKIN), item -> true)),
                "the failed nearer pumpkin was chosen ahead of the untried farther one");
        village.farmWork().clearWorkItemHolds(near);
        helper.assertValueEqual(village.farmWork().workItemFailures(farmerId, near), 0,
                "clearing did not forget the failures");
        helper.succeed();
    }

    // ------------------------------------------------------------------ fixtures

    private static void installAttachedPumpkin(GameTestHelper helper, BlockPos pumpkin) {
        helper.setBlock(pumpkin.south().below(), Blocks.FARMLAND.defaultBlockState());
        helper.setBlock(pumpkin, Blocks.PUMPKIN.defaultBlockState());
        helper.setBlock(pumpkin.south(), Blocks.ATTACHED_PUMPKIN_STEM.defaultBlockState()
                .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH));
    }

    private static void installFloor(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    /** A farmer with free will and its ordinary Brain, in WORK with the given composter as its job site. */
    private static Villager ordinaryFarmer(GameTestHelper helper, VillageRecord village, BlockPos spawn,
                                           BlockPos composter) {
        ServerLevel level = helper.getLevel();
        Villager farmer = helper.spawn(EntityType.VILLAGER, spawn);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.refreshBrain(level);
        farmer.setVillagerXp(1);
        farmer.setOnGround(true);
        farmer.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(composter)));
        farmer.getBrain().setActiveActivityIfPossible(Activity.WORK);
        village.addMember(new VillagerPOIRecord(farmer.getUUID(), farmer.getName().getString(), "FARMER",
                null, null, null, farmer.getHealth(), VillagerPOIRecord.Status.ACTIVE, 0, level.getGameTime()));
        helper.assertTrue(village.refreshFarmerRoster(farmer), "farmer was not added to the village roster");
        return farmer;
    }
}

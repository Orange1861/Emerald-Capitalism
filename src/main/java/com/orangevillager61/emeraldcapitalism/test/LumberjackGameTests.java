package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.datafixers.util.Pair;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.entity.ai.LumberjackWorkBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerSessionCleanup;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.PerformanceTimingCounters;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnacePool;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.VillagerGoalPackages;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.schedule.Schedule;
import net.minecraft.world.entity.schedule.ScheduleBuilder;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Natural-AI tests for the lumberjack's Brain behavior. Every test spawns a real lumberjack with
 * its ordinary Brain at work hours and lets it do the whole job; no test constructs, starts, or
 * ticks the behavior.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class LumberjackGameTests {

    /**
     * Tests of one batch run side by side in neighbouring cells, and a lumberjack searches 24
     * blocks, so a furnace test must not share a batch with tests that build trees.
     */
    private static final String BATCH = "ecap_lumberjack_brain";
    private static final String PRODUCTION_BATCH = "ecap_lumberjack_production";
    /** Run alone: a neighbouring test's lumberjack must not claim these trees. */
    private static final String SURROUNDED_BATCH = "ecap_lumberjack_surrounded_tree";
    private static final String HIGH_BRANCH_BATCH = "ecap_lumberjack_high_branch";
    private static final long WORK_DAY_TIME = 2_500L;
    private static final BlockPos SAWMILL = new BlockPos(15, 1, 1);
    private static final BlockPos SECOND_SAWMILL = new BlockPos(13, 1, 1);
    private static final BlockPos TREE_BASE = new BlockPos(15, 1, 18);

    private LumberjackGameTests() {
    }

    // ------------------------------------------------------------------ felling and replanting

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 1_800)
    public static void lumberjackFellsASmallTreeCollectsItsLogsAndReplants(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the lumberjack has not replanted the tree it felled");
            helper.assertTrue(!helper.getLevel().getBlockState(base.above()).is(Blocks.OAK_LOG)
                            && !helper.getLevel().getBlockState(base.above(2)).is(Blocks.OAK_LOG),
                    "logs of the selected tree are still standing");
            helper.assertTrue(count(lumberjack, Items.OAK_LOG) >= 3,
                    "the felled logs did not reach the lumberjack's inventory");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 1_800)
    public static void lumberjackReachesLogsAboveItsHead(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 6);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the lumberjack did not finish a tall tree");
            helper.assertTrue(count(lumberjack, Items.OAK_LOG) >= 6,
                    "the upper logs of the tall tree were not all collected");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 2_600)
    public static void lumberjackReachesLogsTenBlocksAboveHead(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 12);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> helper.assertTrue(
                helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                "the lumberjack could not harvest a log ten blocks above its head"));
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 2_600)
    public static void lumberjackLooksUpAtTheLogItIsCutting(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 12);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);

        // Negative pitch looks up. Vanilla villagers stop at 40 degrees, so a steeper pitch
        // can only come from the lumberjack looking up the trunk.
        helper.succeedWhen(() -> helper.assertTrue(
                running(lumberjack) && lumberjack.getXRot() < -45.0F,
                "the lumberjack did not look up at a log above it"));
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 2_200)
    public static void twoLumberjacksNeverWorkTheSameTree(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        Villager first = lumberjack(helper, 15, 1, 3);
        Villager second = secondLumberjack(helper, 14, 1, 3);
        first.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        second.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the tree was not felled and replanted");
            helper.assertValueEqual(count(first, Items.OAK_LOG) + count(second, Items.OAK_LOG), 3,
                    "the two lumberjacks did not collect exactly the tree's three logs between them");
            // Leaves drop saplings at random, so the count of saplings left is not fixed; the one
            // planted base block above proves exactly one lumberjack replanted.
            helper.assertTrue(count(first, Items.OAK_SAPLING) + count(second, Items.OAK_SAPLING) >= 1,
                    "a sapling should have been used on the tree base");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 2_200)
    public static void lumberjackCutsABranchAttachedOnlyAtACorner(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        BlockPos branch = TREE_BASE.offset(1, 3, -1);
        // From 1.21.4 the test area has a barrier ceiling at this height, which would make the
        // branch read as a second trunk standing on solid ground.
        helper.setBlock(branch.below(), Blocks.AIR.defaultBlockState());
        helper.setBlock(branch, Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(branch.above(), Blocks.OAK_LEAVES.defaultBlockState());
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the tree was not felled and replanted");
            helper.assertTrue(!helper.getBlockState(branch).is(Blocks.OAK_LOG),
                    "the diagonal branch log was left standing");
            helper.assertTrue(count(lumberjack, Items.OAK_LOG) >= 4,
                    "the trunk and branch logs did not all reach the inventory");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = SURROUNDED_BATCH, timeoutTicks = 1_800)
    public static void lumberjackStandsWhereTheNextLogIsInReach(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        // Glass at head height leaves no room to stand beside the trunk, only two blocks out,
        // where stopping one block short puts the second log out of reach.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) {
                    helper.setBlock(TREE_BASE.offset(dx, 1, dz), Blocks.GLASS.defaultBlockState());
                }
            }
        }
        lumberjack(helper, 15, 1, 3);

        helper.succeedWhen(() -> {
            for (int height = 0; height < 3; height++) {
                helper.assertFalse(helper.getLevel()
                                .getBlockState(helper.absolutePos(TREE_BASE.above(height))).is(Blocks.OAK_LOG),
                        "log " + height + " is still standing");
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = HIGH_BRANCH_BATCH, timeoutTicks = 1_800)
    public static void lumberjackWalksUnderAHighBranchToCutIt(GameTestHelper helper) {
        prepareWork(helper);
        BlockPos base = new BlockPos(10, 1, 18);
        buildTree(helper, base, 6);
        // A branch climbing away from the trunk under leaves: nothing to stand on at its height,
        // and its end is too far to the side to cut from beside the trunk.
        List<BlockPos> branch = List.of(base.offset(1, 6, 0), base.offset(2, 7, 0),
                base.offset(3, 8, 0), base.offset(4, 9, 0), base.offset(5, 10, 0));
        branch.forEach(log -> {
            helper.setBlock(log, Blocks.OAK_LOG.defaultBlockState());
            helper.setBlock(log.above(), Blocks.OAK_LEAVES.defaultBlockState());
        });
        lumberjack(helper, 10, 1, 3);

        helper.succeedWhen(() -> {
            for (BlockPos log : branch) {
                helper.assertFalse(helper.getLevel().getBlockState(helper.absolutePos(log))
                        .is(Blocks.OAK_LOG), "the branch log at " + log + " is still standing");
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 2_200)
    public static void aTrunkStandingDiagonallyBesideATreeIsNotPartOfIt(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        BlockPos neighbour = TREE_BASE.offset(1, 0, 1);
        for (int height = 0; height < 3; height++) {
            helper.setBlock(neighbour.above(height), Blocks.OAK_LOG.defaultBlockState());
        }
        // The torch keeps the neighbour; were the two read as one tree, neither would be cut.
        helper.setBlock(neighbour.above().east(), Blocks.WALL_TORCH.defaultBlockState()
                .setValue(WallTorchBlock.FACING, Direction.EAST));
        lumberjack(helper, 15, 1, 3).getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the unmarked tree was not felled");
            for (int height = 0; height < 3; height++) {
                helper.assertTrue(helper.getBlockState(neighbour.above(height)).is(Blocks.OAK_LOG),
                        "the diagonal neighbour was cut");
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 1_800)
    public static void pathPlansAreTimedUnderTheLumberjackTaskThatAskedForThem(GameTestHelper helper) {
        prepareWork(helper);
        PerformanceTimingCounters.EventCountingScope counting =
                PerformanceTimingCounters.beginEventCountingScope();
        // Closed on a timeout too, so a failure cannot leave counting on for other tests.
        helper.runAfterDelay(1_790, counting::close);
        String selection = "helper/LumberjackWorkBehavior.findReachableTreeApproach";
        String walk = "vanilla/emeraldcapitalism:lumberjack_work";
        long selectionBefore = pathCalls(selection);
        long walkBefore = pathCalls(walk);
        buildTree(helper, TREE_BASE, 3);
        lumberjack(helper, 15, 1, 3);

        helper.succeedWhen(() -> {
            helper.assertTrue(pathCalls(selection) > selectionBefore,
                    "choosing a tree was not timed under its method: "
                            + PerformanceTimingCounters.pathTaskSnapshot().keySet());
            helper.assertTrue(pathCalls(walk) > walkBefore,
                    "walking to the tree was not timed under the lumberjack's walk target: "
                            + PerformanceTimingCounters.pathTaskSnapshot().keySet());
            counting.close();
        });
    }

    private static long pathCalls(String task) {
        PerformanceTimingCounters.Snapshot snapshot =
                PerformanceTimingCounters.pathTaskSnapshot().get(task);
        return snapshot == null ? 0L : snapshot.calls();
    }

    // ------------------------------------------------------------------ trees that are left alone

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 700)
    public static void isolatedLogsAreLeftAlone(GameTestHelper helper) {
        prepareWork(helper);
        BlockPos log = new BlockPos(15, 1, 10);
        helper.setBlock(log.below(), Blocks.DIRT.defaultBlockState());
        helper.setBlock(log, Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(log.above(), Blocks.OAK_LOG.defaultBlockState());
        lumberjack(helper, 15, 1, 3);
        standsUntouched(helper, List.of(log, log.above()), Blocks.OAK_LOG, "logs without a leaf canopy");
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 700)
    public static void horizontalLogConstructionsAreLeftAlone(GameTestHelper helper) {
        prepareWork(helper);
        BlockPos first = new BlockPos(15, 1, 10);
        helper.setBlock(first.below(), Blocks.DIRT.defaultBlockState());
        helper.setBlock(first, Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(first.east(), Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(first.east(2), Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(first.above(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(first.east().above(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(first.above(2), Blocks.OAK_LEAVES.defaultBlockState());
        lumberjack(helper, 15, 1, 3);
        standsUntouched(helper, List.of(first, first.east(), first.east(2)), Blocks.OAK_LOG,
                "a horizontal log construction");
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 700)
    public static void cherryTreesArePreserved(GameTestHelper helper) {
        prepareWork(helper);
        BlockPos base = new BlockPos(15, 1, 10);
        helper.setBlock(base.below(), Blocks.DIRT.defaultBlockState());
        for (int height = 0; height < 3; height++) {
            helper.setBlock(base.above(height), Blocks.CHERRY_LOG.defaultBlockState());
        }
        helper.setBlock(base.above(3), Blocks.CHERRY_LEAVES.defaultBlockState());
        helper.setBlock(base.above(2).west(), Blocks.CHERRY_LEAVES.defaultBlockState());
        helper.setBlock(base.above(2).east(), Blocks.CHERRY_LEAVES.defaultBlockState());
        lumberjack(helper, 15, 1, 3);
        standsUntouched(helper, List.of(base, base.above(), base.above(2)), Blocks.CHERRY_LOG,
                "a cherry tree");
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 700)
    public static void logsInsideTheLumberjacksHomeAreaAreLeftAlone(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getBrain().setMemory(MemoryModuleType.HOME,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(TREE_BASE.south())));
        BlockPos base = TREE_BASE;
        standsUntouched(helper, List.of(base, base.above(), base.above(2)), Blocks.OAK_LOG,
                "logs inside the protected home area");
    }

    // ------------------------------------------------------------------ the shared furnace

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 3_200)
    public static void lumberjackLoadsASharedFurnaceAndCollectsItsCharcoal(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        helper.succeedWhen(() -> {
            FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
            helper.assertTrue(count(lumberjack, Items.CHARCOAL) >= 8,
                    "the lumberjack has not collected the batch's charcoal");
            helper.assertValueEqual(count(lumberjack, Items.OAK_LOG), 0,
                    "the batch's logs were not all loaded into the furnace");
            helper.assertTrue(pool.claimOf(lumberjack.getUUID()).isEmpty(),
                    "the claim on the furnace was not released after the last charcoal was collected");
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getPendingCharcoalFurnace().isEmpty(),
                    "the saved furnace marker was not cleared after collection");
            FurnaceBlockEntity entity = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
            helper.assertTrue(entity != null && entity.getItem(0).isEmpty() && entity.getItem(2).isEmpty(),
                    "the furnace was not left empty");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_seed_batch", timeoutTicks = 4_000)
    public static void theBatchAfterTheFirstCharcoalGetsEnoughFuel(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        // Ten logs and no charcoal: one becomes planks, one the first charcoal, eight the next batch.
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 10));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        boolean[] toppedUp = {false};
        helper.succeedWhen(() -> {
            if (!toppedUp[0]) {
                helper.assertValueEqual(count(lumberjack, Items.CHARCOAL), 1,
                        "the first charcoal has not been collected");
                lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);
                toppedUp[0] = true;
            }
            helper.assertValueEqual(count(lumberjack, Items.CHARCOAL), 8,
                    "the full batch after the first charcoal has not been collected");
            FurnaceBlockEntity entity = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
            helper.assertTrue(entity != null && entity.getItem(0).isEmpty() && entity.getItem(2).isEmpty(),
                    "the furnace was not left empty");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_short_fuel", timeoutTicks = 2_000)
    public static void leftoverPlanksWithoutCharcoalTakeOnlyTheLogsTheyCanSmelt(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        FurnaceBlockEntity entity = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
        entity.setItem(1, new ItemStack(Items.OAK_PLANKS, 2));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 9));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        helper.succeedWhen(() -> {
            helper.assertValueEqual(count(lumberjack, Items.CHARCOAL), 3,
                    "two planks' worth of charcoal has not been collected");
            helper.assertValueEqual(count(lumberjack, Items.OAK_LOG), 6,
                    "more logs left the inventory than the fuel could smelt");
            helper.assertTrue(entity.getItem(0).isEmpty(), "logs were stranded in the furnace");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 1_500)
    public static void aFurnaceHoldingSomeoneElsesItemsIsNeverLoadedOrEmptied(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        FurnaceBlockEntity entity = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
        entity.setItem(0, new ItemStack(Items.COBBLESTONE, 5));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        helper.runAfterDelay(FurnacePool.RELOAD_GRACE_TICKS + 700, () -> {
            helper.assertValueEqual(entity.getItem(0).getCount(), 5,
                    "a player's input was changed by the lumberjack");
            helper.assertTrue(entity.getItem(0).is(Items.COBBLESTONE),
                    "a player's input was replaced");
            helper.assertValueEqual(count(lumberjack, Items.OAK_LOG), 8,
                    "logs were loaded into a furnace that held someone else's items");
            helper.succeed();
        });
    }

    @GameTest(template = "empty_20x3x20", batch = BATCH, timeoutTicks = 1_800)
    public static void aVillageWithNoPoolFurnaceOwesNoCharcoal(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        village.record().reconcileFurnacePool(helper.getLevel());
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(5.0D);
        BlockPos base = helper.absolutePos(TREE_BASE);

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getBlockState(base).is(Blocks.OAK_SAPLING),
                    "the tree was not felled");
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getCharcoalQuota() == 0.0D,
                    "a village without a pool furnace still owes charcoal");
        });
    }


    // ------------------------------------------------------------------ full inventory

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_full_waits_home", timeoutTicks = 3_000)
    public static void aFullLumberjackBreaksNothingWaitsAtItsSawmillAndThenFinishesTheTree(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 4);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        BlockPos base = helper.absolutePos(TREE_BASE);
        BlockPos sawmill = helper.absolutePos(SAWMILL);
        long[] filledAt = {-1L};
        boolean[] freed = {false};
        // Remembered, because succeedWhen retries a failed assertion on the next tick.
        boolean[] cutWhileFull = {false};
        LumberjackWorkBehavior[] work = {null};
        helper.onEachTick(() -> {
            if (filledAt[0] >= 0L && !freed[0]) {
                for (int height = 1; height < 4; height++) {
                    cutWhileFull[0] |= !helper.getLevel().getBlockState(base.above(height)).is(Blocks.OAK_LOG);
                }
            }
        });

        helper.succeedWhen(() -> {
            if (filledAt[0] < 0L) {
                helper.assertFalse(helper.getLevel().getBlockState(base).is(Blocks.OAK_LOG),
                        "waiting for the first log to be cut");
                work[0] = runningWork(lumberjack);
                helper.assertTrue(work[0] != null, "waiting for the work behavior");
                fillInventory(lumberjack);
                filledAt[0] = helper.getTick();
            }
            if (!freed[0]) {
                helper.assertTrue(helper.getTick() - filledAt[0] > 400L, "waiting while full");
                helper.assertTrue(lumberjack.blockPosition().closerThan(sawmill, 4.0D),
                        "a full lumberjack with no bank is not waiting at its sawmill: "
                                + lumberjack.blockPosition().subtract(sawmill));
                helper.assertTrue(work[0].taskStage() == TaskStage.SUSPEND
                                && work[0].lastInterruption() == TaskInterruption.FULL_INVENTORY,
                        "the tree task was not suspended for a full inventory: "
                                + work[0].taskStage() + " " + work[0].lastInterruption());
                lumberjack.getInventory().clearContent();
                freed[0] = true;
            }
            helper.assertFalse(cutWhileFull[0], "a full lumberjack broke a log");
            for (int height = 1; height < 4; height++) {
                helper.assertFalse(helper.getLevel().getBlockState(base.above(height)).is(Blocks.OAK_LOG),
                        "the tree was not finished once there was room");
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_no_room", timeoutTicks = 2_400)
    public static void aTreeIsNotStartedWithoutRoomForAllItsLogs(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 4);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        // Every slot but the three food slots, with room for two of the four logs.
        int lastWorkSlot = lumberjack.getInventory().getContainerSize() - 4;
        for (int slot = 0; slot < lastWorkSlot; slot++) {
            lumberjack.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
        lumberjack.getInventory().setItem(lastWorkSlot, new ItemStack(Items.OAK_LOG, 62));
        BlockPos base = helper.absolutePos(TREE_BASE);
        boolean[] freed = {false};
        boolean[] cutWithoutRoom = {false};
        helper.onEachTick(() -> {
            if (!freed[0]) {
                for (int height = 0; height < 4; height++) {
                    cutWithoutRoom[0] |= !helper.getLevel().getBlockState(base.above(height)).is(Blocks.OAK_LOG);
                }
            }
        });
        helper.runAfterDelay(600, () -> {
            LumberjackWorkBehavior work = runningWork(lumberjack);
            helper.assertTrue(work != null && work.currentTask(lumberjack) == VillagerTask.INVENTORY_FULL,
                    "a lumberjack without room is not waiting for it");
            helper.assertFalse(cutWithoutRoom[0], "a tree was started without room for its logs");
            lumberjack.getInventory().clearContent();
            freed[0] = true;
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(freed[0], "waiting without room");
            for (int height = 1; height < 4; height++) {
                helper.assertFalse(helper.getLevel().getBlockState(base.above(height)).is(Blocks.OAK_LOG),
                        "the tree was not felled once there was room");
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_suspended_tree", timeoutTicks = 2_400)
    public static void aPartlyCutTreeIsFinishedAfterItsTaskIsSuspended(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 6);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        BlockPos base = helper.absolutePos(TREE_BASE);
        LumberjackWorkBehavior[] work = {null};
        long[] tradedAt = {-1L};
        boolean[] checked = {false};
        helper.onEachTick(() -> {
            if (tradedAt[0] < 0L) {
                if (!helper.getLevel().getBlockState(base).is(Blocks.OAK_LOG) && runningWork(lumberjack) != null) {
                    work[0] = runningWork(lumberjack);
                    lumberjack.setTradingPlayer(player);
                    tradedAt[0] = helper.getTick();
                }
            } else if (!checked[0] && helper.getTick() - tradedAt[0] >= 5L) {
                helper.assertTrue(work[0].taskStage() == TaskStage.SUSPEND
                                && work[0].lastInterruption() == TaskInterruption.TRADE,
                        "trading did not suspend the tree task: " + work[0].taskStage()
                                + " " + work[0].lastInterruption());
                helper.assertTrue(helper.getLevel().getBlockState(base.above(5)).is(Blocks.OAK_LOG),
                        "the tree was already finished, so resuming it proves nothing");
                lumberjack.setTradingPlayer(null);
                checked[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(checked[0], "waiting for the interrupted tree");
            for (int height = 1; height < 6; height++) {
                helper.assertFalse(helper.getLevel().getBlockState(base.above(height)).is(Blocks.OAK_LOG),
                        "the suspended tree was not finished");
            }
            helper.assertTrue(work[0].taskStage() != TaskStage.SUSPEND, "the task never resumed");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_tree_chain", timeoutTicks = 2_400)
    public static void aLumberjackCutsTheNextTreeInTheChunkBeforeGoingHome(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 4);
        // The test area need not line up with chunks, so the neighbour is placed inside the chunk.
        BlockPos first = helper.absolutePos(TREE_BASE);
        int step = (first.getX() & 15) >= 6 ? -5 : 5;
        BlockPos neighbourBase = TREE_BASE.offset(step, 0, 0);
        buildTree(helper, neighbourBase, 4);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        BlockPos sawmill = helper.absolutePos(SAWMILL);
        BlockPos second = helper.absolutePos(neighbourBase);
        boolean[] reachedTrees = {false};
        boolean[] wentHomeBetween = {false};
        helper.onEachTick(() -> {
            boolean firstCut = !helper.getLevel().getBlockState(first.above(3)).is(Blocks.OAK_LOG);
            boolean secondCut = !helper.getLevel().getBlockState(second.above(3)).is(Blocks.OAK_LOG);
            reachedTrees[0] |= firstCut || secondCut;
            wentHomeBetween[0] |= reachedTrees[0] && !(firstCut && secondCut)
                    && lumberjack.blockPosition().closerThan(sawmill, 5.0D);
        });

        helper.succeedWhen(() -> {
            helper.assertFalse(wentHomeBetween[0], "the lumberjack went home between neighbouring trees");
            helper.assertFalse(helper.getLevel().getBlockState(first.above(3)).is(Blocks.OAK_LOG),
                    "the first tree is still standing");
            helper.assertFalse(helper.getLevel().getBlockState(second.above(3)).is(Blocks.OAK_LOG),
                    "the neighbouring tree is still standing");
        });
    }

    // ------------------------------------------------------------------ a tree that changes

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_changed_tree", timeoutTicks = 3_000)
    public static void aTreeChangedWhileBeingCutIsLeftAndWorkContinuesElsewhere(GameTestHelper helper) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 5);
        lumberjack(helper, 15, 1, 3);
        BlockPos base = helper.absolutePos(TREE_BASE);
        BlockPos second = new BlockPos(3, 1, 18);
        boolean[] changed = {false};
        boolean[] brokeReplacement = {false};
        helper.onEachTick(() -> {
            if (changed[0]) {
                for (int height = 1; height < 5; height++) {
                    brokeReplacement[0] |= !helper.getLevel().getBlockState(base.above(height)).is(Blocks.STONE);
                }
            }
        });

        helper.succeedWhen(() -> {
            if (!changed[0]) {
                helper.assertFalse(helper.getLevel().getBlockState(base).is(Blocks.OAK_LOG),
                        "waiting for the first log to be cut");
                for (int height = 1; height < 5; height++) {
                    helper.setBlock(TREE_BASE.above(height), Blocks.STONE.defaultBlockState());
                }
                buildTree(helper, second, 3);
                changed[0] = true;
            }
            helper.assertFalse(brokeReplacement[0], "the lumberjack broke a block that replaced its tree");
            for (int height = 0; height < 3; height++) {
                helper.assertFalse(helper.getLevel().getBlockState(helper.absolutePos(second.above(height)))
                        .is(Blocks.OAK_LOG), "the other tree has not been felled");
            }
        });
    }

    // ------------------------------------------------------------------ trading and sleeping

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_interrupt_trade", timeoutTicks = 2_000)
    public static void tradingStopsTheLumberjacksWorkAndWorkResumes(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        interruptionTest(helper, "trading", Activity.WORK,
                lumberjack -> lumberjack.setTradingPlayer(player),
                lumberjack -> lumberjack.setTradingPlayer(null));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_interrupt_sleep", timeoutTicks = 2_000)
    public static void sleepStopsTheLumberjacksWorkAndWorkResumes(GameTestHelper helper) {
        // A real bed: without one the villager wakes on its next tick, still raised to mattress height.
        BlockPos[] bed = {null};
        interruptionTest(helper, "sleep", Activity.REST, lumberjack -> {
            bed[0] = lumberjack.blockPosition();
            placeBed(helper.getLevel(), bed[0]);
            lumberjack.startSleeping(bed[0]);
            lumberjack.getBrain().setActiveActivityIfPossible(Activity.REST);
        }, lumberjack -> {
            helper.assertTrue(lumberjack.isSleeping(), "the lumberjack did not stay asleep");
            lumberjack.stopSleeping();
            // Taken away again, so no later test's villager claims it.
            removeBed(helper.getLevel(), bed[0]);
            lumberjack.getBrain().setActiveActivityIfPossible(Activity.WORK);
        });
    }

    private static void placeBed(ServerLevel level, BlockPos foot) {
        BlockState bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH);
        // Skip shape updates so neither half sees a missing partner while the other is placed.
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT), flags);
        level.setBlock(foot.south(), bed.setValue(BedBlock.PART, BedPart.HEAD), flags);
    }

    private static void removeBed(ServerLevel level, BlockPos foot) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(foot, Blocks.AIR.defaultBlockState(), flags);
        level.setBlock(foot.south(), Blocks.AIR.defaultBlockState(), flags);
    }

    // ------------------------------------------------------------------ furnace stages

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_two_furnaces", timeoutTicks = 3_200)
    public static void oneLumberjackUsesOnlyOneOfTwoFurnaces(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos first = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        BlockPos second = placeFurnace(helper, village, new BlockPos(11, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);
        boolean[] used = new boolean[2];
        helper.onEachTick(() -> {
            used[0] |= !furnaceAt(helper, first).getItem(0).isEmpty();
            used[1] |= !furnaceAt(helper, second).getItem(0).isEmpty();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(count(lumberjack, Items.CHARCOAL) >= 8, "the batch has not been collected");
            helper.assertTrue(used[0] != used[1], "one batch did not use exactly one furnace");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_blocked_furnace", timeoutTicks = 4_000)
    public static void anUnreachableFurnaceIsNotLoadedAndTreeWorkContinues(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos local = new BlockPos(13, 1, 5);
        for (BlockPos position : BlockPos.betweenClosed(local.offset(-3, 0, -3), local.offset(3, 2, 3))) {
            helper.setBlock(position, Blocks.GLASS.defaultBlockState());
        }
        BlockPos furnace = placeFurnace(helper, village, local);
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = batchLumberjack(helper, village);
        lumberjack.moveTo(helper.absoluteVec(new net.minecraft.world.phys.Vec3(18.5D, 1.0D, 3.5D)));

        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getTick() > FurnacePool.RELOAD_GRACE_TICKS + 600L,
                    "waiting past the first furnace requests");
            for (int height = 0; height < 3; height++) {
                helper.assertFalse(helper.getLevel()
                                .getBlockState(helper.absolutePos(TREE_BASE.above(height))).is(Blocks.OAK_LOG),
                        "an unreachable furnace stopped the tree work");
            }
            helper.assertTrue(furnaceAt(helper, furnace).getItem(0).isEmpty(),
                    "an unreachable furnace was loaded");
            helper.assertTrue(count(lumberjack, Items.OAK_LOG) >= 8, "the batch's logs went missing");
        });
    }

    /**
     * A sawmill walled in by stone, with no way to its standing spots: the walk home can only end
     * at the wall. The lumberjack must give the return up and cut the tree instead of trying again
     * and again at the wall.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_walled_in_sawmill", timeoutTicks = 3_000)
    public static void aLumberjackWhoCannotReachItsSawmillGivesUpTheReturnAndCutsTrees(GameTestHelper helper) {
        prepareWork(helper);
        for (BlockPos position : BlockPos.betweenClosed(new BlockPos(11, 1, 0), new BlockPos(19, 2, 6))) {
            helper.setBlock(position, Blocks.STONE.defaultBlockState());
        }
        for (BlockPos position : BlockPos.betweenClosed(new BlockPos(14, 1, 1), new BlockPos(16, 2, 3))) {
            helper.setBlock(position, Blocks.AIR.defaultBlockState());
        }
        helper.setBlock(SAWMILL, ECAPBlocks.SAWMILL.get().defaultBlockState());
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = lumberjack(helper, 4, 1, 12);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        helper.succeedWhen(() -> helper.assertTrue(
                count(lumberjack, Items.OAK_LOG) >= 3,
                "the lumberjack never left the wall around its sawmill to cut the tree"));
    }

    /** Standing close to the sawmill behind a wall is not being at it: the lumberjack walks round to see it. */
    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_sawmill_sight", timeoutTicks = 1_200)
    public static void aLumberjackBehindAWallFromItsSawmillWalksToWhereItSeesIt(GameTestHelper helper) {
        prepareWork(helper);
        for (BlockPos position : BlockPos.betweenClosed(new BlockPos(12, 1, 2), new BlockPos(18, 2, 2))) {
            helper.setBlock(position, Blocks.STONE.defaultBlockState());
        }
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        BlockPos sawmill = helper.absolutePos(SAWMILL);

        helper.succeedWhen(() -> {
            var hit = helper.getLevel().clip(new net.minecraft.world.level.ClipContext(
                    lumberjack.getEyePosition(), net.minecraft.world.phys.Vec3.atCenterOf(sawmill),
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, lumberjack));
            helper.assertTrue(hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS
                            || hit.getBlockPos().equals(sawmill),
                    "the lumberjack stayed where a wall hides its sawmill");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_input_removed", timeoutTicks = 4_000)
    public static void logsRemovedFromTheFurnaceAreOwedAgain(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);
        boolean[] removed = {false};

        helper.succeedWhen(() -> {
            if (!removed[0]) {
                helper.assertTrue(batchLoaded(lumberjack, furnaceAt(helper, furnace)),
                        "waiting for the batch to be loaded");
                furnaceAt(helper, furnace).setItem(0, ItemStack.EMPTY);
                removed[0] = true;
            }
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                    .getCharcoalQuota() >= 7.0D, "the removed logs' charcoal is not owed again");
            helper.assertTrue(village.record().getFurnacePool(helper.getLevel().getGameTime())
                    .claimOf(lumberjack.getUUID()).isEmpty(), "the claim on the emptied furnace survived");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_foreign_output", timeoutTicks = 3_000)
    public static void itemsSomeoneElsePutInTheOutputAreNeverTaken(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);
        long[] placedAt = {-1L};

        helper.succeedWhen(() -> {
            if (placedAt[0] < 0L) {
                helper.assertTrue(batchLoaded(lumberjack, furnaceAt(helper, furnace)),
                        "waiting for the batch to be loaded");
                furnaceAt(helper, furnace).setItem(2, new ItemStack(Items.COBBLESTONE, 3));
                placedAt[0] = helper.getTick();
            }
            helper.assertTrue(helper.getTick() - placedAt[0] > 600L, "waiting for collection checks");
            helper.assertValueEqual(furnaceAt(helper, furnace).getItem(2).getCount(), 3,
                    "someone else's output");
            helper.assertValueEqual(count(lumberjack, Items.COBBLESTONE), 0,
                    "someone else's items taken by the lumberjack");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_full_collection", timeoutTicks = 5_000)
    public static void aFullInventoryAtCollectionKeepsTheClaimAndCollectsLater(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);
        long[] filledAt = {-1L};
        boolean[] freed = {false};

        helper.succeedWhen(() -> {
            FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
            if (filledAt[0] < 0L) {
                helper.assertTrue(batchLoaded(lumberjack, furnaceAt(helper, furnace)),
                        "waiting for the batch to be loaded");
                fillInventory(lumberjack);
                filledAt[0] = helper.getTick();
            }
            if (!freed[0]) {
                // Longer than the whole batch takes to smelt.
                helper.assertTrue(helper.getTick() - filledAt[0] > FurnacePool.SMELT_TICKS_PER_ITEM * 9L,
                        "waiting for the batch to smelt");
                helper.assertTrue(pool.claimOf(lumberjack.getUUID()).isPresent(),
                        "a full lumberjack lost its claim");
                helper.assertValueEqual(furnaceAt(helper, furnace).getItem(2).getCount(), 8,
                        "charcoal waiting in the furnace");
                lumberjack.getInventory().clearContent();
                freed[0] = true;
            }
            helper.assertValueEqual(count(lumberjack, Items.CHARCOAL), 8, "collected charcoal");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_claim_kept", timeoutTicks = 3_000)
    public static void panicAndRestKeepALoadedFurnaceClaim(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(batchLoaded(lumberjack, furnaceAt(helper, furnace)),
                        "waiting for the batch to be loaded"))
                .thenExecute(() -> {
                    lumberjack.setNoAi(true);
                    FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
                    for (Activity activity : List.of(Activity.PANIC, Activity.REST)) {
                        lumberjack.getBrain().setActiveActivityIfPossible(activity);
                        lumberjack.getBrain().tick(helper.getLevel(), lumberjack);
                        lumberjack.getBrain().tick(helper.getLevel(), lumberjack);
                        helper.assertTrue(pool.claimOf(lumberjack.getUUID()).isPresent(),
                                activity + " released a claim on a loaded furnace");
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_holder_dies", timeoutTicks = 6_000)
    public static void anotherLumberjackCollectsTheBatchOfOneThatDied(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager holder = batchLumberjack(helper, village);
        Villager[] heir = {null};

        helper.succeedWhen(() -> {
            if (heir[0] == null) {
                helper.assertTrue(batchLoaded(holder, furnaceAt(helper, furnace)),
                        "waiting for the batch to be loaded");
                holder.remove(Entity.RemovalReason.KILLED);
                heir[0] = secondLumberjack(helper, 14, 1, 3);
                village.record().addMember(member(heir[0], helper.getLevel()));
                heir[0].getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
                heir[0].getInventory().addItem(new ItemStack(Items.CHARCOAL));
                heir[0].getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);
            }
            // The dead lumberjack's eight, then its own eight.
            helper.assertTrue(count(heir[0], Items.CHARCOAL) >= 16,
                    "the next lumberjack has not collected both batches: " + count(heir[0], Items.CHARCOAL));
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_saved_mid_batch", timeoutTicks = 2_000)
    public static void aLoadedBatchSurvivesSavingAndLoadingTheLumberjack(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = batchLumberjack(helper, village);

        helper.succeedWhen(() -> {
            helper.assertTrue(batchLoaded(lumberjack, furnaceAt(helper, furnace)),
                    "waiting for the batch to be loaded");
            lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(3.0D);
            CompoundTag saved = lumberjack.saveWithoutId(new CompoundTag());
            Villager loaded = new Villager(EntityType.VILLAGER, helper.getLevel());
            loaded.load(saved);
            var production = loaded.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
            helper.assertTrue(production.getCharcoalQuota() == 3.0D, "the owed charcoal was not saved");
            helper.assertTrue(production.getPendingCharcoalFurnace()
                    .map(position -> position.pos().equals(furnace)).orElse(false),
                    "the loaded furnace was not saved");
        });
    }

    private static Villager batchLumberjack(GameTestHelper helper, Village village) {
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);
        return lumberjack;
    }

    private static boolean batchLoaded(Villager lumberjack, FurnaceBlockEntity furnace) {
        return lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                .getPendingCharcoalFurnace().isPresent() && !furnace.getItem(0).isEmpty();
    }

    private static FurnaceBlockEntity furnaceAt(GameTestHelper helper, BlockPos position) {
        return (FurnaceBlockEntity) helper.getLevel().getBlockEntity(position);
    }

    private static void fillInventory(Villager villager) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            villager.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
    }

    // ------------------------------------------------------------------ interruptions

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_interrupt_panic", timeoutTicks = 2_000)
    public static void panicStopsTheLumberjacksWorkAndWorkResumes(GameTestHelper helper) {
        interruptionTest(helper, Activity.PANIC);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_interrupt_rest", timeoutTicks = 2_000)
    public static void restStopsTheLumberjacksWorkAndWorkResumes(GameTestHelper helper) {
        interruptionTest(helper, Activity.REST);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_interrupt_raid", timeoutTicks = 2_000)
    public static void raidStopsTheLumberjacksWorkAndWorkResumes(GameTestHelper helper) {
        interruptionTest(helper, Activity.RAID);
    }

    // Each interruption test has its own batch: a paused lumberjack holds no tree reservation, and
    // a neighbouring test's lumberjack in the same batch could otherwise fell the tree it will resume.

    /**
     * Brain-level component test: the villager's AI is off and the test ticks its Brain once per
     * game tick, so the activity is under the test's control. The behavior is never ticked directly.
     */
    private static void interruptionTest(GameTestHelper helper, Activity interrupting) {
        interruptionTest(helper, interrupting.toString(), interrupting,
                lumberjack -> lumberjack.getBrain().setActiveActivityIfPossible(interrupting),
                lumberjack -> lumberjack.getBrain().setActiveActivityIfPossible(Activity.WORK));
    }

    private static void interruptionTest(GameTestHelper helper, String interrupting, Activity during,
                                         Consumer<Villager> begin, Consumer<Villager> end) {
        prepareWork(helper);
        buildTree(helper, TREE_BASE, 6);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.setNoAi(true);
        lumberjack.setOnGround(true);
        lumberjack.getBrain().setActiveActivityIfPossible(Activity.WORK);
        driveUntil(helper, lumberjack, 400, () -> running(lumberjack),
                "the lumberjack's work never started", () -> {
                    // The interrupting packages reapply the schedule (rest on every pass, panic and raid
                    // once calm), which at work time would end the interruption under the test.
                    Schedule usual = lumberjack.getBrain().getSchedule();
                    lumberjack.getBrain().setSchedule(
                            new ScheduleBuilder(new Schedule()).changeActivityAt(10, during).build());
                    begin.accept(lumberjack);
                    // The Brain stops a behavior of the old activity on its next tick.
                    driveFor(helper, lumberjack, 2, () -> null, () ->
                            driveFor(helper, lumberjack, 40, () -> !lumberjack.getBrain().isActive(during)
                                    ? interrupting + " did not last"
                                    : running(lumberjack)
                                    ? "the work behavior kept running during " + interrupting
                                    : ownsWalkTarget(lumberjack)
                                    ? "the lumberjack left a walk target during " + interrupting
                                    : null, () -> {
                                lumberjack.getBrain().setSchedule(usual);
                                end.accept(lumberjack);
                                // The Brain leaves a behavior of the old activity running, and with the AI
                                // off nothing consumes the walk target it keeps writing (a hiding
                                // place, a flee direction), so it is cleared on every tick here.
                                driveResuming(helper, lumberjack, 800,
                                        "the lumberjack's work did not resume after " + interrupting,
                                        helper::succeed);
                            }));
                });
    }

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 800)
    public static void aLumberjackThatLeavesHandsItsFurnaceClaimToTheVillage(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        long later = helper.getLevel().getGameTime() + FurnacePool.RELOAD_GRACE_TICKS + 1L;
        helper.assertTrue(pool.request(lumberjack.getUUID(), later).isPresent(),
                "the lumberjack was not given the furnace");

        // The same cleanup that unloading and dying run through.
        VillagerSessionCleanup.onEntityLeaveLevel(new EntityLeaveLevelEvent(lumberjack, helper.getLevel()));

        helper.assertTrue(pool.isOrphaned(furnace.asLong()),
                "the furnace was not handed to the village when its lumberjack left");
        helper.assertTrue(pool.claimOf(lumberjack.getUUID()).isEmpty(),
                "the departed lumberjack still holds a claim");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 800)
    public static void aProfessionChangeHandsTheFurnaceClaimToTheVillage(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        long later = helper.getLevel().getGameTime() + FurnacePool.RELOAD_GRACE_TICKS + 1L;
        pool.request(lumberjack.getUUID(), later);

        VillagerSessionCleanup.onProfessionChanged(lumberjack);

        helper.assertTrue(pool.isOrphaned(furnace.asLong()),
                "the furnace was not handed to the village when the lumberjack lost its profession");
        helper.succeed();
    }

    // ------------------------------------------------------------------ furnace edge cases

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 1_600)
    public static void aFurnaceRemovedWhileClaimedDropsTheClaimAndTheMarker(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        boolean[] removed = {false};
        helper.succeedWhen(() -> {
            FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
            // The registry manager reads one village's chunks at a time, many tests deep; this
            // calls the same throttled production reconciliation directly.
            village.record().reconcileFurnacePool(helper.getLevel());
            if (!removed[0]) {
                if (pool.claimOf(lumberjack.getUUID()).isPresent()
                        && lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                        .getPendingCharcoalFurnace().isPresent()) {
                    // The batch is loaded: now the furnace disappears.
                    helper.getLevel().setBlock(furnace, Blocks.AIR.defaultBlockState(), 3);
                    removed[0] = true;
                }
                helper.fail("waiting for the lumberjack to load the furnace");
            }
            helper.assertFalse(pool.containsFurnace(furnace.asLong()),
                    "the removed furnace stayed in the pool");
            helper.assertTrue(pool.claimOf(lumberjack.getUUID()).isEmpty(),
                    "the claim on a removed furnace survived");
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getPendingCharcoalFurnace().isEmpty(),
                    "the saved furnace marker survived the furnace");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 6_000)
    public static void twoLumberjacksShareOneFurnaceOneAfterTheOther(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        placeFurnace(helper, village, new BlockPos(13, 1, 3));
        Villager first = lumberjack(helper, 15, 1, 3);
        Villager second = secondLumberjack(helper, 14, 1, 3);
        for (Villager worker : List.of(first, second)) {
            village.record().addMember(member(worker, helper.getLevel()));
            worker.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
            worker.getInventory().addItem(new ItemStack(Items.CHARCOAL));
            worker.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);
        }

        helper.onEachTick(() -> {
            FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
            helper.assertFalse(pool.claimOf(first.getUUID()).isPresent()
                            && pool.claimOf(second.getUUID()).isPresent(),
                    "two lumberjacks held claims on the one furnace at the same time");
        });
        helper.succeedWhen(() -> {
            FurnacePool pool = village.record().getFurnacePool(helper.getLevel().getGameTime());
            helper.assertTrue(count(first, Items.CHARCOAL) >= 8 && count(second, Items.CHARCOAL) >= 8,
                    "both lumberjacks should eventually collect their batch's charcoal: first charcoal="
                            + count(first, Items.CHARCOAL) + " logs=" + count(first, Items.OAK_LOG)
                            + " claim=" + pool.claimOf(first.getUUID()).isPresent()
                            + ", second charcoal=" + count(second, Items.CHARCOAL)
                            + " logs=" + count(second, Items.OAK_LOG)
                            + " claim=" + pool.claimOf(second.getUUID()).isPresent()
                            + ", queue=" + pool.queueOrder().size() + " furnaces=" + pool.furnaces().size()
                            + ", firstQuota=" + first.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getCharcoalQuota()
                            + " secondQuota=" + second.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getCharcoalQuota());
            helper.assertValueEqual(count(first, Items.OAK_LOG) + count(second, Items.OAK_LOG), 0,
                    "a batch's logs were left in an inventory");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 1_400)
    public static void aLumberjackNeverUsesAnotherVillagesFurnace(GameTestHelper helper) {
        prepareWork(helper);
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        VillageRecord villageA = registry.getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(new BlockPos(2, 1, 2)), box(helper, 0, 9));
        VillageRecord villageB = registry.getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(SAWMILL), box(helper, 10, 19));
        footprint(helper, registry, 0, 9);
        footprint(helper, registry, 10, 19);
        helper.setBlock(new BlockPos(5, 1, 3), Blocks.FURNACE.defaultBlockState());
        BlockPos foreign = helper.absolutePos(new BlockPos(5, 1, 3));
        helper.assertTrue(villageA.acceptFurnaceSighting(level, foreign),
                "village A did not accept its own furnace");
        helper.assertFalse(villageB.acceptFurnaceSighting(level, foreign),
                "village B accepted a furnace outside its bounds");

        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        villageB.addMember(member(lumberjack, level));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        lumberjack.getInventory().addItem(new ItemStack(Items.CHARCOAL));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setCharcoalQuota(8.0D);

        helper.runAfterDelay(FurnacePool.RELOAD_GRACE_TICKS + 700, () -> {
            helper.assertTrue(villageA.getFurnacePool(level.getGameTime())
                            .claimOf(lumberjack.getUUID()).isEmpty(),
                    "a lumberjack claimed another village's furnace");
            helper.assertTrue(((FurnaceBlockEntity) level.getBlockEntity(foreign)).getItem(0).isEmpty(),
                    "another village's furnace was loaded");
            helper.assertValueEqual(count(lumberjack, Items.OAK_LOG), 8,
                    "the lumberjack's logs left its inventory without a furnace of its own village");
            helper.succeed();
        });
    }

    /** A saved furnace marker becomes a claim again, as after a save and reload. */
    @GameTest(template = "empty_20x3x20", batch = PRODUCTION_BATCH, timeoutTicks = 900)
    public static void aSavedFurnaceMarkerIsRestoredAsAClaimAndItsCharcoalCollected(GameTestHelper helper) {
        prepareWork(helper);
        Village village = village(helper);
        BlockPos furnace = placeFurnace(helper, village, new BlockPos(13, 1, 3));
        FurnaceBlockEntity entity = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
        entity.setItem(2, new ItemStack(Items.CHARCOAL, 3));
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, helper.getLevel()));
        lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                .setPendingCharcoalFurnace(GlobalPos.of(helper.getLevel().dimension(), furnace));

        helper.succeedWhen(() -> {
            helper.assertTrue(count(lumberjack, Items.CHARCOAL) >= 3,
                    "the restored claim did not collect the charcoal waiting in the furnace");
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getPendingCharcoalFurnace().isEmpty(),
                    "the saved marker was not cleared after the claim finished");
        });
    }

    // ------------------------------------------------------------------ village claims

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_mill_spot", timeoutTicks = 1_800)
    public static void aTreeOnALumbermillSpotIsCutBesideTheSawmillAndTheBuildingStays(GameTestHelper helper) {
        prepareWork(helper);
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        BlockPos spot = new BlockPos(15, 1, 8);
        BlockPos wall = spot.east();
        helper.setBlock(spot, Blocks.OAK_SAPLING.defaultBlockState());
        helper.setBlock(wall, Blocks.OAK_LOG.defaultBlockState());
        helper.setBlock(wall.above(), Blocks.OAK_LOG.defaultBlockState());
        BlockPos min = helper.absolutePos(spot);
        BlockPos max = helper.absolutePos(wall.above());
        registry.recordLumbermillTrees(level, BoundingBox.fromCorners(min, max));
        buildTree(helper, spot, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(min).is(Blocks.OAK_SAPLING),
                    "the tree on the lumbermill's spot was not felled and replanted");
            helper.assertTrue(level.getBlockState(helper.absolutePos(wall)).is(Blocks.OAK_LOG)
                            && level.getBlockState(max).is(Blocks.OAK_LOG),
                    "the lumberjack cut a log of the building");
            helper.assertTrue(registry.isSaplingSpot(min), "the replanted spot was not recorded");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_village_spot", timeoutTicks = 1_800)
    public static void anyMemberHarvestsAndReplantsAVillageSapling(GameTestHelper helper) {
        prepareWork(helper);
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        Village village = village(helper);
        BlockPos spot = new BlockPos(15, 1, 8);
        BlockPos base = helper.absolutePos(spot);
        // Recorded for the village by nobody now alive: the village owns it.
        registry.recordPlantedSapling(village.record(), base, Blocks.OAK_SAPLING);
        buildTree(helper, spot, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        village.record().addMember(member(lumberjack, level));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(base).is(Blocks.OAK_SAPLING),
                    "a member did not harvest the village's grown sapling");
            helper.assertTrue(village.record().getSaplingSpots().contains(base),
                    "the replanted sapling is not recorded on the village");
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_foreign_tree", timeoutTicks = 700)
    public static void aTreeInsideAnotherVillageIsLeftAlone(GameTestHelper helper) {
        prepareWork(helper);
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        VillageRecord home = registry.getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(new BlockPos(2, 1, 2)), box(helper, 0, 9));
        registry.getOrCreateVillage(UUID.randomUUID(), helper.absolutePos(SAWMILL), box(helper, 10, 19));
        buildTree(helper, TREE_BASE, 3);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        // The sawmill stands in the home village, far enough from the tree not to protect it.
        BlockPos homeSawmill = new BlockPos(5, 1, 1);
        helper.setBlock(homeSawmill, ECAPBlocks.SAWMILL.get().defaultBlockState());
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(homeSawmill)));
        home.addMember(member(lumberjack, level));
        standsUntouched(helper, List.of(TREE_BASE, TREE_BASE.above(), TREE_BASE.above(2)), Blocks.OAK_LOG,
                "a tree inside another village");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_lumberjack_outside_quota", timeoutTicks = 1_800)
    public static void logsCutOutsideTheVillageStillCountTowardsCharcoal(GameTestHelper helper) {
        prepareWork(helper);
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        VillageRecord home = registry.getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(SAWMILL), box(helper, 10, 19));
        footprint(helper, registry, 10, 19);
        BlockPos furnace = placeFurnace(helper, new Village(home), new BlockPos(13, 1, 3));
        helper.assertTrue(home.getFurnacePool(level.getGameTime()).containsFurnace(furnace.asLong()),
                "the village did not accept its furnace");
        // Beyond the job site's protected area as well as the village bounds.
        BlockPos tree = new BlockPos(3, 1, 18);
        buildTree(helper, tree, 6);
        Villager lumberjack = lumberjack(helper, 15, 1, 3);
        home.addMember(member(lumberjack, level));
        lumberjack.getInventory().addItem(new ItemStack(Items.OAK_SAPLING));

        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(helper.absolutePos(tree)).is(Blocks.OAK_SAPLING),
                    "the tree outside the village was not felled");
            helper.assertTrue(lumberjack.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                            .getCharcoalQuota() > 0.0D,
                    "logs cut outside the village were not counted towards charcoal");
        });
    }

    // ------------------------------------------------------------------ composition

    @GameTest(template = "empty_3x3x3")
    public static void lumberjackWorkPackageReplacesVanillaMoversAndOtherJobsKeepThem(GameTestHelper helper) {
        List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> lumberjack =
                VillagerGoalPackages.getWorkPackage(ECAPVillagerProfessions.LUMBERJACK.get(), 0.5F);
        helper.assertValueEqual(count(lumberjack, LumberjackWorkBehavior.class), 1,
                "the lumberjack's work package must hold exactly one work behavior");
        helper.assertValueEqual(countNamed(lumberjack, "RunOne"), 1,
                "the lumberjack must keep only vanilla's look-around gate");
        // Vanilla's job-site walker is the package's only priority-2 entry.
        helper.assertValueEqual(countAtPriority(lumberjack, 2), 0,
                "vanilla's pull back to the job site must not run beside the lumberjack's work");
        helper.assertValueEqual(countAtPriority(VillagerGoalPackages.getWorkPackage(
                VillagerProfession.FARMER, 0.5F), 2), 1,
                "control: a farmer's work package keeps vanilla's job-site walker");
        for (VillagerProfession other : List.of(VillagerProfession.FARMER, VillagerProfession.LIBRARIAN,
                VillagerProfession.NONE)) {
            List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> work =
                    VillagerGoalPackages.getWorkPackage(other, 0.5F);
            helper.assertValueEqual(count(work, LumberjackWorkBehavior.class), 0,
                    "a non-lumberjack work package received the lumberjack behavior: " + other);
        }
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3")
    public static void lumberjackWorkRunsOnlyOnTheBrain(GameTestHelper helper) {
        Villager villager = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        villager.setVillagerData(villager.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        villager.refreshBrain(helper.getLevel());
        boolean legacyGoal = villager.goalSelector.getAvailableGoals().stream()
                .anyMatch(goal -> goal.getGoal().getClass().getSimpleName().contains("Lumberjack"));
        helper.assertFalse(legacyGoal, "a lumberjack goal is still registered on the GoalSelector");
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3")
    public static void lumberjackPicksUpSaplingsLogsAndSticks(GameTestHelper helper) {
        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        for (Item item : List.of(Items.OAK_SAPLING, Items.OAK_LOG, Items.STICK)) {
            helper.assertTrue(com.orangevillager61.emeraldcapitalism.util.VillagerPickupCompat.wants(
                            lumberjack, helper.getLevel(), new ItemStack(item)),
                    "the lumberjack did not accept " + item + " when its work inventory had space");
        }
        helper.succeed();
    }

    // ------------------------------------------------------------------ fixtures

    private record Village(VillageRecord record) {
    }

    /** Work hours, mob griefing on, and a dirt floor; the Brain needs WORK hours and a job site. */
    private static void prepareWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(WORK_DAY_TIME);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.DIRT.defaultBlockState());
            }
        }
        helper.setBlock(SAWMILL, ECAPBlocks.SAWMILL.get().defaultBlockState());
    }

    /** A normally registered lumberjack with its ordinary Brain, employed at the sawmill. */
    private static Villager lumberjack(GameTestHelper helper, int x, int y, int z) {
        ServerLevel level = helper.getLevel();
        Villager lumberjack = helper.spawnWithNoFreeWill(EntityType.VILLAGER, x, y, z);
        lumberjack.setVillagerData(lumberjack.getVillagerData()
                .setProfession(ECAPVillagerProfessions.LUMBERJACK.get()));
        // Keeps vanilla from resetting a level-one, zero-XP villager with no job on its first tick.
        lumberjack.setVillagerXp(1);
        lumberjack.refreshBrain(level);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(level.dimension(), helper.absolutePos(SAWMILL)));
        return lumberjack;
    }

    /**
     * A lumberjack with its own sawmill. Vanilla takes the job site from one of two villagers that
     * share it, and without one a villager never starts work.
     */
    private static Villager secondLumberjack(GameTestHelper helper, int x, int y, int z) {
        helper.setBlock(SECOND_SAWMILL, ECAPBlocks.SAWMILL.get().defaultBlockState());
        Villager lumberjack = lumberjack(helper, x, y, z);
        lumberjack.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(helper.getLevel().dimension(), helper.absolutePos(SECOND_SAWMILL)));
        return lumberjack;
    }

    private static void buildTree(GameTestHelper helper, BlockPos base, int logs) {
        helper.setBlock(base.below(), Blocks.DIRT.defaultBlockState());
        for (int height = 0; height < logs; height++) {
            helper.setBlock(base.above(height), Blocks.OAK_LOG.defaultBlockState());
        }
        BlockPos top = base.above(logs - 1);
        helper.setBlock(top.above(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(top.west(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(top.east(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(top.north(), Blocks.OAK_LEAVES.defaultBlockState());
        helper.setBlock(top.south(), Blocks.OAK_LEAVES.defaultBlockState());
    }

    private static void standsUntouched(GameTestHelper helper, List<BlockPos> positions, net.minecraft.world.level.block.Block block,
                                        String what) {
        helper.runAfterDelay(500, () -> {
            for (BlockPos position : positions) {
                helper.assertTrue(helper.getLevel().getBlockState(helper.absolutePos(position)).is(block),
                        "the lumberjack cut " + what);
            }
            helper.succeed();
        });
    }

    /** The whole template is one village with a lumbermill footprint around the sawmill end. */
    private static Village village(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        VillageRegistryData registry = VillageRegistryData.get(level);
        BlockPos min = helper.absolutePos(new BlockPos(0, 0, 0));
        BlockPos max = helper.absolutePos(new BlockPos(19, 3, 19));
        VillageRecord record = registry.getOrCreateVillage(UUID.randomUUID(), helper.absolutePos(SAWMILL),
                new AABB(min.getX(), min.getY(), min.getZ(),
                        max.getX() + 1.0D, max.getY() + 1.0D, max.getZ() + 1.0D));
        BlockPos footMin = helper.absolutePos(new BlockPos(10, 0, 0));
        BlockPos footMax = helper.absolutePos(new BlockPos(19, 3, 8));
        registry.addLumbermillFootprint(new BoundingBox(footMin.getX(), footMin.getY(), footMin.getZ(),
                footMax.getX(), footMax.getY(), footMax.getZ()));
        return new Village(record);
    }

    private static BlockPos placeFurnace(GameTestHelper helper, Village village, BlockPos local) {
        helper.setBlock(local, Blocks.FURNACE.defaultBlockState());
        BlockPos furnace = helper.absolutePos(local);
        village.record().acceptFurnaceSighting(helper.getLevel(), furnace);
        return furnace;
    }

    private static VillagerPOIRecord member(Villager villager, ServerLevel level) {
        return new VillagerPOIRecord(villager.getUUID(), villager.getName().getString(),
                ECAPVillagerProfessions.LUMBERJACK.get().name(), null, null, null, villager.getHealth(),
                VillagerPOIRecord.Status.ACTIVE, 0, level.getGameTime());
    }

    private static boolean running(Villager villager) {
        return villager.getBrain().getRunningBehaviors().stream()
                .anyMatch(behavior -> behavior instanceof LumberjackWorkBehavior);
    }

    private static LumberjackWorkBehavior runningWork(Villager villager) {
        return villager.getBrain().getRunningBehaviors().stream()
                .filter(LumberjackWorkBehavior.class::isInstance)
                .map(LumberjackWorkBehavior.class::cast)
                .findFirst()
                .orElse(null);
    }

    private static boolean ownsWalkTarget(Villager villager) {
        return "emeraldcapitalism:lumberjack_work".equals(BrainMovementIntent.ownerOf(
                villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null)));
    }

    /** Ticks the Brain once per game tick until {@code condition} holds, then runs {@code next}. */
    private static void driveUntil(GameTestHelper helper, Villager villager, int remaining,
                                   BooleanSupplier condition, String failure, Runnable next) {
        villager.getBrain().tick(helper.getLevel(), villager);
        if (condition.getAsBoolean()) {
            next.run();
            return;
        }
        if (remaining <= 0) {
            helper.fail(failure);
            return;
        }
        helper.runAfterDelay(1, () -> driveUntil(helper, villager, remaining - 1, condition, failure, next));
    }

    /**
     * Resumes work after an interruption. The Brain leaves a behavior of the old activity running and
     * it keeps writing a walk target that nothing consumes while the AI is off. Work can only start
     * while no walk target exists, and the start attempt comes before those writes, so the target is
     * cleared before each Brain tick.
     */
    private static void driveResuming(GameTestHelper helper, Villager villager, int remaining,
                                      String failure, Runnable next) {
        if (!ownsWalkTarget(villager)) {
            villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        }
        villager.getBrain().tick(helper.getLevel(), villager);
        if (running(villager)) {
            next.run();
            return;
        }
        if (remaining <= 0) {
            helper.fail(failure);
            return;
        }
        helper.runAfterDelay(1, () -> driveResuming(helper, villager, remaining - 1, failure, next));
    }

    /** Ticks the Brain for {@code ticks} game ticks; a non-null violation fails the test. */
    private static void driveFor(GameTestHelper helper, Villager villager, int ticks,
                                 Supplier<String> violation, Runnable next) {
        villager.getBrain().tick(helper.getLevel(), villager);
        String broken = violation.get();
        if (broken != null) {
            helper.fail(broken);
            return;
        }
        if (ticks <= 1) {
            next.run();
            return;
        }
        helper.runAfterDelay(1, () -> driveFor(helper, villager, ticks - 1, violation, next));
    }

    private static AABB box(GameTestHelper helper, int minX, int maxX) {
        BlockPos min = helper.absolutePos(new BlockPos(minX, 0, 0));
        BlockPos max = helper.absolutePos(new BlockPos(maxX, 3, 19));
        return new AABB(min.getX(), min.getY(), min.getZ(),
                max.getX() + 1.0D, max.getY() + 1.0D, max.getZ() + 1.0D);
    }

    private static void footprint(GameTestHelper helper, VillageRegistryData registry, int minX, int maxX) {
        BlockPos min = helper.absolutePos(new BlockPos(minX, 0, 0));
        BlockPos max = helper.absolutePos(new BlockPos(maxX, 3, 8));
        registry.addLumbermillFootprint(new BoundingBox(min.getX(), min.getY(), min.getZ(),
                max.getX(), max.getY(), max.getZ()));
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

    private static int count(List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> entries, Class<?> type) {
        return (int) entries.stream().filter(entry -> entry.getSecond().getClass() == type).count();
    }

    private static int countAtPriority(List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> entries,
                                       int priority) {
        return (int) entries.stream().filter(entry -> entry.getFirst() == priority).count();
    }

    private static int countNamed(List<Pair<Integer, ? extends BehaviorControl<? super Villager>>> entries,
                                  String simpleName) {
        return (int) entries.stream()
                .filter(entry -> entry.getSecond().getClass().getSimpleName().equals(simpleName)).count();
    }
}

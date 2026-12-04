package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.entity.ai.FarmerWorkBehavior;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItem;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillagerPOIRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Component and natural tests of the farmer's village work as a Brain behavior: dispatch with no
 * range limit, ledger-backed claims, and the interruptions that must end a task and give its work
 * back.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class FarmerWorkBehaviorGameTests {

    private static final BlockPos FARMER_LOCAL = new BlockPos(2, 1, 2);
    private static final BlockPos WORK_LOCAL = new BlockPos(16, 1, 16);

    private FarmerWorkBehaviorGameTests() {
    }

    /** A farmer whose farmer work has started on one repair item that is still far from it. */
    private record Running(VillageRecord village, Villager farmer, BlockPos work, FarmerWorkBehavior behavior) {
    }

    // ------------------------------------------------------------------ claims

    @GameTest(template = "empty_20x3x20")
    public static void aFarmerWorkClaimIsLedgerBackedAndAStaleClaimReleasesNothing(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        VillageRecord village = village(helper);
        BlockPos work = helper.absolutePos(WORK_LOCAL);
        village.addFarmland(work);
        village.addToRepairQueue(work);
        Villager farmer = farmer(helper, village, FARMER_LOCAL);
        helper.assertValueEqual(village.dispatchFarmerWork(level, level.getGameTime()), 1,
                "the farmer should receive the queued work");
        WorkItem item = new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, work.asLong());

        Optional<ClaimLedger.Claim> first = village.farmWork().claimWorkItem(farmer.getUUID(), item);
        helper.assertTrue(first.isPresent(), "the leased farmer could not claim its item");
        helper.assertTrue(village.farmWork().isClaimCurrent(first.get()), "the new claim is not current");
        helper.assertTrue(first.get().owner().equals(farmer.getUUID()), "the claim is not owned by the farmer");
        helper.assertTrue(village.farmWork().claimWorkItem(farmer.getUUID(), item).isEmpty(),
                "the same item was claimed twice");
        helper.assertTrue(village.getClaimedPositions().contains(work), "the claim is not recorded on the village");

        helper.assertTrue(village.farmWork().releaseWorkItem(farmer.getUUID(), item, first.get()),
                "the owner could not release its claim");
        helper.assertFalse(village.farmWork().isClaimCurrent(first.get()), "a released claim is still current");

        Optional<ClaimLedger.Claim> second = village.farmWork().claimWorkItem(farmer.getUUID(), item);
        helper.assertTrue(second.isPresent(), "the item could not be claimed again after release");
        helper.assertTrue(second.get().generation() > first.get().generation(),
                "a new claim did not get a newer generation");
        helper.assertFalse(village.farmWork().releaseWorkItem(farmer.getUUID(), item, first.get()),
                "a stale claim released the newer claim");
        helper.assertTrue(village.farmWork().isClaimCurrent(second.get()), "the newer claim was lost");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20")
    public static void aSecondFarmerCannotClaimWorkInAnotherFarmersCell(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        VillageRecord village = village(helper);
        BlockPos work = helper.absolutePos(WORK_LOCAL);
        village.addFarmland(work);
        village.addToRepairQueue(work);
        Villager first = farmer(helper, village, FARMER_LOCAL);
        Villager second = farmer(helper, village, new BlockPos(3, 1, 2));
        village.dispatchFarmerWork(level, level.getGameTime());
        WorkItem item = new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, work.asLong());
        Villager holder = village.getWorkCellLeasedTo(first.getUUID()) != null ? first : second;
        Villager other = holder == first ? second : first;

        helper.assertTrue(village.farmWork().claimWorkItem(other.getUUID(), item).isEmpty(),
                "a farmer without the lease claimed the item");
        helper.assertTrue(village.farmWork().claimWorkItem(holder.getUUID(), item).isPresent(),
                "the farmer with the lease could not claim the item");
        helper.succeed();
    }

    // ------------------------------------------------------------------ dispatch without a range limit

    @GameTest(template = "empty_20x3x20")
    public static void farmerWorkInsideTheVillageIsStartedFromAnyDistance(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        BlockPos min = helper.absolutePos(new BlockPos(0, 0, 0));
        BlockPos max = helper.absolutePos(new BlockPos(100, 3, 19));
        VillageRecord village = VillageRegistryData.get(level).getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(FARMER_LOCAL), new AABB(min.getX(), min.getY(), min.getZ(),
                        max.getX() + 1.0D, max.getY() + 1.0D, max.getZ() + 1.0D));
        village.setFarmlandRepairEnabled(true);
        BlockPos farWork = helper.absolutePos(new BlockPos(90, 1, 5));
        village.addFarmland(farWork);
        village.addToRepairQueue(farWork);
        Villager farmer = farmer(helper, village, FARMER_LOCAL);
        workableNow(helper, farmer);
        helper.assertTrue(farmer.blockPosition().distSqr(farWork) > 32.0D * 32.0D,
                "the fixture work is not beyond the old 32-block limit");

        helper.assertValueEqual(village.dispatchFarmerWork(level, level.getGameTime()), 1,
                "work beyond 32 blocks from the only farmer was not dispatched");
        FarmerWorkBehavior behavior = new FarmerWorkBehavior();
        helper.assertTrue(behavior.tryStart(level, farmer, level.getGameTime()),
                "the farmer did not start work beyond 32 blocks");
        helper.assertTrue("emeraldcapitalism:farmer_work".equals(BrainMovementIntent.ownerOf(
                        farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))),
                "the started work did not publish its walk through the farmer work intent");
        helper.succeed();
    }

    /**
     * A normal farmer with the ordinary Brain walks to a mature crop that lies more than 32 blocks
     * from it (and from its job site) but inside the village.
     */
    @GameTest(template = "empty_20x3x20", batch = "ecap_farmer_far_field", timeoutTicks = 1_800)
    public static void aFieldBeyondThirtyTwoBlocksOfEveryFarmerIsWorkedByTheBrain(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(2_500L);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int farthest = 48;
        for (int x = 0; x <= farthest; x++) {
            for (int z = 0; z < 6; z++) {
                level.setBlock(origin.offset(x, 0, z), Blocks.STONE.defaultBlockState(), 3);
                for (int y = 1; y <= 3; y++) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
        // Free will would let the farmer wander off the narrow strip before it starts.
        for (int x = 0; x <= farthest; x++) {
            for (int y = 1; y <= 3; y++) {
                level.setBlock(origin.offset(x, y, -1), Blocks.STONE.defaultBlockState(), 3);
                level.setBlock(origin.offset(x, y, 6), Blocks.STONE.defaultBlockState(), 3);
            }
        }
        for (int z = 0; z < 6; z++) {
            for (int y = 1; y <= 3; y++) {
                level.setBlock(origin.offset(-1, y, z), Blocks.STONE.defaultBlockState(), 3);
                level.setBlock(origin.offset(farthest + 1, y, z), Blocks.STONE.defaultBlockState(), 3);
            }
        }
        List<ChunkPos> forced = new ArrayList<>();
        for (int x = origin.getX() >> 4; x <= (origin.getX() + farthest) >> 4; x++) {
            for (int z = origin.getZ() >> 4; z <= (origin.getZ() + 6) >> 4; z++) {
                if (level.setChunkForced(x, z, true)) {
                    forced.add(new ChunkPos(x, z));
                }
            }
        }
        Runnable release = () -> forced.forEach(chunk -> level.setChunkForced(chunk.x, chunk.z, false));
        helper.runAfterDelay(1_790, release);

        BlockPos composter = origin.offset(1, 1, 2);
        level.setBlock(composter, Blocks.COMPOSTER.defaultBlockState(), 3);
        BlockPos crop = origin.offset(44, 2, 2);
        level.setBlock(crop.below(), Blocks.FARMLAND.defaultBlockState(), 3);
        level.setBlock(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, CropBlock.MAX_AGE), 3);
        VillageRecord village = VillageRegistryData.get(level).getOrCreateVillage(UUID.randomUUID(),
                composter, new AABB(origin.getX(), origin.getY(), origin.getZ(),
                        origin.getX() + farthest + 1.0D, origin.getY() + 4.0D, origin.getZ() + 6.0D));
        village.addMatureCropWork(crop, level.getGameTime());

        Villager farmer = helper.spawn(EntityType.VILLAGER, 3, 1, 2);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        farmer.refreshBrain(level);
        farmer.setVillagerXp(1);
        farmer.setOnGround(true);
        farmer.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), composter));
        farmer.getBrain().setActiveActivityIfPossible(Activity.WORK);
        village.addMember(new VillagerPOIRecord(farmer.getUUID(), farmer.getName().getString(), "FARMER",
                null, null, null, farmer.getHealth(), VillagerPOIRecord.Status.ACTIVE, 0, level.getGameTime()));
        helper.assertTrue(village.refreshFarmerRoster(farmer), "farmer was not registered with the village roster");
        helper.assertTrue(farmer.blockPosition().distSqr(crop) > 32.0D * 32.0D,
                "the crop is not beyond 32 blocks from the farmer");
        helper.assertTrue(composter.distSqr(crop) > 32.0D * 32.0D,
                "the crop is not beyond 32 blocks from the job site");

        boolean[] published = {false};
        helper.onEachTick(() -> published[0] |= "emeraldcapitalism:farmer_work".equals(BrainMovementIntent
                .ownerOf(farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))));
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getBlockState(crop).isAir(), "the far crop has not been harvested yet: farmer="
                    + farmer.blockPosition().subtract(origin) + " published=" + published[0]
                    + " walk=" + farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                    + " activity=" + farmer.getBrain().getActiveActivities()
                    + " lease=" + (village.getWorkCellLeasedTo(farmer.getUUID()) != null)
                    + " queued=" + village.getMatureCropWorkQueue().size()
                    + " navDone=" + farmer.getNavigation().isDone());
            helper.assertTrue(published[0], "the far crop was harvested without the farmer work intent");
            helper.assertTrue(farmer.blockPosition().distSqr(crop) < 100.0D,
                    "the far crop was harvested without the farmer walking to it");
            release.run();
        });
    }

    // ------------------------------------------------------------------ interruptions

    @GameTest(template = "empty_20x3x20")
    public static void panicEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        interrupted(helper, TaskInterruption.PANIC,
                running -> running.farmer().getBrain().setActiveActivityIfPossible(Activity.PANIC));
    }

    @GameTest(template = "empty_20x3x20")
    public static void sleepEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        interrupted(helper, TaskInterruption.SLEEP,
                running -> running.farmer().startSleeping(running.farmer().blockPosition()));
    }

    @GameTest(template = "empty_20x3x20")
    public static void tradingEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        interrupted(helper, TaskInterruption.TRADE, running -> running.farmer().setTradingPlayer(player));
    }

    @GameTest(template = "empty_20x3x20")
    public static void losingTheProfessionEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        interrupted(helper, TaskInterruption.PROFESSION_CHANGE, running -> running.farmer().setVillagerData(
                running.farmer().getVillagerData().setProfession(VillagerProfession.LIBRARIAN)));
    }

    @GameTest(template = "empty_20x3x20")
    public static void unloadingTheVillageEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        interrupted(helper, TaskInterruption.PREEMPTED, running -> running.village().clearTransientFarmerAssignments());
    }

    @GameTest(template = "empty_20x3x20")
    public static void removingTheFarmerEndsFarmerWorkAndGivesTheItemBack(GameTestHelper helper) {
        interrupted(helper, TaskInterruption.DEATH, running -> running.farmer().discard());
    }

    private static void interrupted(GameTestHelper helper, TaskInterruption expected, Consumer<Running> cause) {
        ServerLevel level = helper.getLevel();
        Running running = start(helper);
        UUID farmerId = running.farmer().getUUID();
        helper.assertTrue(running.village().getClaimedPositions().contains(running.work()),
                "the running task holds no claim");

        cause.accept(running);
        running.behavior().tickOrStop(level, running.farmer(), level.getGameTime() + 1);

        helper.assertTrue(running.behavior().getStatus() == Behavior.Status.STOPPED,
                "the farmer work kept running after " + expected);
        helper.assertTrue(running.behavior().lastInterruption() == expected,
                "the task recorded " + running.behavior().lastInterruption() + " instead of " + expected);
        helper.assertTrue(running.village().getClaimedPositions().isEmpty(), "the stopped task kept its claim");
        helper.assertTrue(running.village().getWorkCellLeasedTo(farmerId) == null, "the stopped task kept its lease");
        helper.assertTrue(running.village().getRepairQueue().contains(running.work()),
                "the interrupted work was lost instead of given back");
        helper.assertFalse("emeraldcapitalism:farmer_work".equals(BrainMovementIntent.ownerOf(
                        running.farmer().getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))),
                "the stopped task left its walk target behind");
        helper.succeed();
    }

    /** A started farmer work task with one claimed repair item that is out of reach. */
    static Running start(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        installFloor(helper);
        level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING).set(true, level.getServer());
        VillageRecord village = village(helper);
        village.setFarmlandRepairEnabled(true);
        BlockPos work = helper.absolutePos(WORK_LOCAL);
        village.addFarmland(work);
        village.addToRepairQueue(work);
        Villager farmer = farmer(helper, village, FARMER_LOCAL);
        workableNow(helper, farmer);
        FarmerWorkBehavior behavior = new FarmerWorkBehavior();
        helper.assertTrue(behavior.tryStart(level, farmer, level.getGameTime()), "the farmer work did not start");
        return new Running(village, farmer, work, behavior);
    }

    // ------------------------------------------------------------------ fixtures

    private static void installFloor(GameTestHelper helper) {
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
            }
        }
    }

    static VillageRecord village(GameTestHelper helper) {
        BlockPos min = helper.absolutePos(new BlockPos(0, 0, 0));
        BlockPos max = helper.absolutePos(new BlockPos(19, 3, 19));
        return VillageRegistryData.get(helper.getLevel()).getOrCreateVillage(UUID.randomUUID(),
                helper.absolutePos(FARMER_LOCAL), new AABB(min.getX(), min.getY(), min.getZ(),
                        max.getX() + 1.0D, max.getY() + 1.0D, max.getZ() + 1.0D));
    }

    /** A registered farmer held with no free will, so the test alone decides when its Brain acts. */
    static Villager farmer(GameTestHelper helper, VillageRecord village, BlockPos local) {
        ServerLevel level = helper.getLevel();
        Villager farmer = helper.spawnWithNoFreeWill(EntityType.VILLAGER, local);
        farmer.setVillagerData(farmer.getVillagerData().setProfession(VillagerProfession.FARMER));
        // Level-one zero-XP farmers with no job site are reset by vanilla on the first Brain tick.
        farmer.setVillagerXp(1);
        village.addMember(new VillagerPOIRecord(farmer.getUUID(), farmer.getName().getString(), "FARMER",
                null, null, null, farmer.getHealth(), VillagerPOIRecord.Status.ACTIVE, 0, level.getGameTime()));
        helper.assertTrue(village.refreshFarmerRoster(farmer), "farmer was not added to the village roster");
        return farmer;
    }

    /** Puts the farmer's Brain in WORK so the behavior's own activity check holds. */
    static void workableNow(GameTestHelper helper, Villager farmer) {
        farmer.getBrain().setMemory(MemoryModuleType.JOB_SITE,
                GlobalPos.of(helper.getLevel().dimension(), farmer.blockPosition()));
        farmer.getBrain().setActiveActivityIfPossible(Activity.WORK);
        helper.assertTrue(farmer.getBrain().isActive(Activity.WORK), "the fixture farmer is not in WORK");
    }

    /** One line of the state that decides whether a free-will farmer starts village work. */
    static String snapshot(ServerLevel level, Villager farmer, VillageRecord village) {
        var brain = farmer.getBrain();
        return "pos=" + farmer.blockPosition()
                + " inVillage=" + (VillageRegistryData.get(level).getVillageFor(farmer.blockPosition()) == village)
                + " activities=" + brain.getActiveActivities()
                + " walk=" + brain.getMemory(MemoryModuleType.WALK_TARGET)
                        .map(t -> t.getTarget().currentBlockPosition() + "/" + BrainMovementIntent.ownerOf(t))
                        .orElse("none")
                + " dayTime=" + level.getDayTime()
                + " pumpkins=" + village.farmWork().getPendingPumpkinCount()
                + " claimedPumpkins=" + village.farmWork().getClaimedPumpkinPositions()
                + " leased=" + (village.getWorkCellLeasedTo(farmer.getUUID()) != null);
    }
}

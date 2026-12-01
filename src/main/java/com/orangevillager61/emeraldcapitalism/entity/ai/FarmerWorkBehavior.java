package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskLifecycle;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItem;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageWorkCell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The farmer's village work as a Brain behavior: harvest and replant a mature crop, and restore
 * trampled farmland. Vanilla's own local farming ({@code HarvestFarmland}, {@code UseBonemeal}
 * and {@code WorkAtPoi}) is left in the job-site gate and keeps running whenever this behavior
 * has nothing to do.
 *
 * <p>Caller: {@code VillagerGoalPackageIntegration#addWorkBehaviors}, which adds one instance to
 * the farmer's WORK package. The village dispatches a work cell to the farmer by the distance
 * from its job site, with no limit on how far the farmer currently is from the work. Each item
 * the farmer takes from its cell is one task of the shared {@link TaskLifecycle}: claim the exact
 * item in the village's {@code ClaimLedger}, publish the walk through {@link BrainMovementIntent}
 * (vanilla {@code MoveToTargetSink} walks; this behavior never creates a path), act on arrival
 * after revalidating the block, then take the next item of the same cell.
 *
 * <p>Interruptions: the Brain does not stop a running behavior when the activity changes, so
 * {@code canStillUse} ends it for panic, raid, rest, trading, a lost lease (bank employment,
 * expiry), a replaced walk target, and work resumed by vanilla at the job site. A stopped task
 * releases its claim and lease; nothing is saved, and the work is found again from the queue.
 */
public final class FarmerWorkBehavior extends Behavior<Villager> implements VillagerTaskSource {

    /** Ahead of vanilla's job-site walker (priority 2) and its work gate (priority 5). */
    public static final int PRIORITY = 1;

    private static final int RUN_TICKS = 240_000;
    private static final double ARRIVAL_DISTANCE_SQ = 2.25D;
    private static final float SPEED_MODIFIER = 0.6F;
    /** Matches vanilla {@code HarvestFarmland}: the farmer ends beside the block it works. */
    private static final int CLOSE_ENOUGH = 1;
    private static final long JOURNEY_TIMEOUT_TICKS = 600L;
    private static final int EMPTY_LOOKUP_TICKS = 100;
    private static final int FAILED_TARGET_RETRY_TICKS = 100;
    private static final int AFTER_WORK_LOOKUP_TICKS = 20;
    private static final int ROUTE_RETRY_TICKS = 10;
    private static final int MAX_ROUTE_RETRIES = 5;

    private static final List<WorkItem.Kind> KINDS = List.of(
            WorkItem.Kind.MATURE_CROP, WorkItem.Kind.FARMLAND_REPAIR);

    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:farmer_work", BrainMovementIntent.ORDINARY, JOURNEY_TIMEOUT_TICKS);
    private final TaskLifecycle task = new TaskLifecycle();
    private final Map<WorkItem, Long> failedItemsUntil = new HashMap<>();
    @Nullable
    private VillageRecord village;
    @Nullable
    private WorkItem item;
    @Nullable
    private ClaimLedger.Claim claim;
    private long nextLookupTick;
    private long nextRouteAttemptTick;
    private int routeRetries;

    public FarmerWorkBehavior() {
        super(Map.of(MemoryModuleType.WALK_TARGET, MemoryStatus.VALUE_ABSENT), RUN_TICKS, RUN_TICKS);
    }

    /** The stage of the current or most recent task. */
    public TaskStage taskStage() {
        return task.stage();
    }

    /** Why the most recent task stopped early, or null if it was not interrupted. */
    @Nullable
    public TaskInterruption lastInterruption() {
        return task.lastInterruption();
    }

    /** The exact item this farmer holds a claim on, or null. For diagnostics and tests. */
    @Nullable
    public WorkItem currentItem() {
        return item;
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        if (item == null) {
            return null;
        }
        return switch (item.kind()) {
            case MATURE_CROP -> VillagerTask.HARVESTING_CROPS;
            case FARMLAND_REPAIR -> VillagerTask.REPAIRING_FARMLAND;
            case ATTACHED_PUMPKIN -> VillagerTask.HARVESTING_PUMPKINS;
        };
    }

    // ------------------------------------------------------------------ start

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager farmer) {
        long gameTime = level.getGameTime();
        if (gameTime < nextLookupTick || !isEligible(level, farmer)
                || !intent.mayPublishOver(farmer) || vanillaJobSiteWorkActive(level, farmer)) {
            return false;
        }
        VillageRecord assigned = VillageRegistryData.get(level).getVillageFor(farmer.blockPosition());
        if (assigned == null || !assigned.hasMember(farmer.getUUID())) {
            nextLookupTick = gameTime + EMPTY_LOOKUP_TICKS;
            return false;
        }
        if (!assigned.ensureFarmerWorkLease(level, farmer, gameTime)) {
            nextLookupTick = gameTime + EMPTY_LOOKUP_TICKS;
            return false;
        }
        village = assigned;
        if (!selectAndClaim(level, farmer, gameTime)) {
            assigned.releaseFarmerLeases(farmer.getUUID());
            village = null;
            nextLookupTick = earliestFailureExpiry(gameTime);
            return false;
        }
        return true;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        debug(farmer, gameTime, "START");
        ActiveVillagerTasks.begin(farmer, this);
        publishWalk(farmer, gameTime);
    }

    // ------------------------------------------------------------------ continue / stop

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        if (item == null || village == null || claim == null || task.stage().terminal()
                || task.stage() == TaskStage.SUSPEND
                || !isEligible(level, farmer)
                || !farmer.getBrain().isActive(Activity.WORK)
                || vanillaJobSiteWorkActive(level, farmer)
                || !village.hasMember(farmer.getUUID())
                || !village.hasWorkLease(farmer.getUUID(), position())
                || !village.farmWork().isClaimCurrent(claim)) {
            return false;
        }
        return intent.observe(farmer, gameTime) != BrainMovementIntent.Status.REPLACED;
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        debug(farmer, gameTime, "STOP");
        ActiveVillagerTasks.end(farmer, this);
        if (item != null) {
            // Ignored by a task that already ended.
            task.interrupt(stopReason(farmer));
        }
        giveUpItem(farmer, gameTime, task.stage() == TaskStage.FAIL);
        if (village != null) {
            village.releaseFarmerLeases(farmer.getUUID());
        }
        intent.release(farmer);
        village = null;
        routeRetries = 0;
        if (nextLookupTick < gameTime) {
            nextLookupTick = gameTime + AFTER_WORK_LOOKUP_TICKS;
        }
    }

    private static TaskInterruption stopReason(Villager farmer) {
        if (!farmer.isAlive()) {
            return TaskInterruption.DEATH;
        }
        if (farmer.getVillagerData().getProfession() != VillagerProfession.FARMER) {
            return TaskInterruption.PROFESSION_CHANGE;
        }
        if (farmer.isSleeping()) {
            return TaskInterruption.SLEEP;
        }
        if (farmer.isTrading()) {
            return TaskInterruption.TRADE;
        }
        return farmer.getBrain().isActive(Activity.PANIC)
                ? TaskInterruption.PANIC : TaskInterruption.PREEMPTED;
    }

    // ------------------------------------------------------------------ tick

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        if (item == null || village == null) {
            return;
        }
        village.renewWorkLease(farmer.getUUID(), position(), gameTime);
        if (!stillWorthDoing(level)) {
            // Another farmer or vanilla took it, or the block changed: drop it, not a failure.
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            giveUpItem(farmer, gameTime, false);
            intent.release(farmer);
            pickNext(level, farmer, gameTime);
            return;
        }
        if (inReach(farmer)) {
            interactAndContinue(level, farmer, gameTime);
            return;
        }
        BrainMovementIntent.Status status = intent.observe(farmer, gameTime);
        switch (status) {
            case MOVING -> {
                // Vanilla's sink walks; nothing to do until it reports.
            }
            case NONE, ARRIVED, ROUTE_ENDED -> retryRoute(level, farmer, gameTime);
            case UNREACHABLE -> failItem(level, farmer, gameTime, TaskInterruption.UNREACHABLE);
            case TIMED_OUT -> failItem(level, farmer, gameTime, TaskInterruption.TIMEOUT);
            case REPLACED -> {
                // canStillUse ends the behavior; the item is released in stop.
            }
        }
    }

    private void retryRoute(ServerLevel level, Villager farmer, long gameTime) {
        if (gameTime < nextRouteAttemptTick) {
            return;
        }
        if (++routeRetries > MAX_ROUTE_RETRIES) {
            failItem(level, farmer, gameTime, TaskInterruption.UNREACHABLE);
            return;
        }
        nextRouteAttemptTick = gameTime + ROUTE_RETRY_TICKS;
        intent.release(farmer);
        publishWalk(farmer, gameTime);
    }

    private void failItem(ServerLevel level, Villager farmer, long gameTime, TaskInterruption reason) {
        debug(farmer, gameTime, "FAILED " + reason);
        WorkItem failed = item;
        task.interrupt(reason);
        giveUpItem(farmer, gameTime, true);
        intent.release(farmer);
        if (failed != null) {
            failedItemsUntil.put(failed, gameTime + FAILED_TARGET_RETRY_TICKS);
        }
        pickNext(level, farmer, gameTime);
    }

    private void interactAndContinue(ServerLevel level, Villager farmer, long gameTime) {
        if (task.stage() == TaskStage.MOVE) {
            task.routeArrived();
        } else if (task.stage() == TaskStage.CLAIM) {
            task.advance(TaskStage.INTERACT);
        }
        intent.release(farmer);
        boolean done = switch (item.kind()) {
            case MATURE_CROP -> harvestCrop(level, farmer);
            case FARMLAND_REPAIR -> restoreFarmland(level);
            case ATTACHED_PUMPKIN -> false;
        };
        if (!done) {
            failItem(level, farmer, gameTime, TaskInterruption.TARGET_INVALIDATED);
            return;
        }
        task.complete();
        giveUpItem(farmer, gameTime, false);
        pickNext(level, farmer, gameTime);
    }

    /** Takes the next item of the leased cell, or ends the behavior when there is none. */
    private void pickNext(ServerLevel level, Villager farmer, long gameTime) {
        if (village == null || !selectAndClaim(level, farmer, gameTime)) {
            item = null;
            claim = null;
            return;
        }
        publishWalk(farmer, gameTime);
    }

    // ------------------------------------------------------------------ item selection and claims

    private boolean selectAndClaim(ServerLevel level, Villager farmer, long gameTime) {
        failedItemsUntil.values().removeIf(until -> until <= gameTime);
        VillageRecord assigned = village;
        if (assigned == null) {
            return false;
        }
        WorkItem next = assigned.farmWork().nextWorkItem(farmer.getUUID(), farmer.blockPosition(), KINDS,
                candidate -> !failedItemsUntil.containsKey(candidate)
                        && (candidate.kind() != WorkItem.Kind.FARMLAND_REPAIR
                        || assigned.isFarmlandRepairEnabled()));
        if (next == null) {
            return false;
        }
        Optional<ClaimLedger.Claim> taken = assigned.farmWork().claimWorkItem(farmer.getUUID(), next);
        if (taken.isEmpty()) {
            return false;
        }
        item = next;
        claim = taken.get();
        routeRetries = 0;
        nextRouteAttemptTick = 0L;
        task.start();
        task.advance(TaskStage.CLAIM);
        if (!stillWorthDoing(level)) {
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            giveUpItem(farmer, gameTime, false);
            return selectAndClaim(level, farmer, gameTime);
        }
        task.advance(TaskStage.MOVE);
        return true;
    }

    /** Releases this task's claim only; the cell lease stays so the next item can be taken. */
    private void giveUpItem(Villager farmer, long gameTime, boolean failed) {
        if (village != null && item != null && claim != null) {
            if (failed) {
                village.farmWork().releaseWorkItem(farmer.getUUID(), item, claim);
                village.reportWorkLeaseFailure(farmer.getUUID(), position(), gameTime);
            } else {
                village.farmWork().releaseWorkItem(farmer.getUUID(), item, claim);
            }
        }
        item = null;
        claim = null;
    }

    private BlockPos position() {
        return BlockPos.of(item.target());
    }

    /** The work block is still pending, still valid in the world, and the claim is still ours. */
    private boolean stillWorthDoing(ServerLevel level) {
        if (item == null || village == null || claim == null) {
            return false;
        }
        BlockPos pos = position();
        return switch (item.kind()) {
            case MATURE_CROP -> {
                if (village.validateMatureCropWork(level, pos)) {
                    VillageRegistryData.get(level).setDirty();
                }
                yield village.getMatureCropWorkQueue().contains(pos);
            }
            case FARMLAND_REPAIR -> village.getRepairQueue().contains(pos);
            case ATTACHED_PUMPKIN -> false;
        };
    }

    // ------------------------------------------------------------------ movement

    private void publishWalk(Villager farmer, long gameTime) {
        if (item == null) {
            return;
        }
        BlockPos pos = position();
        // A repair target is solid dirt, so the open block above it is what the route ends at.
        BlockPos destination = item.kind() == WorkItem.Kind.FARMLAND_REPAIR ? pos.above() : pos;
        intent.walkTo(farmer, destination, SPEED_MODIFIER, CLOSE_ENOUGH, gameTime);
    }

    private boolean inReach(Villager farmer) {
        return item != null && farmer.blockPosition().distSqr(position()) <= ARRIVAL_DISTANCE_SQ;
    }

    // ------------------------------------------------------------------ interactions

    private boolean harvestCrop(ServerLevel level, Villager farmer) {
        BlockPos pos = position();
        if (!level.destroyBlock(pos, true, farmer)) {
            return false;
        }
        village.removeMatureCropWork(pos);
        boolean replanted = replantWithSeed(level, farmer, pos);
        EmeraldCapitalism.LOGGER.debug("[ECAP][Farmer] HARVESTED farmer={} target={} replanted={}",
                farmer.getUUID(), pos, replanted);
        VillageRegistryData.get(level).setDirty();
        return true;
    }

    private static boolean replantWithSeed(ServerLevel level, Villager farmer, BlockPos pos) {
        if (!farmer.hasFarmSeeds() || !level.getBlockState(pos).isAir()) {
            return false;
        }
        for (int slot = 0; slot < farmer.getInventory().getContainerSize(); slot++) {
            ItemStack seeds = farmer.getInventory().getItem(slot);
            if (!seeds.is(ItemTags.VILLAGER_PLANTABLE_SEEDS) || !(seeds.getItem() instanceof BlockItem seedItem)) {
                continue;
            }
            BlockState planted = seedItem.getBlock().defaultBlockState();
            if (!planted.canSurvive(level, pos) || !level.setBlock(pos, planted, 3)) {
                continue;
            }
            level.gameEvent(GameEvent.BLOCK_PLACE, pos, GameEvent.Context.of(farmer, planted));
            seeds.shrink(1);
            return true;
        }
        return false;
    }

    private boolean restoreFarmland(ServerLevel level) {
        BlockPos pos = position();
        BlockState current = level.getBlockState(pos);
        VillageRegistryData data = VillageRegistryData.get(level);
        if (!current.is(Blocks.DIRT) && !current.is(Blocks.GRASS_BLOCK)) {
            // Not tillable any more: the position is no longer farmland to keep.
            village.removeFarmland(pos);
            data.setDirty();
            return true;
        }
        level.setBlock(pos, Blocks.FARMLAND.defaultBlockState(), 3);
        village.removeFromRepairQueue(pos);
        village.addFarmland(pos);
        data.setDirty();
        return true;
    }

    // ------------------------------------------------------------------ eligibility

    private boolean isEligible(ServerLevel level, Villager farmer) {
        return farmer.isAlive()
                && !farmer.isBaby()
                && !farmer.isSleeping()
                && !farmer.isTrading()
                && farmer.getVillagerData().getProfession() == VillagerProfession.FARMER
                && !VillagerBreedingSessions.shouldYieldCustomWork(farmer)
                && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && !farmer.getBrain().hasMemoryValue(MemoryModuleType.INTERACTION_TARGET)
                && !farmer.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET);
    }

    /** Keeps village work from taking the walk target away from the farmer's vanilla job-site work. */
    private static boolean vanillaJobSiteWorkActive(ServerLevel level, Villager farmer) {
        GlobalPos jobSite = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        if (jobSite == null || jobSite.dimension() != level.dimension()) {
            return false;
        }
        Long lastWorkedAtPoi = farmer.getBrain().getMemory(MemoryModuleType.LAST_WORKED_AT_POI).orElse(null);
        if (lastWorkedAtPoi != null && level.getGameTime() - lastWorkedAtPoi <= 1L) {
            return true;
        }
        WalkTarget walkTarget = farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        return walkTarget != null
                && walkTarget.getTarget().currentBlockPosition().equals(jobSite.pos())
                && !jobSite.pos().closerToCenterThan(farmer.position(), 1.73D);
    }

    private long earliestFailureExpiry(long gameTime) {
        long earliest = Long.MAX_VALUE;
        for (long until : failedItemsUntil.values()) {
            earliest = Math.min(earliest, until);
        }
        return earliest == Long.MAX_VALUE ? gameTime + EMPTY_LOOKUP_TICKS : earliest;
    }

    private void debug(Villager farmer, long gameTime, String label) {
        if (EmeraldCapitalism.LOGGER.isDebugEnabled()) {
            EmeraldCapitalism.LOGGER.debug(
                    "[ECAP][Farmer] {} villager={} pos={} tick={} item={} stage={}",
                    label, farmer.getUUID(), farmer.blockPosition().toShortString(), gameTime,
                    item == null ? "none" : item.kind() + "@" + position().toShortString(), task.stage());
        }
    }

    /** The cell this farmer leases, for diagnostics. */
    @Nullable
    public static VillageWorkCell leasedCell(VillageRecord village, Villager farmer) {
        return village.getWorkCellLeasedTo(farmer.getUUID());
    }
}

package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskLifecycle;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItem;
import com.orangevillager61.emeraldcapitalism.util.EntityDropUtils;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageFarmWork;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import com.orangevillager61.emeraldcapitalism.world.village.VillageWorkCell;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.InteractionHand;
import net.minecraft.sounds.SoundSource;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.Direction;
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
import net.minecraft.world.item.Items;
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
 * The farmer's village work as a Brain behavior: harvest and replant a mature crop, restore
 * trampled farmland, and harvest a naturally grown attached pumpkin. Vanilla's own local farming ({@code HarvestFarmland}, {@code UseBonemeal}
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
 * expiry), a walk target replaced by another intent, and work resumed by vanilla at the job site. A stopped task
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
    /** After a lease whose items turned out to be taken or invalid; other cells may have work. */
    private static final int NO_ITEM_LOOKUP_TICKS = 40;
    private static final int AFTER_WORK_LOOKUP_TICKS = 20;
    private static final int ROUTE_RETRY_TICKS = 10;
    private static final int MAX_ROUTE_RETRIES = 5;
    /** Times one task takes its walk target back from a plain vanilla write before it gives up. */
    private static final int MAX_REASSERTIONS = 8;
    /** As long as a player takes to break a pumpkin by hand. */
    public static final int PUMPKIN_BREAK_TICKS = 30;
    private static final int BREAK_EFFECT_INTERVAL_TICKS = 4;

    private static final List<WorkItem.Kind> KINDS = List.of(
            WorkItem.Kind.MATURE_CROP, WorkItem.Kind.FARMLAND_REPAIR, WorkItem.Kind.ATTACHED_PUMPKIN);
    /** Pumpkins are reached from a neighboring block, so the arrival radius is wider than a crop's. */
    private static final double PUMPKIN_REACH_SQ = 4.0D;

    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:farmer_work", BrainMovementIntent.ORDINARY, JOURNEY_TIMEOUT_TICKS);
    private final TaskLifecycle task = new TaskLifecycle();
    @Nullable
    private VillageRecord village;
    @Nullable
    private WorkItem item;
    @Nullable
    private ClaimLedger.Claim claim;
    private long nextLookupTick;
    private long nextRouteAttemptTick;
    private int routeRetries;
    private int reassertions;
    /** Set when another walk target writer ends the task, as opposed to any other interruption. */
    private boolean walkTargetTaken;
    private int breakTicks;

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
            nextLookupTick = gameTime + NO_ITEM_LOOKUP_TICKS;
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
        BrainMovementIntent.Status status = intent.observe(farmer, gameTime);
        if (status != BrainMovementIntent.Status.REPLACED) {
            return true;
        }
        // A target nobody published is vanilla's job-site strolling (or a similar plain write):
        // village work outranks it, so the journey takes the target back. A target another intent
        // published, or a writer that keeps winning, ends the task.
        if (BrainMovementIntent.ownerOf(farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null)) == null
                && ++reassertions <= MAX_REASSERTIONS) {
            publishWalk(farmer, gameTime);
            return true;
        }
        walkTargetTaken = true;
        return false;
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager farmer, long gameTime) {
        debug(farmer, gameTime, "STOP");
        ActiveVillagerTasks.end(farmer, this);
        if (item != null) {
            // Ignored by a task that already ended.
            task.interrupt(stopReason(farmer));
        }
        // A route that already ended short of reach and then lost its walk target did not get
        // there: without a hold, the next task would pick the same item and walk back and forth.
        // Job-site work, panic and the like say nothing about the item. A retry alone does not
        // either, because a sink still finishing the previous walk erases the new target.
        if (item != null && village != null && routeRetries > 0 && walkTargetTaken) {
            village.farmWork().holdWorkItem(farmer.getUUID(), item, gameTime);
        }
        giveUpItem(farmer, gameTime, task.stage() == TaskStage.FAIL);
        if (village != null) {
            village.releaseFarmerLeases(farmer.getUUID());
        }
        intent.release(farmer);
        village = null;
        routeRetries = 0;
        walkTargetTaken = false;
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
            village.farmWork().clearWorkItemHolds(item);
            giveUpItem(farmer, gameTime, false);
            intent.release(farmer);
            pickNext(level, farmer, gameTime);
            return;
        }
        if (item.kind() == WorkItem.Kind.ATTACHED_PUMPKIN && !canStorePumpkin(farmer)) {
            // Nowhere to put it: give the pumpkin back, with no retry hold, and take other work.
            task.interrupt(TaskInterruption.FULL_INVENTORY);
            giveUpItem(farmer, gameTime, false);
            intent.release(farmer);
            pickNext(level, farmer, gameTime);
            return;
        }
        if (inReach(farmer)) {
            interactAndContinue(level, farmer, gameTime);
            return;
        }
        stopBreaking(farmer);
        BrainMovementIntent.Status status = intent.observe(farmer, gameTime);
        switch (status) {
            case MOVING -> {
                // Vanilla's sink walks; nothing to do until it reports.
            }
            case NONE, ARRIVED, ROUTE_ENDED -> retryRoute(level, farmer, gameTime);
            case UNREACHABLE -> {
                if (canPlanRoute(farmer)) {
                    failItem(level, farmer, gameTime, TaskInterruption.UNREACHABLE);
                } else {
                    // Navigation plans nothing in mid-air, which says nothing about the item.
                    intent.release(farmer);
                    publishWalk(farmer, gameTime);
                }
            }
            case TIMED_OUT -> failItem(level, farmer, gameTime, TaskInterruption.TIMEOUT);
            case REPLACED -> {
                // canStillUse ends the behavior; the item is released in stop.
            }
        }
    }

    /** Mirrors the ground navigation's own condition for planning a path. */
    private static boolean canPlanRoute(Villager farmer) {
        return farmer.onGround() || farmer.isInWater() || farmer.isInLava() || farmer.isPassenger();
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
            village.farmWork().holdWorkItem(farmer.getUUID(), failed, gameTime);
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
        if (item.kind() == WorkItem.Kind.ATTACHED_PUMPKIN && breakTicks < PUMPKIN_BREAK_TICKS) {
            breakPumpkin(level, farmer);
            return;
        }
        boolean done = switch (item.kind()) {
            case MATURE_CROP -> harvestCrop(level, farmer);
            case FARMLAND_REPAIR -> restoreFarmland(level);
            case ATTACHED_PUMPKIN -> harvestPumpkin(level, farmer);
        };
        if (!done) {
            failItem(level, farmer, gameTime, TaskInterruption.TARGET_INVALIDATED);
            return;
        }
        task.complete();
        village.farmWork().clearWorkItemHolds(item);
        giveUpItem(farmer, gameTime, false);
        pickNext(level, farmer, gameTime);
    }

    /**
     * Takes the next item of the leased cell, moving on to another cell when this one has none
     * left, or ends the behavior when the village has no work for this farmer. Ending between
     * cells would hand the farmer back to vanilla, which walks it to its job site.
     */
    private void pickNext(ServerLevel level, Villager farmer, long gameTime) {
        if (village == null || !(selectAndClaim(level, farmer, gameTime)
                || leaseNextCell(level, farmer, gameTime))) {
            item = null;
            claim = null;
            return;
        }
        publishWalk(farmer, gameTime);
    }

    private boolean leaseNextCell(ServerLevel level, Villager farmer, long gameTime) {
        village.releaseFarmerLeases(farmer.getUUID());
        return village.ensureFarmerWorkLease(level, farmer, gameTime)
                && selectAndClaim(level, farmer, gameTime);
    }

    // ------------------------------------------------------------------ item selection and claims

    private boolean selectAndClaim(ServerLevel level, Villager farmer, long gameTime) {
        VillageRecord assigned = village;
        if (assigned == null) {
            return false;
        }
        WorkItem next = assigned.farmWork().nextWorkItem(farmer.getUUID(), farmer.blockPosition(), KINDS,
                candidate -> !assigned.farmWork().isWorkItemHeld(farmer.getUUID(), candidate, gameTime)
                        && (candidate.kind() != WorkItem.Kind.FARMLAND_REPAIR
                        || assigned.isFarmlandRepairEnabled())
                        && (candidate.kind() != WorkItem.Kind.ATTACHED_PUMPKIN || canStorePumpkin(farmer)));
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
        reassertions = 0;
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
        stopBreaking(farmer);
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
            case FARMLAND_REPAIR -> village.getRepairQueue().contains(pos)
                    && !village.farmWork().refreshRepairCover(level, pos);
            case ATTACHED_PUMPKIN -> {
                // A pumpkin removed or detached since it was queued is dropped by the validation.
                village.farmWork().validateAttachedPumpkinWork(level, pos);
                yield village.farmWork().getAttachedPumpkinWork().contains(pos);
            }
        };
    }

    // ------------------------------------------------------------------ movement

    private void publishWalk(Villager farmer, long gameTime) {
        if (item == null) {
            return;
        }
        BlockPos pos = position();
        // A repair target is solid dirt, so the open block above it is what the route ends at.
        BlockPos destination = pos;
        int closeEnough = CLOSE_ENOUGH;
        if (item.kind() == WorkItem.Kind.FARMLAND_REPAIR) {
            destination = pos.above();
        } else if (item.kind() == WorkItem.Kind.ATTACHED_PUMPKIN) {
            // The pumpkin is a solid block: the route ends at an open neighbor, or within two of it.
            BlockPos neighbor = standingNeighbor(farmer, pos);
            destination = neighbor == null ? pos : neighbor;
            closeEnough = neighbor == null ? 2 : CLOSE_ENOUGH;
        }
        // The sink keeps this memory until a later plan succeeds, so one already set belongs to
        // a target this write replaces, such as a vanilla stroll the farmer could not reach.
        farmer.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        intent.walkTo(farmer, destination, SPEED_MODIFIER, closeEnough, gameTime);
    }

    /** The open horizontal neighbor of the pumpkin nearest the farmer, or null if none can be stood on. */
    @Nullable
    private static BlockPos standingNeighbor(Villager farmer, BlockPos pumpkin) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos candidate = pumpkin.relative(direction);
            BlockState state = farmer.level().getBlockState(candidate);
            if (!state.getCollisionShape(farmer.level(), candidate).isEmpty()
                    || state.is(Blocks.ATTACHED_PUMPKIN_STEM)
                    || farmer.level().getBlockState(candidate.below())
                            .getCollisionShape(farmer.level(), candidate.below()).isEmpty()) {
                continue;
            }
            double distance = farmer.blockPosition().distSqr(candidate);
            if (distance < bestDistance) {
                best = candidate;
                bestDistance = distance;
            }
        }
        return best;
    }

    private boolean inReach(Villager farmer) {
        // A farmer still on a ladder is within range of a block through the floor above; it
        // finishes the climb before it works.
        return item != null && !farmer.onClimbable() && farmer.blockPosition().distSqr(position())
                <= (item.kind() == WorkItem.Kind.ATTACHED_PUMPKIN ? PUMPKIN_REACH_SQ : ARRIVAL_DISTANCE_SQ);
    }

    // ------------------------------------------------------------------ interactions

    /** One tick of work on a pumpkin: the villager stays put, and the block cracks, sounds and sheds. */
    private void breakPumpkin(ServerLevel level, Villager farmer) {
        BlockPos pos = position();
        BlockState state = level.getBlockState(pos);
        // Vanilla's job-site stroll would walk the farmer off mid-swing.
        WalkTarget stroll = farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        if (stroll != null && BrainMovementIntent.ownerOf(stroll) == null) {
            farmer.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        }
        farmer.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(pos));
        level.destroyBlockProgress(farmer.getId(), pos, breakTicks * 10 / PUMPKIN_BREAK_TICKS);
        if (breakTicks % BREAK_EFFECT_INTERVAL_TICKS == 0) {
            SoundType sound = state.getSoundType(level, pos, farmer);
            farmer.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, pos, sound.getHitSound(), SoundSource.BLOCKS,
                    (sound.getVolume() + 1.0F) / 4.0F, sound.getPitch() * 0.5F);
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                    pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 6, 0.3D, 0.3D, 0.3D, 0.05D);
        }
        breakTicks++;
    }

    /** Clears the crack overlay; the next pumpkin, or a return to this one, starts over. */
    private void stopBreaking(Villager farmer) {
        if (breakTicks > 0 && item != null && farmer.level() instanceof ServerLevel level) {
            level.destroyBlockProgress(farmer.getId(), position(), -1);
        }
        breakTicks = 0;
    }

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

    /** Pumpkins go straight into the villager's inventory; pricing stays with the bank trade path. */
    private boolean harvestPumpkin(ServerLevel level, Villager farmer) {
        BlockPos pos = position();
        if (!VillageFarmWork.isAttachedPumpkin(level, pos) || !canStorePumpkin(farmer)
                || !level.destroyBlock(pos, false, farmer)) {
            return false;
        }
        village.farmWork().removeAttachedPumpkinWork(pos);
        ItemStack remainder = farmer.getInventory().addItem(new ItemStack(Items.PUMPKIN));
        if (!remainder.isEmpty()) {
            // Capacity was checked on this thread just before, so this should be unreachable.
            EntityDropUtils.spawn(farmer, level, remainder);
        }
        return true;
    }

    private static boolean canStorePumpkin(Villager farmer) {
        for (int slot = 0; slot < farmer.getInventory().getContainerSize(); slot++) {
            ItemStack stack = farmer.getInventory().getItem(slot);
            if (stack.isEmpty() || (stack.is(Items.PUMPKIN) && stack.getCount() < stack.getMaxStackSize())) {
                return true;
            }
        }
        return false;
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

    /**
     * True on the tick vanilla's work-at-POI behavior uses the farmer's job site. Vanilla's own
     * job-site strolling is not a reason to yield: it writes {@code WALK_TARGET} whether or not
     * another behavior holds it, so the journey re-asserts its target instead (see
     * {@link #canStillUse}).
     */
    private static boolean vanillaJobSiteWorkActive(ServerLevel level, Villager farmer) {
        GlobalPos jobSite = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        if (jobSite == null || jobSite.dimension() != level.dimension()) {
            return false;
        }
        Long lastWorkedAtPoi = farmer.getBrain().getMemory(MemoryModuleType.LAST_WORKED_AT_POI).orElse(null);
        return lastWorkedAtPoi != null && level.getGameTime() - lastWorkedAtPoi <= 1L;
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

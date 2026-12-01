package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.attachments.LumberjackProductionAttachment;
import com.orangevillager61.emeraldcapitalism.behavior.BrainMovementIntent;
import com.orangevillager61.emeraldcapitalism.block.entity.BankBlockEntity;
import com.orangevillager61.emeraldcapitalism.market.MarketDemandContext;
import com.orangevillager61.emeraldcapitalism.market.MarketItem;
import com.orangevillager61.emeraldcapitalism.market.MarketPricingEngine;
import com.orangevillager61.emeraldcapitalism.market.MarketRegistry;
import com.orangevillager61.emeraldcapitalism.navigation.TaskInterruption;
import com.orangevillager61.emeraldcapitalism.navigation.TaskLifecycle;
import com.orangevillager61.emeraldcapitalism.navigation.TaskStage;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import com.orangevillager61.emeraldcapitalism.util.PerformanceTimingCounters;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.forestry.CharcoalProductionPolicy;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnaceClaim;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnacePool;
import com.orangevillager61.emeraldcapitalism.world.forestry.TreeSearchPlan;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The lumberjack's whole job as one Brain-owned task: job-site return, tree search and
 * selection, travel to a tree, consecutive log work, drop collection, replanting, and charcoal
 * production in a village-shared furnace.
 *
 * <p>Caller: {@code VillagerGoalPackageIntegration#addWorkBehaviors}, which adds one instance to
 * the lumberjack's WORK package. The Brain is the only scheduler. The behavior starts only while
 * {@code WALK_TARGET} is absent, publishes every journey through {@link BrainMovementIntent}, and
 * lets vanilla {@code MoveToTargetSink} walk it; it never creates a path of its own.
 *
 * <p>Work-slot rule: for a lumberjack the composition removes vanilla's job-site movers
 * ({@code SetWalkTargetFromBlockMemory} and the strolling gate) so nothing but this behavior
 * and genuine interruptions writes {@code WALK_TARGET} during work. Another writer (panic, boat,
 * trade, the inventory-bank trip) holds the target while it runs; this behavior waits, yields if
 * its own target is replaced, and reacquires afterwards.
 *
 * <p>Each journey (a tree, a furnace trip, the walk back to work) is one task of the shared
 * {@link TaskLifecycle}. A suspended tree gives up its claim and is remembered until a later
 * start, which claims it again if it is still there. Nothing about a task is saved; the village's
 * furnace pool and the saved production attachment hold what must survive a reload.
 *
 * <p>Chaining: after a tree, unless the furnace is due, the nearest tree left in the same chunk
 * is claimed at once, one at a time, before the lumberjack walks back to its job site.
 *
 * <p>Inventory room: a tree is taken only with room for all its logs, so the bank visit, which
 * never starts while a tree is claimed, is not needed partway through one. If the room is lost
 * anyway, the tree is suspended and the lumberjack waits for room at the bank or its job site.
 *
 * <p>Furnaces: the village's {@link FurnacePool} is the only source. A claim reserves one furnace
 * and holds no items; this behavior loads logs and fuel itself, leaves while the furnace works,
 * and returns at a stage boundary (after a tree) to collect. Interruptions never release the
 * claim; the village takes it over when the lumberjack dies, unloads, or changes profession.
 */
public final class LumberjackWorkBehavior extends Behavior<Villager> implements VillagerTaskSource {

    /** Ahead of vanilla's WORK-package movers, which the lumberjack composition removes. */
    public static final int PRIORITY = 1;

    private static final int RUN_TICKS = 240_000;
    private static final int SEARCH_INTERVAL_TICKS = 40;
    private static final int EMPTY_SEARCH_INTERVAL_TICKS = 200;
    private static final int SEARCH_SLICE_INTERVAL_TICKS = 1;
    private static final int LOCAL_TREE_PROBE_HORIZONTAL_RANGE = 4;
    private static final int LOCAL_TREE_PROBE_VERTICAL_RANGE = 4;
    private static final int LOCAL_TREE_PROBE_MAX_POSITIONS =
            (LOCAL_TREE_PROBE_HORIZONTAL_RANGE * 2 + 1) * (LOCAL_TREE_PROBE_VERTICAL_RANGE * 2 + 1)
                    * (LOCAL_TREE_PROBE_HORIZONTAL_RANGE * 2 + 1);
    private static final int LOCAL_RESERVED_RETRY_INTERVAL_TICKS = 10;
    private static final double ARRIVAL_DISTANCE_SQ = 9.0D;
    private static final double MAX_VERTICAL_REACH_ABOVE_HEAD = 10.0D;
    private static final float SPEED_MODIFIER = 0.6F;
    private static final float MAX_WORK_LOOK_PITCH = 90.0F;
    /** The walk ends only on the chosen block: a block short of it can be out of reach. */
    private static final int CLOSE_ENOUGH = 0;
    /** Bounds the standing-spot search; the reach rule rejects everything outside this box. */
    private static final int WORK_SPOT_HORIZONTAL = 2;
    private static final int WORK_SPOT_BELOW = 11;
    private static final int WORK_SPOT_ABOVE = 1;
    private static final long JOURNEY_TIMEOUT_TICKS = 600L;
    private static final int HAND_BREAK_TICKS_PER_HARDNESS = 30;
    private static final int HIT_SOUND_INTERVAL_TICKS = 4;
    private static final int NAVIGATION_RETRY_INTERVAL_TICKS = 10;
    private static final int JOB_SITE_SEARCH_RETRY_INTERVAL_TICKS = 100;
    /** How long a sawmill that could not be reached is left alone before the walk home is tried again. */
    private static final int JOB_SITE_UNREACHABLE_RETRY_TICKS = 1_200;
    private static final int BANK_LOOKUP_INTERVAL_TICKS = 20;
    private static final int MAX_NAVIGATION_FAILURES = 20;
    private static final int MAX_UPPER_TRUNK_APPROACHES = 4;
    private static final long UNREACHABLE_TREE_RETRY_TICKS = 6_000L;
    private static final int PRODUCTION_ASK_INTERVAL_TICKS = 100;
    private static final int FULL_INVENTORY_RECHECK_TICKS = 20;
    /** How long a full lumberjack stays at its tree for a bank visit before going home to wait. */
    private static final int FULL_INVENTORY_BANK_GRACE_TICKS = 100;
    private static final long NOT_FULL = Long.MIN_VALUE;
    /** The last inventory slots take only food (see {@code VillagerPickupPolicyMixin}). */
    private static final int RESERVED_FOOD_SLOTS = 3;
    private static final int FURNACE_INPUT_SLOT = 0;
    private static final int FURNACE_FUEL_SLOT = 1;
    private static final int FURNACE_RESULT_SLOT = 2;
    private static final int PLANKS_PER_LOG = 4;
    private static final int FUEL_ITEMS_PER_CHARCOAL = 8;

    /** What the furnace trip is for. */
    private enum Trip {
        NONE,
        LOAD,
        COLLECT
    }

    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:lumberjack_work", BrainMovementIntent.ORDINARY, JOURNEY_TIMEOUT_TICKS);
    private LumberjackTreeScanner treeScanner;
    private boolean localProbeComplete;
    @Nullable
    private LumberjackTreeScanner.TreeSnapshot tree;
    @Nullable
    private BlockPos navigationTarget;
    @Nullable
    private BlockPos breakingPos;
    @Nullable
    private BlockPos jobSiteTarget;
    @Nullable
    private BlockPosTracker workLookTarget;
    private int nextLogIndex;
    private int breakTicks;
    private int logsCollectedThisTree;
    private int lastBreakingStage = -1;
    private long nextSearchTick;
    private long nextNavigationRetryTick;
    private long nextJobSiteReturnAttemptTick = Long.MIN_VALUE;
    private long nextBankLookupTick = Long.MIN_VALUE;
    private long nextProductionAskTick = Long.MIN_VALUE;
    private long nextCollectCheckTick = Long.MIN_VALUE;
    /** When the wait for inventory room began, or {@link #NOT_FULL}. */
    private long inventoryFullSince = NOT_FULL;
    @Nullable
    private ServerLevel cachedBankLevel;
    @Nullable
    private BankBlockEntity cachedVillageBank;
    private int navigationFailures;
    private List<LumberjackTreeScanner.TreeSnapshot> candidateTrees = List.of();
    private int nextCandidateIndex;
    /** Trees whose journey failed, by base, so the search does not walk at them again at once. */
    private final Map<BlockPos, Long> unreachableTreesUntil = new HashMap<>();
    private int searchRange = LumberjackTreeScanner.INITIAL_SEARCH_RANGE;
    private final VillagerNavigationWatchdog navigationWatchdog = new VillagerNavigationWatchdog();
    private boolean returningToJobSite;
    private boolean waitingForInventorySpace;
    private Trip trip = Trip.NONE;
    private final TaskLifecycle task = new TaskLifecycle();
    /** A partly cut tree whose task was suspended, to be claimed again. */
    @Nullable
    private LumberjackTreeScanner.TreeSnapshot unfinishedTree;
    private int unfinishedLogIndex;
    /** The logs there was no room for; the lumberjack waits until they fit. */
    @Nullable
    private List<Item> roomNeeded;

    public LumberjackWorkBehavior() {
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

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        if (!(worker instanceof Villager villager)) {
            return null;
        }
        if (waitingForInventorySpace) {
            return VillagerTask.INVENTORY_FULL;
        }
        if (returningToJobSite) {
            return VillagerTask.RETURNING_TO_WORK;
        }
        if (trip != Trip.NONE) {
            return trip == Trip.LOAD ? VillagerTask.LOADING_FURNACE : VillagerTask.COLLECTING_CHARCOAL;
        }
        BlockPos target = tree == null ? null : currentTarget();
        if (target == null) {
            return null;
        }
        return isWithinWorkReach(villager, target)
                ? VillagerTask.CHOPPING_TREE : VillagerTask.WALKING_TO_TREE;
    }

    // ------------------------------------------------------------------ start

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        if (!isBaseEligible(villager)) {
            return false;
        }
        BankBlockEntity bank = findVillageBankCached(level, villager);
        if (!isEligible(level, villager, bank)) {
            return false;
        }
        long gameTime = level.getGameTime();

        // A saved furnace becomes a claim again; if the claim is gone the marker is cleared.
        if (hasTrackedProduction(villager) && currentGrant(level, villager) == null
                && restoreTrackedClaim(level, villager)) {
            return startProductionTrip(level, villager, Trip.COLLECT);
        }
        if (collectionDue(level, villager, gameTime)) {
            return startProductionTrip(level, villager, Trip.COLLECT);
        }
        if (askForFurnace(level, villager, gameTime)) {
            return startProductionTrip(level, villager, Trip.LOAD);
        }
        if (roomNeeded != null) {
            if (!hasRoomFor(villager, roomNeeded)) {
                waitingForInventorySpace = true;
                return true;
            }
            roomNeeded = null;
            nextSearchTick = gameTime;
        }
        if (reacquireUnfinishedTree(level, villager)) {
            return true;
        }
        if (prepareJobSiteReturn(level, villager)) {
            return true;
        }
        if (gameTime < nextSearchTick) {
            return false;
        }
        return searchForTree(level, villager);
    }

    private boolean searchForTree(ServerLevel level, Villager villager) {
        ensureScanner(villager);
        // A tree beside the lumberjack should not wait behind the bounded world scan. This probe
        // is deliberately small; the full resumable scanner stays authoritative farther away.
        // It runs once per search, repeating only while the shared scan budget cuts it short.
        if (treeScanner.startsNewSearch(level, searchRange)) {
            localProbeComplete = false;
        }
        LocalTreeProbeResult localTreeResult = localProbeComplete
                ? LocalTreeProbeResult.NONE
                : PerformanceTimingCounters.measure(
                        PerformanceTimingCounters.Operation.LUMBERJACK_LOCAL_TREE_PROBE,
                        () -> probeLocallyVisibleTrees(level, villager));
        if (localTreeResult == LocalTreeProbeResult.SELECTED) {
            treeScanner.resetSearch();
            searchRange = LumberjackTreeScanner.INITIAL_SEARCH_RANGE;
            nextSearchTick = level.getGameTime() + SEARCH_INTERVAL_TICKS;
            return true;
        }
        if (localTreeResult == LocalTreeProbeResult.RESERVED) {
            nextSearchTick = level.getGameTime() + LOCAL_RESERVED_RETRY_INTERVAL_TICKS;
            return false;
        }

        if (selectTrackedSaplingTree(level, villager)) {
            treeScanner.resetSearch();
            searchRange = LumberjackTreeScanner.INITIAL_SEARCH_RANGE;
            nextSearchTick = level.getGameTime() + SEARCH_INTERVAL_TICKS;
            return true;
        }

        List<LumberjackTreeScanner.TreeSnapshot> candidates = PerformanceTimingCounters.measure(
                PerformanceTimingCounters.Operation.LUMBERJACK_SEARCH,
                () -> treeScanner.findCandidateTrees(level, searchRange));
        if (!treeScanner.isSearchComplete()) {
            // Discovery is resumable and shares a per-level budget; advance it on the next pass.
            nextSearchTick = level.getGameTime() + SEARCH_SLICE_INTERVAL_TICKS;
            return false;
        }
        if (selectTreeFromCandidates(level, villager, candidates)) {
            treeScanner.resetSearch();
            searchRange = LumberjackTreeScanner.INITIAL_SEARCH_RANGE;
            nextSearchTick = level.getGameTime() + SEARCH_INTERVAL_TICKS;
            return true;
        }

        treeScanner.resetSearch();
        nextSearchTick = level.getGameTime() + TreeSearchPlan.delayAfterEmptySearch(
                searchRange, LumberjackTreeScanner.MAX_SEARCH_RANGE, EMPTY_SEARCH_INTERVAL_TICKS);
        searchRange = nextSearchRange();
        candidateTrees = List.of();
        nextCandidateIndex = 0;
        return false;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        debug(villager, gameTime, "START");
        ActiveVillagerTasks.begin(villager, this);
        navigationWatchdog.reset();
        navigationFailures = 0;
        BlockPos target = currentTarget();
        if (target != null) {
            clearLeafBlockingApproach(level, villager, target);
        }
    }

    // ------------------------------------------------------------------ continue / stop

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        // The Brain does not stop a running behavior when its activity ends (panic, raid, rest),
        // so the behavior ends itself; see the activity rules in the navigation plan.
        if ((task.stage() == TaskStage.FAIL && !waitingForInventorySpace) || !isBaseEligible(villager)
                || !villager.getBrain().isActive(Activity.WORK)) {
            return false;
        }
        if (!returningToJobSite && tree == null && trip == Trip.NONE && !waitingForInventorySpace) {
            return false;
        }
        if (!isEligible(level, villager, findVillageBankCached(level, villager))) {
            return false;
        }
        // Another behavior replaced the target this behavior published: yield to it. A waiting
        // lumberjack keeps waiting through that, because the other mover may be its bank visit.
        return waitingForInventorySpace
                || intent.observe(villager, gameTime) != BrainMovementIntent.Status.REPLACED;
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        debug(villager, gameTime, "STOP");
        ActiveVillagerTasks.end(villager, this);
        if (tree != null || trip != Trip.NONE || returningToJobSite) {
            // Ignored by a task that already ended.
            task.interrupt(stopReason(villager));
        }
        if (task.stage() == TaskStage.SUSPEND) {
            setAsideTree();
        }
        waitingForInventorySpace = false;
        inventoryFullSince = NOT_FULL;
        intent.release(villager);
        releaseWorkLook(villager);
        clearBreakingProgress(level, villager);
        releaseTreeReservation(level, villager);
        if (logsCollectedThisTree > 0) {
            allocateCharcoalQuota(level, villager, logsCollectedThisTree);
        }
        tree = null;
        navigationTarget = null;
        jobSiteTarget = null;
        returningToJobSite = false;
        trip = Trip.NONE;
        nextLogIndex = 0;
        breakTicks = 0;
        logsCollectedThisTree = 0;
        breakingPos = null;
        lastBreakingStage = -1;
        navigationWatchdog.reset();
        nextNavigationRetryTick = 0L;
        navigationFailures = 0;
        candidateTrees = List.of();
        nextCandidateIndex = 0;
    }

    private static TaskInterruption stopReason(Villager villager) {
        if (!villager.isAlive()) {
            return TaskInterruption.DEATH;
        }
        if (villager.getVillagerData().getProfession() != ECAPVillagerProfessions.LUMBERJACK.get()) {
            return TaskInterruption.PROFESSION_CHANGE;
        }
        if (villager.isSleeping()) {
            return TaskInterruption.SLEEP;
        }
        if (villager.isTrading()) {
            return TaskInterruption.TRADE;
        }
        return villager.getBrain().isActive(Activity.PANIC)
                ? TaskInterruption.PANIC : TaskInterruption.PREEMPTED;
    }

    // ------------------------------------------------------------------ task stages

    /** A target has been chosen and claimed: the next task of the lifecycle. */
    private void beginTask() {
        if (task.stage() == TaskStage.SUSPEND) {
            task.resume();
        } else {
            task.start();
        }
        task.advance(TaskStage.CLAIM);
    }

    /** Walking to the work position. Refused, harmlessly, while no task is under way. */
    private void enterMove() {
        if (task.stage() == TaskStage.INTERACT) {
            task.advance(TaskStage.CONTINUE);
        }
        task.advance(TaskStage.MOVE);
    }

    /** At the work position. Refused, harmlessly, while no task is under way. */
    private void enterInteract() {
        if (!task.routeArrived()) {
            task.advance(TaskStage.INTERACT);
        }
    }

    // ------------------------------------------------------------------ tick

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        if (gameTime % 100L == 0L) {
            debug(villager, gameTime, "TICK");
        }
        if (waitingForInventorySpace) {
            if (roomNeeded == null || hasRoomFor(villager, roomNeeded)) {
                // Room again: drop any walk home; the next start chooses what to do.
                waitingForInventorySpace = false;
                roomNeeded = null;
                inventoryFullSince = NOT_FULL;
                intent.release(villager);
                jobSiteTarget = null;
                navigationFailures = 0;
                nextSearchTick = gameTime;
            } else if (!waitsForAnotherMover(villager)) {
                waitForInventorySpace(level, villager, gameTime);
            }
            return;
        }
        if (waitsForAnotherMover(villager)) {
            return;
        }
        if (returningToJobSite) {
            tickReturnToJobSite(level, villager, gameTime);
            return;
        }
        if (trip != Trip.NONE) {
            tickProductionTrip(level, villager, gameTime);
            return;
        }
        if (tree == null) {
            return;
        }

        BlockPos target = currentTarget();
        if (target == null) {
            finishTree(level, villager, gameTime);
            return;
        }

        // A full inventory stops tree work: no log or leaf is broken when there is no room, so
        // nothing spills on the ground.
        BlockState targetState = getLoadedBlockState(level, target);
        if (treeScanner.isLumberjackLog(targetState)
                && !canAccept(villager, new ItemStack(targetState.getBlock().asItem()))) {
            suspendTreeForRoom(level, villager);
            return;
        }

        if (clearLeafBlockingApproach(level, villager, target)) {
            // The old route may have ended at the leaf just removed; replan from here.
            navigationTarget = null;
            intent.release(villager);
            navigationWatchdog.reset();
            navigationFailures = 0;
        }
        if (!isWithinWorkReach(villager, target)) {
            releaseWorkLook(villager);
            travel(level, villager, gameTime, () -> moveToCurrentTarget(level, villager, gameTime));
            return;
        }

        // At a log: hold the position. The target is released so nothing else sees our walk.
        holdPositionWhileWorking(villager);

        BlockState state = getLoadedBlockState(level, target);
        if (!treeScanner.isLumberjackLog(state)) {
            clearBreakingProgress(level, villager);
            // The selected tree changed outside this task. Abandon the stale snapshot instead of
            // walking the remaining positions and replanting over another actor's work.
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            releaseTreeReservation(level, villager);
            tree = null;
            navigationTarget = null;
            nextLogIndex = 0;
            breakTicks = 0;
            logsCollectedThisTree = 0;
            nextSearchTick = gameTime + SEARCH_INTERVAL_TICKS;
            return;
        }

        if (breakingPos == null || !breakingPos.equals(target)) {
            clearBreakingProgress(level, villager);
            breakingPos = target.immutable();
        }

        lookAtWork(villager, target);
        breakTicks++;
        int requiredBreakTicks = handBreakTicks(level, target, state);
        updateBreakingProgress(level, villager, target, requiredBreakTicks);
        if ((breakTicks - 1) % HIT_SOUND_INTERVAL_TICKS == 0) {
            playHitSound(level, villager, target, state);
        }
        if (breakTicks >= requiredBreakTicks) {
            breakTicks = 0;
            clearBreakingProgress(level, villager);
            logsCollectedThisTree += breakBlockAndCollect(level, villager, target, state);
            nextLogIndex++;
            if (currentTarget() != null) {
                task.advance(TaskStage.CONTINUE);
            }
            navigationTarget = null;
            navigationWatchdog.reset();
            navigationFailures = 0;
        }
    }

    /**
     * The room for the rest of the tree is gone: suspends its task, gives up the claim so the bank
     * visit may start, and waits.
     */
    private void suspendTreeForRoom(ServerLevel level, Villager villager) {
        clearBreakingProgress(level, villager);
        releaseWorkLook(villager);
        intent.release(villager);
        task.interrupt(TaskInterruption.FULL_INVENTORY);
        roomNeeded = logItems(level, tree.logs().subList(nextLogIndex, tree.logs().size()));
        setAsideTree();
        allocateCharcoalQuota(level, villager, logsCollectedThisTree);
        releaseTreeReservation(level, villager);
        tree = null;
        navigationTarget = null;
        nextLogIndex = 0;
        breakTicks = 0;
        logsCollectedThisTree = 0;
        waitingForInventorySpace = true;
    }

    /** Remembers a partly cut tree: without its lower trunk the search would not find it again. */
    private void setAsideTree() {
        if (tree != null && nextLogIndex > 0 && currentTarget() != null) {
            unfinishedTree = tree;
            unfinishedLogIndex = nextLogIndex;
        }
    }

    /** Claims the suspended tree again, if its next log is still there and no one else took it. */
    private boolean reacquireUnfinishedTree(ServerLevel level, Villager villager) {
        LumberjackTreeScanner.TreeSnapshot unfinished = unfinishedTree;
        if (unfinished == null) {
            return false;
        }
        ensureScanner(villager);
        List<BlockPos> remaining = unfinished.logs()
                .subList(unfinishedLogIndex, unfinished.logs().size());
        BlockPos next = remaining.get(0);
        BlockState state = getLoadedBlockState(level, next);
        if (state == null) {
            return false;
        }
        if (!treeScanner.isLumberjackLog(state)) {
            unfinishedTree = null;
            return false;
        }
        List<Item> logs = logItems(level, remaining);
        if (!hasRoomFor(villager, logs)) {
            roomNeeded = logs;
            waitingForInventorySpace = true;
            return true;
        }
        unfinishedTree = null;
        BlockPos approach = isWithinWorkReach(villager, next)
                ? villager.blockPosition().immutable()
                : findWorkSpot(level, villager, next, "reacquireUnfinishedTree");
        if (approach == null || !LumberjackTreeClaims.tryClaim(level, villager.getUUID(),
                LumberjackTerritory.of(level, villager).home(), remaining, approach)) {
            return false;
        }
        tree = unfinished;
        nextLogIndex = unfinishedLogIndex;
        navigationTarget = approach;
        breakTicks = 0;
        logsCollectedThisTree = 0;
        navigationFailures = 0;
        beginTask();
        return true;
    }

    /**
     * Waits for room, holding no tree. The inventory-bank visit gets a moment to start from
     * here; if it does not, the lumberjack waits at its job site until the logs would fit.
     */
    private void waitForInventorySpace(ServerLevel level, Villager villager, long gameTime) {
        clearBreakingProgress(level, villager);
        releaseWorkLook(villager);
        breakTicks = 0;
        if (inventoryFullSince == NOT_FULL) {
            inventoryFullSince = gameTime;
        }
        BlockPos jobSite = getJobSite(level, villager);
        if (gameTime - inventoryFullSince < FULL_INVENTORY_BANK_GRACE_TICKS
                || jobSite == null || isAtJobSite(level, villager, jobSite)) {
            holdPositionWhileWorking(villager);
            return;
        }
        travel(level, villager, gameTime, () -> walkToJobSite(level, villager, jobSite, gameTime));
    }

    /**
     * Another behavior (panic, boat, wanted item, the inventory-bank trip) owns the walk target:
     * wait and walk back after it ends instead of alternating the target with it.
     */
    private boolean waitsForAnotherMover(Villager villager) {
        return villager.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)
                && !intent.ownsWalkTarget(villager);
    }

    /**
     * Shared journey handling while the destination block is out of reach: one publish, then
     * observe. Every journey that ends without reaching it counts as a failure, so no
     * destination can be retried forever.
     */
    private void travel(ServerLevel level, Villager villager, long gameTime, Runnable publish) {
        enterMove();
        BrainMovementIntent.Status status = intent.observe(villager, gameTime);
        switch (status) {
            case MOVING -> {
            }
            case ARRIVED, ROUTE_ENDED, UNREACHABLE, TIMED_OUT -> {
                debug(villager, gameTime, "JOURNEY_FAILED_" + status);
                intent.release(villager);
                navigationTarget = null;
                jobSiteTarget = null;
                navigationWatchdog.reset();
                recordNavigationFailure(level, villager, gameTime);
            }
            default -> {
                // Nothing published, or the target was replaced: publish, but never more often
                // than the retry interval.
                if (gameTime >= nextNavigationRetryTick) {
                    if (intent.destination() != null) {
                        intent.release(villager);
                        navigationTarget = null;
                    }
                    publish.run();
                }
            }
        }
    }

    private void holdPositionWhileWorking(Villager villager) {
        enterInteract();
        intent.release(villager);
        navigationTarget = null;
        navigationFailures = 0;
        navigationWatchdog.reset();
    }

    /**
     * Faces the log being cut. The memory keeps vanilla's look behaviors from choosing another
     * target; the direct call lifts the villager's 40 degree pitch limit so it can look up a
     * trunk. {@code LookAtTargetSink} is a CORE behavior and has already ticked, so this wins.
     */
    private void lookAtWork(Villager villager, BlockPos target) {
        if (workLookTarget == null || !workLookTarget.currentBlockPosition().equals(target)) {
            workLookTarget = new BlockPosTracker(target);
        }
        villager.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, workLookTarget);
        Vec3 center = workLookTarget.currentPosition();
        villager.getLookControl().setLookAt(center.x, center.y, center.z,
                villager.getMaxHeadYRot(), MAX_WORK_LOOK_PITCH);
    }

    /** Erases only the look target this behavior published. */
    private void releaseWorkLook(Villager villager) {
        if (workLookTarget != null
                && villager.getBrain().getMemory(MemoryModuleType.LOOK_TARGET).orElse(null) == workLookTarget) {
            villager.getBrain().eraseMemory(MemoryModuleType.LOOK_TARGET);
        }
        workLookTarget = null;
    }

    private boolean isWithinWorkReach(Villager villager, BlockPos target) {
        double targetX = target.getX() + 0.5D;
        double targetY = target.getY() + 0.5D;
        double targetZ = target.getZ() + 0.5D;
        if (villager.distanceToSqr(targetX, targetY, targetZ) <= ARRIVAL_DISTANCE_SQ) {
            return true;
        }
        double horizontalDistanceSq = villager.distanceToSqr(targetX, villager.getY(), targetZ);
        double verticalGapAboveHead = target.getY() - villager.getBoundingBox().maxY;
        return horizontalDistanceSq <= ARRIVAL_DISTANCE_SQ
                && verticalGapAboveHead >= 0.0D
                && verticalGapAboveHead <= MAX_VERTICAL_REACH_ABOVE_HEAD;
    }

    /**
     * True when {@link #isWithinWorkReach} holds for the target wherever in the standing block
     * the villager stops, so each horizontal offset is measured from the block's far side.
     */
    private static boolean reachesFromAnywhereIn(Villager villager, BlockPos standing, BlockPos target) {
        double offsetX = Math.abs(standing.getX() - target.getX()) + 0.5D;
        double offsetZ = Math.abs(standing.getZ() - target.getZ()) + 0.5D;
        double horizontalDistanceSq = offsetX * offsetX + offsetZ * offsetZ;
        double centerRise = target.getY() + 0.5D - standing.getY();
        if (horizontalDistanceSq + centerRise * centerRise <= ARRIVAL_DISTANCE_SQ) {
            return true;
        }
        double verticalGapAboveHead = target.getY() - (standing.getY() + villager.getBbHeight());
        return horizontalDistanceSq <= ARRIVAL_DISTANCE_SQ
                && verticalGapAboveHead >= 0.0D
                && verticalGapAboveHead <= MAX_VERTICAL_REACH_ABOVE_HEAD;
    }

    @Nullable
    private static BlockPos findWorkSpot(ServerLevel level, Villager villager, BlockPos target,
                                         String caller) {
        return VillagerNavigationTargets.findStandingSpotWithinReach(villager,
                "LumberjackWorkBehavior." + caller, target, WORK_SPOT_HORIZONTAL, WORK_SPOT_BELOW, WORK_SPOT_ABOVE,
                standing -> reachesFromAnywhereIn(villager, standing, target)
                        && isPathfindable(level, standing));
    }

    /** At the sawmill: within work reach and with a clear line of sight to it, not through a wall. */
    private boolean isAtJobSite(ServerLevel level, Villager villager, BlockPos jobSite) {
        return isWithinWorkReach(villager, jobSite)
                && seesBlock(level, villager.getEyePosition(), jobSite, villager);
    }

    @Nullable
    private static BlockPos findJobSiteSpot(ServerLevel level, Villager villager, BlockPos jobSite,
                                            String caller) {
        return VillagerNavigationTargets.findStandingSpotWithinReach(villager,
                "LumberjackWorkBehavior." + caller, jobSite, WORK_SPOT_HORIZONTAL, WORK_SPOT_BELOW,
                WORK_SPOT_ABOVE,
                standing -> reachesFromAnywhereIn(villager, standing, jobSite)
                        && isPathfindable(level, standing)
                        && seesBlock(level, new Vec3(standing.getX() + 0.5D,
                        standing.getY() + villager.getEyeHeight(), standing.getZ() + 0.5D), jobSite, villager));
    }

    /** True when nothing solid lies between {@code eye} and the centre of {@code target}. */
    private static boolean seesBlock(ServerLevel level, Vec3 eye, BlockPos target, Villager villager) {
        var hit = level.clip(new ClipContext(eye, Vec3.atCenterOf(target), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, villager));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(target);
    }

    // ------------------------------------------------------------------ eligibility

    private static boolean isBaseEligible(Villager villager) {
        return villager.getVillagerData().getProfession() == ECAPVillagerProfessions.LUMBERJACK.get()
                && !villager.isBaby()
                && !villager.isSleeping()
                && !villager.isTrading()
                && !VillagerBreedingSessions.shouldYieldCustomWork(villager);
    }

    private boolean isEligible(ServerLevel level, Villager villager, @Nullable BankBlockEntity bank) {
        return (lumberjackCuttingEnabled(bank) || hasTrackedProduction(villager))
                && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
    }

    private static boolean lumberjackCuttingEnabled(@Nullable BankBlockEntity bank) {
        return bank == null || (bank.isVillagerDeliveriesEnabled()
                && bank.isLumberjackDeliveriesEnabled());
    }

    @Nullable
    private BankBlockEntity findVillageBankCached(ServerLevel level, Villager villager) {
        long gameTime = level.getGameTime();
        if (gameTime < nextBankLookupTick
                && cachedBankLevel == level
                && (cachedVillageBank == null || !cachedVillageBank.isRemoved())) {
            return cachedVillageBank;
        }
        cachedBankLevel = level;
        nextBankLookupTick = gameTime + BANK_LOOKUP_INTERVAL_TICKS;
        cachedVillageBank = BankEmployeeLookup.findContainingVillageBank(level, villager);
        return cachedVillageBank;
    }

    /** Debug-level state line for diagnosing a stalled lumberjack; never logs at higher levels. */
    private void debug(Villager villager, long gameTime, String label) {
        if (!EmeraldCapitalism.LOGGER.isDebugEnabled()) {
            return;
        }
        EmeraldCapitalism.LOGGER.debug(
                "[ECAP][Lumberjack] {} villager={} pos={} tick={} stage={} trip={} returning={} tree={} "
                        + "logIndex={} walkTarget={} ownsWalkTarget={} intentDestination={}",
                label, villager.getUUID(), villager.blockPosition(), gameTime, task.stage(), trip,
                returningToJobSite, tree == null ? null : tree.base(), nextLogIndex,
                villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                        .map(target -> target.getTarget().currentBlockPosition()).orElse(null),
                intent.ownsWalkTarget(villager), intent.destination());
    }

    private void ensureScanner(Villager villager) {
        if (treeScanner == null) {
            treeScanner = new LumberjackTreeScanner(villager);
        }
    }

    // ------------------------------------------------------------------ tree selection

    private boolean selectTrackedSaplingTree(ServerLevel level, Villager villager) {
        List<BlockPos> grownSpots = LumberjackSaplings.findGrown(level,
                LumberjackTerritory.of(level, villager).home(), villager.blockPosition(), searchRange, 16);
        for (BlockPos spot : grownSpots) {
            if (LumberjackTreeClaims.isClaimedByOther(level, villager.getUUID(), List.of(spot))) {
                continue;
            }
            LumberjackTreeScanner.TreeSnapshot candidate = treeScanner.findCandidateTreeAt(level, spot);
            if (candidate == null) {
                continue;
            }
            if (selectTreeFromCandidates(level, villager, List.of(candidate))) {
                return true;
            }
        }
        return false;
    }

    private LocalTreeProbeResult probeLocallyVisibleTrees(ServerLevel level, Villager villager) {
        BlockPos origin = villager.blockPosition();
        boolean reservedTreeFound = false;
        int positionsToCheck = LumberjackTreeScanner.claimScanBudget(level, LOCAL_TREE_PROBE_MAX_POSITIONS);
        localProbeComplete = positionsToCheck == LOCAL_TREE_PROBE_MAX_POSITIONS;
        Set<BlockPos> examinedLogs = new HashSet<>();
        BlockPos.MutableBlockPos candidatePos = new BlockPos.MutableBlockPos();
        for (int dx = -LOCAL_TREE_PROBE_HORIZONTAL_RANGE; dx <= LOCAL_TREE_PROBE_HORIZONTAL_RANGE; dx++) {
            for (int dy = -LOCAL_TREE_PROBE_VERTICAL_RANGE; dy <= LOCAL_TREE_PROBE_VERTICAL_RANGE; dy++) {
                for (int dz = -LOCAL_TREE_PROBE_HORIZONTAL_RANGE; dz <= LOCAL_TREE_PROBE_HORIZONTAL_RANGE; dz++) {
                    if (positionsToCheck-- <= 0) {
                        return reservedTreeFound ? LocalTreeProbeResult.RESERVED : LocalTreeProbeResult.NONE;
                    }
                    candidatePos.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    BlockState state = getLoadedBlockState(level, candidatePos);
                    if (!treeScanner.isLumberjackLog(state)) {
                        continue;
                    }
                    LumberjackTreeScanner.TreeSnapshot candidate =
                            treeScanner.findCandidateTreeAt(level, candidatePos, examinedLogs);
                    if (candidate == null) {
                        continue;
                    }
                    if (LumberjackTreeClaims.isClaimedByOther(
                            level, villager.getUUID(), candidate.logs())) {
                        reservedTreeFound = true;
                        continue;
                    }
                    if (selectTreeFromCandidates(level, villager, List.of(candidate))) {
                        return LocalTreeProbeResult.SELECTED;
                    }
                }
            }
        }
        return reservedTreeFound ? LocalTreeProbeResult.RESERVED : LocalTreeProbeResult.NONE;
    }

    private enum LocalTreeProbeResult {
        SELECTED,
        RESERVED,
        NONE
    }

    private int nextSearchRange() {
        if (searchRange >= LumberjackTreeScanner.MAX_SEARCH_RANGE) {
            return LumberjackTreeScanner.INITIAL_SEARCH_RANGE;
        }
        return Math.min(LumberjackTreeScanner.MAX_SEARCH_RANGE,
                searchRange + LumberjackTreeScanner.SEARCH_RANGE_INCREMENT);
    }

    private boolean selectTreeFromCandidates(ServerLevel level, Villager villager,
                                             List<LumberjackTreeScanner.TreeSnapshot> candidates) {
        candidateTrees = candidates;
        nextCandidateIndex = 0;
        return selectNextTree(level, villager);
    }

    private boolean selectNextTree(ServerLevel level, Villager villager) {
        while (nextCandidateIndex < candidateTrees.size()) {
            LumberjackTreeScanner.TreeSnapshot candidate = candidateTrees.get(nextCandidateIndex++);
            if (LumberjackTreeClaims.isClaimedByOther(level, villager.getUUID(), candidate.logs())
                    || isSetAsideAsUnreachable(level, candidate.base())) {
                continue;
            }
            List<Item> logs = logItems(level, candidate.logs());
            if (!hasRoomFor(villager, logs)) {
                if (roomNeeded == null || logs.size() < roomNeeded.size()) {
                    roomNeeded = logs;
                }
                continue;
            }
            BlockPos approach = findReachableTreeApproach(level, villager, candidate);
            if (approach == null
                    || !LumberjackTreeClaims.tryClaim(level, villager.getUUID(),
                    LumberjackTerritory.of(level, villager).home(), candidate.logs(), approach)) {
                continue;
            }
            tree = candidate;
            EmeraldCapitalism.LOGGER.debug("[ECAP][Lumberjack] TREE_SELECTED villager={} base={} logs={} approach={}",
                    villager.getUUID(), candidate.base(), candidate.logs().size(), approach);
            navigationTarget = approach;
            nextLogIndex = 0;
            breakTicks = 0;
            logsCollectedThisTree = 0;
            navigationFailures = 0;
            roomNeeded = null;
            unfinishedTree = null;
            beginTask();
            return true;
        }
        tree = null;
        navigationTarget = null;
        return false;
    }

    @Nullable
    private BlockPos findReachableTreeApproach(ServerLevel level, Villager villager,
                                               LumberjackTreeScanner.TreeSnapshot candidate) {
        // A nearby tree is already within cutting reach; do not require a path to the trunk.
        if (isWithinWorkReach(villager, candidate.base())) {
            return villager.blockPosition().immutable();
        }
        BlockPos approach = findWorkSpot(level, villager, candidate.base(),
                "findReachableTreeApproach");
        if (approach != null) {
            return approach;
        }
        int maxIndex = Math.min(candidate.logs().size(), MAX_UPPER_TRUNK_APPROACHES + 1);
        for (int index = 1; index < maxIndex; index++) {
            approach = findWorkSpot(level, villager, candidate.logs().get(index),
                    "findReachableTreeApproach");
            if (approach != null) {
                return approach;
            }
        }
        return null;
    }

    private static boolean isPathfindable(ServerLevel level, BlockPos position) {
        BlockState state = getLoadedBlockState(level, position);
        return state != null && state.isPathfindable(PathComputationType.LAND);
    }

    private boolean isSetAsideAsUnreachable(ServerLevel level, BlockPos base) {
        Long until = unreachableTreesUntil.get(base);
        return until != null && level.getGameTime() < until;
    }

    private boolean selectNextTreeAfterNavigationFailure(ServerLevel level, Villager villager) {
        long gameTime = level.getGameTime();
        unreachableTreesUntil.values().removeIf(until -> until <= gameTime);
        if (tree != null) {
            unreachableTreesUntil.put(tree.base(), gameTime + UNREACHABLE_TREE_RETRY_TICKS);
        }
        clearBreakingProgress(level, villager);
        allocateCharcoalQuota(level, villager, logsCollectedThisTree);
        releaseTreeReservation(level, villager);
        tree = null;
        navigationTarget = null;
        nextLogIndex = 0;
        breakTicks = 0;
        logsCollectedThisTree = 0;
        navigationWatchdog.reset();
        // Giving up on a tree is a stage boundary too: a run of unreachable trees must not keep
        // the furnace waiting.
        if (collectionDue(level, villager, gameTime)
                && startProductionTrip(level, villager, Trip.COLLECT)) {
            return true;
        }
        if (askForFurnace(level, villager, gameTime)
                && startProductionTrip(level, villager, Trip.LOAD)) {
            return true;
        }
        return selectNextTree(level, villager);
    }

    @Nullable
    private BlockPos currentTarget() {
        if (tree == null || nextLogIndex >= tree.logs().size()) {
            return null;
        }
        return tree.logs().get(nextLogIndex);
    }

    private void moveToCurrentTarget(ServerLevel level, Villager villager, long gameTime) {
        BlockPos target = currentTarget();
        if (target == null) {
            return;
        }
        if (navigationTarget == null) {
            navigationTarget = findWorkSpot(level, villager, target, "moveToCurrentTarget");
            if (navigationTarget == null) {
                debug(villager, gameTime, "NO_STANDING_SPOT");
                recordNavigationFailure(level, villager, gameTime);
                return;
            }
        }
        intent.walkTo(villager, navigationTarget, SPEED_MODIFIER, CLOSE_ENOUGH, gameTime);
        nextNavigationRetryTick = gameTime + 20L;
    }

    private void recordNavigationFailure(ServerLevel level, Villager villager, long gameTime) {
        if (waitingForInventorySpace) {
            // No way home while full: stay put and try again later without giving up the tree.
            navigationFailures = 0;
            nextNavigationRetryTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
            return;
        }
        navigationFailures++;
        nextNavigationRetryTick = gameTime + NAVIGATION_RETRY_INTERVAL_TICKS;
        if (navigationFailures >= MAX_NAVIGATION_FAILURES) {
            navigationFailures = 0;
            task.interrupt(TaskInterruption.UNREACHABLE);
            if (trip != Trip.NONE) {
                // A furnace that cannot be reached: keep the claim, stop the trip, try later.
                nextCollectCheckTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
                nextProductionAskTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
                return;
            }
            if (returningToJobSite) {
                // An unreachable sawmill must not hold the lumberjack at its walls: the partial
                // route ends at the nearest corner, and retrying would end there again forever.
                returningToJobSite = false;
                jobSiteTarget = null;
                nextJobSiteReturnAttemptTick = gameTime + JOB_SITE_UNREACHABLE_RETRY_TICKS;
                nextSearchTick = gameTime;
                return;
            }
            if (!selectNextTreeAfterNavigationFailure(level, villager)) {
                searchRange = nextSearchRange();
                nextSearchTick = gameTime + EMPTY_SEARCH_INTERVAL_TICKS;
            }
        }
    }

    /**
     * Removes selected-tree leaves occupying the villager's forward head space. Leaving part of
     * that space blocked can prevent a route from reaching the next log.
     */
    private boolean clearLeafBlockingApproach(ServerLevel level, Villager villager, BlockPos target) {
        if (tree == null) {
            return false;
        }
        BlockPos origin = villager.blockPosition();
        LumberjackTerritory territory = LumberjackTerritory.of(level, villager);
        int targetX = Integer.signum(target.getX() - origin.getX());
        int targetZ = Integer.signum(target.getZ() - origin.getZ());
        boolean cleared = false;
        for (int y = 1; y <= 2; y++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    if ((targetX != 0 || targetZ != 0) && dx * targetX + dz * targetZ <= 0) {
                        continue;
                    }
                    BlockPos candidate = origin.offset(dx, y, dz);
                    if (!tree.leaves().contains(candidate) || !territory.allows(candidate)) {
                        continue;
                    }
                    BlockState state = getLoadedBlockState(level, candidate);
                    if (!treeScanner.isNaturalLeaf(state)) {
                        continue;
                    }
                    breakBlockAndCollect(level, villager, candidate, state);
                    cleared = true;
                }
            }
        }
        return cleared;
    }

    // ------------------------------------------------------------------ job site

    private boolean prepareJobSiteReturn(ServerLevel level, Villager villager) {
        long gameTime = level.getGameTime();
        BlockPos jobSite = getJobSite(level, villager);
        if (jobSite == null || isAtJobSite(level, villager, jobSite)) {
            nextJobSiteReturnAttemptTick = gameTime;
            return false;
        }
        if (gameTime < nextJobSiteReturnAttemptTick) {
            return false;
        }
        jobSiteTarget = findJobSiteSpot(level, villager, jobSite, "prepareJobSiteReturn");
        nextJobSiteReturnAttemptTick = gameTime + JOB_SITE_SEARCH_RETRY_INTERVAL_TICKS;
        if (jobSiteTarget == null) {
            // A stale or obstructed job site must not stop the lumberjack scanning from here.
            return false;
        }
        returningToJobSite = true;
        navigationTarget = null;
        beginTask();
        return true;
    }

    private void tickReturnToJobSite(ServerLevel level, Villager villager, long gameTime) {
        BlockPos jobSite = getJobSite(level, villager);
        if (jobSite == null || isAtJobSite(level, villager, jobSite)) {
            holdPositionWhileWorking(villager);
            task.complete();
            jobSiteTarget = null;
            returningToJobSite = false;
            nextSearchTick = gameTime;
            return;
        }
        travel(level, villager, gameTime, () -> walkToJobSite(level, villager, jobSite, gameTime));
    }

    private void walkToJobSite(ServerLevel level, Villager villager, BlockPos jobSite, long gameTime) {
        if (jobSiteTarget == null) {
            jobSiteTarget = findJobSiteSpot(level, villager, jobSite, "walkToJobSite");
        }
        if (jobSiteTarget == null) {
            if (!waitingForInventorySpace) {
                task.interrupt(TaskInterruption.UNREACHABLE);
            }
            nextNavigationRetryTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
            return;
        }
        intent.walkTo(villager, jobSiteTarget, SPEED_MODIFIER, CLOSE_ENOUGH, gameTime);
        nextNavigationRetryTick = gameTime + 20L;
    }

    @Nullable
    private static BlockPos getJobSite(ServerLevel level, Villager villager) {
        return villager.getBrain().getMemory(MemoryModuleType.JOB_SITE)
                .filter(globalPos -> globalPos.dimension().equals(level.dimension()))
                .map(GlobalPos::pos)
                .filter(pos -> {
                    BlockState state = getLoadedBlockState(level, pos);
                    return state != null && state.is(ECAPBlocks.SAWMILL.get());
                })
                .orElse(null);
    }

    // ------------------------------------------------------------------ cutting

    private int handBreakTicks(ServerLevel level, BlockPos pos, BlockState state) {
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0F) {
            return Integer.MAX_VALUE;
        }
        return Math.max(1, (int) Math.ceil(hardness * HAND_BREAK_TICKS_PER_HARDNESS));
    }

    /** Publishes the vanilla 0-9 block-crack stages; the level sends the packet to clients. */
    private void updateBreakingProgress(ServerLevel level, Villager villager, BlockPos pos,
                                        int requiredBreakTicks) {
        int stage = Math.min(9, (int) ((long) breakTicks * 10L / requiredBreakTicks));
        if (stage != lastBreakingStage) {
            level.destroyBlockProgress(villager.getId(), pos, stage);
            lastBreakingStage = stage;
        }
    }

    private void clearBreakingProgress(ServerLevel level, Villager villager) {
        if (breakingPos != null) {
            level.destroyBlockProgress(villager.getId(), breakingPos, -1);
        }
        breakingPos = null;
        lastBreakingStage = -1;
    }

    /**
     * The knock a player hears while mining, with the volume and pitch of the vanilla client. The
     * client plays it only for its own player, so the server plays it for a villager.
     */
    private static void playHitSound(ServerLevel level, Villager villager, BlockPos pos, BlockState state) {
        SoundType sound = state.getSoundType(level, pos, villager);
        level.playSound(null, pos, sound.getHitSound(), SoundSource.BLOCKS,
                (sound.getVolume() + 1.0F) / 8.0F, sound.getPitch() * 0.5F);
    }

    private int breakBlockAndCollect(ServerLevel level, Villager villager, BlockPos pos, BlockState state) {
        List<ItemStack> drops = Block.getDrops(state, level, pos, null, villager, ItemStack.EMPTY);
        // destroyBlock sends the break sound and debris, as for a player; sending it again doubles both.
        if (level.destroyBlock(pos, false, villager)) {
            return collectDrops(level, villager, drops);
        }
        return 0;
    }

    private void finishTree(ServerLevel level, Villager villager, long gameTime) {
        if (tree == null) {
            return;
        }
        clearBreakingProgress(level, villager);
        LumberjackTerritory territory = LumberjackTerritory.of(level, villager);
        for (BlockPos leafPos : LumberjackCanopy.leavesOf(level, tree.leaves(), tree.logs())) {
            BlockState leafState = getLoadedBlockState(level, leafPos);
            if (leafState != null && leafState.is(BlockTags.LEAVES) && territory.allows(leafPos)) {
                List<ItemStack> drops = Block.getDrops(leafState, level, leafPos, null, villager, ItemStack.EMPTY);
                if (level.destroyBlock(leafPos, false, villager)) {
                    collectDrops(level, villager, drops);
                }
            }
        }
        for (BlockPos log : tree.logs()) {
            territory.data().forgetSaplingSpot(log);
        }
        task.complete();
        BlockPos finishedBase = tree.base();
        replant(level, villager, tree.base(), tree.sapling());
        allocateCharcoalQuota(level, villager, logsCollectedThisTree);
        releaseTreeReservation(level, villager);
        tree = null;
        nextLogIndex = 0;
        breakTicks = 0;
        logsCollectedThisTree = 0;
        // A tree is finished: a stage boundary, where production may start or be collected.
        if (collectionDue(level, villager, gameTime)) {
            startProductionTrip(level, villager, Trip.COLLECT);
        } else if (askForFurnace(level, villager, gameTime)) {
            startProductionTrip(level, villager, Trip.LOAD);
        } else {
            claimNextTreeInChunk(level, villager, finishedBase);
        }
    }

    /**
     * Carries on to a neighbouring tree before heading back. With no tree left in the chunk, or
     * no room for any of them, nothing is claimed and this run of work ends.
     */
    private void claimNextTreeInChunk(ServerLevel level, Villager villager, BlockPos finishedBase) {
        if (!lumberjackCuttingEnabled(findVillageBankCached(level, villager))) {
            return;
        }
        ensureScanner(villager);
        selectTreeFromCandidates(level, villager, PerformanceTimingCounters.measure(
                PerformanceTimingCounters.Operation.LUMBERJACK_SEARCH,
                () -> treeScanner.findTreesInChunk(level, finishedBase)));
    }

    private int collectDrops(ServerLevel level, Villager villager, List<ItemStack> drops) {
        int collectedLogs = 0;
        for (ItemStack drop : drops) {
            ItemStack offered = drop.copy();
            if (!com.orangevillager61.emeraldcapitalism.util.VillagerPickupCompat.wants(villager, level, offered)) {
                com.orangevillager61.emeraldcapitalism.util.EntityDropUtils.spawn(villager, level, offered);
                continue;
            }
            int offeredLogCount = offered.is(ItemTags.LOGS) ? offered.getCount() : 0;
            ItemStack remainder = villager.getInventory().addItem(offered);
            if (!remainder.isEmpty()) {
                com.orangevillager61.emeraldcapitalism.util.EntityDropUtils.spawn(villager, level, remainder);
            }
            if (offeredLogCount > 0) {
                collectedLogs += offeredLogCount - remainder.getCount();
            }
        }
        return collectedLogs;
    }

    private void replant(ServerLevel level, Villager villager, BlockPos base, Item preferredSapling) {
        BlockState baseState = getLoadedBlockState(level, base);
        LumberjackTerritory territory = LumberjackTerritory.of(level, villager);
        if (baseState == null || !baseState.isAir() || !territory.allows(base)) {
            return;
        }
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (!stack.is(preferredSapling)) {
                continue;
            }
            Block saplingBlock = Block.byItem(stack.getItem());
            BlockState saplingState = saplingBlock.defaultBlockState();
            if (!saplingState.canSurvive(level, base)) {
                continue;
            }
            if (!level.setBlock(base, saplingState, 3)) {
                continue;
            }
            territory.data().recordPlantedSapling(territory.home(), base, saplingBlock);
            stack.shrink(1);
            villager.getInventory().setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            return;
        }
    }

    private void releaseTreeReservation(ServerLevel level, Villager villager) {
        LumberjackTreeClaims.giveUp(level, villager.getUUID());
    }

    // ------------------------------------------------------------------ charcoal quota

    /**
     * Adds only the logs actually inserted into the inventory to the persistent quota. A village
     * with no pool furnace accrues none (and, once its pool has been read, owes none). Harvesting
     * never raises the quota above two batches.
     */
    private void allocateCharcoalQuota(ServerLevel level, Villager villager, int newlyCollectedLogs) {
        LumberjackProductionAttachment production = villager.getData(
                EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
        VillageRecord village = LumberjackTerritory.homeVillage(level, villager);
        if (village == null || village.getFurnacePool(level.getGameTime()).furnaces().isEmpty()) {
            if (village != null && village.hasReconciledFurnacePool()) {
                production.setCharcoalQuota(0.0D);
            }
            return;
        }
        if (newlyCollectedLogs <= 0) {
            return;
        }
        double share = charcoalShare(level, villager);
        production.setCharcoalQuota(CharcoalProductionPolicy.accrueQuota(
                production.getCharcoalQuota(), newlyCollectedLogs, share));
    }

    private double charcoalShare(ServerLevel level, Villager villager) {
        BankBlockEntity bank = findVillageBankCached(level, villager);
        if (bank == null) {
            return CharcoalProductionPolicy.DEFAULT_SHARE;
        }
        MarketItem logs = MarketRegistry.get("oak_log").orElse(null);
        MarketItem charcoal = MarketRegistry.get("coal").orElse(null);
        if (logs == null || charcoal == null) {
            return CharcoalProductionPolicy.DEFAULT_SHARE;
        }
        int population = bank.getMarketPopulation(level);
        MarketDemandContext logContext = new MarketDemandContext(population, bank.getMarketTarget(level, logs));
        MarketDemandContext charcoalContext = new MarketDemandContext(
                population, bank.getMarketTarget(level, charcoal));
        double logRate = MarketPricingEngine.midRate(
                logs.config(), bank.getMarketStock(level, logs.item()), logContext);
        double charcoalRate = MarketPricingEngine.midRate(
                charcoal.config(), bank.getMarketStock(level, charcoal.item()), charcoalContext);
        return CharcoalProductionPolicy.charcoalShare(logRate, charcoalRate);
    }

    // ------------------------------------------------------------------ furnace production

    private static boolean hasTrackedProduction(Villager villager) {
        return villager.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                .getPendingCharcoalFurnace().isPresent();
    }

    private static void clearTrackedProduction(Villager villager) {
        villager.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).setPendingCharcoalFurnace(null);
    }

    @Nullable
    private FurnacePool poolOf(ServerLevel level, Villager villager) {
        VillageRecord village = LumberjackTerritory.homeVillage(level, villager);
        return village == null ? null : village.getFurnacePool(level.getGameTime());
    }

    @Nullable
    private FurnacePool.Grant currentGrant(ServerLevel level, Villager villager) {
        FurnacePool pool = poolOf(level, villager);
        return pool == null ? null : pool.activeGrant(villager.getUUID()).orElse(null);
    }

    /** The saved furnace becomes a claim again; if the claim is gone the saved marker is cleared. */
    private boolean restoreTrackedClaim(ServerLevel level, Villager villager) {
        GlobalPos tracked = villager.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION)
                .getPendingCharcoalFurnace().orElse(null);
        if (tracked == null || !tracked.dimension().equals(level.dimension())) {
            return false;
        }
        BlockPos pos = tracked.pos();
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        FurnacePool pool = poolOf(level, villager);
        if (pool == null || !(BankEmployeeLookup.getLoadedBlockEntity(level, pos) instanceof FurnaceBlockEntity furnace)) {
            clearTrackedProduction(villager);
            return false;
        }
        if (pool.restoreClaim(villager.getUUID(), pos.asLong(), observe(furnace)).isPresent()) {
            return true;
        }
        clearTrackedProduction(villager);
        return false;
    }

    /** True once a batch loaded earlier is expected to be ready and the holder is at a stage boundary. */
    private boolean collectionDue(ServerLevel level, Villager villager, long gameTime) {
        FurnacePool.Grant grant = currentGrant(level, villager);
        return grant != null && grant.batch().logsLoaded() > 0 && gameTime >= nextCollectCheckTick;
    }

    /**
     * Asks the village for a furnace, only with a full batch of quota logs in hand. A refusal
     * leaves the lumberjack cutting; it never walks to a furnace it was not given. A furnace
     * already given but not yet loaded, because the walk to it was cut short, is due again.
     */
    private boolean askForFurnace(ServerLevel level, Villager villager, long gameTime) {
        if (gameTime < nextProductionAskTick) {
            return false;
        }
        FurnacePool.Grant held = currentGrant(level, villager);
        if (held != null) {
            if (held.batch().logsLoaded() > 0) {
                return false;
            }
            nextProductionAskTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
            return true;
        }
        if (!hasReadyBatch(villager)) {
            return false;
        }
        nextProductionAskTick = gameTime + PRODUCTION_ASK_INTERVAL_TICKS;
        FurnacePool pool = poolOf(level, villager);
        if (pool == null || pool.furnaces().isEmpty() || !canStartProduction(villager)) {
            return false;
        }
        boolean granted = pool.request(villager.getUUID(), gameTime).isPresent();
        EmeraldCapitalism.LOGGER.debug(
                "[ECAP][Lumberjack] ASK villager={} tick={} granted={} furnaces={} queue={}",
                villager.getUUID(), gameTime, granted, pool.furnaces().size(), pool.queueOrder().size());
        return granted;
    }

    private boolean startProductionTrip(ServerLevel level, Villager villager, Trip kind) {
        FurnacePool.Grant grant = currentGrant(level, villager);
        if (grant == null) {
            return false;
        }
        trip = kind;
        navigationTarget = null;
        beginTask();
        navigationWatchdog.reset();
        return true;
    }

    private void tickProductionTrip(ServerLevel level, Villager villager, long gameTime) {
        FurnacePool.Grant grant = currentGrant(level, villager);
        FurnacePool pool = poolOf(level, villager);
        if (grant == null || pool == null) {
            // The claim is gone (taken over by the village or the furnace was removed).
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            clearTrackedProduction(villager);
            intent.release(villager);
            trip = Trip.NONE;
            return;
        }
        BlockPos furnacePos = BlockPos.of(grant.position());
        if (!level.hasChunk(furnacePos.getX() >> 4, furnacePos.getZ() >> 4)) {
            task.interrupt(TaskInterruption.PREEMPTED);
            trip = Trip.NONE;
            return;
        }
        if (!(BankEmployeeLookup.getLoadedBlockEntity(level, furnacePos) instanceof FurnaceBlockEntity furnace)) {
            // A removed furnace drops its claim; the owner rejoins the queue.
            VillageRecord village = LumberjackTerritory.homeVillage(level, villager);
            if (village != null) {
                village.onFurnaceRemoved(level, furnacePos);
            }
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            clearTrackedProduction(villager);
            intent.release(villager);
            trip = Trip.NONE;
            return;
        }
        if (!isWithinWorkReach(villager, furnacePos)) {
            travel(level, villager, gameTime, () -> moveToFurnace(villager, furnacePos, gameTime));
            return;
        }
        holdPositionWhileWorking(villager);
        if (trip == Trip.LOAD) {
            loadFurnace(level, villager, pool, grant, furnace, furnacePos, gameTime);
        } else {
            collectFromFurnace(level, villager, pool, grant, furnace, gameTime);
        }
        // Refused if loading or collecting already interrupted the task.
        task.complete();
    }

    private void moveToFurnace(Villager villager, BlockPos furnacePos, long gameTime) {
        if (navigationTarget == null) {
            navigationTarget = findWorkSpot((ServerLevel) villager.level(), villager, furnacePos,
                    "moveToFurnace");
            if (navigationTarget == null) {
                recordNavigationFailure((ServerLevel) villager.level(), villager, gameTime);
                return;
            }
        }
        intent.walkTo(villager, navigationTarget, SPEED_MODIFIER, CLOSE_ENOUGH, gameTime);
        nextNavigationRetryTick = gameTime + 20L;
    }

    /**
     * Loads one batch. With charcoal in hand the fuel is one charcoal and up to eight logs go in.
     * Without charcoal this is the seed batch: one log becomes four planks of fuel and one log
     * is smelted; its charcoal stays in the inventory as fuel for every later batch.
     */
    private void loadFurnace(ServerLevel level, Villager villager, FurnacePool pool,
                             FurnacePool.Grant grant, FurnaceBlockEntity furnace, BlockPos furnacePos,
                             long gameTime) {
        trip = Trip.NONE;
        FurnaceClaim.Observation observed = observe(furnace);
        if (grant.batch().logsLoaded() > 0) {
            // Already loaded earlier (reacquired after a stop): go on to collecting later.
            return;
        }
        if (observed.foreign() || observed.inputLogs() > 0 || observed.outputCharcoal() > 0) {
            // Someone else's items: never overwrite, never take. Release and mark it occupied.
            pool.markOccupied(grant.position());
            pool.release(grant.claim());
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            return;
        }
        if (!hasReadyBatch(villager) || !canAccept(villager, new ItemStack(Items.CHARCOAL))) {
            pool.release(grant.claim());
            task.interrupt(hasReadyBatch(villager)
                    ? TaskInterruption.FULL_INVENTORY : TaskInterruption.PREEMPTED);
            return;
        }

        boolean seed = false;
        int fuelPlaced = 0;
        ItemStack fuel = furnace.getItem(FURNACE_FUEL_SLOT);
        if (fuel.isEmpty()) {
            if (removeOneItem(villager, Items.CHARCOAL)) {
                fuel = new ItemStack(Items.CHARCOAL);
                fuelPlaced = 1;
            } else {
                Item fuelLog = findCompatibleLogForPlanks(villager);
                if (fuelLog == null || countLogsInInventory(villager) <= CharcoalProductionPolicy.MIN_CHARCOAL_BATCH_LOGS) {
                    // Keep the quota and go back to cutting rather than waiting at a furnace
                    // that cannot be fuelled.
                    pool.release(grant.claim());
                    task.interrupt(TaskInterruption.NO_FUEL);
                    return;
                }
                removeOneItem(villager, fuelLog);
                fuel = new ItemStack(planksForLog(fuelLog), PLANKS_PER_LOG);
                fuelPlaced = PLANKS_PER_LOG;
                seed = true;
            }
            furnace.setItem(FURNACE_FUEL_SLOT, fuel);
        } else if (!isPoolFuel(fuel)) {
            pool.markOccupied(grant.position());
            pool.release(grant.claim());
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            return;
        }

        LumberjackProductionAttachment production = villager.getData(
                EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
        int wanted = seed ? 1 : Math.min(FUEL_ITEMS_PER_CHARCOAL,
                CharcoalProductionPolicy.wholeConversions(production.getCharcoalQuota(), countLogsInInventory(villager)));
        // Planks left from an earlier batch may not last: swap them for charcoal, or load less.
        if (!seed && fuel.is(ItemTags.PLANKS)
                && CharcoalProductionPolicy.conversionsFromPlanks(fuel.getCount()) < wanted) {
            if (removeOneItem(villager, Items.CHARCOAL)) {
                ItemStack leftover = fuel.copy();
                fuel = new ItemStack(Items.CHARCOAL);
                fuelPlaced = 1;
                furnace.setItem(FURNACE_FUEL_SLOT, fuel);
                collectDrops(level, villager, List.of(leftover));
            } else {
                wanted = CharcoalProductionPolicy.conversionsFromPlanks(fuel.getCount());
            }
        }
        Item logItem = firstLogItem(villager);
        int loaded = 0;
        while (logItem != null && loaded < wanted && removeOneItem(villager, logItem)) {
            loaded++;
        }
        if (loaded <= 0) {
            if (fuelPlaced > 0) {
                furnace.setItem(FURNACE_FUEL_SLOT, ItemStack.EMPTY);
                returnFuel(villager, fuel.getItem(), fuelPlaced);
            }
            pool.release(grant.claim());
            task.interrupt(TaskInterruption.PREEMPTED);
            return;
        }
        furnace.setItem(FURNACE_INPUT_SLOT, new ItemStack(logItem, loaded));
        furnace.setChanged();
        // Charge the quota when the logs enter the furnace: a stop before collection must not
        // let an in-flight conversion be forgotten and counted again.
        production.setCharcoalQuota(CharcoalProductionPolicy.afterConversions(production.getCharcoalQuota(), loaded));
        production.setPendingCharcoalFurnace(GlobalPos.of(level.dimension(), furnacePos));
        pool.recordLoaded(grant.claim(), loaded, gameTime);
        if (fuelPlaced > 0) {
            grant.batch().recordFuel(fuelPlaced);
        }
        grant.batch().beginSmelting();
        nextCollectCheckTick = gameTime + FurnacePool.SMELT_TICKS_PER_ITEM * loaded;
    }

    private void collectFromFurnace(ServerLevel level, Villager villager, FurnacePool pool,
                                    FurnacePool.Grant grant, FurnaceBlockEntity furnace, long gameTime) {
        trip = Trip.NONE;
        FurnaceClaim.Observation observed = observe(furnace);
        Optional<FurnacePool.CheckResult> checked = pool.check(grant.claim(), observed);
        if (checked.isEmpty()) {
            task.interrupt(TaskInterruption.TARGET_INVALIDATED);
            clearTrackedProduction(villager);
            return;
        }
        FurnaceClaim.Reconciliation result = checked.get().reconciliation();
        LumberjackProductionAttachment production = villager.getData(
                EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
        if (result.refundedConversions() > 0) {
            // A log was removed before it smelted; the charcoal is still owed.
            production.setCharcoalQuota(CharcoalProductionPolicy.refundConversions(
                    production.getCharcoalQuota(), result.refundedConversions()));
        }
        int taken = 0;
        ItemStack output = furnace.getItem(FURNACE_RESULT_SLOT);
        if (result.takeCharcoal() > 0 && output.is(Items.CHARCOAL)) {
            int wanted = Math.min(result.takeCharcoal(), output.getCount());
            ItemStack offered = new ItemStack(Items.CHARCOAL, wanted);
            if (canAccept(villager, offered)) {
                ItemStack remainder = villager.getInventory().addItem(offered);
                taken = wanted - remainder.getCount();
            } else {
                task.interrupt(TaskInterruption.FULL_INVENTORY);
            }
            if (taken > 0) {
                output.shrink(taken);
                furnace.setItem(FURNACE_RESULT_SLOT, output.isEmpty() ? ItemStack.EMPTY : output);
                furnace.setChanged();
                grant.batch().recordCollected(taken);
            }
        }
        if (checked.get().released()) {
            clearTrackedProduction(villager);
            nextProductionAskTick = gameTime;
            return;
        }
        if (grant.batch().charcoalOutstanding() == 0) {
            // Everything owed was collected or accounted for; verify the furnace empty next.
            nextCollectCheckTick = gameTime + FULL_INVENTORY_RECHECK_TICKS;
        } else {
            nextCollectCheckTick = gameTime + (taken > 0 ? FurnacePool.SMELT_TICKS_PER_ITEM
                    : PRODUCTION_ASK_INTERVAL_TICKS);
        }
    }

    private static FurnaceClaim.Observation observe(FurnaceBlockEntity furnace) {
        ItemStack input = furnace.getItem(FURNACE_INPUT_SLOT);
        ItemStack output = furnace.getItem(FURNACE_RESULT_SLOT);
        ItemStack fuel = furnace.getItem(FURNACE_FUEL_SLOT);
        boolean foreignInput = !input.isEmpty() && !input.is(ItemTags.LOGS);
        boolean foreignOutput = !output.isEmpty() && !output.is(Items.CHARCOAL);
        boolean foreignFuel = !fuel.isEmpty() && !isPoolFuel(fuel);
        return new FurnaceClaim.Observation(
                input.is(ItemTags.LOGS) ? input.getCount() : 0,
                output.is(Items.CHARCOAL) ? output.getCount() : 0,
                foreignInput, foreignOutput, foreignFuel);
    }

    /** The only fuel the pool ever places: charcoal, or planks made from a log of the batch. */
    private static boolean isPoolFuel(ItemStack stack) {
        return stack.is(Items.CHARCOAL) || stack.is(ItemTags.PLANKS);
    }

    private boolean hasReadyBatch(Villager villager) {
        LumberjackProductionAttachment production = villager.getData(
                EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION);
        return CharcoalProductionPolicy.readyBatchConversions(
                production.getCharcoalQuota(), countLogsInInventory(villager)) > 0;
    }

    /** An eight-log batch also needs fuel: charcoal in hand, or a log beyond the batch for planks. */
    private static boolean canStartProduction(Villager villager) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            if (villager.getInventory().getItem(slot).is(Items.CHARCOAL)) {
                return true;
            }
        }
        return findCompatibleLogForPlanks(villager) != null
                && countLogsInInventory(villager) > CharcoalProductionPolicy.MIN_CHARCOAL_BATCH_LOGS;
    }

    // ------------------------------------------------------------------ inventory helpers

    private static int countLogsInInventory(Villager villager) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(ItemTags.LOGS)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    @Nullable
    private static Item firstLogItem(Villager villager) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(ItemTags.LOGS)) {
                return stack.getItem();
            }
        }
        return null;
    }

    private static boolean removeOneItem(Villager villager, Item item) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(item)) {
                stack.shrink(1);
                villager.getInventory().setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
                return true;
            }
        }
        return false;
    }

    private static void returnFuel(Villager villager, Item fuelItem, int count) {
        if (fuelItem == Items.CHARCOAL) {
            villager.getInventory().addItem(new ItemStack(Items.CHARCOAL, count));
        } else {
            // Planks came from one log; give one log back.
            Item log = logForPlanks(fuelItem);
            if (log != null) {
                villager.getInventory().addItem(new ItemStack(log));
            }
        }
    }

    @Nullable
    private static Item findCompatibleLogForPlanks(Villager villager) {
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(ItemTags.LOGS) && planksForLog(stack.getItem()) != null) {
                return stack.getItem();
            }
        }
        return null;
    }

    @Nullable
    private static Item logForPlanks(Item planks) {
        if (planks == Items.OAK_PLANKS) {
            return Items.OAK_LOG;
        }
        if (planks == Items.SPRUCE_PLANKS) {
            return Items.SPRUCE_LOG;
        }
        if (planks == Items.BIRCH_PLANKS) {
            return Items.BIRCH_LOG;
        }
        if (planks == Items.JUNGLE_PLANKS) {
            return Items.JUNGLE_LOG;
        }
        if (planks == Items.ACACIA_PLANKS) {
            return Items.ACACIA_LOG;
        }
        if (planks == Items.DARK_OAK_PLANKS) {
            return Items.DARK_OAK_LOG;
        }
        if (planks == Items.MANGROVE_PLANKS) {
            return Items.MANGROVE_LOG;
        }
        return null;
    }

    @Nullable
    private static Item planksForLog(Item log) {
        if (log == Items.OAK_LOG || log == Items.OAK_WOOD
                || log == Items.STRIPPED_OAK_LOG || log == Items.STRIPPED_OAK_WOOD) {
            return Items.OAK_PLANKS;
        }
        if (log == Items.SPRUCE_LOG || log == Items.SPRUCE_WOOD
                || log == Items.STRIPPED_SPRUCE_LOG || log == Items.STRIPPED_SPRUCE_WOOD) {
            return Items.SPRUCE_PLANKS;
        }
        if (log == Items.BIRCH_LOG || log == Items.BIRCH_WOOD
                || log == Items.STRIPPED_BIRCH_LOG || log == Items.STRIPPED_BIRCH_WOOD) {
            return Items.BIRCH_PLANKS;
        }
        if (log == Items.JUNGLE_LOG || log == Items.JUNGLE_WOOD
                || log == Items.STRIPPED_JUNGLE_LOG || log == Items.STRIPPED_JUNGLE_WOOD) {
            return Items.JUNGLE_PLANKS;
        }
        if (log == Items.ACACIA_LOG || log == Items.ACACIA_WOOD
                || log == Items.STRIPPED_ACACIA_LOG || log == Items.STRIPPED_ACACIA_WOOD) {
            return Items.ACACIA_PLANKS;
        }
        if (log == Items.DARK_OAK_LOG || log == Items.DARK_OAK_WOOD
                || log == Items.STRIPPED_DARK_OAK_LOG || log == Items.STRIPPED_DARK_OAK_WOOD) {
            return Items.DARK_OAK_PLANKS;
        }
        if (log == Items.MANGROVE_LOG || log == Items.MANGROVE_WOOD
                || log == Items.STRIPPED_MANGROVE_LOG || log == Items.STRIPPED_MANGROVE_WOOD) {
            return Items.MANGROVE_PLANKS;
        }
        return null;
    }

    /** Whether the whole stack fits outside the food slots. */
    private static boolean canAccept(Villager villager, ItemStack incoming) {
        return workSlots(villager).addItem(incoming.copy()).isEmpty();
    }

    private static boolean hasRoomFor(Villager villager, List<Item> items) {
        SimpleContainer slots = workSlots(villager);
        for (Item item : items) {
            if (!slots.addItem(new ItemStack(item)).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** A copy of the slots that take work items, for trying insertions. */
    private static SimpleContainer workSlots(Villager villager) {
        SimpleContainer inventory = villager.getInventory();
        SimpleContainer copy = new SimpleContainer(
                Math.max(0, inventory.getContainerSize() - RESERVED_FOOD_SLOTS));
        for (int slot = 0; slot < copy.getContainerSize(); slot++) {
            copy.setItem(slot, inventory.getItem(slot).copy());
        }
        return copy;
    }

    /** One item per log that still stands at the given positions. */
    private List<Item> logItems(ServerLevel level, List<BlockPos> positions) {
        List<Item> items = new ArrayList<>(positions.size());
        for (BlockPos position : positions) {
            BlockState state = getLoadedBlockState(level, position);
            if (state != null && state.is(BlockTags.LOGS)) {
                items.add(state.getBlock().asItem());
            }
        }
        return items;
    }

    @Nullable
    private static BlockState getLoadedBlockState(ServerLevel level, BlockPos pos) {
        return BankEmployeeLookup.getLoadedBlockState(level, pos);
    }
}

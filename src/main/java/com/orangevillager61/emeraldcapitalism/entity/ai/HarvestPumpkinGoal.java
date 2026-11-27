package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.util.PerformanceTimingCounters;
import com.orangevillager61.emeraldcapitalism.util.LoadedChunkComposition;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Lets farmers harvest pumpkins that are demonstrably part of a pumpkin plant.
 * Loose decorative pumpkins are never selected.
 */
public class HarvestPumpkinGoal extends Goal implements VillagerTaskSource {

    private static final int SEARCH_RANGE = 16;
    private static final int VERTICAL_SEARCH_RANGE = 4;
    private static final int SEARCH_INTERVAL_TICKS = 40;
    private static final int EMPTY_SEARCH_INTERVAL_TICKS = 100;
    private static final int POSITIVE_CACHE_INTERVAL_TICKS = 80;
    private static final int FAILED_TARGET_RETRY_TICKS = 100;
    private static final double ARRIVAL_DISTANCE_SQ = 2.25;
    private static final float SPEED_MODIFIER = 0.6F;

    private final Villager villager;
    @Nullable
    private BlockPos targetPos;
    @Nullable
    private BlockPos navigationTarget;
    private long nextSearchTick;
    /** Reusable attached-pumpkin candidates for this farmer's current area. */
    private List<BlockPos> cachedPumpkinCandidates = List.of();
    @Nullable
    private BlockPos cachedPumpkinOrigin;
    private long pumpkinCacheExpiresTick = Long.MIN_VALUE;
    private final VillagerNavigationWatchdog navigationWatchdog = new VillagerNavigationWatchdog();
    private final Map<BlockPos, Long> failedTargetExpiryTicks = new HashMap<>();
    private boolean failed;
    private boolean tryAlternativePumpkinsDuringCooldown;
    @Nullable
    private MovementRequestHandle movementHandle;
    @Nullable
    private MovementRequestSpec cachedMovementSpec;

    public HarvestPumpkinGoal(Villager villager) {
        this.villager = villager;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.HARVESTING_PUMPKINS;
    }

    @Override
    public boolean canUse() {
        if (villager.getVillagerData().getProfession() != VillagerProfession.FARMER
                || !(villager.level() instanceof ServerLevel level)
                || VillagerBreedingSessions.shouldYieldCustomWork(villager)
                || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || (level.getGameTime() < nextSearchTick && !tryAlternativePumpkinsDuringCooldown)
                || !canStorePumpkin()) {
            return false;
        }

        long gameTime = level.getGameTime();
        removeExpiredFailedTargets(gameTime);
        targetPos = PerformanceTimingCounters.measure(
                PerformanceTimingCounters.Operation.PUMPKIN_SEARCH,
                () -> findNearestAttachedPumpkin(level));
        nextSearchTick = level.getGameTime()
                + (targetPos == null ? EMPTY_SEARCH_INTERVAL_TICKS : SEARCH_INTERVAL_TICKS);
        tryAlternativePumpkinsDuringCooldown = false;
        return targetPos != null;
    }

    @Override
    public boolean canContinueToUse() {
        return targetPos != null
                && !failed
                && villager.isAlive()
                && villager.getVillagerData().getProfession() == VillagerProfession.FARMER
                && villager.level() instanceof ServerLevel level
                && !VillagerBreedingSessions.shouldYieldCustomWork(villager)
                && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && canStorePumpkin()
                && isAttachedPumpkin(level, targetPos)
                && movementHandle != null
                && MovementRequestManager.isActive(villager, movementHandle);
    }

    @Override
    public void start() {
        navigationTarget = targetPos == null
                ? null
                : VillagerNavigationTargets.findReachableTarget(villager, targetPos, 2);
        failed = navigationTarget == null;
        if (failed && targetPos != null) {
            rememberFailedTarget(targetPos);
        }
        navigationWatchdog.reset();
        if (Boolean.getBoolean("emeraldcapitalism.navigationDiagnostics")) {
            EmeraldCapitalism.LOGGER.info(
                    "[ECAP][Navigation] pumpkin-start entity={} target={} navigationTarget={} failed={}",
                    villager.getUUID(), targetPos, navigationTarget, failed);
        }
        setWalkTarget();
    }

    @Override
    public void tick() {
        if (!(villager.level() instanceof ServerLevel level) || targetPos == null || navigationTarget == null) {
            return;
        }
        if (movementHandle == null || !MovementRequestManager.isActive(villager, movementHandle)) {
            return;
        }

        if (villager.blockPosition().distSqr(targetPos) <= ARRIVAL_DISTANCE_SQ) {
            cancelMovement(MovementRequestTerminationReason.ARRIVED);
            harvestPumpkin(level);
        } else if (navigationWatchdog.isStuck(villager, navigationTarget)) {
            rememberFailedTarget(targetPos);
            failed = true;
            cancelMovement(MovementRequestTerminationReason.FAILED);
        } else {
            setWalkTarget();
        }
    }

    @Override
    public void stop() {
        if (Boolean.getBoolean("emeraldcapitalism.navigationDiagnostics") && targetPos != null) {
            EmeraldCapitalism.LOGGER.info(
                    "[ECAP][Navigation] pumpkin-stop entity={} target={} navigationTarget={} failed={} pos={}",
                    villager.getUUID(), targetPos, navigationTarget, failed, villager.blockPosition());
        }
        boolean preempted = movementHandle != null
                && !MovementRequestManager.isActive(villager, movementHandle);
        cancelMovement(MovementRequestTerminationReason.ABANDONED);
        if (preempted && villager.level() instanceof ServerLevel level) {
            nextSearchTick = Math.min(nextSearchTick, level.getGameTime());
            tryAlternativePumpkinsDuringCooldown = true;
        }
        targetPos = null;
        navigationTarget = null;
        navigationWatchdog.reset();
        failed = false;
    }

    @Nullable
    private BlockPos findNearestAttachedPumpkin(ServerLevel level) {
        BlockPos origin = villager.blockPosition();
        long gameTime = level.getGameTime();
        removeExpiredFailedTargets(gameTime);
        if (cachedPumpkinOrigin == null
                || cachedPumpkinOrigin.distSqr(origin) > 256.0D) {
            cachedPumpkinCandidates = List.of();
            cachedPumpkinOrigin = origin.immutable();
            pumpkinCacheExpiresTick = Long.MIN_VALUE;
        }
        if (gameTime < pumpkinCacheExpiresTick) {
            BlockPos cached = nearestAttachedPumpkin(level, origin, cachedPumpkinCandidates);
            if (cached != null || cachedPumpkinCandidates.isEmpty()) {
                return cached;
            }
            // Every cached candidate disappeared, so do not wait for the
            // positive-cache expiry before rebuilding this local result.
        }

        LoadedChunkComposition composition = LoadedChunkComposition.find(
                level,
                origin.getX() - SEARCH_RANGE, origin.getX() + SEARCH_RANGE,
                origin.getY() - VERTICAL_SEARCH_RANGE, origin.getY() + VERTICAL_SEARCH_RANGE,
                origin.getZ() - SEARCH_RANGE, origin.getZ() + SEARCH_RANGE,
                state -> state.is(Blocks.PUMPKIN));
        if (composition.isEmpty()) {
            cachedPumpkinCandidates = List.of();
            cachedPumpkinOrigin = origin.immutable();
            pumpkinCacheExpiresTick = gameTime + EMPTY_SEARCH_INTERVAL_TICKS;
            return null;
        }

        BlockPos nearest = null;
        double nearestDistanceSq = Double.MAX_VALUE;
        List<BlockPos> foundCandidates = new ArrayList<>();

        for (int x = -SEARCH_RANGE; x <= SEARCH_RANGE; x++) {
            for (int z = -SEARCH_RANGE; z <= SEARCH_RANGE; z++) {
                for (int y = -VERTICAL_SEARCH_RANGE; y <= VERTICAL_SEARCH_RANGE; y++) {
                    BlockPos candidate = origin.offset(x, y, z);
                    if (!composition.mayContain(candidate)
                            || isCoolingDown(candidate, gameTime)
                            || !isAttachedPumpkin(composition, candidate)) {
                        continue;
                    }
                    BlockPos immutableCandidate = candidate.immutable();
                    foundCandidates.add(immutableCandidate);
                    double distanceSq = origin.distSqr(candidate);
                    if (distanceSq < nearestDistanceSq) {
                        nearest = immutableCandidate;
                        nearestDistanceSq = distanceSq;
                    }
                }
            }
        }
        cachedPumpkinCandidates = List.copyOf(foundCandidates);
        cachedPumpkinOrigin = origin.immutable();
        pumpkinCacheExpiresTick = gameTime
                + (foundCandidates.isEmpty() ? EMPTY_SEARCH_INTERVAL_TICKS : POSITIVE_CACHE_INTERVAL_TICKS);
        return nearest;
    }

    @Nullable
    private BlockPos nearestAttachedPumpkin(ServerLevel level, BlockPos origin,
                                            List<BlockPos> candidates) {
        BlockPos nearest = null;
        double nearestDistanceSq = Double.MAX_VALUE;
        for (BlockPos candidate : candidates) {
            if (Math.abs(candidate.getX() - origin.getX()) > SEARCH_RANGE
                    || Math.abs(candidate.getY() - origin.getY()) > VERTICAL_SEARCH_RANGE
                    || Math.abs(candidate.getZ() - origin.getZ()) > SEARCH_RANGE
                    || isCoolingDown(candidate, level.getGameTime())
                    || !isAttachedPumpkin(level, candidate)) {
                continue;
            }
            double distanceSq = origin.distSqr(candidate);
            if (distanceSq < nearestDistanceSq) {
                nearest = candidate;
                nearestDistanceSq = distanceSq;
            }
        }
        return nearest;
    }

    private void rememberFailedTarget(BlockPos pos) {
        long gameTime = villager.level().getGameTime();
        failedTargetExpiryTicks.put(pos.immutable(), gameTime + FAILED_TARGET_RETRY_TICKS);
        nextSearchTick = gameTime + FAILED_TARGET_RETRY_TICKS;
        tryAlternativePumpkinsDuringCooldown = true;
    }

    private void removeExpiredFailedTargets(long gameTime) {
        Iterator<Map.Entry<BlockPos, Long>> iterator = failedTargetExpiryTicks.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue() <= gameTime) {
                iterator.remove();
            }
        }
    }

    private boolean isCoolingDown(BlockPos pos, long gameTime) {
        return failedTargetExpiryTicks.getOrDefault(pos, Long.MIN_VALUE) > gameTime;
    }

    private boolean isAttachedPumpkin(ServerLevel level, BlockPos pumpkinPos) {
        if (!level.hasChunk(pumpkinPos.getX() >> 4, pumpkinPos.getZ() >> 4)) {
            return false;
        }
        BlockState pumpkinState = level.getBlockState(pumpkinPos);
        if (!pumpkinState.is(Blocks.PUMPKIN)) {
            return false;
        }

        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos stemPos = pumpkinPos.relative(direction);
            if (!level.hasChunk(stemPos.getX() >> 4, stemPos.getZ() >> 4)) {
                continue;
            }
            BlockState stemState = level.getBlockState(stemPos);
            if (stemState.is(Blocks.ATTACHED_PUMPKIN_STEM)
                    && stemState.getValue(HorizontalDirectionalBlock.FACING) == direction.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    private boolean isAttachedPumpkin(LoadedChunkComposition composition, BlockPos pumpkinPos) {
        BlockState pumpkinState = composition.getBlockStateIfLoaded(pumpkinPos);
        if (pumpkinState == null || !pumpkinState.is(Blocks.PUMPKIN)) {
            return false;
        }

        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockState stemState = composition.getBlockStateIfLoaded(pumpkinPos.relative(direction));
            if (stemState != null && stemState.is(Blocks.ATTACHED_PUMPKIN_STEM)
                    && stemState.getValue(HorizontalDirectionalBlock.FACING) == direction.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    private boolean canStorePumpkin() {
        var inventory = villager.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || (stack.is(Items.PUMPKIN) && stack.getCount() < stack.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    private void setWalkTarget() {
        if (targetPos == null || navigationTarget == null) {
            return;
        }
        MovementRequestSpec spec = cachedMovementSpec;
        if (spec == null || !spec.destination().equals(navigationTarget)
                || !targetPos.equals(spec.lookTarget())) {
            spec = new MovementRequestSpec(
                    "emeraldcapitalism:pumpkin_harvest",
                    "pumpkin-harvest",
                    navigationTarget,
                    SPEED_MODIFIER,
                    0,
                    "pumpkin-interaction-v1",
                    "ground-ladder-v1",
                    MovementRequestManager.PRIORITY_WORK,
                    targetPos);
            cachedMovementSpec = spec;
        }
        MovementRequestSubmission submission = movementHandle == null
                ? MovementRequestManager.submit(villager, spec)
                : MovementRequestManager.maintain(villager, movementHandle, spec);
        if (submission.accepted()) {
            movementHandle = submission.handle();
        } else {
            movementHandle = null;
            failed = true;
        }
    }

    private void cancelMovement(MovementRequestTerminationReason reason) {
        if (movementHandle != null) {
            MovementRequestManager.cancel(villager, movementHandle, reason);
            movementHandle = null;
        }
        cachedMovementSpec = null;
    }

    private void harvestPumpkin(ServerLevel level) {
        if (targetPos == null || !isAttachedPumpkin(level, targetPos) || !canStorePumpkin()) {
            return;
        }

        if (level.destroyBlock(targetPos, false, villager)) {
            ItemStack remainder = villager.getInventory().addItem(new ItemStack(Items.PUMPKIN));
            if (!remainder.isEmpty()) {
                // The capacity check and mutation run on the server thread, so this should be unreachable.
                com.orangevillager61.emeraldcapitalism.util.EntityDropUtils.spawn(villager, level, remainder);
            }
        }
        targetPos = null;
    }

    /** Returns the current pumpkin target for focused navigation regressions. */
    @Nullable
    public BlockPos getTargetPos() {
        return targetPos;
    }
}

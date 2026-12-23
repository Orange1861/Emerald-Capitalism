package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskSource;
import com.orangevillager61.emeraldcapitalism.registry.ECAPVillagerProfessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.schedule.Activity;
import org.jetbrains.annotations.Nullable;

import javax.annotation.Nonnull;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Keeps a village Mayor beside the player standing as that village's governor candidate.
 *
 * <p>Caller: {@link VillagerGoalPackageIntegration}, which adds one instance to the mayor's IDLE,
 * MEET, and WORK packages; each instance runs only while its own activity is active, so panic,
 * raid, and rest end it. It may start over ordinary work: its walk target tracks the live player
 * and is republished every tick, so a vanilla stroll written in the same tick is overwritten
 * before the mayor moves. Vanilla {@code MoveToTargetSink} plans the route and plans it again only
 * once the candidate has moved more than two blocks. Safety flights outrank it.
 */
public final class MayorFollowCandidateBehavior extends Behavior<Villager> implements VillagerTaskSource {

    public static final int PRIORITY = 1;

    private static final double STOP_DISTANCE_SQ = 9.0D;
    private static final float SPEED = 0.6F;
    private static final int CLOSE_ENOUGH = 3;
    private static final long IDLE_RECHECK_TICKS = 20L;
    private static final long FAILURE_RETRY_TICKS = 100L;
    private static final int RUN_TICKS = 1_200;

    private final Activity activity;
    /** A following session has no journey limit: the candidate decides how long it lasts. */
    private final BrainMovementIntent intent = new BrainMovementIntent(
            "emeraldcapitalism:mayor_follow_candidate", BrainMovementIntent.ESCORT, Long.MAX_VALUE);
    @Nullable
    private UUID candidateId;
    private long nextStartTick = Long.MIN_VALUE;
    private boolean failed;

    /** @param activity the activity whose package holds this instance */
    public MayorFollowCandidateBehavior(Activity activity) {
        super(Map.of(
                MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED,
                MemoryModuleType.LOOK_TARGET, MemoryStatus.REGISTERED,
                MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE, MemoryStatus.REGISTERED
        ), RUN_TICKS, RUN_TICKS);
        this.activity = Objects.requireNonNull(activity, "activity");
    }

    @Override
    public VillagerTask currentTask(AbstractVillager worker) {
        return VillagerTask.FOLLOWING_CANDIDATE;
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        long gameTime = level.getGameTime();
        if (gameTime < nextStartTick || !isEligible(villager) || !intent.mayPublishOver(villager)) {
            return false;
        }
        ServerPlayer candidate = resolveCandidate(level, villager);
        if (candidate == null || villager.distanceToSqr(candidate) <= STOP_DISTANCE_SQ) {
            nextStartTick = gameTime + IDLE_RECHECK_TICKS;
            return false;
        }
        candidateId = candidate.getUUID();
        return true;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.begin(villager, this);
        failed = false;
        // A failure recorded for an earlier journey says nothing about this one.
        villager.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        ServerPlayer candidate = resolveCandidate(level, villager);
        if (candidate != null) {
            follow(villager, candidate, gameTime);
        }
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        if (failed || !villager.getBrain().isActive(activity) || !isEligible(villager)
                || !intent.mayPublishOver(villager)) {
            return false;
        }
        ServerPlayer candidate = resolveCandidate(level, villager);
        return candidate != null && candidate.getUUID().equals(candidateId)
                && villager.distanceToSqr(candidate) > STOP_DISTANCE_SQ;
    }

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ServerPlayer candidate = resolveCandidate(level, villager);
        if (candidate == null) {
            return;
        }
        if (intent.observe(villager, gameTime) == BrainMovementIntent.Status.UNREACHABLE) {
            // The failure belongs to this journey; leave nothing for vanilla to act on.
            villager.getBrain().eraseMemory(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
            nextStartTick = gameTime + FAILURE_RETRY_TICKS;
            failed = true;
            return;
        }
        follow(villager, candidate, gameTime);
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.end(villager, this);
        intent.release(villager);
        candidateId = null;
        failed = false;
    }

    private void follow(Villager villager, ServerPlayer candidate, long gameTime) {
        intent.walkToEntity(villager, candidate, SPEED, CLOSE_ENOUGH, gameTime);
        intent.lookAt(villager, candidate);
    }

    private static boolean isEligible(Villager villager) {
        return villager.getVillagerData().getProfession() == ECAPVillagerProfessions.MAYOR.get()
                && !villager.isBaby()
                && !villager.isSleeping()
                && !villager.isTrading();
    }

    /** The online candidate of the village the mayor belongs to and stands in, or null. */
    @Nullable
    private static ServerPlayer resolveCandidate(ServerLevel level, Villager mayor) {
        VillageRecord village = VillageRegistryData.get(level).getVillageFor(mayor.blockPosition());
        if (village == null || !village.hasMember(mayor.getUUID())) {
            return null;
        }
        UUID id = village.getGovernorCandidateId();
        if (id == null) {
            return null;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(id);
        return player == null || !player.isAlive() || player.isSpectator() || player.level() != level
                ? null : player;
    }
}

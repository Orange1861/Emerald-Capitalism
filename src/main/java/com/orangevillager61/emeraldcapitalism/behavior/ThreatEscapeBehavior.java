package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskSource;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import javax.annotation.Nonnull;
import java.util.Map;

/**
 * Shared frame of a CORE safety behavior that walks a villager away from one living threat.
 *
 * <p>Callers: {@link AvoidZombiePlagueBehavior} and {@link FleeHostileVillagePlayerBehavior}.
 * Each subclass keeps its own threat rule, flight range, and choice of escape block; this class
 * only throttles the threat search and publishes the escape through {@link BrainMovementIntent}.
 * Vanilla {@code MoveToTargetSink} plans and walks the route, so no path is created here.
 *
 * <p>Arbitration: a flight publishes over ordinary work and over any lower-ranked intent, and
 * neither starts nor continues while a higher-ranked intent owns {@code WALK_TARGET}.
 */
abstract class ThreatEscapeBehavior<T extends LivingEntity> extends Behavior<Villager>
        implements VillagerTaskSource {

    private static final long THREAT_LOOKUP_INTERVAL_TICKS = 5L;
    private static final long EMPTY_LOOKUP_INTERVAL_TICKS = 20L;
    private static final long REPICK_INTERVAL_TICKS = 10L;
    private static final int MIN_RUN_TICKS = 40;
    private static final int MAX_RUN_TICKS = 80;
    /** Rotations of the straight-away direction, advanced while the walk sink cannot reach a pick. */
    private static final double[] DETOUR_ANGLES = {0.0D, 1.05D, -1.05D, 2.1D, -2.1D};

    private final BrainMovementIntent intent;
    private final float speedModifier;
    @Nullable
    private T cachedThreat;
    private long nextThreatLookupTick = Long.MIN_VALUE;
    private long nextRepickTick = Long.MIN_VALUE;
    private int detour;
    /** Set when no escape position existed, so a boxed-in villager does not rescan every tick. */
    private long noEscapeUntil = Long.MIN_VALUE;

    ThreatEscapeBehavior(String owner, int rank, float speedModifier) {
        super(Map.of(
                MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED,
                MemoryModuleType.LOOK_TARGET, MemoryStatus.REGISTERED
        ), MIN_RUN_TICKS, MAX_RUN_TICKS);
        this.intent = new BrainMovementIntent(owner, rank, MAX_RUN_TICKS);
        this.speedModifier = speedModifier;
    }

    /** Whether this villager flees this kind of threat at all right now. */
    abstract boolean mayFlee(ServerLevel level, Villager villager);

    /** Scans for the closest threat. Called at a bounded rate. */
    @Nullable
    abstract T searchThreat(ServerLevel level, Villager villager);

    /** Rechecks a threat found by an earlier scan. */
    abstract boolean isStillThreat(ServerLevel level, Villager villager, T threat);

    /** Whether the threat is close enough to keep walking away from. */
    abstract boolean isWithinFleeRange(Villager villager, T threat);

    /** A standing position away from the threat along {@code away}, or null when there is none. */
    @Nullable
    abstract BlockPos chooseEscape(Villager villager, T threat, Vec3 away);

    /** Drops subclass lookup state when the flight ends. */
    void forgetThreatContext() {
    }

    @Override
    protected boolean checkExtraStartConditions(@Nonnull ServerLevel level, @Nonnull Villager villager) {
        return level.getGameTime() >= noEscapeUntil
                && intent.mayPublishOver(villager) && mayFlee(level, villager)
                && fleeFrom(level, villager) != null;
    }

    @Override
    protected void start(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.begin(villager, this);
        nextRepickTick = gameTime;
        detour = 0;
        publishEscape(level, villager, gameTime);
    }

    @Override
    protected void tick(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        publishEscape(level, villager, gameTime);
    }

    @Override
    protected void stop(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        ActiveVillagerTasks.end(villager, this);
        intent.release(villager);
        cachedThreat = null;
        nextThreatLookupTick = Long.MIN_VALUE;
        nextRepickTick = Long.MIN_VALUE;
        forgetThreatContext();
    }

    @Override
    protected boolean canStillUse(@Nonnull ServerLevel level, @Nonnull Villager villager, long gameTime) {
        // A null destination means no escape position exists; stop and let the next start look again.
        return intent.destination() != null && intent.mayPublishOver(villager)
                && mayFlee(level, villager) && fleeFrom(level, villager) != null;
    }

    private void publishEscape(ServerLevel level, Villager villager, long gameTime) {
        T threat = fleeFrom(level, villager);
        if (threat == null || !intent.mayPublishOver(villager)) {
            return;
        }
        intent.lookAt(villager, threat);

        BlockPos current = intent.destination();
        if (current != null && gameTime < nextRepickTick) {
            // Safety outranks whatever overwrote the target since the last pick.
            if (!current.equals(villager.blockPosition())) {
                intent.walkTo(villager, current, speedModifier, 0, gameTime);
            }
            return;
        }
        boolean unreachable = current != null
                && villager.getBrain().hasMemoryValue(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        detour = unreachable ? (detour + 1) % DETOUR_ANGLES.length : 0;
        nextRepickTick = gameTime + REPICK_INTERVAL_TICKS;
        BlockPos escape = chooseEscape(villager, threat,
                awayFrom(villager, threat, DETOUR_ANGLES[detour]));
        if (escape != null) {
            intent.walkTo(villager, escape, speedModifier, 0, gameTime);
        } else {
            intent.release(villager);
            noEscapeUntil = gameTime + REPICK_INTERVAL_TICKS;
        }
    }

    /** The horizontal unit vector away from the threat, rotated by {@code angle}. */
    private static Vec3 awayFrom(Villager villager, LivingEntity threat, double angle) {
        Vec3 away = new Vec3(villager.getX() - threat.getX(), 0.0D, villager.getZ() - threat.getZ());
        if (away.lengthSqr() < 1.0E-6D) {
            away = new Vec3(villager.getRandom().nextDouble() - 0.5D, 0.0D,
                    villager.getRandom().nextDouble() - 0.5D);
        }
        Vec3 direction = away.lengthSqr() < 1.0E-6D ? new Vec3(1.0D, 0.0D, 0.0D) : away.normalize();
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        return new Vec3(direction.x * cos - direction.z * sin, 0.0D,
                direction.x * sin + direction.z * cos);
    }

    /** The threat to walk away from now, using the cached result between bounded scans. */
    @Nullable
    private T fleeFrom(ServerLevel level, Villager villager) {
        T threat = closestThreat(level, villager);
        return threat != null && isWithinFleeRange(villager, threat) ? threat : null;
    }

    @Nullable
    private T closestThreat(ServerLevel level, Villager villager) {
        long gameTime = level.getGameTime();
        if (gameTime < nextThreatLookupTick) {
            if (cachedThreat == null) {
                // Empty lookups are cached too, so an idle check never rescans before its expiry.
                return null;
            }
            if (isStillThreat(level, villager, cachedThreat)) {
                return cachedThreat;
            }
        }
        cachedThreat = searchThreat(level, villager);
        nextThreatLookupTick = gameTime + (cachedThreat == null
                ? EMPTY_LOOKUP_INTERVAL_TICKS : THREAT_LOOKUP_INTERVAL_TICKS);
        return cachedThreat;
    }
}

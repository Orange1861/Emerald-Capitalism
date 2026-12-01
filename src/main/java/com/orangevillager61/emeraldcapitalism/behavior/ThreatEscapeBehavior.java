package com.orangevillager61.emeraldcapitalism.behavior;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.entity.ai.ActiveVillagerTasks;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerTaskSource;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import javax.annotation.Nonnull;
import java.util.ArrayList;
import java.util.List;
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
    /** Turns away from the straight-away direction that still lead away from the threat. */
    private static final double[] FORWARD_TURNS = {0.0D, Math.PI / 4.0D, Math.PI / 2.0D};
    /** Turns that lead back past the threat, tried only when nothing ahead is safe. */
    private static final double[] BREAKOUT_TURNS = {Math.PI * 0.75D, Math.PI};
    /** A pick beyond the safe distance by this much is no better than one just past it. */
    private static final double DISTANCE_SCORE_MARGIN = 4.0D;
    private static final double TURN_COST_PER_RADIAN = 0.5D;
    /** Keeps a villager running along one side of a wall instead of switching every repick. */
    private static final double SAME_SIDE_BONUS = 0.75D;

    private final BrainMovementIntent intent;
    @Nullable
    private T cachedThreat;
    private long nextThreatLookupTick = Long.MIN_VALUE;
    private long nextRepickTick = Long.MIN_VALUE;
    private int detour;
    /** The side, +1 or -1, of the last turn away from the straight line. */
    private int preferredSide = 1;
    /** Set when no escape position existed, so a boxed-in villager does not rescan every tick. */
    private long noEscapeUntil = Long.MIN_VALUE;

    ThreatEscapeBehavior(String owner, int rank) {
        super(Map.of(
                MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED,
                MemoryModuleType.LOOK_TARGET, MemoryStatus.REGISTERED
        ), MIN_RUN_TICKS, MAX_RUN_TICKS);
        this.intent = new BrainMovementIntent(owner, rank, MAX_RUN_TICKS);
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

    /** The distance from the threat at which the villager counts as safe. */
    abstract double safeDistance();

    /**
     * A standing position at least {@link #safeDistance} from the threat, found by heading along
     * {@code away}, or null when there is none in that direction.
     */
    @Nullable
    abstract BlockPos chooseEscape(Villager villager, T threat, Vec3 away);

    /** How much a subclass favours {@code spot} over another equally far from the threat. */
    double preference(BlockPos spot) {
        return 0.0D;
    }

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
        preferredSide = 1;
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
                intent.walkTo(villager, current, runSpeed(), 0, gameTime);
            }
            return;
        }
        boolean unreachable = current != null
                && villager.getBrain().hasMemoryValue(MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE);
        detour = unreachable ? (detour + 1) % DETOUR_ANGLES.length : 0;
        nextRepickTick = gameTime + REPICK_INTERVAL_TICKS;
        BlockPos escape = pickEscape(villager, threat, DETOUR_ANGLES[detour]);
        if (escape != null) {
            intent.walkTo(villager, escape, runSpeed(), 0, gameTime);
        } else {
            intent.release(villager);
            noEscapeUntil = gameTime + REPICK_INTERVAL_TICKS;
        }
    }

    private static float runSpeed() {
        return (float) Config.villagerRunSpeedMultiplier;
    }

    /** One candidate escape, scored, with the turn from the straight line that found it. */
    private record Escape(BlockPos spot, double score, int side, double turn, boolean clearRun) {
    }

    /**
     * The best escape from a fan of directions around the straight line away from the threat.
     * Directions that keep moving away are tried first, and only a spot with an open straight run
     * to it counts, so a spot behind a wall is not chosen. Against a wall or in a corner no such
     * spot lies ahead, so the villager then runs past the threat to open ground: being caught for a
     * moment on the way beats standing still in the corner. With no open run anywhere the best
     * block-state pick is used, as before.
     */
    @Nullable
    private BlockPos pickEscape(Villager villager, T threat, double baseAngle) {
        List<Escape> ahead = candidates(villager, threat, baseAngle, FORWARD_TURNS);
        Escape choice = best(ahead, true);
        List<Escape> behind = List.of();
        if (choice == null) {
            behind = candidates(villager, threat, baseAngle, BREAKOUT_TURNS);
            choice = best(behind, true);
        }
        if (choice == null) {
            choice = best(ahead, false);
        }
        if (choice == null) {
            choice = best(behind, false);
        }
        if (choice == null) {
            return null;
        }
        if (choice.turn() != 0.0D) {
            preferredSide = choice.side();
        }
        return choice.spot();
    }

    private List<Escape> candidates(Villager villager, T threat, double baseAngle, double[] turns) {
        List<Escape> found = new ArrayList<>(turns.length * 2);
        for (double turn : turns) {
            for (int pass = 0; pass < (turn == 0.0D ? 1 : 2); pass++) {
                int side = pass == 0 ? preferredSide : -preferredSide;
                BlockPos spot = chooseEscape(villager, threat,
                        awayFrom(villager, threat, baseAngle + turn * side));
                if (spot == null) {
                    continue;
                }
                double dx = spot.getX() + 0.5D - threat.getX();
                double dz = spot.getZ() + 0.5D - threat.getZ();
                double score = Math.min(Math.sqrt(dx * dx + dz * dz), safeDistance() + DISTANCE_SCORE_MARGIN)
                        + preference(spot) - TURN_COST_PER_RADIAN * turn
                        + (turn != 0.0D && side == preferredSide ? SAME_SIDE_BONUS : 0.0D);
                found.add(new Escape(spot, score, side, turn, isClearRun(villager, spot)));
            }
        }
        return found;
    }

    @Nullable
    private static Escape best(List<Escape> candidates, boolean clearRunOnly) {
        Escape best = null;
        for (Escape candidate : candidates) {
            if ((!clearRunOnly || candidate.clearRun()) && (best == null || candidate.score() > best.score())) {
                best = candidate;
            }
        }
        return best;
    }

    /** Whether a straight line from the villager to {@code spot} passes only through open space. */
    private static boolean isClearRun(Villager villager, BlockPos spot) {
        Level level = villager.level();
        Vec3 from = villager.position();
        double dx = spot.getX() + 0.5D - from.x;
        double dz = spot.getZ() + 0.5D - from.z;
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz)));
        BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
        for (int step = 1; step < steps; step++) {
            double t = step / (double) steps;
            int x = Mth.floor(from.x + dx * t);
            int y = Mth.floor(from.y + (spot.getY() - from.y) * t);
            int z = Mth.floor(from.z + dz * t);
            if (!level.getBlockState(cell.set(x, y, z)).getCollisionShape(level, cell).isEmpty()
                    || !level.getBlockState(cell.set(x, y + 1, z)).getCollisionShape(level, cell).isEmpty()) {
                return false;
            }
        }
        return true;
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

package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.navigation.LadderRoute;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * Carries one villager over the ladders on its planned route. It reads only the navigation path,
 * so it serves every job and behavior alike, and it never publishes, erases, or restores a Brain
 * memory. The route is left running: after a climb the villager continues on the same path.
 *
 * <p>A ladder block has a collision shape, so vanilla's move control hops a villager it steers
 * while inside one. A hop pushes forward until the villager lands, and a ladder lifts anything that
 * pushes against it, so it can rise without holding the ladder or hang there for good. Inside a
 * ladder block the villager is therefore moved by velocity, with the move control held still. Only
 * a climb's last step off the ladder steers with it, where there is room to hop.</p>
 *
 * <p>One villager at a time holds a ladder segment through {@link VillagerLadderClaims}. A climb
 * that has started is finished even if its route is dropped, so nobody is left mid-ladder; every
 * phase is bounded and releases the claim when it ends. Caller: {@code VillagerClimbMixin}.</p>
 */
public final class VillagerLadderTraversal {

    private static final double ASCEND_SPEED = 0.2D;
    private static final double DESCEND_SPEED = -0.15D;
    private static final double CENTER_PULL = 0.2D;
    private static final double EXIT_PULL = 0.25D;
    private static final int MAX_STALLED_CLIMB_TICKS = 20;
    private static final int MAX_EXIT_TICKS = 40;
    private static final int MAX_STALLED_EXIT_TICKS = 10;
    private static final int RETRY_DELAY_TICKS = 20;
    private static final double HOP_HEIGHT = 0.5D;

    private enum Phase { APPROACH, CLIMB, EXIT, STEP_OFF }

    private Phase phase = Phase.APPROACH;
    @Nullable
    private VillagerLadderClaims.LadderColumn claim;
    /** The path the current climb was read from. */
    @Nullable
    private Path route;
    @Nullable
    private LadderRoute.Climb climb;
    private boolean ascending;
    @Nullable
    private BlockPos exit;
    private double closest;
    private int stalledTicks;
    private int exitTicks;
    private int retryAfterTick;

    public void tick(Villager villager) {
        if (!Config.enableLadderTraversal) {
            abandon(villager);
            return;
        }
        switch (phase) {
            case APPROACH -> approach(villager);
            case CLIMB -> climb(villager);
            case EXIT -> leave(villager);
            case STEP_OFF -> stepOff(villager);
        }
    }

    /** Claims the ladder ahead on the route and starts climbing once the villager is in its column. */
    private void approach(Villager villager) {
        Path path = villager.getNavigation().getPath();
        if (path == null || path.isDone()) {
            release(villager);
            if (isLadder(villager, villager.blockPosition())) {
                // Nowhere to go, but a route dropped by this tick's Brain update leaves its waypoint
                // in the move control, which would hop the villager up onto the rungs.
                stayPut(villager);
            }
            return;
        }
        if (walkWithoutHop(villager, path) || villager.tickCount < retryAfterTick) {
            release(villager);
            return;
        }
        LadderRoute.Climb next = plan(villager, path);
        BlockPos feet = villager.blockPosition();
        if (next == null || columnDistance(feet, next) > 1
                || path.getNextNodeIndex() < next.firstIndex() - 1) {
            release(villager);
            return;
        }
        VillagerLadderClaims.LadderColumn segment = claim != null && claim.x() == next.x() && claim.z() == next.z()
                ? claim
                : VillagerLadderClaims.column(villager, new BlockPos(next.x(), next.rungY(), next.z()));
        if (feet.getY() < segment.minY() - 1 || feet.getY() > segment.maxY() + 1) {
            release(villager);
            return;
        }
        if (claim != null && !claim.equals(segment)) {
            release(villager);
        }
        if (!VillagerLadderClaims.tryClaim(villager, segment)) {
            hold(villager);
            return;
        }
        claim = segment;
        if (columnDistance(feet, next) > 0) {
            // Ordinary movement walks it into the column.
            return;
        }
        route = path;
        climb = next;
        ascending = next.targetY() > villager.getY();
        closest = Double.MAX_VALUE;
        stalledTicks = 0;
        phase = Phase.CLIMB;
        climb(villager);
    }

    /**
     * Walks a villager inside a ladder block to the route's next node, when that is at its own
     * height or lower, beside it or in the same block. Height is left to gravity, which the
     * navigator needs to see it standing: a villager still above that height slides down the ladder
     * first. Going down the column is a climb and is not handled here.
     */
    private boolean walkWithoutHop(Villager villager, Path path) {
        BlockPos feet = villager.blockPosition();
        if (!isLadder(villager, feet)) {
            return false;
        }
        BlockPos next = path.getNextNodePos();
        int beside = Math.max(Math.abs(next.getX() - feet.getX()), Math.abs(next.getZ() - feet.getZ()));
        if (beside > 1 || next.getY() > feet.getY() || beside == 0 && next.getY() < feet.getY()) {
            return false;
        }
        BlockPos toward = villager.getY() > next.getY() + 0.05D && !villager.onGround() ? feet : next;
        stayPut(villager);
        villager.setDeltaMovement((toward.getX() + 0.5D - villager.getX()) * EXIT_PULL,
                villager.getDeltaMovement().y, (toward.getZ() + 0.5D - villager.getZ()) * EXIT_PULL);
        return true;
    }

    private void climb(Villager villager) {
        Path path = villager.getNavigation().getPath();
        if (path != null && path != route && villager.onGround()) {
            // A route planned from the ground replaces this one; read it from the start.
            LadderRoute.Climb replanned = plan(villager, path);
            if (replanned == null || replanned.x() != climb.x() || replanned.z() != climb.z()
                    || replanned.targetY() != climb.targetY()) {
                abandon(villager);
                return;
            }
            route = path;
            climb = replanned;
        }
        BlockPos feet = villager.blockPosition();
        if (columnDistance(feet, climb) > 1 || !isLadderNear(villager, climb, feet.getY())) {
            abandon(villager);
            return;
        }
        if (!VillagerLadderClaims.tryClaim(villager, claim)) {
            hold(villager);
            return;
        }
        double remaining = ascending ? climb.targetY() - villager.getY() : villager.getY() - climb.targetY();
        if (remaining <= 0.01D) {
            startExit(villager);
            return;
        }
        if (remaining < closest - 0.05D) {
            closest = remaining;
            stalledTicks = 0;
        } else if (++stalledTicks > MAX_STALLED_CLIMB_TICKS) {
            recover(villager);
            return;
        }
        // Velocity alone: a forward push overshoots the middle, and a villager that bumps into
        // the ladder or the edge of a landing is lifted or left standing there.
        drive(villager, climb.x() + 0.5D, climb.targetY(), climb.z() + 0.5D, CENTER_PULL);
    }

    /**
     * Picks where to step off: the route's own node, or at the end of the ladder any safe neighbor.
     * A climb that stops partway with no level node beside it leaves the stepping off to the route.
     */
    private void startExit(Villager villager) {
        BlockPos planned = plannedExit();
        boolean ladderEnd = ascending ? climb.targetY() >= claim.maxY() : climb.targetY() <= claim.minY();
        BlockPos chosen = planned != null && isExit(villager, planned) ? planned : null;
        if (chosen == null && ladderEnd) {
            chosen = endExit(villager);
            if (chosen == null) {
                recover(villager);
                return;
            }
        }
        if (chosen == null) {
            advanceRoute(villager);
            startStepOff();
            return;
        }
        exit = chosen;
        phase = Phase.EXIT;
        closest = Double.MAX_VALUE;
        stalledTicks = 0;
        exitTicks = 0;
        VillagerLadderClaims.setActiveExit(villager, chosen);
        leave(villager);
    }

    private void leave(Villager villager) {
        if (!isExit(villager, exit)) {
            recover(villager);
            return;
        }
        double dx = exit.getX() + 0.5D - villager.getX();
        double dy = exit.getY() - villager.getY();
        double dz = exit.getZ() + 0.5D - villager.getZ();
        double flat = dx * dx + dz * dz;
        boolean inColumn = columnDistance(villager.blockPosition(), climb) == 0;
        if (!inColumn && flat <= 0.16D && Math.abs(dy) <= 0.2D) {
            finish(villager);
            return;
        }
        if (flat + dy * dy < closest - 0.0025D) {
            closest = flat + dy * dy;
            stalledTicks = 0;
        } else {
            stalledTicks++;
        }
        if (++exitTicks > MAX_EXIT_TICKS || stalledTicks > MAX_STALLED_EXIT_TICKS) {
            recover(villager);
            return;
        }
        if (!inColumn && !villager.onClimbable()) {
            release(villager);
        }
        if (hasRoomToHop(villager, exit)) {
            // The move control's forward push also carries it past anyone standing by the ladder.
            villager.getMoveControl().setWantedPosition(exit.getX() + 0.5D, exit.getY(), exit.getZ() + 0.5D, 1.0D);
        } else {
            stayPut(villager);
        }
        // Settles on the exit's own height: a gap just tall enough leaves no room to hover above it.
        villager.setDeltaMovement(dx * EXIT_PULL, verticalSpeed(dy), dz * EXIT_PULL);
    }

    /**
     * The route drops or hops off partway, or a climb was given up on the rungs. On the way down the
     * villager slides straight to the ground; on the way up ordinary movement takes it off. The
     * ladder stays held until it is out of the column or on the ground, so nobody joins it on the
     * rungs.
     */
    private void stepOff(Villager villager) {
        if (!ascending) {
            stayPut(villager);
            villager.setDeltaMovement(0.0D, villager.getDeltaMovement().y, 0.0D);
        }
        if (villager.getY() < closest - 0.05D) {
            // Still sliding down: a long ladder takes a while.
            closest = villager.getY();
            exitTicks = 0;
        }
        if (columnDistance(villager.blockPosition(), climb) > 0 || villager.onGround()
                || ++exitTicks > MAX_EXIT_TICKS) {
            VillagerLadderClaims.recordExit(villager, villager.blockPosition());
            abandon(villager);
        }
    }

    /** Ends a climb that reached its exit. */
    private void finish(Villager villager) {
        VillagerLadderClaims.recordExit(villager, villager.blockPosition());
        advanceRoute(villager);
        abandon(villager);
    }

    /** Moves the route past the climb, so the follower does not turn back. */
    private void advanceRoute(Villager villager) {
        Path path = villager.getNavigation().getPath();
        if (path != null && path == route) {
            int resume = climb.exitIndex() >= 0 ? climb.exitIndex() : climb.lastIndex() + 1;
            if (path.getNextNodeIndex() < resume) {
                path.setNextNodeIndex(Math.min(resume, path.getNodeCount()));
            }
        }
    }

    private void startStepOff() {
        phase = Phase.STEP_OFF;
        closest = Double.MAX_VALUE;
        exitTicks = 0;
    }

    /** Gives up a blocked climb and has navigation plan afresh. */
    private void recover(Villager villager) {
        if (claim != null && columnDistance(villager.blockPosition(), climb) == 0 && !villager.onGround()) {
            if (exit != null) {
                VillagerLadderClaims.clearActiveExit(villager);
                exit = null;
            }
            ascending = false;
            startStepOff();
        } else {
            abandon(villager);
        }
        retryAfterTick = villager.tickCount + RETRY_DELAY_TICKS;
        villager.getNavigation().stop();
        villager.setDeltaMovement(0.0D, Math.min(0.0D, villager.getDeltaMovement().y), 0.0D);
    }

    private void abandon(Villager villager) {
        release(villager);
        if (exit != null) {
            VillagerLadderClaims.clearActiveExit(villager);
        }
        phase = Phase.APPROACH;
        route = null;
        climb = null;
        exit = null;
    }

    private void release(Villager villager) {
        if (claim != null) {
            VillagerLadderClaims.release(villager, claim);
            claim = null;
        }
    }

    /**
     * Moves toward a point by velocity, overriding the navigator's waypoint for this tick: a move
     * control told to stay put neither steers nor hops.
     */
    private static void drive(Villager villager, double x, double y, double z, double pull) {
        stayPut(villager);
        villager.setDeltaMovement((x - villager.getX()) * pull, verticalSpeed(y - villager.getY()),
                (z - villager.getZ()) * pull);
    }

    private static void stayPut(Villager villager) {
        villager.getMoveControl().setWantedPosition(villager.getX(), villager.getY(), villager.getZ(), 0.0D);
    }

    /** Climbing speed toward a height {@code offset} away, without passing it. */
    private static double verticalSpeed(double offset) {
        return Mth.clamp(offset, DESCEND_SPEED, ASCEND_SPEED);
    }

    /** Waits for the ladder without dropping the route. */
    private static void hold(Villager villager) {
        stayPut(villager);
        villager.setDeltaMovement(0.0D, villager.onClimbable() ? 0.0D : villager.getDeltaMovement().y, 0.0D);
    }

    @Nullable
    private static LadderRoute.Climb plan(Villager villager, Path path) {
        LadderRoute.Nodes nodes = new LadderRoute.Nodes() {
            @Override
            public int count() {
                return path.getNodeCount();
            }

            @Override
            public int x(int index) {
                return path.getNode(index).x;
            }

            @Override
            public int y(int index) {
                return path.getNode(index).y;
            }

            @Override
            public int z(int index) {
                return path.getNode(index).z;
            }
        };
        return LadderRoute.nextClimb(nodes, path.getNextNodeIndex(),
                (x, y, z) -> isLadder(villager, new BlockPos(x, y, z))).orElse(null);
    }

    private static int columnDistance(BlockPos feet, LadderRoute.Climb climb) {
        return Math.max(Math.abs(feet.getX() - climb.x()), Math.abs(feet.getZ() - climb.z()));
    }

    private static boolean isLadder(Villager villager, BlockPos pos) {
        return villager.level().getBlockState(pos).is(BlockTags.CLIMBABLE);
    }

    /** Feet may be one above the top rung, so the rungs around them count. */
    private static boolean isLadderNear(Villager villager, LadderRoute.Climb climb, int feetY) {
        for (int y = feetY - 1; y <= feetY + 1; y++) {
            if (isLadder(villager, new BlockPos(climb.x(), y, climb.z()))) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private BlockPos plannedExit() {
        if (climb.exitIndex() < 0 || climb.exitIndex() >= route.getNodeCount()) {
            return null;
        }
        return route.getNode(climb.exitIndex()).asBlockPos();
    }

    /** Any safe neighbor of the ladder's end, preferring the side the ladder faces. */
    @Nullable
    private BlockPos endExit(Villager villager) {
        BlockState rung = villager.level().getBlockState(
                new BlockPos(climb.x(), ascending ? claim.maxY() : claim.minY(), climb.z()));
        Direction preferred = rung.hasProperty(LadderBlock.FACING)
                ? rung.getValue(LadderBlock.FACING) : Direction.SOUTH;
        BlockPos end = new BlockPos(climb.x(), climb.targetY(), climb.z());
        for (Direction direction : new Direction[] {preferred, preferred.getOpposite(),
                preferred.getClockWise(), preferred.getCounterClockWise()}) {
            BlockPos candidate = end.relative(direction);
            if (isExit(villager, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Whether the villager can walk off the column to {@code feet}: beside it, about level with the
     * climb, with something underfoot and room for its whole body. Movement, never a position
     * change, gets it there.
     */
    private boolean isExit(Villager villager, BlockPos feet) {
        if (Math.abs(feet.getX() - climb.x()) + Math.abs(feet.getZ() - climb.z()) != 1
                || Math.abs(feet.getY() - climb.targetY()) > 1) {
            return false;
        }
        BlockPos below = feet.below();
        BlockState support = villager.level().getBlockState(below);
        if (!support.is(BlockTags.CLIMBABLE) && support.getCollisionShape(villager.level(), below).isEmpty()) {
            return false;
        }
        return villager.level().noCollision(villager, bodyAt(villager, feet));
    }

    /**
     * Whether the small hop a move control makes on leaving a ladder block stays clear at
     * {@code feet}. It does not in an opening only just tall enough.
     */
    private static boolean hasRoomToHop(Villager villager, BlockPos feet) {
        return villager.level().noCollision(villager, bodyAt(villager, feet).move(0.0D, HOP_HEIGHT, 0.0D));
    }

    private static AABB bodyAt(Villager villager, BlockPos feet) {
        return villager.getBoundingBox().move(
                feet.getX() + 0.5D - villager.getX(),
                feet.getY() - villager.getBoundingBox().minY,
                feet.getZ() + 0.5D - villager.getZ());
    }
}

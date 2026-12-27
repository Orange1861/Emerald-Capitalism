package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.behavior.InteractWithFenceGateBehavior;
import com.orangevillager61.emeraldcapitalism.entity.ai.VillagerLadderClaims;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Gates, doors, obstacles, and ladders as properties of a route. The villagers are unemployed: a
 * test publishes only the walk target a job would publish, and vanilla plans and walks the route.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class RouteCapabilityGameTests {

    private static final int CORRIDOR_END = 16;
    private static final int SHARED_RUNGS = 4;
    private static final float SPEED = 0.5F;
    /** The ladder column of every ladder fixture, facing south. */
    private static final int LADDER_X = 1;
    private static final int LADDER_Z = 0;

    private RouteCapabilityGameTests() {
    }

    // ------------------------------------------------------------------ gates, doors, obstacles

    @GameTest(template = "empty_20x3x20", batch = "ecap_route_gate", timeoutTicks = 400)
    public static void villagerWalksThroughAClosedFenceGateAndClosesIt(GameTestHelper helper) {
        installCorridor(helper);
        BlockPos gate = new BlockPos(4, 1, 1);
        helper.setBlock(gate, Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(FenceGateBlock.FACING, Direction.EAST));
        walkThrough(helper, gate, state -> state.getValue(FenceGateBlock.OPEN));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_route_emerald_door", timeoutTicks = 400)
    public static void villagerWalksThroughAClosedEmeraldDoorAndClosesIt(GameTestHelper helper) {
        installCorridor(helper);
        BlockPos door = installDoor(helper, ECAPBlocks.EMERALD_DOOR.get());
        walkThrough(helper, door, state -> state.getValue(DoorBlock.OPEN));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_route_wooden_door", timeoutTicks = 400)
    public static void villagerStillUsesAVanillaDoorTheVanillaWay(GameTestHelper helper) {
        installCorridor(helper);
        BlockPos door = installDoor(helper, Blocks.OAK_DOOR);
        walkThrough(helper, door, state -> state.getValue(DoorBlock.OPEN));
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_route_gate_timeout", timeoutTicks = 100)
    public static void gateBehaviorDoesNotTimeOutOnALongRoute(GameTestHelper helper) {
        installCorridor(helper);
        BlockPos gate = new BlockPos(2, 1, 1);
        helper.setBlock(gate, Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(FenceGateBlock.FACING, Direction.EAST));
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 1, 1, 1);
        villager.setOnGround(true);
        Path path = villager.getNavigation().createPath(helper.absolutePos(new BlockPos(7, 1, 1)), 0);
        helper.assertTrue(path != null && villager.getNavigation().moveTo(path, 0.5D), "no route through the gate");
        villager.getBrain().setMemory(MemoryModuleType.PATH, path);

        InteractWithFenceGateBehavior behavior = new InteractWithFenceGateBehavior();
        long now = helper.getLevel().getGameTime();
        helper.assertTrue(behavior.tryStart(helper.getLevel(), villager, now), "gate behavior did not start");
        helper.assertTrue(helper.getBlockState(gate).getValue(FenceGateBlock.OPEN), "gate was not opened");
        behavior.tickOrStop(helper.getLevel(), villager, now + 1_000L);
        helper.assertTrue(helper.getBlockState(gate).getValue(FenceGateBlock.OPEN),
                "the behavior timed out and shut the gate on a villager still walking through it");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_route_obstacle", timeoutTicks = 500)
    public static void villagerWalksRoundAnObstaclePlacedOnItsRoute(GameTestHelper helper) {
        for (int x = 0; x <= 10; x++) {
            for (int z = 0; z <= 4; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
                if (z == 0 || z == 4 || x == 0 || x == 10) {
                    wall(helper, x, z);
                }
            }
        }
        Villager villager = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        BlockPos target = helper.absolutePos(new BlockPos(9, 1, 1));
        boolean[] blocked = new boolean[1];
        helper.onEachTick(() -> {
            keepWalking(villager, target);
            if (!blocked[0] && villager.blockPosition().getX() >= helper.absolutePos(new BlockPos(3, 1, 1)).getX()) {
                blocked[0] = true;
                // Two of the three lanes close ahead of the villager.
                wall(helper, 6, 1);
                wall(helper, 6, 2);
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(blocked[0], "the obstacle was never placed");
            helper.assertTrue(villager.blockPosition().equals(target), "not there yet: " + villager.blockPosition());
            villager.discard();
        });
    }

    // A POI search computes paths it never follows; a door on the way then has the route recomputed.
    @GameTest(template = "empty_20x3x20", batch = "ecap_route_recompute", timeoutTicks = 100)
    public static void aPathOnlySearchedDoesNotRedirectAWalkingVillager(GameTestHelper helper) {
        installCorridor(helper);
        Villager villager = helper.spawnWithNoFreeWill(EntityType.VILLAGER, 5, 1, 1);
        PathNavigation navigation = villager.getNavigation();
        BlockPos destination = helper.absolutePos(new BlockPos(12, 1, 1));
        BlockPos elsewhere = helper.absolutePos(new BlockPos(1, 1, 1));
        // A recompute waits twenty ticks after the one before it, and a fresh world counts as one.
        helper.runAfterDelay(25, () -> {
            Path route = navigation.createPath(destination, 0);
            helper.assertTrue(route != null && navigation.moveTo(route, 0.5D), "no route to walk");
            helper.assertTrue(navigation.createPath(elsewhere, 0) != null, "the second search found nothing");
            navigation.recomputePath();
            Path recomputed = navigation.getPath();
            helper.assertTrue(recomputed != null && recomputed != route, "the route was not recomputed");
            helper.assertTrue(recomputed.getTarget().equals(destination),
                    "the villager was redirected to " + recomputed.getTarget());

            navigation.stop();
            navigation.createPath(elsewhere, 0);
            helper.runAfterDelay(25, () -> {
                navigation.recomputePath();
                helper.assertTrue(navigation.getPath() == null, "a searched path set a stopped villager walking");
                villager.discard();
                helper.succeed();
            });
        });
    }

    // ------------------------------------------------------------------ ladders

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_short_ladder_up", timeoutTicks = 600)
    public static void villagerClimbsAShortLadder(GameTestHelper helper) {
        installTower(helper, 2, 2);
        journey(helper, new BlockPos(0, 1, 0), new BlockPos(1, 3, 2));
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_tall_ladder_up", timeoutTicks = 600)
    public static void villagerClimbsATallLadder(GameTestHelper helper) {
        installTower(helper, 5, 5);
        journey(helper, new BlockPos(0, 1, 0), new BlockPos(1, 6, 2));
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_tall_ladder_down", timeoutTicks = 600)
    public static void villagerDescendsATallLadder(GameTestHelper helper) {
        installTower(helper, 5, 5);
        journey(helper, new BlockPos(1, 6, 2), new BlockPos(0, 1, 0));
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_ledge_up", timeoutTicks = 600)
    public static void villagerLeavesALadderPartwayUp(GameTestHelper helper) {
        installTower(helper, 6, 3);
        journey(helper, new BlockPos(0, 1, 0), new BlockPos(1, 4, 2));
    }

    // A ladder block has a collision shape, so vanilla jumps a villager it steers sideways out of one.
    // Under a two-high opening that puts its head in the lintel, and pushing sideways into anything
    // on a ladder lifts it all the way up.
    @GameTest(template = "empty_3x8x3", batch = "ecap_route_low_doorway_out", timeoutTicks = 300)
    public static void villagerWalksOutOfALadderFootThroughALowDoorway(GameTestHelper helper) {
        installTower(helper, 5, 0);
        lintel(helper, LADDER_X + 1);
        Villager villager = helper.spawn(EntityType.VILLAGER, LADDER_X, 1, LADDER_Z);
        BlockPos target = helper.absolutePos(new BlockPos(LADDER_X + 1, 1, LADDER_Z));
        double floor = villager.getY();
        boolean[] arrived = new boolean[1];
        helper.onEachTick(() -> {
            if (!arrived[0]) {
                keepWalking(villager, target);
                arrived[0] = villager.blockPosition().equals(target);
                helper.assertTrue(villager.getY() < floor + 0.6D, "lifted up the ladder: " + villager.position());
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(arrived[0], "not through yet: " + villager.position());
            villager.discard();
        });
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_low_doorway_down", timeoutTicks = 600)
    public static void villagerDescendsIntoALowDoorway(GameTestHelper helper) {
        installTower(helper, 5, 5);
        lintel(helper, LADDER_X - 1);
        lintel(helper, LADDER_X + 1);
        journey(helper, new BlockPos(1, 6, 2), new BlockPos(0, 1, 0));
    }

    // The ladder stands on a ledge, so the villager cannot come down to the next height first.
    @GameTest(template = "empty_3x8x3", batch = "ecap_route_ledge_step_down", timeoutTicks = 60)
    public static void villagerStepsDownFromALadderStandingOnALedge(GameTestHelper helper) {
        installTower(helper, 5, 0);
        helper.setBlock(new BlockPos(LADDER_X, 1, LADDER_Z), Blocks.STONE.defaultBlockState());
        Villager villager = helper.spawn(EntityType.VILLAGER, LADDER_X, 2, LADDER_Z);
        BlockPos target = helper.absolutePos(new BlockPos(LADDER_X + 1, 1, LADDER_Z));
        boolean[] arrived = new boolean[1];
        helper.onEachTick(() -> {
            if (!arrived[0]) {
                keepWalking(villager, target);
                arrived[0] = villager.blockPosition().equals(target);
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(arrived[0], "still on the ledge: " + villager.position());
            villager.discard();
        });
    }

    // A behavior can drop a route after the navigator has set this tick's waypoint, and the move
    // control still acts on it. Inside a ladder block that is a hop, high enough to be on the rungs.
    @GameTest(template = "empty_3x8x3", batch = "ecap_route_dropped_foot", timeoutTicks = 100)
    public static void aWaypointLeftAtALadderFootDoesNotHop(GameTestHelper helper) {
        installTower(helper, SHARED_RUNGS, SHARED_RUNGS);
        Villager villager = helper.spawn(EntityType.VILLAGER, LADDER_X, 1, LADDER_Z);
        // No route of its own, so the waypoint written below is the only thing that could move it.
        villager.getBrain().removeAllBehaviors();
        double floor = villager.getY();
        int[] waypoints = new int[1];
        helper.onEachTick(() -> {
            helper.assertTrue(villager.getY() < floor + 0.1D, "hopped: " + villager.position());
            if (villager.onGround()) {
                villager.getMoveControl().setWantedPosition(villager.getX(), floor + 1.0D, villager.getZ(), SPEED);
                waypoints[0]++;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(waypoints[0] >= 20, "not standing in the ladder yet: " + villager.position());
            villager.discard();
        });
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_two_up", timeoutTicks = 900)
    public static void twoVillagersTakeTurnsOnOneLadder(GameTestHelper helper) {
        installTower(helper, SHARED_RUNGS, SHARED_RUNGS);
        shareLadder(helper, new BlockPos(0, 1, 0), new BlockPos(0, 5, 2),
                new BlockPos(2, 1, 0), new BlockPos(2, 5, 2));
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_two_ways", timeoutTicks = 900)
    public static void twoVillagersPassEachOtherOnOneLadder(GameTestHelper helper) {
        installTower(helper, SHARED_RUNGS, SHARED_RUNGS);
        shareLadder(helper, new BlockPos(0, 1, 0), new BlockPos(0, 5, 2),
                new BlockPos(2, 5, 1), new BlockPos(2, 1, 0));
    }

    @GameTest(template = "empty_3x8x3", batch = "ecap_route_cancel", timeoutTicks = 600)
    public static void aDroppedRouteMidClimbLeavesNoClaim(GameTestHelper helper) {
        installTower(helper, 5, 5);
        Villager villager = helper.spawn(EntityType.VILLAGER, 0, 1, 0);
        BlockPos target = helper.absolutePos(new BlockPos(1, 6, 2));
        double floor = helper.absolutePos(new BlockPos(1, 1, 0)).getY();
        boolean[] dropped = new boolean[1];
        helper.onEachTick(() -> {
            if (dropped[0]) {
                return;
            }
            keepWalking(villager, target);
            if (villager.onClimbable() && villager.getY() > floor + 1.0D
                    && VillagerLadderClaims.claimedColumn(villager) != null) {
                dropped[0] = true;
                villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                villager.getNavigation().stop();
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(dropped[0], "the villager never climbed: " + villager.position());
            helper.assertTrue(VillagerLadderClaims.claimedColumn(villager) == null, "claim kept");
            helper.assertTrue(VillagerLadderClaims.activeExit(villager) == null, "exit kept");
            helper.assertTrue(!villager.onClimbable(), "left on the ladder: " + villager.position());
            helper.assertTrue(helper.getLevel().noCollision(villager, villager.getBoundingBox()), "colliding");
            villager.discard();
        });
    }

    // ------------------------------------------------------------------ fixtures

    /** A one-wide walled lane along x, so the only way on is through whatever stands in it. */
    private static void installCorridor(GameTestHelper helper) {
        for (int x = 0; x <= CORRIDOR_END; x++) {
            for (int z = 0; z <= 2; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
                if (z != 1 || x == 0 || x == CORRIDOR_END) {
                    wall(helper, x, z);
                }
            }
        }
    }

    private static void wall(GameTestHelper helper, int x, int z) {
        helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE.defaultBlockState());
        helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE.defaultBlockState());
    }

    private static BlockPos installDoor(GameTestHelper helper, Block door) {
        BlockPos lower = new BlockPos(4, 1, 1);
        BlockState state = door.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
        BlockPos absolute = helper.absolutePos(lower);
        // Neither half may be shape-updated while its partner is still missing.
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        helper.getLevel().setBlock(absolute, state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), flags);
        helper.getLevel().setBlock(absolute.above(), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), flags);
        return lower;
    }

    private static void walkThrough(GameTestHelper helper, BlockPos openable,
                                    java.util.function.Predicate<BlockState> open) {
        Villager villager = helper.spawn(EntityType.VILLAGER, 1, 1, 1);
        // Well past the opening: vanilla only closes a door while its user still has route left.
        BlockPos target = helper.absolutePos(new BlockPos(CORRIDOR_END - 1, 1, 1));
        boolean[] opened = new boolean[1];
        boolean[] shutBehind = new boolean[1];
        boolean[] arrived = new boolean[1];
        helper.onEachTick(() -> {
            if (!arrived[0]) {
                keepWalking(villager, target);
                arrived[0] = villager.blockPosition().equals(target);
            }
            boolean isOpen = open.test(helper.getBlockState(openable));
            opened[0] |= isOpen;
            // Checked on the way past: the villager's own idle strolls may bring it back later.
            shutBehind[0] |= opened[0] && !isOpen
                    && villager.blockPosition().getX() > helper.absolutePos(openable).getX();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(arrived[0], "not through yet: " + villager.blockPosition());
            helper.assertTrue(opened[0], "the way was never opened");
            helper.assertTrue(shutBehind[0], "left open behind the villager");
            villager.discard();
        });
    }

    /**
     * A floor with a ladder of {@code rungs} in the middle of its near row, and behind the ladder a
     * solid ledge {@code ledge} blocks high. A ladder that goes higher than the ledge has to be
     * left partway. The floor beside the ladder's foot, at x 0 and 2, is the lower level.
     */
    private static void installTower(GameTestHelper helper, int rungs, int ledge) {
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE.defaultBlockState());
                if (z > 0) {
                    for (int y = 1; y <= ledge; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState());
                    }
                }
            }
        }
        for (int y = 1; y <= rungs; y++) {
            helper.setBlock(new BlockPos(LADDER_X, y, LADDER_Z), Blocks.LADDER.defaultBlockState()
                    .setValue(LadderBlock.FACING, Direction.SOUTH));
        }
    }

    /** Fills the space beside the ladder from two blocks up, leaving a two-high opening at its foot. */
    private static void lintel(GameTestHelper helper, int x) {
        for (int y = 3; y <= 6; y++) {
            helper.setBlock(new BlockPos(x, y, LADDER_Z), Blocks.STONE.defaultBlockState());
        }
    }

    // Route tests discard their villagers on success. Left alive, they claim the beds and job sites
    // of the scenes the grid puts beside them.
    private static void journey(GameTestHelper helper, BlockPos from, BlockPos to) {
        Villager villager = helper.spawn(EntityType.VILLAGER, from.getX(), from.getY(), from.getZ());
        BlockPos target = helper.absolutePos(to);
        BlockPos column = helper.absolutePos(new BlockPos(LADDER_X, 1, LADDER_Z));
        boolean[] climbed = new boolean[1];
        boolean[] arrived = new boolean[1];
        helper.onEachTick(() -> {
            if (arrived[0]) {
                return;
            }
            keepWalking(villager, target);
            if (VillagerLadderClaims.claimedColumn(villager) != null) {
                climbed[0] = true;
                assertBesideColumn(helper, villager, column);
            }
            arrived[0] = villager.blockPosition().equals(target) && !villager.onClimbable();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(arrived[0], "not there yet: " + villager.position());
            helper.assertTrue(climbed[0], "arrived without using the ladder");
            helper.assertTrue(VillagerLadderClaims.claimedColumn(villager) == null, "claim kept");
            villager.discard();
        });
    }

    private static void shareLadder(GameTestHelper helper, BlockPos firstStart, BlockPos firstEnd,
                                    BlockPos secondStart, BlockPos secondEnd) {
        Villager first = helper.spawn(EntityType.VILLAGER, firstStart.getX(), firstStart.getY(), firstStart.getZ());
        Villager second = helper.spawn(EntityType.VILLAGER,
                secondStart.getX(), secondStart.getY(), secondStart.getZ());
        Villager[] villagers = {first, second};
        BlockPos[] targets = {helper.absolutePos(firstEnd), helper.absolutePos(secondEnd)};
        BlockPos column = helper.absolutePos(new BlockPos(LADDER_X, 1, LADDER_Z));
        boolean[] climbed = new boolean[2];
        boolean[] arrived = new boolean[2];
        helper.onEachTick(() -> {
            for (int index = 0; index < 2; index++) {
                Villager villager = villagers[index];
                if (!arrived[index]) {
                    keepWalking(villager, targets[index]);
                    arrived[index] = villager.blockPosition().equals(targets[index]) && !villager.onClimbable()
                            && VillagerLadderClaims.claimedColumn(villager) == null;
                    if (arrived[index]) {
                        // Its journey is over. Left to stroll, it takes the ladder again or walks off the ledge
                        // into the top of the shaft, and neither is a turn on the ladder.
                        villager.setNoAi(true);
                    }
                }
                if (VillagerLadderClaims.claimedColumn(villager) != null) {
                    climbed[index] = true;
                    assertBesideColumn(helper, villager, column);
                }
            }
            helper.assertFalse(onRungs(first, column) && onRungs(second, column),
                    "both villagers were on the rungs at once");
        });
        helper.succeedWhen(() -> {
            for (int index = 0; index < 2; index++) {
                helper.assertTrue(arrived[index], "villager " + index + " not there yet: "
                        + villagers[index].position());
                helper.assertTrue(climbed[index], "villager " + index + " never held the ladder");
                helper.assertTrue(VillagerLadderClaims.claimedColumn(villagers[index]) == null, "claim kept");
            }
            first.discard();
            second.discard();
        });
    }

    /** Between the floor and the shared ladder's landing, inside its column. */
    private static boolean onRungs(Villager villager, BlockPos column) {
        return villager.blockPosition().getX() == column.getX() && villager.blockPosition().getZ() == column.getZ()
                && villager.getY() > column.getY() + 0.5D && villager.getY() < column.getY() + SHARED_RUNGS - 0.5D;
    }

    private static void assertBesideColumn(GameTestHelper helper, Villager villager, BlockPos column) {
        BlockPos feet = villager.blockPosition();
        helper.assertTrue(Math.abs(feet.getX() - column.getX()) <= 1 && Math.abs(feet.getZ() - column.getZ()) <= 1,
                "the ladder was held from across the room: " + villager.position());
    }

    private static void keepWalking(Villager villager, BlockPos target) {
        boolean published = villager.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                .map(walk -> walk.getTarget().currentBlockPosition().equals(target))
                .orElse(false);
        if (!published) {
            villager.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(target, SPEED, 0));
        }
    }
}

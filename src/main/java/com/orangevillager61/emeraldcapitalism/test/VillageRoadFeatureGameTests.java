package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.world.village.VillageTerrainSnapshot;
import com.orangevillager61.emeraldcapitalism.world.village.VillageTerrain;
import com.orangevillager61.emeraldcapitalism.registry.ECAPBlocks;
import com.orangevillager61.emeraldcapitalism.world.village.VillageBridgeBlocks;
import com.orangevillager61.emeraldcapitalism.world.village.VillageLumbermillStructurePlacer;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRoadPathGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

/**
 * Connector paths grade 2+ block terrain steps into stair ramps and span
 * short water channels with railed bridges.
 */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public final class VillageRoadFeatureGameTests {
    private static final int CLIFF_X = 6;
    private static final int CHANNEL_MIN_X = 11;
    private static final int CHANNEL_MAX_X = 13;
    private static final int STREET_MIN_X = 17;
    private static final int STREET_MAX_X = 18;
    private static final int LOW_SURFACE_Y = 1;
    private static final int HIGH_SURFACE_Y = 4;
    private static final int WATER_Y = 3;
    private static final int ROUTE_Z = 10;

    private VillageRoadFeatureGameTests() {
    }

    @GameTest(template = "empty_20x3x20", timeoutTicks = 100, batch = "ecap_road_features")
    public static void connectorClimbsCliffWithStairsAndBridgesWater(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        List<int[]> forcedChunks = forceChunks(level, origin);
        try {
            buildTerrain(helper, CLIFF_X, CHANNEL_MIN_X, CHANNEL_MAX_X);
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            BlockPos streetMin = helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0));
            BlockPos streetMax = helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19));
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(streetMin, streetMax));
            VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, LOW_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z)),
                    List.of(), "PLAINS", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "connector over a cliff and a channel was not planned");

            // The planning worker reads a terrain snapshot on another thread; it
            // must plan exactly the connector the live level does.
            VillageTerrainSnapshot snapshot = new VillageTerrainSnapshot(level,
                    (origin.getX() - 24) >> 4, (origin.getX() + 44) >> 4,
                    (origin.getZ() - 24) >> 4, (origin.getZ() + 44) >> 4);
            while (!snapshot.captureStep(level, 64)) {
                // Capture every chunk now; the pipeline spreads this over ticks.
            }
            BlockPos start = helper.absolutePos(new BlockPos(1, LOW_SURFACE_Y, ROUTE_Z));
            BlockPos hint = helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z));
            VillageRoadPathGenerator.PlannedPath fromSnapshot = java.util.concurrent.CompletableFuture
                    .supplyAsync(() -> generator.planLumbermillConnection(snapshot, start, hint,
                            List.of(), "PLAINS", Direction.EAST, roads, null))
                    .join();
            helper.assertTrue(fromSnapshot != null, "snapshot planning on another thread found no connector");
            helper.assertTrue(fromSnapshot.reservedSurfaceCells().equals(path.reservedSurfaceCells()),
                    "snapshot plan differs from the live plan");
            helper.assertTrue(fromSnapshot.touchedColumns().equals(path.touchedColumns()),
                    "snapshot plan decorates different columns than the live plan");

            generator.place(level, path);

            for (int z = ROUTE_Z - 1; z <= ROUTE_Z + 1; z++) {
                // Ramp: the 3-block cliff is graded into stairs rising one block per column.
                assertStair(helper, CLIFF_X - 1, LOW_SURFACE_Y + 1, z);
                assertStair(helper, CLIFF_X, LOW_SURFACE_Y + 2, z);
                assertStair(helper, CLIFF_X + 1, LOW_SURFACE_Y + 3, z);
                assertBlock(helper, CLIFF_X - 1, LOW_SURFACE_Y, z, Blocks.DIRT,
                        "dirt below the first stair");
                assertBlock(helper, CLIFF_X, LOW_SURFACE_Y + 1, z, Blocks.DIRT,
                        "dirt below the graded second stair");
                assertBlock(helper, CLIFF_X, HIGH_SURFACE_Y, z, Blocks.AIR, "ramp headroom cut");
                assertBlock(helper, CLIFF_X + 2, HIGH_SURFACE_Y, z, Blocks.DIRT_PATH,
                        "path at the top of the ramp");

                // Bridge: a deck level with the banks over the water channel.
                for (int x = CHANNEL_MIN_X; x <= CHANNEL_MAX_X; x++) {
                    assertBlock(helper, x, HIGH_SURFACE_Y, z, Blocks.OAK_PLANKS, "bridge deck");
                }
                assertBlock(helper, CHANNEL_MIN_X - 1, HIGH_SURFACE_Y, z, Blocks.DIRT_PATH,
                        "path before the bridge");
                assertBlock(helper, CHANNEL_MAX_X + 1, HIGH_SURFACE_Y, z, Blocks.DIRT_PATH,
                        "path after the bridge");
            }
            for (int x = CHANNEL_MIN_X; x <= CHANNEL_MAX_X; x++) {
                assertBlock(helper, x, HIGH_SURFACE_Y + 1, ROUTE_Z - 2, Blocks.OAK_FENCE, "north railing");
                assertBlock(helper, x, HIGH_SURFACE_Y + 1, ROUTE_Z + 2, Blocks.OAK_FENCE, "south railing");
            }
            for (int x : new int[] {CHANNEL_MIN_X, CHANNEL_MAX_X}) {
                assertBlock(helper, x, WATER_Y, ROUTE_Z - 2, Blocks.OAK_LOG, "bridge end post");
                assertBlock(helper, x, WATER_Y, ROUTE_Z + 2, Blocks.OAK_LOG, "bridge end post");
            }
            assertBlock(helper, CHANNEL_MIN_X + 1, WATER_Y, ROUTE_Z, Blocks.WATER,
                    "water under the deck");

            // A later connector walks over the existing stairs and deck and never repaves them.
            VillageRoadPathGenerator.PlannedPath second = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, LOW_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z)),
                    List.of(), "PLAINS", Direction.EAST, roads, null);
            helper.assertTrue(second != null, "a second connector could not cross the first one's stairs and deck");
            for (BlockPos cell : second.reservedSurfaceCells()) {
                BlockState state = level.getBlockState(cell);
                helper.assertTrue(!state.is(ECAPBlocks.DIRT_PATH_STAIRS.get()) && !state.is(Blocks.OAK_PLANKS),
                        "second connector would repave " + state + " at " + cell);
            }

        } catch (RuntimeException exception) {
            releaseChunks(level, forcedChunks);
            throw exception;
        }

        // The cliff is too high to jump, so a villager can reach the top only by
        // the stairs. Navigation plans only once the villager has landed.
        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(2, LOW_SURFACE_Y + 1, ROUTE_Z));
        helper.runAfterDelay(10, () -> {
            try {
                Path route = villager.getNavigation().createPath(
                        helper.absolutePos(new BlockPos(CLIFF_X + 3, HIGH_SURFACE_Y + 1, ROUTE_Z)), 0);
                helper.assertTrue(route != null && route.canReach(),
                        "villager pathfinding cannot climb the generated stair ramp");
                helper.succeed();
            } finally {
                releaseChunks(level, forcedChunks);
            }
        });
    }

    private static void releaseChunks(ServerLevel level, List<int[]> forcedChunks) {
        for (int[] chunk : forcedChunks) {
            level.setChunkForced(chunk[0], chunk[1], false);
        }
    }

    @GameTest(template = "empty_3x3x3", batch = "ecap_road_features")
    public static void bridgeMaterialsFollowVillageType(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        assertBridge(helper, VillageBridgeBlocks.forBiome("SAVANNA"), Blocks.ACACIA_PLANKS, Blocks.ACACIA_LOG);
        assertBridge(helper, VillageBridgeBlocks.forBiome("DESERT"), Blocks.SMOOTH_SANDSTONE,
                Blocks.CUT_SANDSTONE);
        assertBridge(helper, VillageBridgeBlocks.forBiome("PLAINS"), Blocks.OAK_PLANKS, Blocks.OAK_LOG);
        boolean sawBirch = false;
        boolean sawOak = false;
        for (int index = 0; index < 64; index++) {
            BlockPos bell = new BlockPos(index * 97, 64, index * -53);
            boolean variantTwo = VillageLumbermillStructurePlacer.isPlainsVariantTwoSelected(level.getSeed(), bell);
            VillageBridgeBlocks blocks = VillageBridgeBlocks.forVillage(level, bell, "PLAINS");
            assertBridge(helper, blocks, variantTwo ? Blocks.BIRCH_PLANKS : Blocks.OAK_PLANKS,
                    variantTwo ? Blocks.BIRCH_LOG : Blocks.OAK_LOG);
            sawBirch |= variantTwo;
            sawOak |= !variantTwo;
        }
        helper.assertTrue(sawBirch && sawOak, "plains bell sample did not cover both lumbermill variants");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void wideRiverBridgeHasEvenlySpacedPosts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        int channelMinX = 3;
        int channelMaxX = 10;
        try {
            // No cliff: the whole fixture stands at the high surface.
            buildTerrain(helper, Integer.MIN_VALUE, channelMinX, channelMaxX);
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, HIGH_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z)),
                    List.of(), "SAVANNA", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "connector across an 8-wide river was not planned");
            generator.place(level, path);

            for (int x = channelMinX; x <= channelMaxX; x++) {
                assertBlock(helper, x, HIGH_SURFACE_Y, ROUTE_Z, Blocks.ACACIA_PLANKS, "savanna bridge deck");
                assertBlock(helper, x, HIGH_SURFACE_Y + 1, ROUTE_Z - 2, Blocks.ACACIA_FENCE, "railing");
            }
            // An 8-row span gets end posts plus two interior posts at most 3 rows apart.
            for (int x : new int[] {3, 5, 8, 10}) {
                assertBlock(helper, x, WATER_Y, ROUTE_Z - 2, Blocks.ACACIA_LOG, "bridge post");
                assertBlock(helper, x, WATER_Y, ROUTE_Z + 2, Blocks.ACACIA_LOG, "bridge post");
            }
            assertBlock(helper, 4, WATER_Y, ROUTE_Z - 2, Blocks.WATER, "open water between posts");
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void desertConnectorPavesSandWithSmoothSandstone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        try {
            // Desert villages: sand terrain and smooth sandstone streets, no channel.
            buildTerrain(helper, CLIFF_X, Integer.MAX_VALUE, Integer.MIN_VALUE,
                    Blocks.SAND.defaultBlockState(), Blocks.SMOOTH_SANDSTONE.defaultBlockState());
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, LOW_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z)),
                    List.of(), "DESERT", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "desert connector to a smooth sandstone street was not planned");
            generator.place(level, path);

            // Natural sand is paved, not mistaken for an existing street.
            assertBlock(helper, 3, LOW_SURFACE_Y, ROUTE_Z, Blocks.SMOOTH_SANDSTONE, "paved sand at the start");
            assertBlock(helper, CLIFF_X + 3, HIGH_SURFACE_Y, ROUTE_Z, Blocks.SMOOTH_SANDSTONE, "paved sand above the ramp");
            for (int x = CLIFF_X - 1; x <= CLIFF_X + 1; x++) {
                BlockState stair = level.getBlockState(helper.absolutePos(
                        new BlockPos(x, LOW_SURFACE_Y + 1 + (x - CLIFF_X + 1), ROUTE_Z)));
                helper.assertTrue(stair.is(Blocks.SMOOTH_SANDSTONE_STAIRS),
                        "desert ramp step at x=" + x + " is " + stair);
            }
            assertBlock(helper, CLIFF_X - 1, LOW_SURFACE_Y, ROUTE_Z, Blocks.SANDSTONE, "sandstone under a desert stair");
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void desertConnectorToSandStreetIsStillSmoothSandstone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        try {
            // A desert street piece also covers plain sand beside the smooth sandstone.
            // The connector must end on the real street and pave that sand.
            buildTerrain(helper, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE,
                    Blocks.SAND.defaultBlockState(), Blocks.SMOOTH_SANDSTONE.defaultBlockState());
            for (int z = 0; z <= 19; z++) {
                level.setBlock(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, z)),
                        Blocks.SAND.defaultBlockState(), 2);
            }
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, HIGH_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, ROUTE_Z)),
                    List.of(), "DESERT", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "desert connector to a sand street was not planned");
            generator.place(level, path);
            for (int x = 2; x <= STREET_MIN_X; x++) {
                assertBlock(helper, x, HIGH_SURFACE_Y, ROUTE_Z, Blocks.SMOOTH_SANDSTONE, "desert connector paving");
            }
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void entranceRowsAboveTheGroundStepDownWithStairs(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        try {
            // The door sits two blocks above flat ground. A library connector paves
            // its three entrance rows at door height, then must step down with
            // stairs instead of leaving a two-block ledge after the last row.
            buildTerrain(helper, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE);
            int doorY = HIGH_SURFACE_Y + 2;
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planLibraryConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, doorY, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(1, doorY, ROUTE_Z)),
                    List.of(), "PLAINS", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "connector from a raised door was not planned");
            generator.place(level, path);

            for (int x = 4; x <= 5; x++) {
                BlockPos stairPos = helper.absolutePos(new BlockPos(x, doorY + 4 - x, ROUTE_Z));
                BlockState stair = level.getBlockState(stairPos);
                helper.assertTrue(stair.is(ECAPBlocks.DIRT_PATH_STAIRS.get())
                                && stair.getValue(StairBlock.FACING) == Direction.WEST,
                        "step down from the entrance rows at x=" + x + " is " + stair);
            }
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    @GameTest(template = "empty_20x3x20", timeoutTicks = 100, batch = "ecap_road_features")
    public static void connectorCutsARampIntoASteepBankInFrontOfTheDoor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        int bankX = 3;
        int lowY = 1;
        int highY = lowY + 5;
        try {
            // The door opens one column before a five-block bank, too steep for a
            // ramp that only cuts two blocks. The connector must cut its ramp into it.
            for (int x = -2; x <= 21; x++) {
                for (int z = -2; z <= 21; z++) {
                    int surfaceY = x < bankX ? lowY : highY;
                    for (int y = 0; y <= 10; y++) {
                        BlockState state = y < surfaceY ? Blocks.STONE.defaultBlockState()
                                : y > surfaceY ? Blocks.AIR.defaultBlockState()
                                : x >= STREET_MIN_X && x <= STREET_MAX_X && z >= 0 && z <= 19
                                ? Blocks.DIRT_PATH.defaultBlockState() : Blocks.GRASS_BLOCK.defaultBlockState();
                        level.setBlock(helper.absolutePos(new BlockPos(x, y, z)), state, 2);
                    }
                }
            }
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, highY, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, highY, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, lowY, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, highY, ROUTE_Z)),
                    List.of(), "PLAINS", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "connector from a door facing a five-block bank was not planned");
            generator.place(level, path);
        } catch (RuntimeException exception) {
            releaseChunks(level, forcedChunks);
            throw exception;
        }

        Villager villager = helper.spawn(EntityType.VILLAGER, new BlockPos(1, lowY + 1, ROUTE_Z));
        helper.runAfterDelay(10, () -> {
            try {
                Path route = villager.getNavigation().createPath(
                        helper.absolutePos(new BlockPos(12, highY + 1, ROUTE_Z)), 0);
                helper.assertTrue(route != null && route.canReach(),
                        "villager pathfinding cannot climb the ramp cut into the bank");
                helper.succeed();
            } finally {
                releaseChunks(level, forcedChunks);
            }
        });
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void groundRisingPastTheEntranceRowsGetsItsStairOnTheLastRow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        int riseX = 5;
        int streetY = HIGH_SURFACE_Y + 1;
        try {
            // A bank paves four entrance rows (x 1 to 4) at door height. The ground
            // is one block higher from the next column on, so the stair for that
            // rise stands on the last entrance row, level with the road behind it.
            for (int x = -2; x <= 21; x++) {
                for (int z = -2; z <= 21; z++) {
                    int surfaceY = x < riseX ? HIGH_SURFACE_Y : streetY;
                    for (int y = 0; y <= 8; y++) {
                        BlockState state = y < surfaceY ? Blocks.STONE.defaultBlockState()
                                : y > surfaceY ? Blocks.AIR.defaultBlockState()
                                : x >= STREET_MIN_X && x <= STREET_MAX_X && z >= 0 && z <= 19
                                ? Blocks.DIRT_PATH.defaultBlockState() : Blocks.GRASS_BLOCK.defaultBlockState();
                        level.setBlock(helper.absolutePos(new BlockPos(x, y, z)), state, 2);
                    }
                }
            }
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, streetY, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, streetY, 19))));
            VillageRoadPathGenerator.PlannedPath path = generator.planBankConnection(VillageTerrain.live(level),
                    helper.absolutePos(new BlockPos(1, HIGH_SURFACE_Y, ROUTE_Z)),
                    helper.absolutePos(new BlockPos(STREET_MIN_X, streetY, ROUTE_Z)),
                    List.of(), "PLAINS", Direction.EAST, roads, null);
            helper.assertTrue(path != null, "bank connector up a one-block rise was not planned");
            generator.place(level, path);

            for (int z = ROUTE_Z - 2; z <= ROUTE_Z + 1; z++) {
                assertStair(helper, riseX - 1, streetY, z);
                assertBlock(helper, riseX - 1, HIGH_SURFACE_Y, z, Blocks.DIRT, "dirt below the entrance stair");
                assertBlock(helper, riseX - 2, streetY, z, Blocks.AIR, "air above the level entrance row");
                assertBlock(helper, riseX, streetY, z, Blocks.DIRT_PATH, "road above the rise");
                assertBlock(helper, riseX, streetY + 1, z, Blocks.AIR, "no step on top of the road");
            }
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_road_features")
    public static void lumbermillRoadMeetsADoorThatIsNotAtTerrainHeight(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<int[]> forcedChunks = forceChunks(level, helper.absolutePos(BlockPos.ZERO));
        try {
            // A lumbermill is levelled to its footprint's median height, so the
            // ground just past its door can be a block lower or higher. The road
            // must still start at the door's height and step from there.
            buildTerrain(helper, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE);
            VillageRoadPathGenerator generator = new VillageRoadPathGenerator();
            VillageRoadPathGenerator.PreparedVillageRoads roads = generator.prepareStreetArea(level,
                    BoundingBox.fromCorners(helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, 0)),
                            helper.absolutePos(new BlockPos(STREET_MAX_X, HIGH_SURFACE_Y, 19))));
            int raisedZ = 14;
            int sunkenZ = 4;
            for (int[] door : new int[][] {{raisedZ, HIGH_SURFACE_Y + 1}, {sunkenZ, HIGH_SURFACE_Y - 1}}) {
                VillageRoadPathGenerator.PlannedPath path = generator.planLumbermillConnection(
                        VillageTerrain.live(level),
                        helper.absolutePos(new BlockPos(1, door[1], door[0])),
                        helper.absolutePos(new BlockPos(STREET_MIN_X, HIGH_SURFACE_Y, door[0])),
                        List.of(), "PLAINS", Direction.EAST, roads, null);
                helper.assertTrue(path != null, "connector from a door at y=" + door[1] + " was not planned");
                generator.place(level, path);
            }

            for (int z = raisedZ - 1; z <= raisedZ + 1; z++) {
                assertBlock(helper, 1, HIGH_SURFACE_Y + 1, z, Blocks.DIRT_PATH, "road at the raised door");
                BlockState stair = level.getBlockState(helper.absolutePos(new BlockPos(2, HIGH_SURFACE_Y + 1, z)));
                helper.assertTrue(stair.is(ECAPBlocks.DIRT_PATH_STAIRS.get())
                        && stair.getValue(StairBlock.FACING) == Direction.WEST,
                        "step down from the raised door at z=" + z + " is " + stair);
            }
            for (int z = sunkenZ - 1; z <= sunkenZ + 1; z++) {
                assertStair(helper, 1, HIGH_SURFACE_Y, z);
                assertBlock(helper, 1, HIGH_SURFACE_Y - 1, z, Blocks.DIRT, "dirt below the sunken door stair");
                assertBlock(helper, 1, HIGH_SURFACE_Y + 1, z, Blocks.AIR, "headroom at the sunken door");
            }
            helper.succeed();
        } finally {
            releaseChunks(level, forcedChunks);
        }
    }

    private static void buildTerrain(GameTestHelper helper, int cliffX, int channelMinX, int channelMaxX) {
        buildTerrain(helper, cliffX, channelMinX, channelMaxX, Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.DIRT_PATH.defaultBlockState());
    }

    private static void buildTerrain(GameTestHelper helper, int cliffX, int channelMinX, int channelMaxX,
                                     BlockState ground, BlockState street) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState grass = ground;
        for (int x = -2; x <= 21; x++) {
            for (int z = -2; z <= 21; z++) {
                boolean channel = x >= channelMinX && x <= channelMaxX && z >= 0 && z <= 19;
                int surfaceY = x < cliffX ? LOW_SURFACE_Y : HIGH_SURFACE_Y;
                for (int y = 0; y <= 8; y++) {
                    BlockState state;
                    if (channel) {
                        state = y < WATER_Y ? stone : y == WATER_Y ? Blocks.WATER.defaultBlockState()
                                : Blocks.AIR.defaultBlockState();
                    } else if (y < surfaceY) {
                        state = stone;
                    } else if (y == surfaceY) {
                        state = x >= STREET_MIN_X && x <= STREET_MAX_X && z >= 0 && z <= 19
                                ? street : grass;
                    } else {
                        state = Blocks.AIR.defaultBlockState();
                    }
                    helper.getLevel().setBlock(helper.absolutePos(new BlockPos(x, y, z)), state, 2);
                }
            }
        }
    }

    private static List<int[]> forceChunks(ServerLevel level, BlockPos origin) {
        List<int[]> chunks = new java.util.ArrayList<>();
        for (int chunkX = (origin.getX() - 24) >> 4; chunkX <= (origin.getX() + 44) >> 4; chunkX++) {
            for (int chunkZ = (origin.getZ() - 24) >> 4; chunkZ <= (origin.getZ() + 44) >> 4; chunkZ++) {
                if (level.setChunkForced(chunkX, chunkZ, true)) {
                    chunks.add(new int[] {chunkX, chunkZ});
                }
            }
        }
        return chunks;
    }

    private static void assertStair(GameTestHelper helper, int x, int y, int z) {
        BlockState state = helper.getLevel().getBlockState(helper.absolutePos(new BlockPos(x, y, z)));
        helper.assertTrue(state.is(ECAPBlocks.DIRT_PATH_STAIRS.get()),
                "expected dirt path stairs at " + x + "," + y + "," + z + " but found " + state);
        helper.assertTrue(state.getValue(StairBlock.FACING) == Direction.EAST,
                "ramp stair at " + x + "," + y + "," + z + " does not face uphill: " + state);
    }

    private static void assertBlock(GameTestHelper helper, int x, int y, int z, Block block, String what) {
        BlockState state = helper.getLevel().getBlockState(helper.absolutePos(new BlockPos(x, y, z)));
        helper.assertTrue(state.is(block), what + " at " + x + "," + y + "," + z + " is " + state);
    }

    private static void assertBridge(GameTestHelper helper, VillageBridgeBlocks blocks, Block deck, Block post) {
        helper.assertTrue(blocks.deck().is(deck), "unexpected bridge deck " + blocks.deck());
        helper.assertTrue(blocks.post().is(post), "unexpected bridge post " + blocks.post());
    }
}

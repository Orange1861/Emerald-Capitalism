package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRoadPathGenerator;
import com.orangevillager61.emeraldcapitalism.world.village.VillageTerrain;
import com.orangevillager61.emeraldcapitalism.world.villagefarms.VillageFarmPathGenerator;
import com.orangevillager61.emeraldcapitalism.world.villagefarms.ChunkLoadBudget;
import com.orangevillager61.emeraldcapitalism.world.villagefarms.FarmPlacement;
import com.orangevillager61.emeraldcapitalism.world.villagefarms.VillageFarmPlacer;
import com.orangevillager61.emeraldcapitalism.world.villagefarms.VillageFarmSiteSelector;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Every outskirt farm template places as a complete farm on flat ground. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public class OutskirtFarmGameTests {
    private static final int ARENA = 20;

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void plainsOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "PLAINS", EmeraldCapitalism.MODID, EmeraldCapitalism.MODID, EmeraldCapitalism.MODID);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void desertOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "DESERT", EmeraldCapitalism.MODID, EmeraldCapitalism.MODID);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void savannaOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "SAVANNA", EmeraldCapitalism.MODID, EmeraldCapitalism.MODID);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void taigaOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "TAIGA", EmeraldCapitalism.MODID, "minecraft");
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void snowyOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "SNOWY", EmeraldCapitalism.MODID);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void outskirtFarmFillsAStepInsteadOfDiggingItAndIgnoresTrees(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(EmeraldCapitalism.MODID,
                "village/plains/houses/plains_small_farm_1");
        StructureTemplate template = level.getStructureManager().get(location).orElse(null);
        helper.assertTrue(template != null, "missing outskirt farm template " + location);
        resetGround(level, floor);
        // A three-high step under a few rows, and a tree trunk that is not ground.
        for (int x = 0; x < template.getSize().getX(); x++) {
            for (int z = 0; z < 3; z++) {
                raise(level, floor, x, z, 3, Blocks.STONE);
            }
        }
        raise(level, floor, 6, 6, 6, Blocks.OAK_LOG);
        FarmPlacement placement = new FarmPlacement(floor, location,
                ResourceLocation.withDefaultNamespace("farm_plains"),
                Rotation.NONE, template.getSize().getX(), template.getSize().getZ());
        VillageFarmPlacer.FarmPlacementTask task = new VillageFarmPlacer().createPlacementTask(level, placement,
                "PLAINS", new ChunkLoadBudget(), new VillageFarmSiteSelector().buildSpatialCache(level, floor,
                        new BoundingBox(floor.getX(), floor.getY() - 8, floor.getZ(), floor.getX() + ARENA - 1,
                                floor.getY() + 40, floor.getZ() + ARENA - 1), List.of()));
        for (int step = 0; step < 2_000 && !task.processStep(); step++) {
            // Runs to completion.
        }
        helper.assertTrue(task.succeeded(), location + " failed in phase " + task.phaseName());
        helper.assertValueEqual(task.result().placementY(), floor.getY() + 1, "farm platform height");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void outskirtFarmSitesRejectSlopesAndWalls(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        VillageTerrain terrain = VillageTerrain.live(level);
        int x = floor.getX() + 6;
        int z = floor.getZ() + 6;

        resetGround(level, floor);
        raise(level, floor, 9, 9, 6, Blocks.OAK_LOG);
        helper.assertTrue(VillageFarmSiteSelector.isGroundLevelEnough(terrain, x, z, 8, 8),
                "flat ground with a tree trunk was rejected");

        resetGround(level, floor);
        raise(level, floor, 9, 9, 8, Blocks.STONE);
        helper.assertFalse(VillageFarmSiteSelector.isGroundLevelEnough(terrain, x, z, 8, 8),
                "a footprint eight blocks out of level was accepted");

        resetGround(level, floor);
        raise(level, floor, 15, 9, 6, Blocks.STONE);
        helper.assertFalse(VillageFarmSiteSelector.isGroundLevelEnough(terrain, x, z, 8, 8),
                "a site beside a six-high wall was accepted");
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void outskirtFarmPathReachesTheFarmAcrossItsOpenStrip(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(EmeraldCapitalism.MODID,
                "village/plains/houses/plains_small_farm_1");
        StructureTemplate template = level.getStructureManager().get(location).orElse(null);
        helper.assertTrue(template != null, "missing outskirt farm template " + location);
        resetGround(level, floor);
        BlockPos origin = floor.offset(1, 0, 3);
        FarmPlacement placement = new FarmPlacement(origin, location,
                ResourceLocation.withDefaultNamespace("farm_plains"),
                Rotation.NONE, template.getSize().getX(), template.getSize().getZ());
        VillageFarmPlacer.FarmPlacementTask task = new VillageFarmPlacer().createPlacementTask(level, placement,
                "PLAINS", new ChunkLoadBudget(), new VillageFarmSiteSelector().buildSpatialCache(level, floor,
                        new BoundingBox(floor.getX(), floor.getY() - 8, floor.getZ(), floor.getX() + ARENA - 1,
                                floor.getY() + 40, floor.getZ() + ARENA - 1), List.of()));
        for (int step = 0; step < 2_000 && !task.processStep(); step++) {
            // Runs to completion.
        }
        helper.assertTrue(task.succeeded(), location + " failed in phase " + task.phaseName());
        for (int x = 17; x < ARENA; x++) {
            for (int z = 0; z < ARENA; z++) {
                level.setBlock(floor.offset(x, 0, z), Blocks.DIRT_PATH.defaultBlockState(), 2);
            }
        }
        VillageRoadPathGenerator roads = new VillageRoadPathGenerator();
        VillageRoadPathGenerator.PlannedPath path = new VillageFarmPathGenerator().planPath(
                VillageTerrain.live(level), task.result(), floor.offset(ARENA - 1, 0, 9), List.of(), "PLAINS",
                roads.prepareStreetArea(level, new BoundingBox(floor.getX() + 17, floor.getY() - 2, floor.getZ(),
                        floor.getX() + ARENA - 1, floor.getY() + 2, floor.getZ() + ARENA - 1)),
                new ChunkLoadBudget());
        helper.assertTrue(path != null, "no connector was planned to the street");
        roads.place(level, path);

        // The template's east log border is at x = 11; x = 12 is its open strip.
        int entryZ = path.pathStart().getZ() - origin.getZ();
        for (int z = entryZ - 1; z <= entryZ + 1; z++) {
            helper.assertTrue(level.getBlockState(origin.offset(11, 1, z)).is(Blocks.OAK_LOG),
                    "the connector did not enter across the east border at z " + z);
            for (int x = 12; x <= 15; x++) {
                helper.assertTrue(level.getBlockState(origin.offset(x, 0, z)).is(Blocks.DIRT_PATH),
                        "the path stops short of the farm at " + x + ", " + z);
            }
        }
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void outskirtFarmGradesCliffsIntoSlopesWithoutTouchingBuiltBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(EmeraldCapitalism.MODID,
                "village/desert/houses/desert_farm_2");
        StructureTemplate template = level.getStructureManager().get(location).orElse(null);
        helper.assertTrue(template != null, "missing outskirt farm template " + location);
        resetGround(level, floor);
        // A cliff east of the farm with something built on it, and a drop to its south.
        for (int x = 9; x < ARENA; x++) {
            for (int z = 0; z < 6; z++) {
                raise(level, floor, x, z, 8, Blocks.STONE);
            }
        }
        raise(level, floor, 12, 0, 10, Blocks.OAK_PLANKS);
        for (int x = 1; x < 9; x++) {
            for (int z = 6; z < ARENA; z++) {
                for (int y = -3; y <= 0; y++) {
                    level.setBlock(floor.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
                }
                level.setBlock(floor.offset(x, -4, z), Blocks.STONE.defaultBlockState(), 2);
            }
        }
        FarmPlacement placement = new FarmPlacement(floor.offset(1, 0, 1), location,
                ResourceLocation.withDefaultNamespace("farm_desert"),
                Rotation.NONE, template.getSize().getX(), template.getSize().getZ());
        VillageFarmPlacer.FarmPlacementTask task = new VillageFarmPlacer().createPlacementTask(level, placement,
                "DESERT", new ChunkLoadBudget(), new VillageFarmSiteSelector().buildSpatialCache(level, floor,
                        new BoundingBox(floor.getX(), floor.getY() - 8, floor.getZ(), floor.getX() + ARENA - 1,
                                floor.getY() + 40, floor.getZ() + ARENA - 1), List.of()));
        for (int step = 0; step < 2_000 && !task.processStep(); step++) {
            // Runs to completion.
        }
        helper.assertTrue(task.succeeded(), location + " failed in phase " + task.phaseName());
        // The footprint ends at x = 8 and z = 5: one block of rise or fall per block from there.
        for (int distance = 1; distance <= 7; distance++) {
            assertGroundAt(helper, level, floor.offset(8 + distance, distance, 3));
        }
        for (int distance = 1; distance <= 3; distance++) {
            assertGroundAt(helper, level, floor.offset(4, -distance, 5 + distance));
        }
        helper.assertTrue(level.getBlockState(floor.offset(12, 10, 0)).is(Blocks.OAK_PLANKS),
                "grading removed a built block");
        helper.succeed();
    }

    private static void assertGroundAt(GameTestHelper helper, ServerLevel level, BlockPos pos) {
        helper.assertTrue(!level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir(),
                "ground is not graded to " + pos + ": " + level.getBlockState(pos).getBlock()
                        + " under " + level.getBlockState(pos.above()).getBlock());
    }

    @GameTest(template = "empty_3x3x3", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void crowdedVillageStillGetsItsMinimumFarms(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos center = helper.absolutePos(BlockPos.ZERO);
        BoundingBox village = new BoundingBox(center.getX() - 16, 60, center.getZ() - 16,
                center.getX() + 16, 80, center.getZ() + 16);
        VillageFarmSiteSelector selector = new VillageFarmSiteSelector();
        VillageFarmSiteSelector.SiteSearch search = selector.prepareSiteSearch(level, center, "PLAINS");
        helper.assertTrue(search != null, "plains farm templates are missing");

        // Unusably rough inside the village and past where the preferred search can move a farm:
        // only the wider search reaches the flat ground beyond.
        BoundingBox crowded = village.inflatedBy(24);
        List<FarmPlacement> sites = selector.findSites(rough(crowded), search, center, "PLAINS", village,
                List.of(), selector.buildSpatialCache(level, center, village, List.of()));
        helper.assertValueEqual(sites.size(), VillageFarmSiteSelector.MIN_FARMS, "farms around a crowded village");
        for (FarmPlacement site : sites) {
            helper.assertFalse(crowded.intersects(site.origin().getX(), site.origin().getZ(),
                    site.origin().getX() + site.footprintX() - 1, site.origin().getZ() + site.footprintZ() - 1),
                    "a farm was put on the rough ground at " + site.origin());
        }

        // Rough everywhere in reach: no farm is forced onto ground that cannot take it.
        BoundingBox everywhere = village.inflatedBy(96);
        List<FarmPlacement> none = selector.findSites(rough(everywhere), search, center, "PLAINS", village,
                List.of(), selector.buildSpatialCache(level, center, village, List.of()));
        helper.assertTrue(none.isEmpty(), "farms were placed on unusable ground: " + none);
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void gapFarmsSitFlushWithTheGroundWithoutComposters(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        for (String biome : List.of("PLAINS", "DESERT", "SAVANNA", "TAIGA", "SNOWY")) {
            List<ResourceLocation> templates = VillageFarmSiteSelector.infillTemplates(biome);
            helper.assertFalse(templates.isEmpty(), biome + " has no gap farm templates");
            for (ResourceLocation location : templates) {
                StructureTemplate template = level.getStructureManager().get(location).orElse(null);
                helper.assertTrue(template != null, "missing gap farm template " + location);
                resetGround(level, floor);
                FarmPlacement placement = new FarmPlacement(floor, location,
                        ResourceLocation.withDefaultNamespace("farm_" + biome.toLowerCase(Locale.ROOT)),
                        Rotation.NONE, template.getSize().getX(), template.getSize().getZ(), true);
                VillageFarmPlacer.FarmPlacementTask task = new VillageFarmPlacer().createPlacementTask(level,
                        placement, biome, new ChunkLoadBudget(), new VillageFarmSiteSelector().buildSpatialCache(
                                level, floor, new BoundingBox(floor.getX(), floor.getY() - 8, floor.getZ(),
                                        floor.getX() + ARENA - 1, floor.getY() + 40, floor.getZ() + ARENA - 1),
                                List.of()));
                for (int step = 0; step < 2_000 && !task.processStep(); step++) {
                    // Runs to completion.
                }
                helper.assertTrue(task.succeeded(), location + " failed in phase " + task.phaseName());
                int farmland = 0;
                for (int x = 0; x < placement.footprintX(); x++) {
                    for (int z = 0; z < placement.footprintZ(); z++) {
                        for (int y = -2; y < template.getSize().getY(); y++) {
                            Block block = level.getBlockState(floor.offset(x, y, z)).getBlock();
                            helper.assertTrue(block != Blocks.COMPOSTER && block != Blocks.JIGSAW,
                                    location + " left " + block + " in the world");
                            if (block == Blocks.FARMLAND) {
                                helper.assertValueEqual(y, 0, location + " farmland height above the ground");
                                farmland++;
                            }
                        }
                    }
                }
                helper.assertTrue(farmland > 0, location + " was placed without farmland");
            }
        }
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void gapFarmsFillOnlyFreeFlatGroundInsideTheVillage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos center = helper.absolutePos(BlockPos.ZERO);
        BoundingBox village = new BoundingBox(center.getX() - 24, 60, center.getZ() - 24,
                center.getX() + 24, 80, center.getZ() + 24);
        VillageFarmSiteSelector selector = new VillageFarmSiteSelector();
        VillageFarmSiteSelector.SiteSearch search = selector.prepareSiteSearch(level, center, "PLAINS");
        helper.assertTrue(search != null, "plains farm templates are missing");
        BoundingBox building = new BoundingBox(center.getX() - 24, 0, center.getZ() - 24,
                center.getX(), 255, center.getZ());
        FarmPlacement planned = new FarmPlacement(center.offset(4, 0, 4),
                VillageFarmSiteSelector.farmTemplates("PLAINS").get(0),
                ResourceLocation.withDefaultNamespace("farm_plains"), Rotation.NONE, 10, 10);
        VillageFarmSiteSelector.VillageSpatialCache cache = selector.buildSpatialCache(level, center, village,
                List.of()).withPipelineReservations(List.of(building), Set.of());

        // The pillars are far away, so the village itself is flat.
        List<FarmPlacement> sites = selector.findInfillSites(
                rough(village.moved(4_000, 0, 0)), search, village, cache, List.of(planned), null);
        helper.assertTrue(!sites.isEmpty() && sites.size() <= Config.outskirtFarmsInfillCount.get(),
                "gap farms on open ground: " + sites.size());
        List<BoundingBox> taken = new ArrayList<>(List.of(building, spaced(planned, 3)));
        for (FarmPlacement site : sites) {
            BoundingBox box = spaced(site, 0);
            helper.assertTrue(site.infill(), "a gap farm was not marked as one");
            helper.assertTrue(box.minX() >= village.minX() && box.maxX() <= village.maxX()
                            && box.minZ() >= village.minZ() && box.maxZ() <= village.maxZ(),
                    "a gap farm left the village at " + site.origin());
            helper.assertTrue(taken.stream().noneMatch(box::intersects),
                    "a gap farm overlaps a building or farm at " + site.origin());
            taken.add(spaced(site, 2));
        }

        cache = selector.buildSpatialCache(level, center, village, List.of());
        helper.assertTrue(selector.findInfillSites(rough(village.inflatedBy(16)), search, village, cache, List.of(),
                null).isEmpty(), "gap farms were put on uneven ground");

        // No road fits anywhere, so no gap farm is placed. A new cache: the last one
        // remembers every site as uneven.
        cache = selector.buildSpatialCache(level, center, village, List.of());
        VillageTerrain flat = rough(village.moved(4_000, 0, 0));
        helper.assertTrue(selector.findInfillSites(flat, search, village, cache, List.of(),
                (farm, farms) -> null).isEmpty(), "gap farms were put where no road reaches");

        // A farm's planned road stays free.
        List<BlockPos> road = new ArrayList<>();
        for (int x = village.minX(); x <= village.maxX(); x++) {
            road.add(new BlockPos(x, 64, center.getZ()));
        }
        List<FarmPlacement> beside = selector.findInfillSites(flat, search, village, cache, List.of(planned),
                (farm, farms) -> farm.equals(planned) ? road : List.of());
        helper.assertTrue(!beside.isEmpty(), "no gap farm was placed beside a road");
        for (FarmPlacement site : beside) {
            BoundingBox box = spaced(site, 0);
            helper.assertTrue(box.minZ() > center.getZ() || box.maxZ() < center.getZ(),
                    "a gap farm was put across a road at " + site.origin());
        }
        helper.succeed();
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void gapFarmRoadIsFoundOnlyWhenOneFits(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        resetGround(level, floor);
        for (int x = 16; x < ARENA; x++) {
            for (int z = 0; z < ARENA; z++) {
                level.setBlock(floor.offset(x, 0, z), Blocks.DIRT_PATH.defaultBlockState(), 2);
            }
        }
        FarmPlacement farm = new FarmPlacement(floor.offset(2, 0, 5),
                VillageFarmSiteSelector.infillTemplates("PLAINS").get(0),
                ResourceLocation.withDefaultNamespace("farm_plains"), Rotation.NONE, 7, 9, true);
        VillageFarmSiteSelector.FarmRoads roads = new VillageFarmPathGenerator().roadsFor(
                VillageTerrain.live(level), floor.offset(ARENA - 1, 0, 9), List.of(), "PLAINS",
                new VillageRoadPathGenerator().prepareStreetArea(level, new BoundingBox(floor.getX() + 16,
                        floor.getY() - 2, floor.getZ(), floor.getX() + ARENA - 1, floor.getY() + 2,
                        floor.getZ() + ARENA - 1)));

        helper.assertTrue(roads.route(farm, List.of(spaced(farm, 0))) != null, "no road across open ground");
        // Neighbours on every side leave no room for a road.
        List<BoundingBox> walledIn = new ArrayList<>(List.of(spaced(farm, 0)));
        BoundingBox around = spaced(farm, 1);
        walledIn.add(new BoundingBox(around.minX(), 0, around.minZ(), around.maxX(), 255, around.minZ()));
        walledIn.add(new BoundingBox(around.minX(), 0, around.maxZ(), around.maxX(), 255, around.maxZ()));
        walledIn.add(new BoundingBox(around.minX(), 0, around.minZ(), around.minX(), 255, around.maxZ()));
        walledIn.add(new BoundingBox(around.maxX(), 0, around.minZ(), around.maxX(), 255, around.maxZ()));
        helper.assertTrue(roads.route(farm, walledIn) == null, "a road was planned through a neighbour");

        // A farm against the street is already connected.
        FarmPlacement beside = new FarmPlacement(floor.offset(9, 0, 5), farm.templateLocation(),
                farm.processorList(), Rotation.NONE, 7, 9, true);
        helper.assertTrue(roads.route(beside, List.of(spaced(beside, 0))) != null,
                "a farm bordering the street was treated as unreachable");
        helper.succeed();
    }

    private static BoundingBox spaced(FarmPlacement farm, int margin) {
        return new BoundingBox(farm.origin().getX() - margin, 0, farm.origin().getZ() - margin,
                farm.origin().getX() + farm.footprintX() - 1 + margin, 255,
                farm.origin().getZ() + farm.footprintZ() - 1 + margin);
    }

    /** Flat grass at y = 64, broken into fourteen-high pillars inside {@code area}. */
    private static VillageTerrain rough(BoundingBox area) {
        return new VillageTerrain() {
            private int surface(int x, int z) {
                boolean inside = x >= area.minX() && x <= area.maxX() && z >= area.minZ() && z <= area.maxZ();
                return inside && ((x + z) & 1) != 0 ? 78 : 64;
            }

            @Override
            public boolean hasChunk(int chunkX, int chunkZ) {
                return true;
            }

            @Override
            public int getHeight(Heightmap.Types type, int x, int z) {
                return surface(x, z) + 1;
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return pos.getY() <= surface(pos.getX(), pos.getZ())
                        ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.AIR.defaultBlockState();
            }

            @Override
            public boolean hasCollision(BlockPos pos) {
                return !getBlockState(pos).isAir();
            }

            @Override
            public int minBuildHeight() {
                return 0;
            }
        };
    }

    /** Stacks {@code height} blocks on the arena floor at one column. */
    private static void raise(ServerLevel level, BlockPos floor, int x, int z, int height, Block block) {
        for (int y = 1; y <= height; y++) {
            level.setBlock(floor.offset(x, y, z), block.defaultBlockState(), 2);
        }
    }

    /** Places every template of a biome; {@code namespaces} names each one's owner, in catalog order. */
    private static void placeEach(GameTestHelper helper, String biome, String... namespaces) {
        ServerLevel level = helper.getLevel();
        List<ResourceLocation> templates = VillageFarmSiteSelector.farmTemplates(biome);
        helper.assertValueEqual(templates.size(), namespaces.length, biome + " outskirt farm templates");
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        for (int i = 0; i < namespaces.length; i++) {
            ResourceLocation location = templates.get(i);
            helper.assertValueEqual(location.getNamespace(), namespaces[i], "namespace of " + location);
            StructureTemplate template = level.getStructureManager().get(location).orElse(null);
            helper.assertTrue(template != null, "missing outskirt farm template " + location);
            resetGround(level, floor);
            FarmPlacement placement = new FarmPlacement(floor, location,
                    ResourceLocation.withDefaultNamespace("farm_" + biome.toLowerCase(Locale.ROOT)),
                    Rotation.NONE, template.getSize().getX(), template.getSize().getZ());
            VillageFarmPlacer.FarmPlacementTask task = new VillageFarmPlacer().createPlacementTask(level, placement,
                    biome, new ChunkLoadBudget(), new VillageFarmSiteSelector().buildSpatialCache(level, floor,
                            new BoundingBox(floor.getX(), floor.getY() - 8, floor.getZ(), floor.getX() + ARENA - 1,
                                    floor.getY() + 40, floor.getZ() + ARENA - 1), List.of()));
            for (int step = 0; step < 2_000 && !task.processStep(); step++) {
                // Runs to completion.
            }
            helper.assertTrue(task.succeeded(), location + " failed in phase " + task.phaseName());
            assertFarm(helper, level, floor, placement, template.getSize().getY());
        }
        helper.succeed();
    }

    private static void assertFarm(GameTestHelper helper, ServerLevel level, BlockPos floor,
                                   FarmPlacement placement, int height) {
        Map<Block, Integer> blocks = new HashMap<>();
        for (int x = 0; x < placement.footprintX(); x++) {
            for (int z = 0; z < placement.footprintZ(); z++) {
                helper.assertFalse(level.getBlockState(floor.offset(x, 0, z)).isAir(),
                        placement.templateLocation() + " left a hole in the ground at " + x + ", " + z);
                for (int y = 0; y < height; y++) {
                    blocks.merge(level.getBlockState(floor.offset(x, y, z)).getBlock(), 1, Integer::sum);
                }
            }
        }
        for (Block leftover : List.of(Blocks.STRUCTURE_BLOCK, Blocks.JIGSAW, Blocks.STRUCTURE_VOID)) {
            helper.assertFalse(blocks.containsKey(leftover),
                    placement.templateLocation() + " left " + leftover + " in the world");
        }
        for (Block required : List.of(Blocks.FARMLAND, Blocks.WATER, Blocks.COMPOSTER)) {
            helper.assertTrue(blocks.containsKey(required),
                    placement.templateLocation() + " was placed without " + required);
        }
    }

    private static void resetGround(ServerLevel level, BlockPos floor) {
        for (int x = 0; x < ARENA; x++) {
            for (int z = 0; z < ARENA; z++) {
                for (int y = -2; y <= 14; y++) {
                    level.setBlock(floor.offset(x, y, z),
                            (y <= 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
                }
            }
        }
    }
}

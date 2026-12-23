package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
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
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Every outskirt farm template places as a complete farm on flat ground. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public class OutskirtFarmGameTests {
    private static final int ARENA = 20;

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void plainsOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "PLAINS", EmeraldCapitalism.MODID, 3);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void desertOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "DESERT", EmeraldCapitalism.MODID, 2);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void savannaOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "SAVANNA", EmeraldCapitalism.MODID, 1);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void taigaOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "TAIGA", "minecraft", 3);
    }

    @GameTest(template = "empty_20x3x20", batch = "ecap_outskirt_farms", timeoutTicks = 200)
    public static void snowyOutskirtFarmsPlaceCleanly(GameTestHelper helper) {
        placeEach(helper, "SNOWY", "minecraft", 2);
    }

    private static void placeEach(GameTestHelper helper, String biome, String namespace, int count) {
        ServerLevel level = helper.getLevel();
        List<ResourceLocation> templates = VillageFarmSiteSelector.farmTemplates(biome);
        helper.assertValueEqual(templates.size(), count, biome + " outskirt farm templates");
        BlockPos floor = helper.absolutePos(BlockPos.ZERO);
        for (ResourceLocation location : templates) {
            helper.assertValueEqual(location.getNamespace(), namespace, "namespace of " + location);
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

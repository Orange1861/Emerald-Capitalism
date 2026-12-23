package com.orangevillager61.emeraldcapitalism.test;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Village house pools offer the mod's farms in place of vanilla's, at vanilla's odds. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public class VillageFarmPoolGameTests {
    private static final Pattern FARM = Pattern.compile("[a-z_]+:village/[a-z_/]*farm[a-z_0-9]*");
    private static final int VILLAGES_PER_TYPE = 60;

    @GameTest(template = "empty_3x3x3")
    public static void villagePoolsOfferModFarmsAtVanillaOdds(GameTestHelper helper) {
        assertPool(helper, "plains/houses", 87, Map.of(
                "emeraldcapitalism:village/plains/houses/plains_large_farm_2", 4,
                "emeraldcapitalism:village/plains/houses/plains_small_farm_1", 4));
        assertPool(helper, "plains/zombie/houses", 83, Map.of(
                "emeraldcapitalism:village/plains/houses/plains_large_farm_2", 4,
                "emeraldcapitalism:village/plains/houses/plains_small_farm_1", 4));
        assertPool(helper, "desert/houses", 72, Map.of(
                "emeraldcapitalism:village/desert/houses/desert_farm_1", 10,
                "emeraldcapitalism:village/desert/houses/desert_farm_2", 9));
        assertPool(helper, "desert/zombie/houses", 68, Map.of(
                "emeraldcapitalism:village/desert/houses/desert_farm_1", 8,
                "emeraldcapitalism:village/desert/houses/desert_farm_2", 7));
        assertPool(helper, "savanna/houses", 81, Map.of(
                "emeraldcapitalism:village/savanna/houses/savanna_large_farm_2", 14));
        assertPool(helper, "savanna/zombie/houses", 72, Map.of(
                "emeraldcapitalism:village/savanna/houses/savanna_large_farm_2", 12));
        helper.succeed();
    }

    @GameTest(template = "empty_3x3x3")
    public static void taigaAndSnowyPoolsKeepVanillaFarms(GameTestHelper helper) {
        assertPool(helper, "taiga/houses", -1, Map.of(
                "minecraft:village/taiga/houses/taiga_large_farm_1", 6,
                "minecraft:village/taiga/houses/taiga_large_farm_2", 6,
                "minecraft:village/taiga/houses/taiga_small_farm_1", 1));
        assertPool(helper, "snowy/houses", -1, Map.of(
                "minecraft:village/snowy/houses/snowy_farm_1", 3,
                "minecraft:village/snowy/houses/snowy_farm_2", 3));
        helper.succeed();
    }

    /** Runs vanilla village assembly, which rejects farms whose connector or size cannot fit a street. */
    @GameTest(template = "empty_3x3x3")
    public static void generatedVillagesContainEveryModFarmAndNoVanillaFarm(GameTestHelper helper) {
        assertGenerated(helper, "plains",
                "emeraldcapitalism:village/plains/houses/plains_large_farm_2",
                "emeraldcapitalism:village/plains/houses/plains_small_farm_1");
        assertGenerated(helper, "desert",
                "emeraldcapitalism:village/desert/houses/desert_farm_1",
                "emeraldcapitalism:village/desert/houses/desert_farm_2");
        assertGenerated(helper, "savanna",
                "emeraldcapitalism:village/savanna/houses/savanna_large_farm_2");
        helper.succeed();
    }

    private static void assertPool(GameTestHelper helper, String path, int size, Map<String, Integer> expected) {
        Registry<StructureTemplatePool> pools = RegistryAccessCompat.get(
                helper.getLevel().registryAccess(), Registries.TEMPLATE_POOL);
        StructureTemplatePool pool = RegistryAccessCompat.getValue(pools,
                ResourceLocation.withDefaultNamespace("village/" + path));
        Map<String, Integer> farms = new TreeMap<>();
        for (StructurePoolElement element : pool.getShuffledTemplates(RandomSource.create(0L))) {
            countFarm(farms, element);
        }
        helper.assertTrue(farms.equals(expected), path + " farm weights are " + farms + ", expected " + expected);
        helper.assertTrue(size < 0 || pool.size() == size,
                path + " total weight is " + pool.size() + ", expected " + size);
    }

    private static void assertGenerated(GameTestHelper helper, String village, String... modFarms) {
        ServerLevel level = helper.getLevel();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        Registry<Structure> structures = RegistryAccessCompat.get(level.registryAccess(), Registries.STRUCTURE);
        ResourceLocation id = ResourceLocation.withDefaultNamespace("village_" + village);
        Structure structure = RegistryAccessCompat.getValue(structures, id);
        Map<String, Integer> farms = new TreeMap<>();
        for (long seed = 0; seed < VILLAGES_PER_TYPE; seed++) {
//? if >=1.21.4 {
            /*StructureStart start = structure.generate(structures.wrapAsHolder(structure), level.dimension(),
                    level.registryAccess(), generator, generator.getBiomeSource(),
                    level.getChunkSource().randomState(), level.getStructureManager(), seed,
                    new ChunkPos(0, 0), 0, level, biome -> true);
*///?} else {
            StructureStart start = structure.generate(level.registryAccess(), generator,
                    generator.getBiomeSource(), level.getChunkSource().randomState(),
                    level.getStructureManager(), seed, new ChunkPos(0, 0), 0, level, biome -> true);
 //?}
            for (StructurePiece piece : start.getPieces()) {
                if (piece instanceof PoolElementStructurePiece poolPiece) {
                    countFarm(farms, poolPiece.getElement());
                }
            }
        }
        EmeraldCapitalism.LOGGER.info("[ECAP] Farms in {} generated {} villages: {}",
                VILLAGES_PER_TYPE, village, farms);
        for (String farm : modFarms) {
            helper.assertTrue(farms.containsKey(farm), village + " villages never generated " + farm + ": " + farms);
        }
        helper.assertTrue(farms.size() == modFarms.length,
                village + " villages generated a farm that is not the mod's: " + farms);
    }

    private static void countFarm(Map<String, Integer> farms, StructurePoolElement element) {
        Matcher matcher = FARM.matcher(element.toString());
        if (matcher.find()) {
            farms.merge(matcher.group(), 1, Integer::sum);
        }
    }
}

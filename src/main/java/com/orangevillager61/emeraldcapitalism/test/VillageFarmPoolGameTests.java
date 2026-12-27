package com.orangevillager61.emeraldcapitalism.test;

import com.mojang.serialization.DynamicOps;
import com.orangevillager61.emeraldcapitalism.mixin.SinglePoolElementAccessor;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.BlockState;
import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Village house pools keep vanilla's farms, which generate without their composters. */
@GameTestHolder("emeraldcapitalism")
@PrefixGameTestTemplate(false)
public class VillageFarmPoolGameTests {
    private static final Pattern FARM = Pattern.compile("[a-z_]+:village/[a-z_/]*farm[a-z_0-9]*");
    private static final int VILLAGES_PER_TYPE = 60;

    @GameTest(template = "empty_20x3x20")
    public static void villagePoolsKeepVanillaFarmsWithoutComposters(GameTestHelper helper) {
        assertPool(helper, "plains/houses", 87, Map.of(
                "minecraft:village/plains/houses/plains_large_farm_1", 4,
                "minecraft:village/plains/houses/plains_small_farm_1", 4));
        assertPool(helper, "plains/zombie/houses", 83, Map.of(
                "minecraft:village/plains/houses/plains_large_farm_1", 4,
                "minecraft:village/plains/houses/plains_small_farm_1", 4));
        assertPool(helper, "desert/houses", 72, Map.of(
                "minecraft:village/desert/houses/desert_large_farm_1", 11,
                "minecraft:village/desert/houses/desert_farm_1", 4,
                "minecraft:village/desert/houses/desert_farm_2", 4));
        assertPool(helper, "desert/zombie/houses", 68, Map.of(
                "minecraft:village/desert/houses/desert_large_farm_1", 7,
                "minecraft:village/desert/houses/desert_farm_1", 4,
                "minecraft:village/desert/houses/desert_farm_2", 4));
        assertPool(helper, "savanna/houses", 81, Map.of(
                "minecraft:village/savanna/houses/savanna_large_farm_1", 4,
                "minecraft:village/savanna/houses/savanna_large_farm_2", 6,
                "minecraft:village/savanna/houses/savanna_small_farm", 4));
        assertPool(helper, "savanna/zombie/houses", 72, Map.of(
                "minecraft:village/savanna/houses/savanna_large_farm_1", 4,
                "minecraft:village/savanna/zombie/houses/savanna_large_farm_2", 4,
                "minecraft:village/savanna/houses/savanna_small_farm", 4));
        assertPool(helper, "taiga/houses", 76, Map.of(
                "minecraft:village/taiga/houses/taiga_large_farm_1", 6,
                "minecraft:village/taiga/houses/taiga_large_farm_2", 6,
                "minecraft:village/taiga/houses/taiga_small_farm_1", 1));
        assertPool(helper, "taiga/zombie/houses", 74, Map.of(
                "minecraft:village/taiga/houses/taiga_large_farm_1", 6,
                "minecraft:village/taiga/zombie/houses/taiga_large_farm_2", 6,
                "minecraft:village/taiga/houses/taiga_small_farm_1", 1));
        assertPool(helper, "snowy/houses", 68, Map.of(
                "minecraft:village/snowy/houses/snowy_farm_1", 3,
                "minecraft:village/snowy/houses/snowy_farm_2", 3));
        assertPool(helper, "snowy/zombie/houses", 65, Map.of(
                "minecraft:village/snowy/houses/snowy_farm_1", 3,
                "minecraft:village/snowy/houses/snowy_farm_2", 3));
        helper.succeed();
    }

    /** A street ends at a farm's connector, so a template with open ground there needs its own path. */
    @GameTest(template = "empty_3x3x3")
    public static void plainsFarmTemplatesPaveFromTheStreetToTheFarm(GameTestHelper helper) {
        assertPaved(helper, "plains_small_farm_1", new BlockPos(0, 0, 6));
        assertPaved(helper, "plains_large_farm_2", new BlockPos(6, 0, 13), new BlockPos(6, 0, 14));
        helper.succeed();
    }

    private static void assertPaved(GameTestHelper helper, String farm, BlockPos... expected) {
        StructureTemplate template = helper.getLevel().getStructureManager()
                .get(ResourceLocation.fromNamespaceAndPath(EmeraldCapitalism.MODID,
                        "village/plains/houses/" + farm))
                .orElse(null);
        helper.assertTrue(template != null, "missing farm template " + farm);
        List<BlockPos> paved = template.filterBlocks(BlockPos.ZERO, new StructurePlaceSettings(), Blocks.DIRT_PATH)
                .stream().map(StructureTemplate.StructureBlockInfo::pos).toList();
        helper.assertTrue(paved.size() == expected.length && paved.containsAll(List.of(expected)),
                farm + " paths are at " + paved);
    }

    /** Runs vanilla village assembly, the path that places farms along the streets. */
    @GameTest(template = "empty_3x3x3")
    public static void generatedVillagesContainOnlyVanillaFarms(GameTestHelper helper) {
        for (String village : List.of("plains", "desert", "savanna", "taiga", "snowy")) {
            assertGenerated(helper, village);
        }
        helper.succeed();
    }

    private static void assertPool(GameTestHelper helper, String path, int size, Map<String, Integer> expected) {
        Registry<StructureTemplatePool> pools = RegistryAccessCompat.get(
                helper.getLevel().registryAccess(), Registries.TEMPLATE_POOL);
        StructureTemplatePool pool = RegistryAccessCompat.getValue(pools,
                ResourceLocation.withDefaultNamespace("village/" + path));
        Map<String, Integer> farms = new TreeMap<>();
        Map<String, StructurePoolElement> elements = new TreeMap<>();
        for (StructurePoolElement element : pool.getShuffledTemplates(RandomSource.create(0L))) {
            Map<String, Integer> found = new TreeMap<>();
            countFarm(found, element);
            for (String farm : found.keySet()) {
                farms.merge(farm, 1, Integer::sum);
                elements.put(farm, element);
            }
        }
        helper.assertTrue(farms.equals(expected), path + " farm weights are " + farms + ", expected " + expected);
        helper.assertTrue(pool.size() == size, path + " total weight is " + pool.size() + ", expected " + size);
        elements.values().forEach(element -> assertPlacesWithoutComposter(helper, element));
    }

    /** Places the farm as a village reloaded from disk would, with the processors its saved piece keeps. */
    private static void assertPlacesWithoutComposter(GameTestHelper helper, StructurePoolElement element) {
        ServerLevel level = helper.getLevel();
        DynamicOps<Tag> ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        Tag saved = StructurePoolElement.CODEC.encodeStart(ops, element).getOrThrow();
        SinglePoolElementAccessor reloaded = (SinglePoolElementAccessor)
                StructurePoolElement.CODEC.parse(ops, saved).getOrThrow();
        ResourceLocation id = reloaded.emeraldcapitalism$getTemplate().left().orElseThrow();
        StructureTemplate template = level.getStructureManager().get(id).orElse(null);
        helper.assertTrue(template != null, "missing farm template " + id);
        BlockPos origin = helper.absolutePos(new BlockPos(0, 1, 0));
        StructurePlaceSettings settings = new StructurePlaceSettings();
        helper.assertTrue(!template.filterBlocks(origin, settings, Blocks.COMPOSTER).isEmpty(),
                id + " has no composter to strip");
        reloaded.emeraldcapitalism$getProcessors().value().list().forEach(settings::addProcessor);
        template.placeInWorld(level, origin, origin, settings, level.getRandom(), 2);

        int composters = 0;
        int farmland = 0;
        Vec3i size = template.getSize();
        for (BlockPos pos : BlockPos.betweenClosed(origin,
                origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1))) {
            BlockState state = level.getBlockState(pos);
            composters += state.is(Blocks.COMPOSTER) ? 1 : 0;
            farmland += state.is(Blocks.FARMLAND) ? 1 : 0;
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
        }
        helper.assertTrue(composters == 0, id + " placed " + composters + " composters");
        helper.assertTrue(farmland > 0, id + " placed no farmland");
    }

    private static void assertGenerated(GameTestHelper helper, String village) {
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
        helper.assertTrue(!farms.isEmpty() && farms.keySet().stream().allMatch(farm -> farm.startsWith("minecraft:")),
                village + " villages did not generate only vanilla farms: " + farms);
    }

    private static void countFarm(Map<String, Integer> farms, StructurePoolElement element) {
        Matcher matcher = FARM.matcher(element.toString());
        if (matcher.find()) {
            farms.merge(matcher.group(), 1, Integer::sum);
        }
    }
}

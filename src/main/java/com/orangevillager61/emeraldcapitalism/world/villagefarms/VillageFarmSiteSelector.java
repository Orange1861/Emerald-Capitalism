package com.orangevillager61.emeraldcapitalism.world.villagefarms;

import javax.annotation.Nullable;
import com.orangevillager61.emeraldcapitalism.world.village.VillageTerrain;
import com.orangevillager61.emeraldcapitalism.Config;
import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.block.entity.VillageManagerBlockEntity;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import java.util.*;

/**
 * Selects valid farm sites from village path endpoints and empty gaps inside
 * the village bounding box.
 *
 * <p>Path endpoints are preferred, with bounded random candidates inside the
 * village bounds filling any remaining capacity.</p>
 */
public class VillageFarmSiteSelector {
    /** Blocks kept clear between two outskirt farms, one connector road wide. */
    private static final int FARM_SPACING = 3;
    /** Width of the band around a farm that must not stand above it as a wall. */
    private static final int WALL_CHECK_MARGIN = 2;
    /** Outskirt farms every village is given, wherever the ground allows them at all. */
    public static final int MIN_FARMS = 3;
    /** How far past the village bounds the minimum-farm search looks; the terrain preload covers it. */
    private static final int FALLBACK_REACH = 28;
    private static final int FALLBACK_STEP = 4;
    /** Blocks between gap farms and each other; the mod's farms keep the wider {@link #FARM_SPACING}. */
    private static final int INFILL_SPACING = 2;
    private static final int INFILL_STEP = 2;
    private static final long INFILL_SEED = 0x6761706661726d73L;
    /** Gap sites without a road tried before a village is taken to be full. */
    private static final int MAX_UNREACHABLE_GAPS = 40;
    /** Blocks scanned down through a tree to find the ground under it. */
    private static final int MAX_TREE_SCAN = 10;

    private static final Map<String, List<FarmTemplate>> BIOME_FARMS = new HashMap<>();
    private static final int[][] PATH_CLEAR_DIRECTIONS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    static {
        BIOME_FARMS.put("PLAINS", List.of(
                new FarmTemplate("emeraldcapitalism:village/plains/houses/plains_large_farm_1", "minecraft:farm_plains"),
                new FarmTemplate("emeraldcapitalism:village/plains/houses/plains_large_farm_2", "minecraft:farm_plains"),
                new FarmTemplate("emeraldcapitalism:village/plains/houses/plains_small_farm_1", "minecraft:farm_plains")
        ));
        BIOME_FARMS.put("DESERT", List.of(
                new FarmTemplate("emeraldcapitalism:village/desert/houses/desert_farm_1", "minecraft:farm_desert"),
                new FarmTemplate("emeraldcapitalism:village/desert/houses/desert_farm_2", "minecraft:farm_desert")
        ));
        BIOME_FARMS.put("SAVANNA", List.of(
                new FarmTemplate("emeraldcapitalism:village/savanna/houses/savanna_large_farm_1", "minecraft:farm_savanna"),
                new FarmTemplate("emeraldcapitalism:village/savanna/houses/savanna_large_farm_2", "minecraft:farm_savanna")
        ));
        // The mod has no small taiga farm of its own.
        BIOME_FARMS.put("TAIGA", List.of(
                new FarmTemplate("emeraldcapitalism:village/taiga/houses/taiga_large_farm_1", "minecraft:farm_taiga"),
                new FarmTemplate("minecraft:village/taiga/houses/taiga_small_farm_1", "minecraft:farm_taiga")
        ));
        BIOME_FARMS.put("SNOWY", List.of(
                new FarmTemplate("emeraldcapitalism:village/snowy/houses/snowy_farm_1", "minecraft:farm_snowy")
        ));
    }

    /** Small vanilla farms fitted into the gaps a village leaves between its buildings. */
    private static final Map<String, List<FarmTemplate>> INFILL_FARMS = Map.of(
            "PLAINS", List.of(vanillaFarm("plains", "plains_small_farm_1")),
            "DESERT", List.of(vanillaFarm("desert", "desert_farm_1"), vanillaFarm("desert", "desert_farm_2")),
            "SAVANNA", List.of(vanillaFarm("savanna", "savanna_small_farm")),
            "TAIGA", List.of(vanillaFarm("taiga", "taiga_small_farm_1")),
            "SNOWY", List.of(vanillaFarm("snowy", "snowy_farm_1"), vanillaFarm("snowy", "snowy_farm_2")));

    private static FarmTemplate vanillaFarm(String village, String name) {
        return new FarmTemplate("minecraft:village/" + village + "/houses/" + name,
                "minecraft:farm_" + village);
    }

    private record FarmTemplate(String nbtPath, String processorPath) {
        ResourceLocation nbtLocation() {
            return ResourceLocation.parse(nbtPath);
        }
        ResourceLocation processorLocation() {
            return ResourceLocation.parse(processorPath);
        }
    }

    /** Templates that outskirt farms of this biome type are chosen from. */
    public static List<ResourceLocation> farmTemplates(String biomeType) {
        return BIOME_FARMS.getOrDefault(biomeType, List.of()).stream().map(FarmTemplate::nbtLocation).toList();
    }

    /** Plans the road a farm would get, so gap farms only go where one fits. */
    @FunctionalInterface
    public interface FarmRoads {
        /**
         * The road from {@code farm} to a street while every footprint in {@code farms}
         * stands, or null if none can be planned.
         */
        @Nullable
        List<BlockPos> route(FarmPlacement farm, List<BoundingBox> farms);
    }

    /** Templates that gap farms of this biome type are chosen from. */
    public static List<ResourceLocation> infillTemplates(String biomeType) {
        return INFILL_FARMS.getOrDefault(biomeType, List.of()).stream().map(FarmTemplate::nbtLocation).toList();
    }

    private record TemplateDetails(FarmTemplate template, int sizeX, int sizeZ) {}

    private record TerrainKey(int x, int z, int footprintX, int footprintZ, Limits limits) {}

    /** How uneven a site may be. */
    private record Limits(int relief, int wall) {
        static final Limits NORMAL = new Limits(FarmSiteLeveling.MAX_RELIEF, FarmSiteLeveling.MAX_WALL);
        static final Limits FALLBACK = new Limits(FarmSiteLeveling.FALLBACK_RELIEF, FarmSiteLeveling.FALLBACK_WALL);
        /** Gap farms sit among the buildings, so they only take ground that needs little reshaping. */
        static final Limits INFILL = new Limits(2, 2);
    }

    public static final class VillageSpatialCache {
        private final Set<Block> blacklist;
        private final List<BoundingBox> nonVillagePieceBoxes;
        private final List<BoundingBox> bankExclusionBoxes;
        private final List<BoundingBox> paddedVillageBuildingBoxes;
        private final List<StructurePiece> pathPieces;
        private final List<BoundingBox> pipelineBuildingReservations;
        private final Set<Long> pipelinePathReservations;
        private final Map<TerrainKey, Boolean> terrainSuitability = new HashMap<>();

        private VillageSpatialCache(Set<Block> blacklist,
                                    List<BoundingBox> nonVillagePieceBoxes,
                                     List<BoundingBox> bankExclusionBoxes,
                                     List<BoundingBox> paddedVillageBuildingBoxes,
                                     List<StructurePiece> pathPieces,
                                     List<BoundingBox> pipelineBuildingReservations,
                                     Set<Long> pipelinePathReservations) {
            this.blacklist = Set.copyOf(blacklist);
            this.nonVillagePieceBoxes = List.copyOf(nonVillagePieceBoxes);
            this.bankExclusionBoxes = List.copyOf(bankExclusionBoxes);
            this.paddedVillageBuildingBoxes = List.copyOf(paddedVillageBuildingBoxes);
            this.pathPieces = List.copyOf(pathPieces);
            this.pipelineBuildingReservations = List.copyOf(pipelineBuildingReservations);
            this.pipelinePathReservations = Set.copyOf(pipelinePathReservations);
        }

        Set<Block> blacklist() { return blacklist; }
        List<BoundingBox> nonVillagePieceBoxes() { return nonVillagePieceBoxes; }
        List<BoundingBox> bankExclusionBoxes() { return bankExclusionBoxes; }
        List<BoundingBox> paddedVillageBuildingBoxes() { return paddedVillageBuildingBoxes; }
        List<StructurePiece> pathPieces() { return pathPieces; }

        /** Areas that farm landscaping must leave alone. */
        List<BoundingBox> protectedBoxes() {
            List<BoundingBox> boxes = new ArrayList<>(paddedVillageBuildingBoxes);
            boxes.addAll(nonVillagePieceBoxes);
            boxes.addAll(bankExclusionBoxes);
            boxes.addAll(pipelineBuildingReservations);
            return boxes;
        }

        /** Adds pre-placement claims without repeating the expensive structure scan. */
        public VillageSpatialCache withPipelineReservations(List<BoundingBox> buildingReservations,
                                                            Set<Long> pathReservations) {
            return new VillageSpatialCache(blacklist, nonVillagePieceBoxes, bankExclusionBoxes,
                    paddedVillageBuildingBoxes, pathPieces, buildingReservations, pathReservations);
        }
    }

    private record StructureBoxSets(List<BoundingBox> villageBuildings,
                                    List<BoundingBox> nonVillagePieces) {}

    public VillageSpatialCache buildSpatialCache(ServerLevel level, BlockPos center,
                                                  BoundingBox villageBB,
                                                  List<StructurePiece> pieces) {
        int overlapPaddingChunks = 2;
        int windowMinCX = (villageBB.minX() >> 4) - overlapPaddingChunks;
        int windowMaxCX = (villageBB.maxX() >> 4) + overlapPaddingChunks;
        int windowMinCZ = (villageBB.minZ() >> 4) - overlapPaddingChunks;
        int windowMaxCZ = (villageBB.maxZ() >> 4) + overlapPaddingChunks;

        StructureBoxSets structureBoxes = collectStructurePieceBoxes(
                level, windowMinCX, windowMaxCX, windowMinCZ, windowMaxCZ);
        List<BoundingBox> villageBuildings = new ArrayList<>(structureBoxes.villageBuildings());
        if (villageBuildings.isEmpty()) {
            for (StructurePiece piece : pieces) {
                if (!isPathPiece(piece)) {
                    villageBuildings.add(piece.getBoundingBox());
                }
            }
        }

        List<BoundingBox> paddedBuildings = new ArrayList<>(villageBuildings.size());
        for (BoundingBox box : villageBuildings) {
            paddedBuildings.add(new BoundingBox(
                    box.minX() - 2, 0, box.minZ() - 2,
                    box.maxX() + 2, 255, box.maxZ() + 2));
        }

        List<StructurePiece> pathPieces = new ArrayList<>();
        for (StructurePiece piece : pieces) {
            if (isPathPiece(piece)) {
                pathPieces.add(piece);
            }
        }

        return new VillageSpatialCache(resolveBlockBlacklist(), structureBoxes.nonVillagePieces(),
                collectBankExclusionBoxes(level, center), paddedBuildings, pathPieces,
                List.of(), Set.of());
    }

    /**
     * Find suitable farm placement sites around a village.
     *
     * @param level      the server level
     * @param center     the village center position
     * @param biomeType  the biome type (PLAINS, DESERT, etc.)
     * @param villageBB  the village bounds used for farm count and in-bounds candidates
     * @param pieces     the village structure pieces
     * @param budget chunk loading budget for force-loading unloaded chunks
     * @return list of farm placements (may be empty if no suitable sites)
     */
    public List<FarmPlacement> findSites(ServerLevel level, BlockPos center, String biomeType,
                                          BoundingBox villageBB, List<StructurePiece> pieces,
                                          ChunkLoadBudget budget, VillageSpatialCache context) {
        SiteSearch search = prepareSiteSearch(level, center, biomeType);
        return search == null ? Collections.emptyList()
                : findSites(VillageTerrain.live(level), search, center, biomeType, villageBB, pieces, context);
    }

    /**
     * The server-thread part of a farm site search: loads the biome's templates
     * and derives the deterministic placement seed, so {@link #findSites(VillageTerrain,
     * SiteSearch, BlockPos, String, BoundingBox, List, VillageSpatialCache)} needs no level.
     */
    @Nullable
    public SiteSearch prepareSiteSearch(ServerLevel level, BlockPos center, String biomeType) {
        List<FarmTemplate> farmTemplates = BIOME_FARMS.get(biomeType);
        if (farmTemplates == null || farmTemplates.isEmpty()) {
            EmeraldCapitalism.LOGGER.warn("[ECAP] No farm templates for biome: {}", biomeType);
            return null;
        }
        Map<FarmTemplate, TemplateDetails> templateDetails =
                buildTemplateDetails(farmTemplates, level.getStructureManager());
        if (templateDetails.isEmpty()) {
            EmeraldCapitalism.LOGGER.warn("[ECAP] No loadable farm templates for biome: {}", biomeType);
            return null;
        }
        // Seed placement RNG from the world seed and village center for deterministic layouts.
        long villageSeed = level.getSeed()
                ^ ((long) center.getX() * 341873128712L)
                ^ ((long) center.getZ() * 132897987541L);
        List<TemplateDetails> infill = List.copyOf(buildTemplateDetails(
                INFILL_FARMS.getOrDefault(biomeType, List.of()), level.getStructureManager()).values());
        return new SiteSearch(templateDetails, infill.stream()
                .sorted(Comparator.comparing((TemplateDetails details) -> details.template().nbtPath()))
                .toList(), villageSeed);
    }

    /** Loaded farm templates and the placement seed for one village's site search. */
    public static final class SiteSearch {
        private final Map<FarmTemplate, TemplateDetails> templateDetails;
        private final List<TemplateDetails> infillDetails;
        private final long villageSeed;

        private SiteSearch(Map<FarmTemplate, TemplateDetails> templateDetails,
                           List<TemplateDetails> infillDetails, long villageSeed) {
            this.templateDetails = templateDetails;
            this.infillDetails = infillDetails;
            this.villageSeed = villageSeed;
        }
    }

    /**
     * Finds farm sites using only {@code terrain}, so it may run on the planning
     * worker against a terrain snapshot. A footprint whose chunks are not loaded
     * in that terrain is rejected.
     */
    public List<FarmPlacement> findSites(VillageTerrain level, SiteSearch search, BlockPos center,
                                          String biomeType, BoundingBox villageBB,
                                          List<StructurePiece> pieces, VillageSpatialCache context) {
        RandomSource random = RandomSource.create(search.villageSeed);

        int bbChunksX = (villageBB.maxX() >> 4) - (villageBB.minX() >> 4) + 1;
        int bbChunksZ = (villageBB.maxZ() >> 4) - (villageBB.minZ() >> 4) + 1;
        int bbChunkCount = bbChunksX * bbChunksZ;

        int baseFarms = Config.outskirtFarmsBaseFarmCount.get();
        int perChunkBonus = Config.outskirtFarmsPerChunkBonus.get();
        int maxCount = Math.min(baseFarms + perChunkBonus * bbChunkCount, Config.outskirtFarmsMaxCount.get());

        Map<FarmTemplate, TemplateDetails> templateDetails = search.templateDetails;

        EmeraldCapitalism.LOGGER.debug(
                "[ECAP] Village BB covers {}x{} = {} chunks, target farm count: {} (base {} + {} per chunk, max {})",
                bbChunksX, bbChunksZ, bbChunkCount, maxCount, baseFarms, perChunkBonus, Config.outskirtFarmsMaxCount.get());

        List<StructurePiece> pathPieces = context.pathPieces();

        EmeraldCapitalism.LOGGER.debug(
                "[ECAP] Village at ({}, {}, {}): {} path pieces, {} building pieces",
                center.getX(), center.getY(), center.getZ(), pathPieces.size(), pieces.size() - pathPieces.size());

        List<BoundingBox> villageBuildingPieceBoxes = context.paddedVillageBuildingBoxes();
        EmeraldCapitalism.LOGGER.debug(
                "[ECAP] Building overlap set for village at ({}, {}, {}): {} building boxes",
                center.getX(), center.getY(), center.getZ(), villageBuildingPieceBoxes.size());

        List<CandidateSite> candidates = new ArrayList<>();
        int bbCenterX = (villageBB.minX() + villageBB.maxX()) / 2;
        int bbCenterZ = (villageBB.minZ() + villageBB.maxZ()) / 2;

        // Prefer path endpoints, then fill remaining capacity inside the village bounds.
        List<PathEndpoint> endpoints = findPathEndpoints(pathPieces, center);
        for (PathEndpoint endpoint : endpoints) {
            CandidateSite site = createCandidateAtEndpoint(
                    endpoint, random, templateDetails,
                    level, villageBuildingPieceBoxes, pathPieces, context);
            if (site != null) {
                candidates.add(site);
            }
        }

        EmeraldCapitalism.LOGGER.debug(
                "[ECAP] Path-endpoint candidates: {}/{} endpoints yielded valid sites",
                candidates.size(), endpoints.size());

        if (candidates.size() < maxCount) {
            int insideCount = Math.max(20, maxCount * 3);
            int bbWidth = villageBB.maxX() - villageBB.minX();
            int bbDepth = villageBB.maxZ() - villageBB.minZ();

            for (int i = 0; i < insideCount; i++) {
                int candidateX = villageBB.minX() + random.nextInt(Math.max(1, bbWidth));
                int candidateZ = villageBB.minZ() + random.nextInt(Math.max(1, bbDepth));
                double angle = Math.atan2(candidateZ - bbCenterZ, candidateX - bbCenterX);

                CandidateSite site = createCandidateAt(
                        candidateX, candidateZ, angle, random, templateDetails,
                        level, villageBuildingPieceBoxes, pathPieces, context);
                if (site != null) {
                    candidates.add(site);
                }
            }
        }

        // Select by angular spread, checking overlap before acceptance.
        candidates.sort(Comparator.comparingDouble(c -> c.angle));

        List<FarmPlacement> placements = new ArrayList<>();
        List<BoundingBox> placedFootprints = new ArrayList<>();
        Set<CandidateSite> used = new HashSet<>();

        while (placements.size() < maxCount && used.size() < candidates.size()) {
            // Prefer the unused candidate farthest from accepted angles, then the shortest path.
            double bestMinDist = -1;
            int bestPathDistance = Integer.MAX_VALUE;
            CandidateSite bestCandidate = null;

            // Prefer roadside plots whenever any remain. More distant candidates
            // are retained as a fallback when terrain prevents enough roadside farms.
            boolean hasRoadsideCandidate = candidates.stream()
                    .anyMatch(candidate -> !used.contains(candidate) && candidate.pathDistance <= 1);

            for (CandidateSite candidate : candidates) {
                if (used.contains(candidate)) continue;
                if (hasRoadsideCandidate && candidate.pathDistance > 1) continue;

                double minAngularDist = Double.MAX_VALUE;
                for (CandidateSite sel : used) {
                    double dist = Math.abs(candidate.angle - sel.angle);
                    dist = Math.min(dist, 2 * Math.PI - dist);
                    minAngularDist = Math.min(minAngularDist, dist);
                }

                if (minAngularDist > bestMinDist
                        || (Double.compare(minAngularDist, bestMinDist) == 0
                        && candidate.pathDistance < bestPathDistance)) {
                    bestMinDist = minAngularDist;
                    bestPathDistance = candidate.pathDistance;
                    bestCandidate = candidate;
                }
            }

            if (bestCandidate == null) break;

            used.add(bestCandidate);

            // Check overlap with already-placed farms
            int centerSampleX = bestCandidate.x + bestCandidate.footprintX / 2;
            int centerSampleZ = bestCandidate.z + bestCandidate.footprintZ / 2;
            int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, centerSampleX, centerSampleZ) - 1;

            BoundingBox farmBB = new BoundingBox(
                    bestCandidate.x, 0, bestCandidate.z,
                    bestCandidate.x + bestCandidate.footprintX - 1, 255,
                    bestCandidate.z + bestCandidate.footprintZ - 1
            );

            // Keep a road-width gap between outskirt farms: a farm packed against
            // another would put its connector entrances inside its neighbour.
            BoundingBox spacedFarmBB = new BoundingBox(
                    farmBB.minX() - FARM_SPACING, farmBB.minY(), farmBB.minZ() - FARM_SPACING,
                    farmBB.maxX() + FARM_SPACING, farmBB.maxY(), farmBB.maxZ() + FARM_SPACING);
            if (placedFootprints.stream().anyMatch(spacedFarmBB::intersects)) continue;

            placedFootprints.add(farmBB);
            placements.add(new FarmPlacement(
                    new BlockPos(bestCandidate.x, surfaceY, bestCandidate.z),
                    bestCandidate.template.nbtLocation(),
                    bestCandidate.template.processorLocation(),
                    bestCandidate.rotation,
                    bestCandidate.footprintX,
                    bestCandidate.footprintZ
            ));
        }

        int minimum = Math.min(MIN_FARMS, maxCount);
        for (Limits limits : List.of(Limits.NORMAL, Limits.FALLBACK)) {
            if (placements.size() >= minimum) break;
            addSurroundingSites(level, templateDetails, villageBB, villageBuildingPieceBoxes,
                    pathPieces, context, limits, minimum, placements, placedFootprints);
        }
        if (placements.size() < minimum) {
            EmeraldCapitalism.LOGGER.warn("[ECAP] Village at {} has room for only {} of {} outskirt farms",
                    center, placements.size(), minimum);
        }
        return placements;
    }

    /**
     * Fits small vanilla farms into the ground the village left empty inside its bounds,
     * up to the configured count. They take no building slot and keep clear of
     * {@code planned}, the farms already chosen.
     *
     * @param roads when given, a site is taken only if a road reaches it, and only if
     *              it leaves the roads of the farms before it where they were planned
     */
    public List<FarmPlacement> findInfillSites(VillageTerrain level, SiteSearch search, BoundingBox villageBB,
                                               VillageSpatialCache context, List<FarmPlacement> planned,
                                               @Nullable FarmRoads roads) {
        int wanted = Config.outskirtFarmsInfillCount.get();
        if (wanted == 0 || search.infillDetails.isEmpty()) {
            return List.of();
        }
        RandomSource random = RandomSource.create(search.villageSeed ^ INFILL_SEED);
        List<BlockPos> positions = new ArrayList<>();
        for (int x = villageBB.minX(); x <= villageBB.maxX(); x += INFILL_STEP) {
            for (int z = villageBB.minZ(); z <= villageBB.maxZ(); z += INFILL_STEP) {
                positions.add(new BlockPos(x, 0, z));
            }
        }
        // Shuffled so the farms scatter through the village instead of filling one corner.
        for (int i = positions.size() - 1; i > 0; i--) {
            Collections.swap(positions, i, random.nextInt(i + 1));
        }

        List<BoundingBox> keptClear = new ArrayList<>();
        List<BoundingBox> farms = new ArrayList<>();
        for (FarmPlacement farm : planned) {
            keptClear.add(footprint(farm.origin().getX(), farm.origin().getZ(),
                    farm.footprintX(), farm.footprintZ(), FARM_SPACING));
            farms.add(footprint(farm.origin().getX(), farm.origin().getZ(),
                    farm.footprintX(), farm.footprintZ(), 0));
        }
        Set<Long> roadColumns = new HashSet<>();
        if (roads != null) {
            for (FarmPlacement farm : planned) {
                addColumns(roadColumns, roads.route(farm, farms));
            }
        }
        int unreachable = 0;
        List<FarmPlacement> placements = new ArrayList<>();
        for (BlockPos position : positions) {
            if (placements.size() >= wanted) break;
            TemplateDetails details = search.infillDetails.get(random.nextInt(search.infillDetails.size()));
            Rotation rotation = Rotation.values()[random.nextInt(Rotation.values().length)];
            boolean turned = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
            int footprintX = turned ? details.sizeZ() : details.sizeX();
            int footprintZ = turned ? details.sizeX() : details.sizeZ();
            int x = position.getX();
            int z = position.getZ();
            BoundingBox farm = footprint(x, z, footprintX, footprintZ, 0);
            if (farm.maxX() > villageBB.maxX() || farm.maxZ() > villageBB.maxZ()
                    || keptClear.stream().anyMatch(farm::intersects)
                    || context.paddedVillageBuildingBoxes().stream().anyMatch(farm::intersects)
                    || countPathOverlap(x, z, footprintX, footprintZ, context.pathPieces()) > 0
                    || !isTerrainSuitable(level, x, z, footprintX, footprintZ,
                            context.paddedVillageBuildingBoxes(), context, Limits.INFILL)
                    || overlapsExistingPathSurface(level, x, z, footprintX, footprintZ)
                    || coversAny(farm, roadColumns)) {
                continue;
            }
            int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE,
                    x + footprintX / 2, z + footprintZ / 2) - 1;
            FarmPlacement placement = new FarmPlacement(new BlockPos(x, surfaceY, z),
                    details.template().nbtLocation(), details.template().processorLocation(),
                    rotation, footprintX, footprintZ, true);
            farms.add(farm);
            if (roads != null) {
                List<BlockPos> road = roads.route(placement, farms);
                if (road == null) {
                    farms.remove(farms.size() - 1);
                    if (++unreachable >= MAX_UNREACHABLE_GAPS) break;
                    continue;
                }
                addColumns(roadColumns, road);
            }
            keptClear.add(footprint(x, z, footprintX, footprintZ, INFILL_SPACING));
            placements.add(placement);
        }
        return placements;
    }

    private static void addColumns(Set<Long> columns, @Nullable List<BlockPos> road) {
        if (road != null) {
            for (BlockPos cell : road) {
                columns.add(ChunkPos.asLong(cell.getX(), cell.getZ()));
            }
        }
    }

    private static boolean coversAny(BoundingBox box, Set<Long> columns) {
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                if (columns.contains(ChunkPos.asLong(x, z))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BoundingBox footprint(int x, int z, int footprintX, int footprintZ, int margin) {
        return new BoundingBox(x - margin, 0, z - margin,
                x + footprintX - 1 + margin, 255, z + footprintZ - 1 + margin);
    }

    /**
     * Adds farms until {@code wanted} by trying every position around the village, nearest
     * its middle first, and every template, smallest first. Used when the preferred
     * candidates leave a village short.
     */
    private void addSurroundingSites(VillageTerrain level, Map<FarmTemplate, TemplateDetails> templateDetails,
                                     BoundingBox villageBB, List<BoundingBox> buildingPieceBoxes,
                                     List<StructurePiece> pathPieces, VillageSpatialCache context,
                                     Limits limits, int wanted, List<FarmPlacement> placements,
                                     List<BoundingBox> placedFootprints) {
        List<TemplateDetails> smallestFirst = templateDetails.values().stream()
                .sorted(Comparator.<TemplateDetails>comparingInt(d -> d.sizeX() * d.sizeZ())
                        .thenComparing(d -> d.template().nbtPath()))
                .toList();
        BlockPos middle = villageBB.getCenter();
        List<BlockPos> positions = new ArrayList<>();
        for (int x = villageBB.minX() - FALLBACK_REACH; x <= villageBB.maxX() + FALLBACK_REACH; x += FALLBACK_STEP) {
            for (int z = villageBB.minZ() - FALLBACK_REACH; z <= villageBB.maxZ() + FALLBACK_REACH; z += FALLBACK_STEP) {
                positions.add(new BlockPos(x, 0, z));
            }
        }
        positions.sort(Comparator.comparingInt(position -> Math.abs(position.getX() - middle.getX())
                + Math.abs(position.getZ() - middle.getZ())));

        for (BlockPos position : positions) {
            for (TemplateDetails details : smallestFirst) {
                for (Rotation rotation : List.of(Rotation.NONE, Rotation.CLOCKWISE_90)) {
                    if (placements.size() >= wanted) return;
                    boolean turned = rotation != Rotation.NONE;
                    int footprintX = turned ? details.sizeZ() : details.sizeX();
                    int footprintZ = turned ? details.sizeX() : details.sizeZ();
                    int x = position.getX();
                    int z = position.getZ();
                    BoundingBox spaced = new BoundingBox(
                            x - FARM_SPACING, 0, z - FARM_SPACING,
                            x + footprintX - 1 + FARM_SPACING, 255, z + footprintZ - 1 + FARM_SPACING);
                    if (placedFootprints.stream().anyMatch(spaced::intersects)
                            || countPathOverlap(x, z, footprintX, footprintZ, pathPieces) > 0
                            || !isTerrainSuitable(level, x, z, footprintX, footprintZ,
                                    buildingPieceBoxes, context, limits)
                            || overlapsExistingPathSurface(level, x, z, footprintX, footprintZ)) {
                        continue;
                    }
                    int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE,
                            x + footprintX / 2, z + footprintZ / 2) - 1;
                    placedFootprints.add(new BoundingBox(x, 0, z, x + footprintX - 1, 255, z + footprintZ - 1));
                    placements.add(new FarmPlacement(new BlockPos(x, surfaceY, z),
                            details.template().nbtLocation(), details.template().processorLocation(),
                            rotation, footprintX, footprintZ));
                }
            }
        }
    }

    // Path piece detection

    /**
     * Checks if a structure piece is a village path/street piece by inspecting
     * the pool element's template name.
     */
    private static boolean isPathPiece(StructurePiece piece) {
        if (piece instanceof PoolElementStructurePiece poolPiece) {
            String elementStr = poolPiece.getElement().toString();
            return elementStr.contains("/streets/") || elementStr.contains("/street/");
        }
        return false;
    }

    private record PathEndpoint(int x, int z, double dirX, double dirZ) {
        double angle() {
            return Math.atan2(dirZ, dirX);
        }
    }

    /**
     * For each path piece, find its outward endpoint: the end of the path BB
     * that faces away from the village center.
     */
    private List<PathEndpoint> findPathEndpoints(List<StructurePiece> pathPieces, BlockPos villageCenter) {
        List<PathEndpoint> endpoints = new ArrayList<>();
        int vcx = villageCenter.getX();
        int vcz = villageCenter.getZ();

        for (StructurePiece piece : pathPieces) {
            BoundingBox bb = piece.getBoundingBox();
            int midX = (bb.minX() + bb.maxX()) / 2;
            int midZ = (bb.minZ() + bb.maxZ()) / 2;

            // Direction from village center to this piece's center
            double dx = midX - vcx;
            double dz = midZ - vcz;
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len < 1) continue; // Too close to center, skip

            double normDx = dx / len;
            double normDz = dz / len;

            // The outward endpoint is the edge of the BB in the outward direction.
            // For a path elongated in X: outward end is minX or maxX.
            // For a path elongated in Z: outward end is minZ or maxZ.
            int extentX = bb.maxX() - bb.minX();
            int extentZ = bb.maxZ() - bb.minZ();

            int endpointX, endpointZ;
            if (extentX >= extentZ) {
                // Elongated in X: pick the X edge facing outward
                endpointX = (normDx >= 0) ? bb.maxX() : bb.minX();
                endpointZ = midZ;
            } else {
                // Elongated in Z: pick the Z edge facing outward
                endpointX = midX;
                endpointZ = (normDz >= 0) ? bb.maxZ() : bb.minZ();
            }

            endpoints.add(new PathEndpoint(endpointX, endpointZ, normDx, normDz));
        }

        // Deduplicate endpoints that are very close to each other (within 6 blocks)
        List<PathEndpoint> deduplicated = new ArrayList<>();
        for (PathEndpoint ep : endpoints) {
            boolean tooClose = false;
            for (PathEndpoint existing : deduplicated) {
                int ddx = ep.x - existing.x;
                int ddz = ep.z - existing.z;
                if (ddx * ddx + ddz * ddz < 36) { // 6 blocks
                    tooClose = true;
                    break;
                }
            }
            if (!tooClose) {
                deduplicated.add(ep);
            }
        }

        return deduplicated;
    }

    // Candidate creation

    /**
     * Create a candidate farm site at a path endpoint, trying multiple offsets.
     * Tries: right at the endpoint, then small outward offsets, then sideways nudges.
     */
    private CandidateSite createCandidateAtEndpoint(PathEndpoint endpoint, RandomSource random,
                                                     Map<FarmTemplate, TemplateDetails> templateDetails,
                                                     VillageTerrain level, List<BoundingBox> buildingPieceBoxes,
                                                     List<StructurePiece> pathPieces,
                                                     VillageSpatialCache context) {
        // Perpendicular direction for sideways nudges
        double perpX = -endpoint.dirZ;
        double perpZ = endpoint.dirX;

        // Try multiple placements: outward offsets 0,3,6 blocks, then sideways nudges +/-8
        int[][] offsets = {
                {0, 0}, {3, 0}, {6, 0},
                {2, 8}, {2, -8},
        };
        for (int[] off : offsets) {
            int candidateX = endpoint.x + (int) (endpoint.dirX * off[0] + perpX * off[1]);
            int candidateZ = endpoint.z + (int) (endpoint.dirZ * off[0] + perpZ * off[1]);

            CandidateSite site = createCandidateAt(candidateX, candidateZ, endpoint.angle(), random,
                    templateDetails, level, buildingPieceBoxes, pathPieces, context);
            if (site != null) {
                return site;
            }
        }
        return null;
    }

    /**
     * Create a candidate farm site at an arbitrary position, checking terrain and building overlap.
     * Tries all templates in shuffled order, falling back to smaller ones if the first pick doesn't fit.
     * Road overlap is never accepted: an overlapping anchor is moved far enough to put the complete
     * farm footprint beside the road, with direct roadside adjacency preferred.
     */
    private CandidateSite createCandidateAt(int candidateX, int candidateZ, double angle, RandomSource random,
                                             Map<FarmTemplate, TemplateDetails> templateDetails,
                                             VillageTerrain level, List<BoundingBox> buildingPieceBoxes,
                                             List<StructurePiece> pathPieces,
                                             VillageSpatialCache context) {
        // Shuffle templates so we try them in random order, falling back to others if one doesn't fit
        List<TemplateDetails> shuffled = new ArrayList<>(templateDetails.values());
        Collections.shuffle(shuffled, new java.util.Random(random.nextLong()));
        Rotation rotation = Rotation.getRandom(random);

        for (TemplateDetails details : shuffled) {
            FarmTemplate template = details.template();
            int footprintX, footprintZ;
            if (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90) {
                footprintX = details.sizeZ();
                footprintZ = details.sizeX();
            } else {
                footprintX = details.sizeX();
                footprintZ = details.sizeZ();
            }

            CandidatePosition position = findPathClearPosition(
                    level, candidateX, candidateZ, footprintX, footprintZ,
                    buildingPieceBoxes, pathPieces, context);
            if (position != null) {
                return new CandidateSite(position.x, position.z, angle, template, rotation,
                        footprintX, footprintZ, position.pathDistance);
            }
        }

        return null;
    }

    /**
     * Count how many blocks of a farm footprint overlap with path piece bounding boxes (horizontal only).
     */
    static int countPathOverlap(int x, int z, int footprintX, int footprintZ,
                                List<StructurePiece> pathPieces) {
        BoundingBox farmBB = new BoundingBox(x, 0, z, x + footprintX - 1, 255, z + footprintZ - 1);
        int overlap = 0;
        for (StructurePiece path : pathPieces) {
            BoundingBox pathBB = path.getBoundingBox();
            BoundingBox pathHoriz = new BoundingBox(pathBB.minX(), 0, pathBB.minZ(),
                    pathBB.maxX(), 255, pathBB.maxZ());
            if (farmBB.intersects(pathHoriz)) {
                // Approximate overlap area as intersection of the two horizontal rectangles
                int overlapMinX = Math.max(x, pathBB.minX());
                int overlapMaxX = Math.min(x + footprintX - 1, pathBB.maxX());
                int overlapMinZ = Math.max(z, pathBB.minZ());
                int overlapMaxZ = Math.min(z + footprintZ - 1, pathBB.maxZ());
                overlap += (overlapMaxX - overlapMinX + 1) * (overlapMaxZ - overlapMinZ + 1);
            }
        }
        return overlap;
    }

    /**
     * Finds the nearest valid footprint that clears both structure road boxes and
     * already-generated road surface blocks. The widening search is intentionally
     * bounded by the farm size so site selection stays deterministic and cheap.
     */
    @javax.annotation.Nullable
    private CandidatePosition findPathClearPosition(VillageTerrain level, int candidateX, int candidateZ,
                                                    int footprintX, int footprintZ,
                                                    List<BoundingBox> buildingPieceBoxes,
                                                    List<StructurePiece> pathPieces,
                                                    VillageSpatialCache context) {
        CandidatePosition direct = validatePathClearPosition(
                level, candidateX, candidateZ, footprintX, footprintZ,
                buildingPieceBoxes, pathPieces, context);
        if (direct != null) {
            return direct;
        }

        int maxNudge = Math.max(footprintX, footprintZ) + 6;
        CandidatePosition best = null;
        int bestMovement = Integer.MAX_VALUE;
        for (int distance = 1; distance <= maxNudge; distance++) {
            for (int[] direction : PATH_CLEAR_DIRECTIONS) {
                int offsetX = direction[0] * distance;
                int offsetZ = direction[1] * distance;
                int x = candidateX + offsetX;
                int z = candidateZ + offsetZ;
                CandidatePosition position = validatePathClearPosition(
                        level, x, z, footprintX, footprintZ,
                        buildingPieceBoxes, pathPieces, context);
                if (position == null) {
                    continue;
                }
                int movement = Math.abs(offsetX) + Math.abs(offsetZ);
                if (best == null
                        || position.pathDistance < best.pathDistance
                        || (position.pathDistance == best.pathDistance && movement < bestMovement)) {
                    best = position;
                    bestMovement = movement;
                }
            }
            if (best != null && best.pathDistance == 0) {
                return best;
            }
        }
        return best;
    }

    @javax.annotation.Nullable
    private CandidatePosition validatePathClearPosition(VillageTerrain level, int x, int z,
                                                        int footprintX, int footprintZ,
                                                        List<BoundingBox> buildingPieceBoxes,
                                                        List<StructurePiece> pathPieces,
                                                        VillageSpatialCache context) {
        if (countPathOverlap(x, z, footprintX, footprintZ, pathPieces) > 0) {
            return null;
        }
        if (!isTerrainSuitable(level, x, z, footprintX, footprintZ,
                buildingPieceBoxes, context, Limits.NORMAL)) {
            return null;
        }
        // Terrain validation above ensures every footprint chunk is available
        // before this exact surface scan reads the existing road blocks.
        if (overlapsExistingPathSurface(level, x, z, footprintX, footprintZ)) {
            return null;
        }
        return new CandidatePosition(x, z,
                distanceToNearestPath(x, z, footprintX, footprintZ, pathPieces));
    }

    /** Returns true when an existing village-road surface would be replaced by the farm. */
    static boolean overlapsExistingPathSurface(VillageTerrain level, int x, int z,
                                               int footprintX, int footprintZ) {
        for (int sx = x; sx < x + footprintX; sx++) {
            for (int sz = z; sz < z + footprintZ; sz++) {
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, sx, sz) - 1;
                BlockState state = level.getBlockState(new BlockPos(sx, surfaceY, sz));
                if (state.is(net.minecraft.world.level.block.Blocks.DIRT_PATH)
                        || state.is(net.minecraft.world.level.block.Blocks.SMOOTH_SANDSTONE)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Horizontal block gap between a farm footprint and the nearest road piece. */
    private int distanceToNearestPath(int x, int z, int footprintX, int footprintZ,
                                      List<StructurePiece> pathPieces) {
        if (pathPieces.isEmpty()) {
            return Integer.MAX_VALUE;
        }
        int maxX = x + footprintX - 1;
        int maxZ = z + footprintZ - 1;
        int nearest = Integer.MAX_VALUE;
        for (StructurePiece path : pathPieces) {
            BoundingBox box = path.getBoundingBox();
            int gapX = Math.max(0, Math.max(box.minX() - maxX - 1, x - box.maxX() - 1));
            int gapZ = Math.max(0, Math.max(box.minZ() - maxZ - 1, z - box.maxZ() - 1));
            nearest = Math.min(nearest, Math.max(gapX, gapZ));
        }
        return nearest;
    }

    // Terrain validation

    /** Returns whether the exact block below a farm candidate has a sturdy upward face. */
    public static boolean isFarmSurfaceSupported(BlockGetter level, BlockPos supportPos) {
        BlockState supportState = level.getBlockState(supportPos);
        return supportState.isFaceSturdy(level, supportPos, Direction.UP);
    }

    /**
     * The terrain form of {@link #isFarmSurfaceSupported(BlockGetter, BlockPos)}.
     * Sturdiness is judged from the block state alone, without neighbouring blocks.
     */
    static boolean isFarmSurfaceSupported(VillageTerrain terrain, BlockPos supportPos) {
        return terrain.getBlockState(supportPos)
                .isFaceSturdy(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, supportPos, Direction.UP);
    }

    /** Validates terrain and structure constraints for a candidate footprint. */
    private boolean isTerrainSuitable(VillageTerrain level, int x, int z, int footprintX, int footprintZ,
                                       List<BoundingBox> buildingPieceBoxes,
                                       VillageSpatialCache context, Limits limits) {
        TerrainKey key = new TerrainKey(x, z, footprintX, footprintZ, limits);
        Boolean cached = context.terrainSuitability.get(key);
        if (cached != null) {
            return cached;
        }
        boolean suitable = evaluateTerrainSuitability(
                level, x, z, footprintX, footprintZ, buildingPieceBoxes, context, limits);
        context.terrainSuitability.put(key, suitable);
        return suitable;
    }

    private boolean evaluateTerrainSuitability(VillageTerrain level, int x, int z,
                                                int footprintX, int footprintZ,
                                                List<BoundingBox> buildingPieceBoxes,
                                                VillageSpatialCache context, Limits limits) {
        if (overlapsPipelineReservation(x, z, footprintX, footprintZ, context)) {
            return false;
        }

        int minChunkX = x >> 4;
        int maxChunkX = (x + footprintX - 1) >> 4;
        int minChunkZ = z >> 4;
        int maxChunkZ = (z + footprintZ - 1) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    return false;
                }
            }
        }

        int sampleStep = 3;
        int totalSamples = 0;
        int badSamples = 0;

        for (int sx = x; sx < x + footprintX; sx += sampleStep) {
            for (int sz = z; sz < z + footprintZ; sz += sampleStep) {
                totalSamples++;
                int surfaceY = level.getHeight(Heightmap.Types.WORLD_SURFACE, sx, sz) - 1;

                BlockPos surfacePos = new BlockPos(sx, surfaceY, sz);
                BlockState surfaceState = level.getBlockState(surfacePos);

                if (!context.blacklist().isEmpty()) {
                    for (int dy = 0; dy >= -3; dy--) {
                        if (context.blacklist().contains(
                                level.getBlockState(surfacePos.offset(0, dy, 0)).getBlock())) {
                            return false;
                        }
                    }
                }

                if (!surfaceState.getFluidState().isEmpty() ||
                        surfaceState.getBlock() == net.minecraft.world.level.block.Blocks.ICE ||
                        surfaceState.getBlock() == net.minecraft.world.level.block.Blocks.PACKED_ICE ||
                        surfaceState.getBlock() == net.minecraft.world.level.block.Blocks.BLUE_ICE) {
                    badSamples++;
                    continue;
                }

                if (!isFarmSurfaceSupported(level, surfacePos)) {
                    badSamples++;
                }
            }
        }

        if (totalSamples > 0 && badSamples * 5 > totalSamples * 2) {
            return false;
        }

        // Check overlap with individual building pieces only (NOT the overall village BB).
        // Path pieces are excluded: farms are allowed to be adjacent to/near paths.
        BoundingBox farmBB = new BoundingBox(x, 0, z, x + footprintX - 1, 255, z + footprintZ - 1);
        for (BoundingBox pieceBB : buildingPieceBoxes) {
            if (farmBB.intersects(pieceBB)) {
                return false;
            }
        }

        // The bank is placed before farms. Keep both its footprint and the entrance
        // approach clear so an outskirt farm cannot obstruct the door or overlap it.
        if (overlapsBankExclusion(x, z, footprintX, footprintZ, context)) {
            return false;
        }

        // Check overlap with non-village generated structures
        if (overlapsNonVillageStructure(x, z, footprintX, footprintZ, context)) {
            return false;
        }

        // Reads every column, so it runs after the cheaper rejections.
        return isGroundLevelEnough(level, x, z, footprintX, footprintZ, limits);
    }

    /**
     * Whether a farm can be leveled here: the footprint is not too uneven and no ground
     * beside it stands too high above the platform to be graded into a slope.
     */
    public static boolean isGroundLevelEnough(VillageTerrain level, int x, int z,
                                              int footprintX, int footprintZ) {
        return isGroundLevelEnough(level, x, z, footprintX, footprintZ, Limits.NORMAL);
    }

    private static boolean isGroundLevelEnough(VillageTerrain level, int x, int z,
                                               int footprintX, int footprintZ, Limits limits) {
        int[] heights = new int[footprintX * footprintZ];
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (int dx = 0; dx < footprintX; dx++) {
            for (int dz = 0; dz < footprintZ; dz++) {
                int height = groundHeight(level, x + dx, z + dz);
                heights[dx * footprintZ + dz] = height;
                minY = Math.min(minY, height);
                maxY = Math.max(maxY, height);
                if (maxY - minY > limits.relief()) {
                    return false;
                }
            }
        }

        int wallY = FarmSiteLeveling.platformY(heights) + limits.wall();
        for (int sx = x - WALL_CHECK_MARGIN; sx < x + footprintX + WALL_CHECK_MARGIN; sx++) {
            for (int sz = z - WALL_CHECK_MARGIN; sz < z + footprintZ + WALL_CHECK_MARGIN; sz++) {
                if (sx >= x && sx < x + footprintX && sz >= z && sz < z + footprintZ) {
                    continue;
                }
                if (level.hasChunk(sx >> 4, sz >> 4) && groundHeight(level, sx, sz) > wallY) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The y of the top ground or fluid block of a column. Trees and plants are not
     * ground: a farm leveled to them would sit in the air. The downward scan stays
     * inside the block window a terrain snapshot captures.
     */
    static int groundHeight(VillageTerrain level, int x, int z) {
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int depth = 0; depth <= MAX_TREE_SCAN; depth++) {
            BlockState state = level.getBlockState(pos.set(x, top - depth, z));
            if (!state.getFluidState().isEmpty()
                    || !(state.canBeReplaced() || state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES))) {
                return top - depth;
            }
        }
        return top;
    }

    // Structure overlap checks

    private boolean overlapsNonVillageStructure(int x, int z, int footprintX, int footprintZ,
                                                VillageSpatialCache context) {
        BoundingBox farmBB = new BoundingBox(x, Integer.MIN_VALUE / 2, z,
                x + footprintX - 1, Integer.MAX_VALUE / 2, z + footprintZ - 1);

        for (BoundingBox pieceBB : context.nonVillagePieceBoxes()) {
            if (farmBB.intersects(pieceBB)) {
                return true;
            }
        }
        return false;
    }

    private boolean overlapsBankExclusion(int x, int z, int footprintX, int footprintZ,
                                          VillageSpatialCache context) {
        BoundingBox farmBB = new BoundingBox(x, Integer.MIN_VALUE / 2, z,
                x + footprintX - 1, Integer.MAX_VALUE / 2, z + footprintZ - 1);
        for (BoundingBox bankBox : context.bankExclusionBoxes()) {
            if (farmBB.intersects(bankBox)) {
                return true;
            }
        }
        return false;
    }

    private boolean overlapsPipelineReservation(int x, int z, int footprintX, int footprintZ,
                                                VillageSpatialCache context) {
        BoundingBox farmBB = new BoundingBox(x, Integer.MIN_VALUE / 2, z,
                x + footprintX - 1, Integer.MAX_VALUE / 2, z + footprintZ - 1);
        for (BoundingBox reserved : context.pipelineBuildingReservations) {
            if (farmBB.intersects(reserved)) {
                return true;
            }
        }
        for (int sx = x; sx < x + footprintX; sx++) {
            for (int sz = z; sz < z + footprintZ; sz++) {
                long key = ((long) sx << 32) ^ (sz & 0xFFFFFFFFL);
                if (context.pipelinePathReservations.contains(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns the bank building plus an eight-block no-farm apron on every side.
     * The template is unrotated today, but protecting the full perimeter avoids
     * coupling farm safety to a specific door orientation.
     */
    private List<BoundingBox> collectBankExclusionBoxes(ServerLevel level, BlockPos villageCenter) {
        VillageRecord village = VillageRegistryData.get(level).getVillageFor(villageCenter);
        if (village == null) {
            return List.of();
        }
        BlockPos managerPos = VillageRegistryData.get(level).getVMPos(village.getVillageId());
        if (managerPos == null
                || !(level.getBlockEntity(managerPos) instanceof VillageManagerBlockEntity manager)
                || manager.getBankPos() == null) {
            return List.of();
        }

        BlockPos bankPos = manager.getBankPos();
        // Bank building: X [-7, +6], Z [-5, +8] from the bank block. Reserve an
        // eight-block apron around all four sides, including the doorway approach.
        return List.of(new BoundingBox(
                bankPos.getX() - 15, Integer.MIN_VALUE / 2, bankPos.getZ() - 13,
                bankPos.getX() + 14, Integer.MAX_VALUE / 2, bankPos.getZ() + 16
        ));
    }

    private List<BoundingBox> collectVillageBuildingPieceBoxes(ServerLevel level,
                                                         int minCX, int maxCX,
                                                         int minCZ, int maxCZ,
                                                         List<StructurePiece> fallbackPieces) {
        Registry<Structure> structureRegistry =
                com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat.get(
                        level.registryAccess(), Registries.STRUCTURE);
        List<BoundingBox> boxes = new ArrayList<>();
        Set<Long> visitedStarts = new HashSet<>();

        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    continue;
                }
                ChunkAccess chunk = level.getChunk(cx, cz);

                for (Map.Entry<Structure, StructureStart> entry : chunk.getAllStarts().entrySet()) {
                    if (!entry.getValue().isValid()) continue;
                    ResourceLocation id = structureRegistry.getKey(entry.getKey());
                    if (id == null || !isVillageStructure(id)) continue;

                    for (StructurePiece piece : entry.getValue().getPieces()) {
                        if (!isPathPiece(piece)) {
                            boxes.add(piece.getBoundingBox());
                        }
                    }
                }

                for (Map.Entry<Structure, LongSet> entry : chunk.getAllReferences().entrySet()) {
                    ResourceLocation id = structureRegistry.getKey(entry.getKey());
                    if (id == null || !isVillageStructure(id)) continue;

                    for (long startChunkLong : entry.getValue()) {
                        if (!visitedStarts.add(startChunkLong)) {
                            continue;
                        }

                        int startCX = ChunkPos.getX(startChunkLong);
                        int startCZ = ChunkPos.getZ(startChunkLong);
                        if (!level.hasChunk(startCX, startCZ)) {
                            continue;
                        }

                        ChunkAccess startChunk = level.getChunk(startCX, startCZ);
                        StructureStart start = startChunk.getStartForStructure(entry.getKey());
                        if (start == null || !start.isValid()) continue;

                        for (StructurePiece piece : start.getPieces()) {
                            if (!isPathPiece(piece)) {
                                boxes.add(piece.getBoundingBox());
                            }
                        }
                    }
                }
            }
        }

        if (boxes.isEmpty()) {
            for (StructurePiece piece : fallbackPieces) {
                if (!isPathPiece(piece)) {
                    boxes.add(piece.getBoundingBox());
                }
            }
        }

        return boxes;
    }

    private Map<FarmTemplate, TemplateDetails> buildTemplateDetails(List<FarmTemplate> farmTemplates,
                                                                     StructureTemplateManager templateManager) {
        Map<FarmTemplate, TemplateDetails> details = new HashMap<>();
        for (FarmTemplate template : farmTemplates) {
            Optional<StructureTemplate> structureTemplate = templateManager.get(template.nbtLocation());
            if (structureTemplate.isEmpty()) {
                continue;
            }
            net.minecraft.core.Vec3i rawSize = structureTemplate.get().getSize();
            details.put(template, new TemplateDetails(template, rawSize.getX(), rawSize.getZ()));
        }
        return details;
    }

    private StructureBoxSets collectStructurePieceBoxes(ServerLevel level,
                                                         int minCX, int maxCX,
                                                         int minCZ, int maxCZ) {
        Registry<Structure> structureRegistry =
                com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat.get(
                        level.registryAccess(), Registries.STRUCTURE);
        List<BoundingBox> villageBuildings = new ArrayList<>();
        List<BoundingBox> nonVillagePieces = new ArrayList<>();
        Set<StructureStart> visitedStarts = Collections.newSetFromMap(new IdentityHashMap<>());

        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    continue;
                }
                ChunkAccess chunk = level.getChunk(cx, cz);

                for (Map.Entry<Structure, StructureStart> entry : chunk.getAllStarts().entrySet()) {
                    collectStructureStart(entry.getKey(), entry.getValue(), structureRegistry,
                            visitedStarts, villageBuildings, nonVillagePieces);
                }

                for (Map.Entry<Structure, LongSet> entry : chunk.getAllReferences().entrySet()) {
                    for (long startChunkLong : entry.getValue()) {
                        int startCX = ChunkPos.getX(startChunkLong);
                        int startCZ = ChunkPos.getZ(startChunkLong);
                        if (!level.hasChunk(startCX, startCZ)) {
                            continue;
                        }
                        StructureStart start = level.getChunk(startCX, startCZ)
                                .getStartForStructure(entry.getKey());
                        collectStructureStart(entry.getKey(), start, structureRegistry,
                                visitedStarts, villageBuildings, nonVillagePieces);
                    }
                }
            }
        }
        return new StructureBoxSets(villageBuildings, nonVillagePieces);
    }

    private void collectStructureStart(Structure structure, StructureStart start,
                                       Registry<Structure> structureRegistry,
                                       Set<StructureStart> visitedStarts,
                                       List<BoundingBox> villageBuildings,
                                       List<BoundingBox> nonVillagePieces) {
        if (start == null || !start.isValid() || !visitedStarts.add(start)) {
            return;
        }
        ResourceLocation id = structureRegistry.getKey(structure);
        if (id != null && isVillageStructure(id)) {
            for (StructurePiece piece : start.getPieces()) {
                if (!isPathPiece(piece)) {
                    villageBuildings.add(piece.getBoundingBox());
                }
            }
            return;
        }
        for (StructurePiece piece : start.getPieces()) {
            nonVillagePieces.add(piece.getBoundingBox());
        }
    }

    private List<BoundingBox> collectNonVillagePieceBoxes(ServerLevel level,
                                                          int minCX, int maxCX,
                                                          int minCZ, int maxCZ) {
        Registry<Structure> structureRegistry =
                com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat.get(
                        level.registryAccess(), Registries.STRUCTURE);
        List<BoundingBox> boxes = new ArrayList<>();
        Set<Long> visitedStarts = new HashSet<>();

        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    continue;
                }
                ChunkAccess chunk = level.getChunk(cx, cz);

                for (Map.Entry<Structure, StructureStart> entry : chunk.getAllStarts().entrySet()) {
                    if (!entry.getValue().isValid()) continue;
                    ResourceLocation id = structureRegistry.getKey(entry.getKey());
                    if (id != null && isVillageStructure(id)) continue;

                    for (StructurePiece piece : entry.getValue().getPieces()) {
                        boxes.add(piece.getBoundingBox());
                    }
                }

                for (Map.Entry<Structure, LongSet> entry : chunk.getAllReferences().entrySet()) {
                    ResourceLocation id = structureRegistry.getKey(entry.getKey());
                    if (id != null && isVillageStructure(id)) continue;

                    for (long startChunkLong : entry.getValue()) {
                        if (!visitedStarts.add(startChunkLong)) {
                            continue;
                        }

                        int startCX = ChunkPos.getX(startChunkLong);
                        int startCZ = ChunkPos.getZ(startChunkLong);
                        if (!level.hasChunk(startCX, startCZ)) {
                            continue;
                        }

                        ChunkAccess startChunk = level.getChunk(startCX, startCZ);
                        StructureStart start = startChunk.getStartForStructure(entry.getKey());
                        if (start == null || !start.isValid()) continue;

                        for (StructurePiece piece : start.getPieces()) {
                            boxes.add(piece.getBoundingBox());
                        }
                    }
                }
            }
        }

        return boxes;
    }

    private static boolean isVillageStructure(ResourceLocation id) {
        return id.getNamespace().equals("minecraft") && id.getPath().startsWith("village_");
    }

    private Set<Block> resolveBlockBlacklist() {
        Set<Block> blocks = new HashSet<>();
        for (String blockId : Config.outskirtFarmsBlockBlacklist.get()) {
            ResourceLocation rl = ResourceLocation.tryParse(blockId);
            if (rl != null) {
                BuiltInRegistries.BLOCK.getOptional(rl).ifPresent(blocks::add);
            }
        }
        return blocks;
    }

    // Utilities

    private record CandidatePosition(int x, int z, int pathDistance) {
    }

    private record CandidateSite(int x, int z, double angle,
                                 FarmTemplate template, Rotation rotation,
                                 int footprintX, int footprintZ,
                                 int pathDistance) {
    }
}

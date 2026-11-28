package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.util.LoadedChunkComposition;
import com.orangevillager61.emeraldcapitalism.world.forestry.TreeSearchPlan;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Finds bounded, harvestable tree snapshots for a lumberjack goal. */
final class LumberjackTreeScanner {

    static final int INITIAL_SEARCH_RANGE = 24;
    static final int MAX_SEARCH_RANGE = 72;
    static final int SEARCH_RANGE_INCREMENT = 24;
    private static final int VERTICAL_SEARCH_RANGE = 16;
    /** Height searched either side of a finished tree for the next one in its chunk. */
    private static final int CHUNK_VERTICAL_RANGE = 8;
    private static final int HOME_PROTECTION_HORIZONTAL_RADIUS = 8;
    private static final int HOME_PROTECTION_VERTICAL_RADIUS = 6;
    private static final int JOB_SITE_PROTECTION_HORIZONTAL_RADIUS = 14;
    private static final int JOB_SITE_PROTECTION_VERTICAL_RADIUS = 8;
    private static final TagKey<Structure> VILLAGE_STRUCTURE_TAG = TagKey.create(
            Registries.STRUCTURE,
            ResourceLocation.fromNamespaceAndPath("minecraft", "village"));
    private static final int MIN_LOGS = 3;
    private static final int MIN_LEAVES = 4;
    private static final int MAX_LOGS = 96;
    private static final int MAX_LEAVES = 160;
    private static final int SPOT_TREE_RADIUS = 4;
    private static final int CANOPY_HORIZONTAL_PADDING = 4;
    private static final int CANOPY_VERTICAL_PADDING = 4;
    private static final int MAX_SCAN_POSITIONS_PER_SERVER_TICK = 8192;
    private static final int MAX_SCAN_POSITIONS_PER_SLICE = 4096;
    private static final int SEARCH_ORIGIN_RESTART_DISTANCE_SQ = 256;
    private static final Map<ServerLevel, ScanBudget> SCAN_BUDGETS = new WeakHashMap<>();

    private final Villager villager;
    @Nullable
    private ServerLevel activeSearchLevel;
    @Nullable
    private BlockPos activeSearchOrigin;
    @Nullable
    private LoadedChunkComposition activeComposition;
    private Set<BlockPos> examinedLogs = Set.of();
    private List<TreeSnapshot> candidates = List.of();
    private int activeSearchRange = -1;
    private int searchIndex;
    private boolean searchComplete;

    LumberjackTreeScanner(Villager villager) {
        this.villager = villager;
    }

    @Nullable
    TreeSnapshot findNearestTree(ServerLevel level) {
        return findCandidateTrees(level, INITIAL_SEARCH_RANGE).stream().findFirst().orElse(null);
    }

    /** True if the next {@link #findCandidateTrees} call starts a search instead of resuming one. */
    boolean startsNewSearch(ServerLevel level, int requestedSearchRange) {
        return activeSearchLevel != level
                || activeSearchOrigin == null
                || activeSearchOrigin.distSqr(villager.blockPosition()) > SEARCH_ORIGIN_RESTART_DISTANCE_SQ
                || activeSearchRange != clampSearchRange(requestedSearchRange)
                || activeComposition == null;
    }

    private static int clampSearchRange(int requestedSearchRange) {
        return Math.max(INITIAL_SEARCH_RANGE, Math.min(MAX_SEARCH_RANGE, requestedSearchRange));
    }

    List<TreeSnapshot> findCandidateTrees(ServerLevel level, int requestedSearchRange) {
        if (startsNewSearch(level, requestedSearchRange)) {
            beginSearch(level, villager.blockPosition(), clampSearchRange(requestedSearchRange));
        }

        if (!searchComplete) {
            int positionsToCheck = claimScanBudget(level, MAX_SCAN_POSITIONS_PER_SLICE);
            BlockPos searchOrigin = activeSearchOrigin;
            LoadedChunkComposition composition = activeComposition;
            int side = activeSearchRange * 2 + 1;
            int verticalSpan = VERTICAL_SEARCH_RANGE * 2 + 1;
            int positionsPerX = side * verticalSpan;
            int totalPositions = side * positionsPerX;
            BlockPos.MutableBlockPos candidate = new BlockPos.MutableBlockPos();

            while (positionsToCheck-- > 0 && searchIndex < totalPositions) {
                int index = searchIndex++;
                int xOffset = index / positionsPerX - activeSearchRange;
                int zOffset = (index / verticalSpan) % side - activeSearchRange;
                int yOffset = index % verticalSpan - VERTICAL_SEARCH_RANGE;
                candidate.set(searchOrigin.getX() + xOffset,
                        searchOrigin.getY() + yOffset,
                        searchOrigin.getZ() + zOffset);
                if (!composition.mayContain(candidate)) {
                    searchIndex += TreeSearchPlan.positionsLeftInSection(
                            candidate.getY(), VERTICAL_SEARCH_RANGE - yOffset);
                    continue;
                }
                BlockState candidateState = composition.getBlockStateIfLoaded(candidate);
                if (!isLumberjackLog(candidateState)) {
                    continue;
                }

                BlockPos immutableCandidate = candidate.immutable();
                if (examinedLogs.contains(immutableCandidate)) {
                    continue;
                }
                if (LumberjackTreeClaims.isLogClaimedByOther(
                        level, villager.getUUID(), immutableCandidate)) {
                    continue;
                }

                double distanceSq = searchOrigin.distSqr(immutableCandidate);
                if (distanceSq > (double) activeSearchRange * activeSearchRange) {
                    continue;
                }

                TreeSnapshot found = scanTree(level, immutableCandidate, examinedLogs);
                if (found != null && !LumberjackTreeClaims.isClaimedByOther(
                        level, villager.getUUID(), found.logs())) {
                    candidates.add(found);
                }
            }
            searchComplete = searchIndex >= totalPositions;
        }

        if (searchComplete) {
            BlockPos sortOrigin = activeSearchOrigin;
            candidates.sort(Comparator.comparingDouble(tree -> sortOrigin.distSqr(tree.base())));
        }
        return List.copyOf(candidates);
    }

    /**
     * The trees of one chunk, nearest to {@code origin} first, found in a single pass. Sections
     * without logs are skipped, and the pass stops early if this tick's scan budget runs out.
     */
    List<TreeSnapshot> findTreesInChunk(ServerLevel level, BlockPos origin) {
        int minX = origin.getX() & ~15;
        int minZ = origin.getZ() & ~15;
        int minY = origin.getY() - CHUNK_VERTICAL_RANGE;
        int maxY = origin.getY() + CHUNK_VERTICAL_RANGE;
        LoadedChunkComposition composition = LoadedChunkComposition.find(
                level, minX, minX + 15, minY, maxY, minZ, minZ + 15, this::isLumberjackLog);
        if (composition.isEmpty()) {
            return List.of();
        }
        LumberjackTreeClaims.prune(level);
        Set<BlockPos> examined = new HashSet<>();
        List<TreeSnapshot> found = new ArrayList<>();
        BlockPos.MutableBlockPos candidate = new BlockPos.MutableBlockPos();
        int budget = claimScanBudget(level, 16 * 16 * (CHUNK_VERTICAL_RANGE * 2 + 1));
        for (int x = minX; x <= minX + 15; x++) {
            for (int z = minZ; z <= minZ + 15; z++) {
                for (int y = minY; y <= maxY; y++) {
                    candidate.set(x, y, z);
                    if (!composition.mayContain(candidate)) {
                        continue;
                    }
                    if (budget-- <= 0) {
                        return sortedByDistance(found, origin);
                    }
                    if (!isLumberjackLog(composition.getBlockStateIfLoaded(candidate))
                            || examined.contains(candidate)) {
                        continue;
                    }
                    TreeSnapshot tree = scanTree(level, candidate.immutable(), examined);
                    if (tree != null) {
                        found.add(tree);
                    }
                }
            }
        }
        return sortedByDistance(found, origin);
    }

    private static List<TreeSnapshot> sortedByDistance(List<TreeSnapshot> trees, BlockPos origin) {
        trees.sort(Comparator.comparingDouble(tree -> origin.distSqr(tree.base())));
        return trees;
    }

    boolean isSearchComplete() {
        return searchComplete;
    }

    void resetSearch() {
        activeSearchLevel = null;
        activeSearchOrigin = null;
        activeComposition = null;
        examinedLogs = Set.of();
        candidates = List.of();
        activeSearchRange = -1;
        searchIndex = 0;
        searchComplete = false;
    }

    private void beginSearch(ServerLevel level, BlockPos origin, int searchRange) {
        // Remove disconnected/dead lumberjacks once for the whole search. The
        // old implementation performed this cleanup for every candidate tree.
        LumberjackTreeClaims.prune(level);
        activeSearchLevel = level;
        activeSearchOrigin = origin.immutable();
        activeSearchRange = searchRange;
        activeComposition = LoadedChunkComposition.find(
                level,
                origin.getX() - searchRange, origin.getX() + searchRange,
                origin.getY() - VERTICAL_SEARCH_RANGE, origin.getY() + VERTICAL_SEARCH_RANGE,
                origin.getZ() - searchRange, origin.getZ() + searchRange,
                this::isLumberjackLog);
        examinedLogs = new HashSet<>();
        candidates = new ArrayList<>();
        searchIndex = 0;
        searchComplete = activeComposition.isEmpty();
    }

    static int claimScanBudget(ServerLevel level, int requested) {
        ScanBudget budget = SCAN_BUDGETS.computeIfAbsent(level, ignored -> new ScanBudget());
        long gameTime = level.getGameTime();
        if (budget.gameTime != gameTime) {
            budget.gameTime = gameTime;
            budget.remaining = MAX_SCAN_POSITIONS_PER_SERVER_TICK;
        }
        int granted = Math.min(requested, budget.remaining);
        budget.remaining -= granted;
        return granted;
    }

    private static final class ScanBudget {
        private long gameTime = Long.MIN_VALUE;
        private int remaining;
    }

    @Nullable
    TreeSnapshot findCandidateTreeAt(ServerLevel level, BlockPos seed) {
        return findCandidateTreeAt(level, seed, new HashSet<>());
    }

    @Nullable
    TreeSnapshot findCandidateTreeAt(ServerLevel level, BlockPos seed, Set<BlockPos> examinedLogs) {
        BlockState state = getLoadedBlockState(level, seed);
        if (!isLumberjackLog(state)) {
            return null;
        }
        BlockPos immutableSeed = seed.immutable();
        if (examinedLogs.contains(immutableSeed)) {
            return null;
        }
        return scanTree(level, immutableSeed, examinedLogs);
    }

    boolean isNaturalLeaf(BlockState state) {
        return state != null && state.is(BlockTags.LEAVES)
                && (!state.hasProperty(LeavesBlock.PERSISTENT)
                || !state.getValue(LeavesBlock.PERSISTENT));
    }

    boolean isLumberjackLog(BlockState state) {
        return state != null && state.is(BlockTags.LOGS) && !isCherryLog(state);
    }

    @Nullable
    private TreeSnapshot scanTree(ServerLevel level, BlockPos seed, Set<BlockPos> examinedLogs) {
        VillageRegistryData registry = VillageRegistryData.get(level);
        Set<BlockPos> logs = connectedTreeLogs(level, registry, seed);
        examinedLogs.addAll(logs);
        // The size check comes first: it is free, and the checks below look up every log.
        if (logs.size() < MIN_LOGS || logs.size() >= MAX_LOGS) {
            return null;
        }
        // A torch on the trunk marks a tree to keep. The plains village center tree generates with
        // one on each side, and a player can keep any other tree the same way.
        if (logs.stream().anyMatch(pos -> hasAttachedTorch(level, pos))) {
            return null;
        }
        BlockPos base = logs.stream()
                .filter(pos -> {
                    BlockPos below = pos.below();
                    BlockState belowState = getLoadedBlockState(level, below);
                    return belowState != null && belowState.isFaceSturdy(level, below, Direction.UP);
                })
                .min(Comparator.comparingInt(BlockPos::getY))
                .orElse(null);
        if (base == null) {
            return null;
        }
        LumberjackTerritory territory = LumberjackTerritory.of(level, villager);
        if (!logs.stream().allMatch(territory::allows)) {
            return null;
        }
        // A tree on a recorded spot may be cut near buildings, provided it keeps a tree's width:
        // anything wider has joined logs that did not grow there.
        boolean grownOnSpot = registry.isSaplingSpot(base)
                && logs.stream().allMatch(pos -> Math.abs(pos.getX() - base.getX()) <= SPOT_TREE_RADIUS
                && Math.abs(pos.getZ() - base.getZ()) <= SPOT_TREE_RADIUS);
        if (!grownOnSpot && logs.stream().anyMatch(pos -> isProtectedBuildingLog(level, pos))) {
            return null;
        }
        if (logs.stream().anyMatch(pos -> {
            BlockState state = getLoadedBlockState(level, pos);
            return state == null || isCherryLog(state);
        })) {
            return null;
        }

        Item sapling = null;
        for (BlockPos log : logs) {
            BlockState logState = getLoadedBlockState(level, log);
            if (logState == null) {
                return null;
            }
            Item logSapling = saplingForLog(logState.getBlock());
            if (logSapling == null) {
                return null;
            }
            if (sapling == null) {
                sapling = logSapling;
            } else if (sapling != logSapling) {
                return null;
            }
        }

        Set<BlockPos> directLeaves = new HashSet<>();
        for (BlockPos log : logs) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        BlockPos adjacent = log.offset(dx, dy, dz);
                        BlockState adjacentState = getLoadedBlockState(level, adjacent);
                        if (adjacentState != null && isNaturalLeaf(adjacentState)) {
                            directLeaves.add(adjacent.immutable());
                        }
                    }
                }
            }
        }
        if (directLeaves.isEmpty()) {
            return null;
        }

        BlockBounds logBounds = BlockBounds.around(logs);
        Set<BlockPos> leaves = connectedCanopy(level, directLeaves, logBounds, MAX_LEAVES);
        // Neighbouring farm trees share one canopy, so a spot tree may reach the leaf limit.
        if (leaves.size() < MIN_LEAVES || (!grownOnSpot && leaves.size() >= MAX_LEAVES)) {
            return null;
        }

        int verticalTrunkHeight = 1;
        while (logs.contains(base.above(verticalTrunkHeight))) {
            verticalTrunkHeight++;
        }
        if (verticalTrunkHeight < 2
                || directLeaves.stream().noneMatch(leaf -> leaf.getY() >= base.getY() + 1)) {
            return null;
        }

        List<BlockPos> orderedLogs = new ArrayList<>(logs);
        orderedLogs.sort(Comparator.<BlockPos>comparingLong(pos -> pos.getY())
                .thenComparingLong(pos -> pos.getX())
                .thenComparingLong(pos -> pos.getZ()));
        return new TreeSnapshot(orderedLogs, leaves, base.immutable(), sapling);
    }

    /** True for a wall torch hung on this log, or a torch standing on top of it. */
    private boolean hasAttachedTorch(ServerLevel level, BlockPos log) {
        BlockState above = getLoadedBlockState(level, log.above());
        if (above != null && above.getBlock() instanceof BaseTorchBlock
                && !above.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return true;
        }
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockState beside = getLoadedBlockState(level, log.relative(side));
            if (beside != null && beside.getBlock() instanceof BaseTorchBlock
                    && beside.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    && beside.getValue(BlockStateProperties.HORIZONTAL_FACING) == side) {
                return true;
            }
        }
        return false;
    }

    /**
     * Village structure pieces are authoritative for generated houses. The home
     * and job-site bounds cover custom/player-built housing that has no structure
     * metadata, including the custom lumbermill template.
     */
    private boolean isProtectedBuildingLog(ServerLevel level, BlockPos pos) {
        StructureStart villageStructure = level.structureManager()
                .getStructureWithPieceAt(pos, VILLAGE_STRUCTURE_TAG);
        if (villageStructure != null && villageStructure.isValid()) {
            return true;
        }
        return isNearMemory(level, pos, MemoryModuleType.HOME,
                HOME_PROTECTION_HORIZONTAL_RADIUS, HOME_PROTECTION_VERTICAL_RADIUS)
                || isNearMemory(level, pos, MemoryModuleType.JOB_SITE,
                JOB_SITE_PROTECTION_HORIZONTAL_RADIUS, JOB_SITE_PROTECTION_VERTICAL_RADIUS);
    }

    private boolean isNearMemory(ServerLevel level, BlockPos pos,
                                 MemoryModuleType<GlobalPos> memoryType,
                                 int horizontalRadius, int verticalRadius) {
        return villager.getBrain().getMemory(memoryType)
                .filter(globalPos -> globalPos.dimension().equals(level.dimension()))
                .map(GlobalPos::pos)
                .stream()
                .anyMatch(anchor -> Math.abs(pos.getX() - anchor.getX()) <= horizontalRadius
                        && Math.abs(pos.getY() - anchor.getY()) <= verticalRadius
                        && Math.abs(pos.getZ() - anchor.getZ()) <= horizontalRadius);
    }

    /**
     * Logs connected to the seed by a face, or by an edge or corner to a branch of the same log.
     * A lumbermill's own logs are never part of a tree.
     */
    private Set<BlockPos> connectedTreeLogs(ServerLevel level, VillageRegistryData registry, BlockPos seed) {
        Set<BlockPos> found = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        BlockState seedState = getLoadedBlockState(level, seed);
        if (seedState != null && seedState.is(BlockTags.LOGS) && !registry.isLumbermillLog(seed)) {
            found.add(seed.immutable());
            queue.add(seed.immutable());
        }

        while (!queue.isEmpty() && found.size() < MAX_LOGS) {
            BlockPos current = queue.removeFirst();
            BlockState currentState = getLoadedBlockState(level, current);
            for (int dx = -1; dx <= 1 && found.size() < MAX_LOGS; dx++) {
                for (int dy = -1; dy <= 1 && found.size() < MAX_LOGS; dy++) {
                    for (int dz = -1; dz <= 1 && found.size() < MAX_LOGS; dz++) {
                        BlockPos next = current.offset(dx, dy, dz);
                        if (found.contains(next)) {
                            continue;
                        }
                        BlockState nextState = getLoadedBlockState(level, next);
                        if (nextState == null || !nextState.is(BlockTags.LOGS)
                                || registry.isLumbermillLog(next)) {
                            continue;
                        }
                        boolean sharesFace = Math.abs(dx) + Math.abs(dy) + Math.abs(dz) == 1;
                        if (!sharesFace && (currentState == null || !nextState.is(currentState.getBlock())
                                || standsOnGround(level, next, nextState.getBlock()))) {
                            continue;
                        }
                        found.add(next);
                        queue.addLast(next);
                    }
                }
            }
        }
        return found;
    }

    /**
     * True if the column of this log reaches down to solid ground, which makes a diagonal
     * neighbour another trunk and not a branch. An unloaded block counts as ground.
     */
    private boolean standsOnGround(ServerLevel level, BlockPos log, Block block) {
        BlockPos.MutableBlockPos below = log.mutable().move(Direction.DOWN);
        BlockState state = getLoadedBlockState(level, below);
        for (int depth = 0; depth < MAX_LOGS && state != null && state.is(block); depth++) {
            state = getLoadedBlockState(level, below.move(Direction.DOWN));
        }
        return state == null || state.isFaceSturdy(level, below, Direction.UP);
    }

    private Set<BlockPos> connectedCanopy(ServerLevel level, Set<BlockPos> seeds,
                                          BlockBounds logBounds, int limit) {
        Set<BlockPos> found = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        for (BlockPos seed : seeds) {
            BlockState seedState = getLoadedBlockState(level, seed);
            if (seedState != null && isNaturalLeaf(seedState)
                    && logBounds.contains(seed, CANOPY_HORIZONTAL_PADDING, CANOPY_VERTICAL_PADDING)
                    && found.add(seed.immutable())) {
                queue.add(seed.immutable());
            }
        }

        while (!queue.isEmpty() && found.size() < limit) {
            BlockPos current = queue.removeFirst();
            for (Direction direction : Direction.values()) {
                BlockPos next = current.relative(direction);
                BlockState nextState = getLoadedBlockState(level, next);
                if (nextState != null && isNaturalLeaf(nextState)
                        && logBounds.contains(next, CANOPY_HORIZONTAL_PADDING, CANOPY_VERTICAL_PADDING)
                        && found.add(next.immutable())) {
                    queue.addLast(next.immutable());
                    if (found.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return found;
    }

    @Nullable
    private BlockState getLoadedBlockState(ServerLevel level, BlockPos pos) {
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return null;
        }
        return level.getBlockState(pos);
    }

    private boolean isCherryLog(BlockState state) {
        return state.is(Blocks.CHERRY_LOG) || state.is(Blocks.STRIPPED_CHERRY_LOG);
    }

    @Nullable
    private Item saplingForLog(Block log) {
        if (log == Blocks.OAK_LOG) {
            return Items.OAK_SAPLING;
        }
        if (log == Blocks.SPRUCE_LOG) {
            return Items.SPRUCE_SAPLING;
        }
        if (log == Blocks.BIRCH_LOG) {
            return Items.BIRCH_SAPLING;
        }
        if (log == Blocks.JUNGLE_LOG) {
            return Items.JUNGLE_SAPLING;
        }
        if (log == Blocks.ACACIA_LOG) {
            return Items.ACACIA_SAPLING;
        }
        if (log == Blocks.DARK_OAK_LOG) {
            return Items.DARK_OAK_SAPLING;
        }
        if (log == Blocks.MANGROVE_LOG) {
            return Items.MANGROVE_PROPAGULE;
        }
        return null;
    }

    record TreeSnapshot(List<BlockPos> logs, Set<BlockPos> leaves, BlockPos base, Item sapling) {
    }

    private record BlockBounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {

        private static BlockBounds around(Set<BlockPos> positions) {
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (BlockPos pos : positions) {
                minX = Math.min(minX, pos.getX());
                maxX = Math.max(maxX, pos.getX());
                minY = Math.min(minY, pos.getY());
                maxY = Math.max(maxY, pos.getY());
                minZ = Math.min(minZ, pos.getZ());
                maxZ = Math.max(maxZ, pos.getZ());
            }
            return new BlockBounds(minX, maxX, minY, maxY, minZ, maxZ);
        }

        private boolean contains(BlockPos pos, int horizontalPadding, int verticalPadding) {
            return pos.getX() >= minX - horizontalPadding && pos.getX() <= maxX + horizontalPadding
                    && pos.getY() >= minY - verticalPadding && pos.getY() <= maxY + verticalPadding
                    && pos.getZ() >= minZ - horizontalPadding && pos.getZ() <= maxZ + horizontalPadding;
        }
    }
}

package com.orangevillager61.emeraldcapitalism.entity.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Divides a canopy shared between trunks when one of those trees is felled. */
final class LumberjackCanopy {

    /** The farthest a log keeps a leaf from decaying, counted in face-to-face leaf steps. */
    private static final int SUPPORT_DISTANCE = LeavesBlock.DECAY_DISTANCE - 1;

    private LumberjackCanopy() {
    }

    /**
     * The leaves of a felled tree that go with it. A leaf that another trunk supports from at least
     * as near stays: stripping it would leave that neighbour a bare trunk that no longer reads as a
     * tree. Every leaf on the way from such a trunk to a kept leaf is kept too, so none is left
     * without support.
     *
     * @param leaves the felled tree's canopy, which may run into its neighbours'
     * @param trunk the felled tree's logs, whether or not they are still standing
     */
    static List<BlockPos> leavesOf(ServerLevel level, Set<BlockPos> leaves, List<BlockPos> trunk) {
        Set<BlockPos> felled = new HashSet<>(trunk);
        // Any support for a canopy leaf lies within this many steps of the canopy.
        Set<BlockPos> region = new HashSet<>(distances(level, leaves, null, SUPPORT_DISTANCE).keySet());
        Set<BlockPos> besideTrunk = new HashSet<>();
        Set<BlockPos> besideOtherLog = new HashSet<>();
        for (BlockPos leaf : region) {
            for (Direction direction : Direction.values()) {
                BlockPos next = leaf.relative(direction);
                if (felled.contains(next)) {
                    besideTrunk.add(leaf);
                } else if (level.isLoaded(next) && level.getBlockState(next).is(BlockTags.LOGS)) {
                    besideOtherLog.add(leaf);
                }
            }
        }
        // A leaf touching a log is one step from it.
        Map<BlockPos, Integer> own = distances(level, besideTrunk, region, SUPPORT_DISTANCE - 1);
        Map<BlockPos, Integer> other = distances(level, besideOtherLog, region, SUPPORT_DISTANCE - 1);
        List<BlockPos> removed = new ArrayList<>();
        for (BlockPos leaf : leaves) {
            Integer support = other.get(leaf);
            if (support == null || support > own.getOrDefault(leaf, Integer.MAX_VALUE)) {
                removed.add(leaf);
            }
        }
        return removed;
    }

    /**
     * Breadth-first steps through natural leaves from the seeds, which are at zero. A non-null
     * region confines the walk to those positions.
     */
    private static Map<BlockPos, Integer> distances(ServerLevel level, Set<BlockPos> seeds,
                                                    Set<BlockPos> region, int limit) {
        Map<BlockPos, Integer> steps = new HashMap<>();
        List<BlockPos> frontier = new ArrayList<>();
        for (BlockPos seed : seeds) {
            if (isNaturalLeaf(level, seed)) {
                steps.put(seed, 0);
                frontier.add(seed);
            }
        }
        for (int step = 1; step <= limit && !frontier.isEmpty(); step++) {
            List<BlockPos> reached = new ArrayList<>();
            for (BlockPos current : frontier) {
                for (Direction direction : Direction.values()) {
                    BlockPos next = current.relative(direction);
                    if (!steps.containsKey(next)
                            && (region == null ? isNaturalLeaf(level, next) : region.contains(next))) {
                        steps.put(next, step);
                        reached.add(next);
                    }
                }
            }
            frontier = reached;
        }
        return steps;
    }

    private static boolean isNaturalLeaf(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return state.is(BlockTags.LEAVES)
                && (!state.hasProperty(LeavesBlock.PERSISTENT) || !state.getValue(LeavesBlock.PERSISTENT));
    }
}

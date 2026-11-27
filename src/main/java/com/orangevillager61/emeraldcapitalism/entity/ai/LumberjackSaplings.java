package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Looks up saved sapling spots for trees that have grown. */
final class LumberjackSaplings {

    private LumberjackSaplings() {
    }

    /**
     * Returns the loaded spots in range that now hold a log, nearest first, among the village's
     * own plantings and the lumbermill tree spots. A loaded spot holding neither its sapling nor
     * a log is dropped. The caller still runs the exact tree validator.
     */
    static List<BlockPos> findGrown(ServerLevel level, @Nullable VillageRecord village, BlockPos origin,
                                    int horizontalRange, int verticalRange) {
        VillageRegistryData data = VillageRegistryData.get(level);
        List<BlockPos> grown = new ArrayList<>();
        List<BlockPos> stale = new ArrayList<>();
        for (Map.Entry<BlockPos, ResourceLocation> spot : data.getSaplingSpots(village).entrySet()) {
            BlockPos position = spot.getKey();
            if (!isInRange(origin, position, horizontalRange, verticalRange)
                    || !level.hasChunk(position.getX() >> 4, position.getZ() >> 4)) {
                continue;
            }
            BlockState state = level.getBlockState(position);
            if (state.is(BlockTags.LOGS)) {
                grown.add(position);
            } else if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).equals(spot.getValue())) {
                stale.add(position);
            }
        }
        stale.forEach(data::forgetSaplingSpot);
        grown.sort(Comparator.comparingDouble(origin::distSqr));
        return grown;
    }

    private static boolean isInRange(BlockPos origin, BlockPos position,
                                     int horizontalRange, int verticalRange) {
        long dx = origin.getX() - position.getX();
        long dz = origin.getZ() - position.getZ();
        return dx * dx + dz * dz <= (long) horizontalRange * horizontalRange
                && Math.abs(origin.getY() - position.getY()) <= verticalRange;
    }
}

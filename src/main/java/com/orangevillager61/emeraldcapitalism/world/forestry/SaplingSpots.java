package com.orangevillager61.emeraldcapitalism.world.forestry;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A bounded, saved set of positions where trees are grown, with the sapling planted there.
 *
 * <p>A spot is a lookup hint and permits cutting what grows there near a building. It is never a
 * claim on the tree. An unknown sapling ID never matches a live block, so it is dropped on its
 * first lookup. The owner of the instance marks its saved data dirty after a change.
 */
public final class SaplingSpots {

    public static final int MAX_SPOTS = 4_096;

    private record Spot(BlockPos position, ResourceLocation sapling) {
        private static final Codec<Spot> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("position").forGetter(Spot::position),
                ResourceLocation.CODEC.fieldOf("sapling").forGetter(Spot::sapling)
        ).apply(instance, Spot::new));
    }

    public static final Codec<SaplingSpots> CODEC = Spot.CODEC.sizeLimitedListOf(MAX_SPOTS)
            .xmap(SaplingSpots::fromEntries, SaplingSpots::entries);

    private final Map<BlockPos, ResourceLocation> spots = new LinkedHashMap<>();

    private static SaplingSpots fromEntries(List<Spot> entries) {
        SaplingSpots result = new SaplingSpots();
        entries.forEach(spot -> result.put(spot.position(), spot.sapling()));
        return result;
    }

    private List<Spot> entries() {
        return spots.entrySet().stream().map(entry -> new Spot(entry.getKey(), entry.getValue())).toList();
    }

    public boolean put(BlockPos position, Block sapling) {
        return put(position, BuiltInRegistries.BLOCK.getKey(sapling));
    }

    /** Returns whether anything changed. A full set forgets its oldest spot for a new one. */
    private boolean put(BlockPos position, ResourceLocation sapling) {
        if (!spots.containsKey(position) && spots.size() >= MAX_SPOTS) {
            spots.remove(spots.keySet().iterator().next());
        }
        return !sapling.equals(spots.put(position.immutable(), sapling));
    }

    public void addAll(SaplingSpots other) {
        other.spots.forEach(this::put);
    }

    public boolean remove(BlockPos position) {
        return spots.remove(position) != null;
    }

    public boolean contains(BlockPos position) {
        return spots.containsKey(position);
    }

    /** Positions and the registry ID of the sapling planted at each. */
    public Map<BlockPos, ResourceLocation> view() {
        return Collections.unmodifiableMap(spots);
    }
}

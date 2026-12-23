package com.orangevillager61.emeraldcapitalism.village;

import com.orangevillager61.emeraldcapitalism.util.ModIds;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Set;

/** The vanilla farms in each village house pool and the mod farms that take their place. */
public final class FarmStructureCatalog {

    /**
     * Farms of one village type.
     *
     * @param village      village type as it appears in the pool path
     * @param vanillaFarms exact vanilla templates to replace, including abandoned-village variants
     * @param modFarms     mod templates that share the vanilla farms' weight evenly
     */
    public record VillageFarms(String village, Set<ResourceLocation> vanillaFarms,
                               List<ResourceLocation> modFarms) {}

    /**
     * Taiga and snowy villages are absent because they have no mod farms yet, so they keep
     * the vanilla ones. The mod's {@code plains_large_farm_1} is absent because at 20 blocks
     * long it cannot fit inside any plains street piece, which a village building must do.
     * Outskirt farms have no such limit and do use it.
     */
    public static final List<VillageFarms> REPLACED_FARMS = List.of(
            new VillageFarms("plains",
                    Set.of(vanilla("village/plains/houses/plains_large_farm_1"),
                            vanilla("village/plains/houses/plains_small_farm_1")),
                    List.of(ModIds.id("village/plains/houses/plains_large_farm_2"),
                            ModIds.id("village/plains/houses/plains_small_farm_1"))),
            new VillageFarms("desert",
                    Set.of(vanilla("village/desert/houses/desert_large_farm_1"),
                            vanilla("village/desert/houses/desert_farm_1"),
                            vanilla("village/desert/houses/desert_farm_2")),
                    List.of(ModIds.id("village/desert/houses/desert_farm_1"),
                            ModIds.id("village/desert/houses/desert_farm_2"))),
            new VillageFarms("savanna",
                    Set.of(vanilla("village/savanna/houses/savanna_large_farm_1"),
                            vanilla("village/savanna/houses/savanna_large_farm_2"),
                            vanilla("village/savanna/houses/savanna_small_farm"),
                            vanilla("village/savanna/zombie/houses/savanna_large_farm_2")),
                    List.of(ModIds.id("village/savanna/houses/savanna_large_farm_2"))));

    private FarmStructureCatalog() {
    }

    private static ResourceLocation vanilla(String path) {
        return ResourceLocation.withDefaultNamespace(path);
    }
}

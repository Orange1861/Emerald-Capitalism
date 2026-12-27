package com.orangevillager61.emeraldcapitalism.village;

import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Set;

/** The vanilla farms in each village house pool. */
public final class FarmStructureCatalog {

    /**
     * Farms of one village type.
     *
     * @param village      village type as it appears in the pool path
     * @param vanillaFarms exact vanilla templates, including abandoned-village variants
     */
    public record VillageFarms(String village, Set<ResourceLocation> vanillaFarms) {}

    public static final List<VillageFarms> VANILLA_FARMS = List.of(
            new VillageFarms("plains",
                    Set.of(vanilla("village/plains/houses/plains_large_farm_1"),
                            vanilla("village/plains/houses/plains_small_farm_1"))),
            new VillageFarms("desert",
                    Set.of(vanilla("village/desert/houses/desert_large_farm_1"),
                            vanilla("village/desert/houses/desert_farm_1"),
                            vanilla("village/desert/houses/desert_farm_2"))),
            new VillageFarms("savanna",
                    Set.of(vanilla("village/savanna/houses/savanna_large_farm_1"),
                            vanilla("village/savanna/houses/savanna_large_farm_2"),
                            vanilla("village/savanna/houses/savanna_small_farm"),
                            vanilla("village/savanna/zombie/houses/savanna_large_farm_2"))),
            new VillageFarms("taiga",
                    Set.of(vanilla("village/taiga/houses/taiga_large_farm_1"),
                            vanilla("village/taiga/houses/taiga_large_farm_2"),
                            vanilla("village/taiga/zombie/houses/taiga_large_farm_2"),
                            vanilla("village/taiga/houses/taiga_small_farm_1"))),
            new VillageFarms("snowy",
                    Set.of(vanilla("village/snowy/houses/snowy_farm_1"),
                            vanilla("village/snowy/houses/snowy_farm_2"))));

    private FarmStructureCatalog() {
    }

    private static ResourceLocation vanilla(String path) {
        return ResourceLocation.withDefaultNamespace(path);
    }
}

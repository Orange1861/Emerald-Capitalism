package com.orangevillager61.emeraldcapitalism.world.villagefarms;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.mixin.SinglePoolElementAccessor;
import com.orangevillager61.emeraldcapitalism.mixin.StructureTemplatePoolAccessor;
import com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat;
import com.orangevillager61.emeraldcapitalism.village.FarmStructureCatalog;
import com.orangevillager61.emeraldcapitalism.village.FarmStructureCatalog.VillageFarms;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

import java.util.List;

/**
 * Swaps vanilla farms for the mod's farms in the loaded village house pools.
 *
 * <p>Editing the loaded pools leaves every other entry alone, including those added by
 * datapacks and other mods; shipping a replacement pool file would discard them. Pools are
 * rebuilt from data for each server, so this must run once per server, before its levels load.</p>
 */
public final class VillageFarmPoolReplacer {
    private VillageFarmPoolReplacer() {
    }

    public static void replaceVanillaFarms(RegistryAccess registries) {
        Registry<StructureTemplatePool> pools = RegistryAccessCompat.get(registries, Registries.TEMPLATE_POOL);
        for (VillageFarms farms : FarmStructureCatalog.REPLACED_FARMS) {
            replaceIn(pools, "village/" + farms.village() + "/houses", farms);
            replaceIn(pools, "village/" + farms.village() + "/zombie/houses", farms);
        }
    }

    private static void replaceIn(Registry<StructureTemplatePool> pools, String path, VillageFarms farms) {
        StructureTemplatePool pool =
                RegistryAccessCompat.getValue(pools, ResourceLocation.withDefaultNamespace(path));
        // A datapack may remove the pool; the accessor is absent only while the mixin audit disables it.
        if (!((Object) pool instanceof StructureTemplatePoolAccessor accessor)) {
            EmeraldCapitalism.LOGGER.error("[ECAP] Could not edit village pool {}; its vanilla farms remain", path);
            return;
        }
        // The list holds one slot per point of weight, so replacing slots keeps the pool's odds.
        List<StructurePoolElement> slots = accessor.emeraldcapitalism$getTemplates();
        int replaced = 0;
        for (int i = 0; i < slots.size(); i++) {
            StructurePoolElement element = slots.get(i);
            if (!(element instanceof SinglePoolElementAccessor single)
                    || single.emeraldcapitalism$getTemplate().left()
                            .filter(farms.vanillaFarms()::contains).isEmpty()) {
                continue;
            }
            ResourceLocation modFarm = farms.modFarms().get(replaced % farms.modFarms().size());
            // Keep the slot's processors: they pick the biome's crops or age an abandoned village.
            slots.set(i, StructurePoolElement
                    .legacy(modFarm.toString(), single.emeraldcapitalism$getProcessors())
                    .apply(element.getProjection()));
            replaced++;
        }
        EmeraldCapitalism.LOGGER.debug("[ECAP] Replaced {} vanilla farm slots in village pool {}", replaced, path);
    }
}

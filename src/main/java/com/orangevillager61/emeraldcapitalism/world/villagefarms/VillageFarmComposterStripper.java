package com.orangevillager61.emeraldcapitalism.world.villagefarms;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.mixin.SinglePoolElementAccessor;
import com.orangevillager61.emeraldcapitalism.mixin.StructureTemplatePoolAccessor;
import com.orangevillager61.emeraldcapitalism.util.RegistryAccessCompat;
import com.orangevillager61.emeraldcapitalism.village.FarmStructureCatalog;
import com.orangevillager61.emeraldcapitalism.village.FarmStructureCatalog.VillageFarms;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Makes the vanilla farms in village house pools generate without their composters, so they
 * add crops while the mod's outskirt farms supply the farmers.
 *
 * <p>Only the farm entries are rebuilt, with one extra processor, so weights and every other
 * entry, including those added by datapacks and other mods, are left alone. Pools are rebuilt
 * from data for each server, so this must run once per server, before its levels load.</p>
 */
public final class VillageFarmComposterStripper {
    private VillageFarmComposterStripper() {
    }

    public static void stripComposters(RegistryAccess registries) {
        Registry<StructureTemplatePool> pools = RegistryAccessCompat.get(registries, Registries.TEMPLATE_POOL);
        for (VillageFarms farms : FarmStructureCatalog.VANILLA_FARMS) {
            stripIn(pools, "village/" + farms.village() + "/houses", farms);
            stripIn(pools, "village/" + farms.village() + "/zombie/houses", farms);
        }
    }

    private static void stripIn(Registry<StructureTemplatePool> pools, String path, VillageFarms farms) {
        StructureTemplatePool pool =
                RegistryAccessCompat.getValue(pools, ResourceLocation.withDefaultNamespace(path));
        // A datapack may remove the pool; the accessor is absent only while the mixin audit disables it.
        if (!((Object) pool instanceof StructureTemplatePoolAccessor accessor)) {
            EmeraldCapitalism.LOGGER.error("[ECAP] Could not edit village pool {}; its farms keep composters", path);
            return;
        }
        // The list holds the same element once per point of weight.
        List<StructurePoolElement> slots = accessor.emeraldcapitalism$getTemplates();
        Map<StructurePoolElement, StructurePoolElement> rebuilt = new IdentityHashMap<>();
        for (int i = 0; i < slots.size(); i++) {
            StructurePoolElement element = slots.get(i);
            if (element instanceof SinglePoolElementAccessor single
                    && single.emeraldcapitalism$getTemplate().left()
                            .filter(farms.vanillaFarms()::contains).isPresent()) {
                slots.set(i, rebuilt.computeIfAbsent(element,
                        ignored -> withoutComposter(single, element.getProjection())));
            }
        }
        EmeraldCapitalism.LOGGER.debug("[ECAP] Stripped composters from {} farms in village pool {}",
                rebuilt.size(), path);
    }

    private static StructurePoolElement withoutComposter(SinglePoolElementAccessor single,
                                                         StructureTemplatePool.Projection projection) {
        List<StructureProcessor> processors =
                new ArrayList<>(single.emeraldcapitalism$getProcessors().value().list());
        processors.add(new BlockIgnoreProcessor(List.of(Blocks.COMPOSTER)));
        // A direct list is saved inline with the village piece, so it needs no registry entry.
        return StructurePoolElement.legacy(
                single.emeraldcapitalism$getTemplate().left().orElseThrow().toString(),
                Holder.direct(new StructureProcessorList(processors))).apply(projection);
    }
}

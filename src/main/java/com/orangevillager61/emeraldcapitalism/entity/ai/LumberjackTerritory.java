package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import org.jetbrains.annotations.Nullable;

/**
 * Where one lumberjack may fell and replant: anywhere in its own village or in the wild, never
 * inside another village's bounds. Where bounds overlap, its own village's bounds win.
 */
record LumberjackTerritory(VillageRegistryData data, @Nullable VillageRecord home) {

    /** The home village, or for a villager that has none, the village around where it stands. */
    static LumberjackTerritory of(ServerLevel level, Villager villager) {
        VillageRegistryData data = VillageRegistryData.get(level);
        VillageRecord home = homeVillage(level, villager);
        return new LumberjackTerritory(data, home != null ? home : data.getVillageFor(villager.blockPosition()));
    }

    /**
     * The village around the villager's job site, or else one that lists it as a member. It does
     * not depend on where the villager stands: trees are mostly outside village bounds. The job
     * site comes first because a villager that loads inside another village is listed there too.
     */
    @Nullable
    static VillageRecord homeVillage(ServerLevel level, Villager villager) {
        VillageRegistryData data = VillageRegistryData.get(level);
        VillageRecord workplace = villager.getBrain().getMemory(MemoryModuleType.JOB_SITE)
                .filter(jobSite -> jobSite.dimension().equals(level.dimension()))
                .map(GlobalPos::pos)
                .map(data::getVillageFor)
                .orElse(null);
        if (workplace != null) {
            return workplace;
        }
        for (VillageRecord village : data.getVillages().values()) {
            if (village.hasMember(villager.getUUID())) {
                return village;
            }
        }
        return null;
    }

    boolean allows(BlockPos position) {
        double x = position.getX() + 0.5D;
        double y = position.getY() + 0.5D;
        double z = position.getZ() + 0.5D;
        if (home != null && home.getBoundingBox().contains(x, y, z)) {
            return true;
        }
        for (VillageRecord village : data.getVillages().values()) {
            if (village != home && village.getBoundingBox().contains(x, y, z)) {
                return false;
            }
        }
        return true;
    }
}

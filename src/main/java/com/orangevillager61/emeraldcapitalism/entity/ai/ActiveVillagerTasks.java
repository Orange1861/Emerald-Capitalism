package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.world.entity.npc.Villager;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The Brain behaviors currently running for one villager. Vanilla only exposes running behaviors
 * through a deprecated debug method, so the mod's behaviors record themselves from {@code start}
 * and {@code stop}. Transient: it lives and dies with the entity.
 */
public final class ActiveVillagerTasks {

    private final List<VillagerTaskSource> sources = new ArrayList<>(2);

    public static void begin(Villager villager, VillagerTaskSource source) {
        List<VillagerTaskSource> sources =
                villager.getData(EmeraldCapitalismAttachments.ACTIVE_VILLAGER_TASKS).sources;
        if (!sources.contains(source)) {
            sources.add(source);
        }
    }

    public static void end(Villager villager, VillagerTaskSource source) {
        villager.getData(EmeraldCapitalismAttachments.ACTIVE_VILLAGER_TASKS).sources.remove(source);
    }

    /** Adds the tasks of the running behaviors to {@code tasks}. */
    public static void collect(Villager villager, Set<VillagerTask> tasks) {
        if (!villager.hasData(EmeraldCapitalismAttachments.ACTIVE_VILLAGER_TASKS)) {
            return;
        }
        for (VillagerTaskSource source
                : villager.getData(EmeraldCapitalismAttachments.ACTIVE_VILLAGER_TASKS).sources) {
            VillagerTask task = source.currentTask(villager);
            if (task != null) {
                tasks.add(task);
            }
        }
    }
}

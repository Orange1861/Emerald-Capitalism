package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import net.minecraft.world.entity.npc.AbstractVillager;

import javax.annotation.Nullable;

/**
 * AI work that can name what it is doing. A goal is asked only while its selector runs it; a Brain
 * behavior is asked only between {@link ActiveVillagerTasks#begin} and
 * {@link ActiveVillagerTasks#end}.
 */
public interface VillagerTaskSource {

    /** Server-side only. Null when there is nothing worth showing. */
    @Nullable
    VillagerTask currentTask(AbstractVillager villager);
}

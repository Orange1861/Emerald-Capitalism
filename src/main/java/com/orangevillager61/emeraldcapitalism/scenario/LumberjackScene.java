package com.orangevillager61.emeraldcapitalism.scenario;

import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.entity.ai.LumberjackWorkBehavior;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Locale;

/** What the two lumberjack scenes share: inventory counts and task inspection. */
abstract class LumberjackScene extends PenScene {

    protected LumberjackScene(String id, ServerLevel level, BlockPos origin) {
        super(id, level, origin);
    }

    protected static int logs(Villager villager) {
        int count = 0;
        for (int slot = 0; slot < villager.getInventory().getContainerSize(); slot++) {
            ItemStack stack = villager.getInventory().getItem(slot);
            if (stack.is(ItemTags.LOGS)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    protected static int charcoal(Villager villager) {
        return villager.getInventory().countItem(Items.CHARCOAL);
    }

    protected static double quota(Villager villager) {
        return villager.getData(EmeraldCapitalismAttachments.LUMBERJACK_PRODUCTION).getCharcoalQuota();
    }

    @Override
    protected String describe(Villager villager) {
        String task = villager.getBrain().getRunningBehaviors().stream()
                .filter(LumberjackWorkBehavior.class::isInstance)
                .map(LumberjackWorkBehavior.class::cast)
                .findFirst()
                .map(work -> work.taskStage() + " lastInterruption=" + work.lastInterruption())
                .orElse("not running");
        return format("task", task, "logs", logs(villager), "charcoal", charcoal(villager),
                "quota", String.format(Locale.ROOT, "%.1f", quota(villager)));
    }
}

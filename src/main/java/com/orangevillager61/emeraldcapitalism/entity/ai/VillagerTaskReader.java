package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.attachments.EmeraldCapitalismAttachments;
import com.orangevillager61.emeraldcapitalism.util.VillagerBreedingSessions;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTaskSelection;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTaskSelection.Routine;
import net.minecraft.world.entity.ai.goal.AvoidEntityGoal;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;

import java.util.EnumSet;
import java.util.Set;

/** Server-side snapshot of a villager's AI state, reduced to the task shown to players. */
public final class VillagerTaskReader {

    private VillagerTaskReader() {
    }

    public static VillagerTask read(AbstractVillager villager) {
        if (villager.isNoAi()) {
            return VillagerTask.IDLE;
        }
        Set<VillagerTask> reported = EnumSet.noneOf(VillagerTask.class);
        boolean fleeing = false;
        for (WrappedGoal wrapped : villager.goalSelector.getAvailableGoals()) {
            if (!wrapped.isRunning()) {
                continue;
            }
            if (wrapped.getGoal() instanceof VillagerTaskSource source) {
                VillagerTask task = source.currentTask(villager);
                if (task != null) {
                    reported.add(task);
                }
            } else if (wrapped.getGoal() instanceof PanicGoal
                    || wrapped.getGoal() instanceof AvoidEntityGoal<?>) {
                // Wandering traders flee through goals; villagers use the panic activity.
                fleeing = true;
            }
        }

        if (!(villager instanceof Villager regular)) {
            return VillagerTaskSelection.select(new VillagerTaskSelection.Situation(
                    villager.isSleeping(), villager.isTrading(), false, false, false,
                    !villager.getNavigation().isDone(), false,
                    fleeing ? Routine.PANIC : Routine.IDLE, reported));
        }

        ActiveVillagerTasks.collect(regular, reported);
        VillagerProfession profession = regular.getVillagerData().getProfession();
        return VillagerTaskSelection.select(new VillagerTaskSelection.Situation(
                regular.isSleeping(),
                regular.isTrading(),
                VillagerBreedingSessions.shouldYieldCustomWork(regular),
                regular.getData(EmeraldCapitalismAttachments.VILLAGER_STATS).isEating(),
                profession != VillagerProfession.NONE && profession != VillagerProfession.NITWIT,
                regular.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET),
                regular.getBrain().hasMemoryValue(MemoryModuleType.INTERACTION_TARGET),
                routine(regular),
                reported));
    }

    private static Routine routine(Villager villager) {
        Activity activity = villager.getBrain().getActiveNonCoreActivity().orElse(Activity.IDLE);
        if (activity == Activity.PANIC) {
            return Routine.PANIC;
        }
        if (activity == Activity.HIDE) {
            return Routine.HIDE;
        }
        if (activity == Activity.PRE_RAID) {
            return Routine.PRE_RAID;
        }
        if (activity == Activity.RAID) {
            return Routine.RAID;
        }
        if (activity == Activity.REST) {
            return Routine.REST;
        }
        if (activity == Activity.MEET) {
            return Routine.MEET;
        }
        if (activity == Activity.PLAY) {
            return Routine.PLAY;
        }
        return activity == Activity.WORK ? Routine.WORK : Routine.IDLE;
    }
}

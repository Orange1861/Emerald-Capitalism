package com.orangevillager61.emeraldcapitalism.villager;

import java.util.Set;

/** Picks the one task to show when several things are true of a villager at once. */
public final class VillagerTaskSelection {

    private VillagerTaskSelection() {
    }

    /** The scheduled or emergency activity a villager is in. */
    public enum Routine {
        PANIC,
        HIDE,
        PRE_RAID,
        RAID,
        REST,
        MEET,
        PLAY,
        WORK,
        IDLE
    }

    /**
     * A villager's state at one moment.
     *
     * @param employed    has a profession that comes with work
     * @param walking     is currently going somewhere
     * @param interacting has chosen someone to interact with
     * @param reported    tasks of the mod AI work that is running now
     */
    public record Situation(boolean sleeping, boolean trading, boolean startingFamily, boolean eating,
                            boolean employed, boolean walking, boolean interacting,
                            Routine routine, Set<VillagerTask> reported) {
    }

    public static VillagerTask select(Situation situation) {
        if (situation.sleeping()) {
            return VillagerTask.SLEEPING;
        }
        if (situation.trading()) {
            return VillagerTask.TRADING;
        }
        VillagerTask reported = situation.reported().stream()
                .filter(task -> task != VillagerTask.UNKNOWN)
                .min(VillagerTask::compareTo)
                .orElse(null);
        // A specific escape says more than the panic or raid activity around it.
        if (reported != null && isEscape(reported)) {
            return reported;
        }
        switch (situation.routine()) {
            case PANIC -> {
                return VillagerTask.FLEEING_DANGER;
            }
            case HIDE -> {
                return VillagerTask.HIDING_FROM_RAID;
            }
            case PRE_RAID -> {
                return VillagerTask.PREPARING_FOR_RAID;
            }
            case RAID -> {
                return VillagerTask.REACTING_TO_RAID;
            }
            default -> {
            }
        }
        if (situation.startingFamily()) {
            return VillagerTask.STARTING_FAMILY;
        }
        if (situation.eating()) {
            return VillagerTask.EATING;
        }
        if (reported != null) {
            return reported;
        }
        return routineTask(situation);
    }

    private static boolean isEscape(VillagerTask task) {
        return task == VillagerTask.FLEEING_PLAGUE
                || task == VillagerTask.FLEEING_HOSTILE_PLAYER
                || task == VillagerTask.AVOIDING_BOAT;
    }

    private static VillagerTask routineTask(Situation situation) {
        return switch (situation.routine()) {
            case REST -> situation.walking() ? VillagerTask.GOING_TO_BED : VillagerTask.RESTING;
            case MEET -> VillagerTask.SOCIALIZING;
            case PLAY -> VillagerTask.PLAYING;
            case WORK -> situation.employed() ? VillagerTask.WORKING : unoccupiedTask(situation);
            default -> unoccupiedTask(situation);
        };
    }

    private static VillagerTask unoccupiedTask(Situation situation) {
        if (situation.interacting()) {
            return VillagerTask.SOCIALIZING;
        }
        return situation.walking() ? VillagerTask.WANDERING : VillagerTask.IDLE;
    }
}

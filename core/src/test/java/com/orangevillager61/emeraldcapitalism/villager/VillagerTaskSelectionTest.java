package com.orangevillager61.emeraldcapitalism.villager;

import com.orangevillager61.emeraldcapitalism.villager.VillagerTaskSelection.Routine;
import com.orangevillager61.emeraldcapitalism.villager.VillagerTaskSelection.Situation;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VillagerTaskSelectionTest {

    private static Situation situation(Routine routine, boolean employed, boolean walking,
                                       boolean interacting, VillagerTask... reported) {
        return new Situation(false, false, false, false, employed, walking, interacting,
                routine, Set.of(reported));
    }

    @Test
    void routineSuppliesTheTaskWhenNothingElseDoes() {
        assertEquals(VillagerTask.IDLE, select(situation(Routine.IDLE, false, false, false)));
        assertEquals(VillagerTask.WANDERING, select(situation(Routine.IDLE, false, true, false)));
        assertEquals(VillagerTask.SOCIALIZING, select(situation(Routine.IDLE, false, true, true)));
        assertEquals(VillagerTask.WORKING, select(situation(Routine.WORK, true, true, false)));
        assertEquals(VillagerTask.IDLE, select(situation(Routine.WORK, false, false, false)));
        assertEquals(VillagerTask.GOING_TO_BED, select(situation(Routine.REST, true, true, false)));
        assertEquals(VillagerTask.RESTING, select(situation(Routine.REST, true, false, false)));
        assertEquals(VillagerTask.SOCIALIZING, select(situation(Routine.MEET, true, false, false)));
        assertEquals(VillagerTask.PLAYING, select(situation(Routine.PLAY, false, false, false)));
    }

    @Test
    void reportedWorkReplacesTheRoutineAndTheEarliestTaskWins() {
        assertEquals(VillagerTask.VISITING_BANK, select(situation(Routine.WORK, true, true, false,
                VillagerTask.CHOPPING_TREE, VillagerTask.VISITING_BANK)));
        assertEquals(VillagerTask.WORKING, select(situation(Routine.WORK, true, false, false,
                VillagerTask.UNKNOWN)));
    }

    @Test
    void emergenciesOutrankWorkButASpecificEscapeNamesThem() {
        assertEquals(VillagerTask.FLEEING_DANGER, select(situation(Routine.PANIC, true, true, false,
                VillagerTask.VISITING_BANK)));
        assertEquals(VillagerTask.FLEEING_PLAGUE, select(situation(Routine.PANIC, true, true, false,
                VillagerTask.FLEEING_PLAGUE)));
        assertEquals(VillagerTask.HIDING_FROM_RAID, select(situation(Routine.HIDE, true, true, false)));
        assertEquals(VillagerTask.PREPARING_FOR_RAID, select(situation(Routine.PRE_RAID, true, true, false)));
        assertEquals(VillagerTask.REACTING_TO_RAID, select(situation(Routine.RAID, true, true, false)));
    }

    @Test
    void sleepTradeBreedingAndEatingOutrankWork() {
        Set<VillagerTask> work = Set.of(VillagerTask.HARVESTING_CROPS);
        assertEquals(VillagerTask.SLEEPING, select(new Situation(
                true, true, true, true, true, false, false, Routine.REST, work)));
        assertEquals(VillagerTask.TRADING, select(new Situation(
                false, true, true, true, true, false, false, Routine.WORK, work)));
        assertEquals(VillagerTask.STARTING_FAMILY, select(new Situation(
                false, false, true, true, true, false, false, Routine.IDLE, work)));
        assertEquals(VillagerTask.EATING, select(new Situation(
                false, false, false, true, true, false, false, Routine.WORK, work)));
    }

    @Test
    void networkIdsRoundTripAndRejectUnknownValues() {
        for (VillagerTask task : VillagerTask.values()) {
            assertEquals(task, VillagerTask.byNetworkId(task.networkId()));
        }
        assertEquals(VillagerTask.UNKNOWN, VillagerTask.byNetworkId(-1));
        assertEquals(VillagerTask.UNKNOWN, VillagerTask.byNetworkId(VillagerTask.values().length));
    }

    private static VillagerTask select(Situation situation) {
        return VillagerTaskSelection.select(situation);
    }
}

package com.orangevillager61.emeraldcapitalism.client.presentation;

import com.orangevillager61.emeraldcapitalism.villager.VillagerTask;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VillagerTaskPresentationTest {

    @Test
    void everyTaskHasItsOwnShortLabel() {
        Set<String> labels = new HashSet<>();
        for (VillagerTask task : VillagerTask.values()) {
            String text = VillagerTaskPresentation.row(task).text();
            assertTrue(!text.isBlank() && text.length() <= 24, task + " label: " + text);
            assertTrue(labels.add(text), "duplicate label: " + text);
        }
    }

    @Test
    void emphasisesDangerAndBlockedWork() {
        assertEquals(PresentationStyle.NEGATIVE,
                VillagerTaskPresentation.row(VillagerTask.FLEEING_DANGER).style());
        assertEquals(PresentationStyle.WARNING,
                VillagerTaskPresentation.row(VillagerTask.INVENTORY_FULL).style());
        assertEquals(PresentationStyle.NEUTRAL,
                VillagerTaskPresentation.row(VillagerTask.IDLE).style());
    }
}

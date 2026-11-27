package com.orangevillager61.emeraldcapitalism.world.forestry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TreeSearchPlanTest {

    @Test
    void skipsToTheTopOfTheSection() {
        assertEquals(15, TreeSearchPlan.positionsLeftInSection(64, 32));
        assertEquals(0, TreeSearchPlan.positionsLeftInSection(79, 32));
        assertEquals(5, TreeSearchPlan.positionsLeftInSection(74, 32));
    }

    @Test
    void handlesNegativeHeights() {
        assertEquals(15, TreeSearchPlan.positionsLeftInSection(-64, 32));
        assertEquals(0, TreeSearchPlan.positionsLeftInSection(-1, 32));
    }

    @Test
    void neverSkipsPastTheColumn() {
        assertEquals(3, TreeSearchPlan.positionsLeftInSection(64, 3));
        assertEquals(0, TreeSearchPlan.positionsLeftInSection(64, 0));
    }

    @Test
    void restsOnlyAfterTheWidestRadius() {
        assertEquals(1, TreeSearchPlan.delayAfterEmptySearch(24, 72, 200));
        assertEquals(1, TreeSearchPlan.delayAfterEmptySearch(48, 72, 200));
        assertEquals(200, TreeSearchPlan.delayAfterEmptySearch(72, 72, 200));
    }
}

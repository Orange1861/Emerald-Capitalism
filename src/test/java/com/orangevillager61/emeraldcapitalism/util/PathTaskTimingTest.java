package com.orangevillager61.emeraldcapitalism.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PathTaskTimingTest {

    private static final PerformanceTimingCounters.Operation OPERATION =
            PerformanceTimingCounters.Operation.MOVEMENT_HELPER_PATH_PLAN_ATTEMPT;

    @AfterEach
    void clearCounters() {
        PerformanceTimingCounters.clear();
    }

    @Test
    void eachTaskIsCountedUnderItsOwnName() {
        try (var ignored = PerformanceTimingCounters.beginEventCountingScope()) {
            plan("helper/First.walk");
            plan("helper/First.walk");
            plan("vanilla/second");
        }

        var tasks = PerformanceTimingCounters.pathTaskSnapshot();
        assertEquals(2L, tasks.get("helper/First.walk").calls());
        assertEquals(1L, tasks.get("vanilla/second").calls());
    }

    @Test
    void theMostExpensiveTaskIsListedFirst() {
        boolean previous = PerformanceTimingCounters.isDetailedTimingEnabled();
        PerformanceTimingCounters.setDetailedTimingEnabled(true);
        try {
            PerformanceTimingCounters.measurePathPlan(OPERATION, () -> "quick", () -> 1);
            PerformanceTimingCounters.measurePathPlan(OPERATION, () -> "slow", () -> {
                long until = System.nanoTime() + 5_000_000L;
                while (System.nanoTime() < until) {
                    Thread.onSpinWait();
                }
                return 1;
            });
        } finally {
            PerformanceTimingCounters.setDetailedTimingEnabled(previous);
        }

        List<String> lines = PerformanceTimingCounters.formatPathTasks();
        assertTrue(lines.get(0).startsWith("slow{calls=1,totalMs="), lines.toString());
        assertTrue(lines.get(1).startsWith("quick{calls=1,"), lines.toString());
    }

    @Test
    void tasksPastTheLimitShareOneCounter() {
        int extra = 5;
        try (var ignored = PerformanceTimingCounters.beginEventCountingScope()) {
            for (int task = 0; task < PerformanceTimingCounters.MAX_PATH_TASKS + extra; task++) {
                plan("task" + task);
            }
        }

        var tasks = PerformanceTimingCounters.pathTaskSnapshot();
        assertEquals(PerformanceTimingCounters.MAX_PATH_TASKS + 1, tasks.size());
        assertEquals(extra, tasks.get(PerformanceTimingCounters.OTHER_PATH_TASKS).calls());
    }

    @Test
    void aLambdaIsReportedUnderItsMethod() {
        assertEquals("tickReturnToJobSite",
                PerformanceTimingCounters.sourceMethodName("lambda$tickReturnToJobSite$3"));
        assertEquals("canUse", PerformanceTimingCounters.sourceMethodName("canUse"));
    }

    private static void plan(String task) {
        PerformanceTimingCounters.measurePathPlan(OPERATION, () -> task, () -> 1);
    }
}

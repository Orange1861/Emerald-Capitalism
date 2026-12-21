package com.orangevillager61.emeraldcapitalism.util;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/** Low-overhead cumulative timings for expensive server operations. */
public final class PerformanceTimingCounters {

    public enum Operation {
        VILLAGE_FULL_SCAN,
        VILLAGE_GENERATION,
        VILLAGE_GEN_BUILD_CACHES,
        VILLAGE_GEN_CAPTURE_TERRAIN,
        VILLAGE_GEN_PLAN_BUILDINGS,
        VILLAGE_GEN_PLACE_MANAGER,
        VILLAGE_GEN_PLACE_BUILDINGS,
        VILLAGE_GEN_GENERATE_PATHS,
        VILLAGE_GEN_PREPARE_POST_PROCESS,
        VILLAGE_GEN_POST_PROCESS,
        VILLAGE_GEN_SPAWN_AND_FINISH,
        VILLAGE_GEN_FINALIZE,
        VILLAGE_PRELOAD_POLL,
        VILLAGE_PRELOAD_ADD_TICKET,
        VILLAGE_PRELOAD_CHUNK_FUTURE,
        VILLAGE_PRELOAD_ROAD_PREPARE,
        VILLAGE_PRELOAD_SPATIAL_CACHE,
        VILLAGE_DETECTION_TICK,
        VILLAGE_DETECTION_CHUNK_LOAD,
        VILLAGE_REGISTRY_MANAGER_TICK,
        LUMBERJACK_SEARCH,
        LUMBERJACK_LOCAL_TREE_PROBE,
        LUMBERJACK_FURNACE_SEARCH,
        PUMPKIN_SEARCH,
        FARM_TEMPLATE_PLACEMENT,
        MOVEMENT_REQUEST_SUBMISSION,
        MOVEMENT_REQUEST_REPLAN,
        MOVEMENT_REQUEST_PREEMPTION,
        MOVEMENT_REQUEST_REJECTION,
        MOVEMENT_MANAGER_TIME,
        BEHAVIOR_REGISTRY_TIME,
        MOVEMENT_PATH_PLAN_ATTEMPT,
        MOVEMENT_PATH_OBJECT_CREATED,
        MOVEMENT_HELPER_PATH_PLAN_ATTEMPT,
        MOVEMENT_HELPER_PATH_OBJECT_CREATED,
        MOVEMENT_VANILLA_PATH_PLAN_ATTEMPT,
        MOVEMENT_VANILLA_PATH_OBJECT_CREATED,
        MOVEMENT_DESTINATION_REACHABLE,
        MOVEMENT_ARRIVAL,
        MOVEMENT_RETRY,
        MOVEMENT_ABANDONED,
        MOVEMENT_FAILURE,
        MOVEMENT_PREEMPTED,
        MOVEMENT_REPLACED,
        MOVEMENT_UNLOADED,
        MOVEMENT_SHUTDOWN,
        POI_DYNAMIC_REFRESH,
        BANK_CHEST_CACHE_REBUILD,
        BANK_INVENTORY_TOTAL_REFRESH,
        LADDER_SEGMENT_SCAN,
        LADDER_BLOCK_SCAN,
        LADDER_PURGE_VISIT,
        /** One whole server tick, for the performance baseline (B4). */
        SERVER_TICK,
        /** One villager entity tick including its Brain and goals, for the performance baseline (B4). */
        VILLAGER_ENTITY_TICK
    }

    public record Snapshot(long calls, long totalNanos, long maximumNanos,
                           long p50Nanos, long p95Nanos, long p99Nanos) {
        public double averageMillis() {
            return calls == 0 ? 0.0D : totalNanos / (double) calls / 1_000_000.0D;
        }

        public double maximumMillis() {
            return maximumNanos / 1_000_000.0D;
        }

        public double p50Millis() {
            return p50Nanos / 1_000_000.0D;
        }

        public double p95Millis() {
            return p95Nanos / 1_000_000.0D;
        }

        public double p99Millis() {
            return p99Nanos / 1_000_000.0D;
        }
    }

    /** Bounds the per-task counters; each one keeps its own timing samples. */
    static final int MAX_PATH_TASKS = 64;
    static final String OTHER_PATH_TASKS = "other";

    /** Bounds the remembered path destinations, and the walkers counted for each. */
    static final int MAX_PATH_DESTINATIONS = 256;
    private static final int MAX_WALKERS_PER_DESTINATION = 64;
    static final String OTHER_PATH_DESTINATIONS = "other";

    public enum PathOutcome { REACHED, PARTIAL, NONE }

    private static final Map<String, Destination> PATH_DESTINATIONS = new ConcurrentHashMap<>();
    private static final Map<Operation, Counter> COUNTERS = new EnumMap<>(Operation.class);
    private static final Map<String, Counter> PATH_TASKS = new ConcurrentHashMap<>();
    private static final AtomicInteger EVENT_COUNTING_SCOPES = new AtomicInteger();
    private static volatile boolean detailedTimingEnabled =
            Boolean.getBoolean("emeraldcapitalism.performanceTiming");
    private static volatile boolean eventCountingEnabled =
            Boolean.getBoolean("emeraldcapitalism.performanceEvents");

    static {
        for (Operation operation : Operation.values()) {
            COUNTERS.put(operation, new Counter());
        }
    }

    private PerformanceTimingCounters() {
    }

    public static <T> T measure(Operation operation, Supplier<T> action) {
        if (!detailedTimingEnabled) {
            return action.get();
        }
        long started = System.nanoTime();
        try {
            return action.get();
        } finally {
            record(operation, System.nanoTime() - started);
        }
    }

    /**
     * Times a path computation under both its operation and the task that asked for it. With
     * event counting enabled without detailed timing, it still counts the invocation. This keeps
     * helper and vanilla createPath calls visible in the same opt-in run.
     *
     * @param task names the asking task; evaluated only when timing or counting is on
     */
    public static <T> T measurePathPlan(Operation operation, Supplier<String> task, Supplier<T> action) {
        boolean timed = detailedTimingEnabled;
        if (!timed && !isEventCountingEnabled()) {
            return action.get();
        }
        // Named before the clock starts, so naming the task is not charged to the path.
        Counter taskCounter = pathTaskCounter(task.get());
        long started = timed ? System.nanoTime() : 0L;
        try {
            return action.get();
        } finally {
            long elapsed = timed ? Math.max(0L, System.nanoTime() - started) : 0L;
            COUNTERS.get(operation).record(elapsed);
            taskCounter.record(elapsed);
        }
    }

    private static Counter pathTaskCounter(String task) {
        Counter existing = PATH_TASKS.get(task);
        if (existing != null) {
            return existing;
        }
        String key = PATH_TASKS.size() < MAX_PATH_TASKS ? task : OTHER_PATH_TASKS;
        return PATH_TASKS.computeIfAbsent(key, ignored -> new Counter());
    }

    /**
     * Counts one path attempt toward a destination, so a run shows which destinations are planned
     * for again and again and whether paths ever reach them. Only kept while detailed timing is on.
     *
     * @param destination names the asking task and where it wants to go
     * @param walker identifies who asked
     */
    public static void recordPathDestination(String destination, Object walker, PathOutcome outcome) {
        if (!detailedTimingEnabled) {
            return;
        }
        Destination counter = PATH_DESTINATIONS.get(destination);
        if (counter == null) {
            String key = PATH_DESTINATIONS.size() < MAX_PATH_DESTINATIONS
                    ? destination : OTHER_PATH_DESTINATIONS;
            counter = PATH_DESTINATIONS.computeIfAbsent(key, ignored -> new Destination());
        }
        counter.record(walker, outcome);
    }

    /** One line per destination, the most often planned first. */
    public static List<String> formatPathDestinations(int limit) {
        return PATH_DESTINATIONS.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Destination>>comparingLong(
                                entry -> entry.getValue().attempts()).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(entry -> entry.getKey() + entry.getValue().format())
                .toList();
    }

    /** "Class.method" of the nearest caller outside this class and {@code helper}. */
    public static String callerOutside(Class<?> helper) {
        String own = PerformanceTimingCounters.class.getName();
        String skipped = helper.getName();
        return StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> !frame.getClassName().equals(own)
                        && !frame.getClassName().equals(skipped))
                .findFirst()
                .map(frame -> frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1)
                        + "." + sourceMethodName(frame.getMethodName()))
                .orElse("unknown"));
    }

    /** A lambda is reported under the method it was written in. */
    static String sourceMethodName(String methodName) {
        if (!methodName.startsWith("lambda$")) {
            return methodName;
        }
        int end = methodName.indexOf('$', "lambda$".length());
        return methodName.substring("lambda$".length(), end < 0 ? methodName.length() : end);
    }

    public static Map<String, Snapshot> pathTaskSnapshot() {
        Map<String, Snapshot> result = new java.util.HashMap<>();
        PATH_TASKS.forEach((task, counter) -> result.put(task, counter.snapshot()));
        return Map.copyOf(result);
    }

    /** One line per path-planning task, the most expensive first. */
    public static List<String> formatPathTasks() {
        return pathTaskSnapshot().entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Snapshot>>comparingLong(
                                entry -> entry.getValue().totalNanos()).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(entry -> format(entry.getKey(), entry.getValue()))
                .toList();
    }

    public static void measure(Operation operation, Runnable action) {
        measure(operation, () -> {
            action.run();
            return null;
        });
    }

    public static void setDetailedTimingEnabled(boolean enabled) {
        detailedTimingEnabled = enabled;
    }

    public static boolean isDetailedTimingEnabled() {
        return detailedTimingEnabled;
    }

    /**
     * Starts a timing scope without allocating a capturing lambda. The hot
     * movement manager uses this form so the disabled path does no clock read.
     */
    public static long startTiming(Operation operation) {
        return detailedTimingEnabled ? System.nanoTime() : Long.MIN_VALUE;
    }

    public static void finishTiming(Operation operation, long started) {
        if (started != Long.MIN_VALUE && detailedTimingEnabled) {
            record(operation, Math.max(0L, System.nanoTime() - started));
        }
    }

    public static void setEventCountingEnabled(boolean enabled) {
        eventCountingEnabled = enabled;
    }

    public static boolean isEventCountingEnabled() {
        return eventCountingEnabled || EVENT_COUNTING_SCOPES.get() > 0;
    }

    /** Enables event counting until the returned scope is closed. Scopes compose safely. */
    public static EventCountingScope beginEventCountingScope() {
        EVENT_COUNTING_SCOPES.incrementAndGet();
        return new EventCountingScope();
    }

    public static final class EventCountingScope implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();

        private EventCountingScope() {
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                EVENT_COUNTING_SCOPES.decrementAndGet();
            }
        }
    }

    public static Map<Operation, Snapshot> snapshot() {
        Map<Operation, Snapshot> result = new EnumMap<>(Operation.class);
        COUNTERS.forEach((operation, counter) -> result.put(operation, counter.snapshot()));
        return Map.copyOf(result);
    }

    /** Returns a compact, log-friendly snapshot for server shutdown diagnostics. */
    public static String formatSnapshot() {
        StringBuilder result = new StringBuilder();
        for (Operation operation : Operation.values()) {
            if (result.length() > 0) {
                result.append(' ');
            }
            result.append(format(operation.name().toLowerCase(Locale.ROOT),
                    COUNTERS.get(operation).snapshot()));
        }
        return result.toString();
    }

    private static String format(String name, Snapshot snapshot) {
        return String.format(Locale.ROOT,
                "%s{calls=%d,totalMs=%.3f,avgMs=%.3f,p50Ms=%.3f,p95Ms=%.3f,p99Ms=%.3f,maxMs=%.3f}",
                name, snapshot.calls(), snapshot.totalNanos() / 1_000_000.0D,
                snapshot.averageMillis(), snapshot.p50Millis(), snapshot.p95Millis(),
                snapshot.p99Millis(), snapshot.maximumMillis());
    }

    public static void clear() {
        COUNTERS.values().forEach(Counter::clear);
        PATH_TASKS.clear();
        PATH_DESTINATIONS.clear();
    }

    /** Records a bounded state transition that has no useful duration. */
    public static void recordEvent(Operation operation) {
        if (isEventCountingEnabled()) {
            COUNTERS.get(operation).record(0L);
        }
    }

    private static void record(Operation operation, long elapsedNanos) {
        COUNTERS.get(operation).record(Math.max(0L, elapsedNanos));
    }

    private static final class Destination {
        private final long[] outcomes = new long[PathOutcome.values().length];
        private final java.util.Set<Object> walkers = new java.util.HashSet<>();

        private synchronized void record(Object walker, PathOutcome outcome) {
            outcomes[outcome.ordinal()]++;
            if (walkers.size() < MAX_WALKERS_PER_DESTINATION) {
                walkers.add(walker);
            }
        }

        private synchronized long attempts() {
            return java.util.Arrays.stream(outcomes).sum();
        }

        private synchronized String format() {
            return String.format(Locale.ROOT, "{attempts=%d,reached=%d,partial=%d,none=%d,walkers=%d}",
                    attempts(), outcomes[PathOutcome.REACHED.ordinal()],
                    outcomes[PathOutcome.PARTIAL.ordinal()], outcomes[PathOutcome.NONE.ordinal()],
                    walkers.size());
        }
    }

    private static final class Counter {
        private static final int SAMPLE_CAPACITY = 8_192;
        private final LongAdder calls = new LongAdder();
        private final LongAdder totalNanos = new LongAdder();
        private final AtomicLong maximumNanos = new AtomicLong();
        private final long[] samples = new long[SAMPLE_CAPACITY];
        private long sampleCount;
        private long sampleCursor;

        private void record(long elapsedNanos) {
            calls.increment();
            totalNanos.add(elapsedNanos);
            maximumNanos.accumulateAndGet(elapsedNanos, Math::max);
            synchronized (samples) {
                samples[(int) (sampleCursor++ % SAMPLE_CAPACITY)] = elapsedNanos;
                if (sampleCount < SAMPLE_CAPACITY) {
                    sampleCount++;
                }
            }
        }

        private Snapshot snapshot() {
            long[] sampleCopy;
            synchronized (samples) {
                sampleCopy = new long[(int) sampleCount];
                System.arraycopy(samples, 0, sampleCopy, 0, sampleCopy.length);
            }
            java.util.Arrays.sort(sampleCopy);
            return new Snapshot(calls.sum(), totalNanos.sum(), maximumNanos.get(),
                    percentile(sampleCopy, 0.50D), percentile(sampleCopy, 0.95D),
                    percentile(sampleCopy, 0.99D));
        }

        private void clear() {
            calls.reset();
            totalNanos.reset();
            maximumNanos.set(0L);
            synchronized (samples) {
                java.util.Arrays.fill(samples, 0L);
                sampleCount = 0L;
                sampleCursor = 0L;
            }
        }

        private static long percentile(long[] values, double percentile) {
            if (values.length == 0) {
                return 0L;
            }
            int index = (int) Math.ceil(percentile * values.length) - 1;
            return values[Math.max(0, Math.min(index, values.length - 1))];
        }
    }
}

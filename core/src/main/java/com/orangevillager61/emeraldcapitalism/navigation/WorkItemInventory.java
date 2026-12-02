package com.orangevillager61.emeraldcapitalism.navigation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A village's pending work, deduplicated by exact item. A second sighting of the same block adds
 * nothing, so two detectors that see one pumpkin leave one item. The inventory holds no leases,
 * claims, or routes; those are separate and transient.
 */
public final class WorkItemInventory {

    private final Map<WorkItem.Kind, Set<Long>> byKind = new EnumMap<>(WorkItem.Kind.class);

    /** Returns true when the item was not already pending. */
    public boolean add(WorkItem item) {
        Objects.requireNonNull(item, "item");
        return byKind.computeIfAbsent(item.kind(), kind -> new HashSet<>()).add(item.target());
    }

    public boolean remove(WorkItem item) {
        Objects.requireNonNull(item, "item");
        Set<Long> targets = byKind.get(item.kind());
        return targets != null && targets.remove(item.target());
    }

    public boolean contains(WorkItem item) {
        Objects.requireNonNull(item, "item");
        Set<Long> targets = byKind.get(item.kind());
        return targets != null && targets.contains(item.target());
    }

    public int count(WorkItem.Kind kind) {
        Set<Long> targets = byKind.get(kind);
        return targets == null ? 0 : targets.size();
    }

    public int size() {
        int total = 0;
        for (Set<Long> targets : byKind.values()) {
            total += targets.size();
        }
        return total;
    }

    /** Pending items of one kind in one chunk-aligned cell, in no particular order. */
    public List<WorkItem> inCell(WorkItem.Kind kind, int chunkX, int chunkZ) {
        Set<Long> targets = byKind.get(kind);
        if (targets == null) {
            return List.of();
        }
        List<WorkItem> found = new ArrayList<>();
        for (long target : targets) {
            WorkItem item = new WorkItem(kind, target);
            if (item.chunkX() == chunkX && item.chunkZ() == chunkZ) {
                found.add(item);
            }
        }
        return found;
    }

    /** A snapshot of every pending item of one kind. */
    public List<WorkItem> all(WorkItem.Kind kind) {
        Set<Long> targets = byKind.get(kind);
        if (targets == null) {
            return List.of();
        }
        List<WorkItem> found = new ArrayList<>(targets.size());
        for (long target : targets) {
            found.add(new WorkItem(kind, target));
        }
        return Collections.unmodifiableList(found);
    }

    public void clear() {
        byKind.clear();
    }
}

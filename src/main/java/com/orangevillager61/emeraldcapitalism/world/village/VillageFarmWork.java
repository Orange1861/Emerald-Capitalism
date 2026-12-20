package com.orangevillager61.emeraldcapitalism.world.village;

import com.orangevillager61.emeraldcapitalism.EmeraldCapitalism;
import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItem;
import com.orangevillager61.emeraldcapitalism.navigation.WorkItemInventory;
import com.orangevillager61.emeraldcapitalism.util.LoadedChunkComposition;
import com.orangevillager61.emeraldcapitalism.util.WorldHeightCompat;
import com.orangevillager61.emeraldcapitalism.util.BankEmployeeLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;
import java.util.*;

/**
 * One village's farm work queue and farmer dispatch: repair and mature-crop
 * positions, the chunk-aligned work cells built from them, the loaded farmer
 * roster, and the cell leases and position claims handed to farmers. The
 * owning {@link VillageRecord} keeps the persisted fields and forwards its
 * public farm methods here.
 */
public final class VillageFarmWork {
    private static final long FARMER_WORK_LEASE_TICKS = 200L;
    private static final long FARMER_WORK_RETRY_TICKS = 40L;
    private static final long FAILED_ITEM_HOLD_TICKS = 100L;
    private static final int MAX_TRACKED_HOLDS = 256;

    private final VillageRecord owner;
    /** Farmland positions that need repair (trampled or turned to dirt). */
    private final Set<BlockPos> repairQueue = new HashSet<>();
    /** Mature crop positions waiting for harvest/replant work. */
    private final Set<BlockPos> matureCropWorkQueue = new HashSet<>();
    /** Transient materialized non-empty, chunk-aligned farmer work cells. */
    private final Map<VillageWorkCell.Key, VillageWorkCell> workCells = new HashMap<>();
    /** Transient loaded, eligible farmer roster for this village. */
    private final Set<UUID> farmerRoster = new HashSet<>();
    /** Farmland positions currently claimed by a farmer for repair. Cleared on server load. */
    private final Set<BlockPos> claimedPositions = new HashSet<>();
    /** Mature-crop positions currently claimed by a farmer for queued harvest. */
    private final Set<BlockPos> claimedMatureCropPositions = new HashSet<>();
    /** Round-robin cursor for bounded mature-crop queue verification. */
    private int matureCropVerificationCursor;
    /** Attached pumpkins, as exact work items. Transient: rediscovered from the world. */
    private final WorkItemInventory pumpkinWork = new WorkItemInventory();
    /** Pumpkin positions currently claimed by a farmer. */
    private final Set<BlockPos> claimedPumpkinPositions = new HashSet<>();
    /** The ledger claim behind each position claim, so only the exact claim is released. */
    private final Map<WorkItem, ClaimLedger.Claim> heldClaims = new HashMap<>();
    private int pumpkinSweepCursor;
    /** Transient: items a farmer could not do, held back until the stored game time. */
    private final Map<HeldItem, Long> heldUntil = new HashMap<>();
    /** Queued repairs under a block, where farmland would turn straight back to dirt. Transient. */
    private final Set<BlockPos> coveredRepairs = new HashSet<>();
    private final Map<HeldItem, Integer> holdFailures = new HashMap<>();
    private int pumpkinVerificationCursor;

    VillageFarmWork(VillageRecord owner) {
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    private boolean containsPos(BlockPos pos) {
        AABB box = owner.getBoundingBox();
        return pos.getX() >= box.minX && pos.getX() <= box.maxX
                && pos.getY() >= box.minY && pos.getY() <= box.maxY
                && pos.getZ() >= box.minZ && pos.getZ() <= box.maxZ;
    }

    /** Adds a position loaded from a saved village; the caller rebuilds the cell index afterwards. */
    void loadMatureCropPosition(BlockPos position) {
        if (containsPos(position)) {
            matureCropWorkQueue.add(position.immutable());
        }
    }

    /** Forgets the bare repair claim on one position, as when its farmland leaves the registry. */
    void forgetRepairClaim(BlockPos pos) {
        claimedPositions.remove(pos);
    }

    /** Drops every farmland claim, as when repair is switched off. */
    void clearRepairClaims() {
        claimedPositions.clear();
    }

    /** Migrates the phase-2 persisted cell buckets into canonical position sets. */
    void mergeLegacyWorkCells(Collection<VillageWorkCell> persistedCells) {
        for (VillageWorkCell persistedCell : persistedCells) {
            for (BlockPos position : persistedCell.getFarmlandRepairPositions()) {
                if (containsPos(position)) {
                    repairQueue.add(position.immutable());
                }
            }
            for (BlockPos position : persistedCell.getMatureCropWorkPositions()) {
                if (containsPos(position)) {
                    matureCropWorkQueue.add(position.immutable());
                }
            }
        }
        rebuildWorkCellIndex();
    }

    /** Merges the legacy top-level repair queue with the cell index on load. */
    void mergeLegacyRepairQueue(Collection<BlockPos> persistedPositions) {
        for (BlockPos position : persistedPositions) {
            if (containsPos(position)) {
                addRepairQueuePosition(position);
            }
        }
        synchronizeRepairCells();
    }

    private void addRepairQueuePosition(BlockPos position) {
        BlockPos immutablePosition = position.immutable();
        repairQueue.add(immutablePosition);
        VillageWorkCell cell = workCells.computeIfAbsent(
                VillageWorkCell.Key.from(immutablePosition), VillageWorkCell::new);
        cell.addFarmlandRepair(immutablePosition);
    }

    /** Rebuilds only the transient spatial index from canonical queue sets. */
    void rebuildWorkCellIndex() {
        workCells.clear();
        for (BlockPos position : repairQueue) {
            if (containsPos(position)) {
                workCells.computeIfAbsent(
                        VillageWorkCell.Key.from(position), VillageWorkCell::new)
                        .addFarmlandRepair(position);
            }
        }
        for (BlockPos position : matureCropWorkQueue) {
            if (containsPos(position)) {
                workCells.computeIfAbsent(
                        VillageWorkCell.Key.from(position), VillageWorkCell::new)
                        .addMatureCropWork(position);
            }
        }
        for (WorkItem item : pumpkinWork.all(WorkItem.Kind.ATTACHED_PUMPKIN)) {
            BlockPos position = positionOf(item);
            if (containsPos(position)) {
                workCells.computeIfAbsent(
                        VillageWorkCell.Key.from(position), VillageWorkCell::new)
                        .addAttachedPumpkin(position);
            }
        }
    }

    private void synchronizeRepairCells() {
        workCells.values().forEach(cell ->
                cell.retainFarmlandRepairs(position -> repairQueue.contains(position)
                        && containsPos(position)));
        for (BlockPos position : repairQueue) {
            if (containsPos(position)) {
                addRepairQueuePosition(position);
            }
        }
        workCells.values().removeIf(VillageWorkCell::isEmpty);
    }

    void pruneWorkCellsToBounds() {
        repairQueue.removeIf(position -> !containsPos(position));
        matureCropWorkQueue.removeIf(position -> !containsPos(position));
        for (WorkItem item : pumpkinWork.all(WorkItem.Kind.ATTACHED_PUMPKIN)) {
            if (!containsPos(positionOf(item))) {
                pumpkinWork.remove(item);
                dropLedgerClaim(item);
            }
        }
        workCells.values().forEach(cell -> {
            cell.retainFarmlandRepairs(position -> containsPos(position));
            cell.retainMatureCropWork(position -> containsPos(position));
            cell.retainAttachedPumpkins(position -> containsPos(position));
        });
        synchronizeRepairCells();
        claimedPositions.retainAll(repairQueue);
        claimedMatureCropPositions.retainAll(matureCropWorkQueue);
        claimedPumpkinPositions.retainAll(getAttachedPumpkinWork());
        workCells.values().removeIf(VillageWorkCell::isEmpty);
    }

    /** Returns the transient loaded farmer roster owned by this village. */
    public Set<UUID> getFarmerRoster() {
        return Collections.unmodifiableSet(farmerRoster);
    }

    /**
     * Adds or removes one loaded villager from this village's farmer roster.
     * Position is sampled only at lifecycle/reconciliation boundaries; the
     * roster does not maintain an exact per-tick position index.
     */
    public boolean refreshFarmerRoster(Villager villager) {
        Objects.requireNonNull(villager, "villager");
        if (isEligibleFarmer(villager)) {
            return farmerRoster.add(villager.getUUID());
        }
        return removeFarmerFromRoster(villager.getUUID());
    }

    /** Removes a farmer and any leases that still point at that entity. */
    public boolean removeFarmerFromRoster(UUID farmerId) {
        Objects.requireNonNull(farmerId, "farmerId");
        boolean changed = farmerRoster.remove(farmerId);
        heldUntil.keySet().removeIf(key -> key.farmerId().equals(farmerId));
        holdFailures.keySet().removeIf(key -> key.farmerId().equals(farmerId));
        for (VillageWorkCell cell : workCells.values()) {
            changed |= releaseLeaseAndClaims(cell, farmerId);
        }
        heldClaims.values().removeIf(claim -> claim.owner().equals(farmerId));
        owner.getClaimLedger().releaseOwner(farmerId, WorkItem.FARMER);
        return changed;
    }

    /** Clears transient roster and lease state when the owning level unloads. */
    public void clearTransientFarmerAssignments() {
        farmerRoster.clear();
        heldUntil.clear();
        holdFailures.clear();
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null) {
                releaseClaimsForLease(cell, lease);
            }
            cell.clearTransientLeaseState();
        }
        claimedPositions.clear();
        claimedMatureCropPositions.clear();
        claimedPumpkinPositions.clear();
        releaseAllHeldClaims();
    }

    /** Releases a farmer's active cell lease without removing the roster entry. */
    public boolean releaseWorkLease(UUID farmerId, BlockPos workPosition) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        return cell != null && releaseLeaseAndClaims(cell, farmerId);
    }

    /** Releases every cell lease the farmer holds, with the claims taken under them. */
    public boolean releaseFarmerLeases(UUID farmerId) {
        Objects.requireNonNull(farmerId, "farmerId");
        boolean changed = false;
        for (VillageWorkCell cell : new ArrayList<>(workCells.values())) {
            changed |= releaseLeaseAndClaims(cell, farmerId);
        }
        return changed;
    }

    /** Extends an active lease while its farmer is still making progress. */
    public boolean renewWorkLease(UUID farmerId, BlockPos workPosition, long gameTime) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        return cell != null && cell.renewLease(farmerId, gameTime, FARMER_WORK_LEASE_TICKS);
    }

    /** Reports a pathing failure and leaves the cell ready for later reassignment. */
    public boolean reportWorkLeaseFailure(UUID farmerId, BlockPos workPosition, long gameTime) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(workPosition, "workPosition");
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        if (cell == null) {
            return false;
        }
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        releaseClaimsForLease(cell, lease);
        return cell.recordLeaseFailure(farmerId, gameTime, FARMER_WORK_RETRY_TICKS);
    }

    /** Returns the cell currently leased to a farmer, if any. */
    @Nullable
    public VillageWorkCell getWorkCellLeasedTo(UUID farmerId) {
        Objects.requireNonNull(farmerId, "farmerId");
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null && lease.farmerId().equals(farmerId)) {
                return cell;
            }
        }
        return null;
    }

    /** Checks whether a farmer owns the lease covering a particular work position. */
    public boolean hasWorkLease(UUID farmerId, BlockPos workPosition) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(workPosition));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        return lease != null && lease.farmerId().equals(farmerId);
    }

    /**
     * Assigns ready cells to loaded farmers. A farmer is chosen by the distance from its job
     * site (or, with no job site, where it stands) to the cell's pending work, never by a limit
     * on how far it currently is from the work: any eligible farmer of the village can be given
     * any cell inside the village. No route is planned here; reachability is the task's
     * business and a failed journey sends the cell back for another farmer.
     */
    public int dispatchFarmerWork(ServerLevel level, long gameTime) {
        Objects.requireNonNull(level, "level");
        pruneFarmerRoster(level);

        // Vanilla HarvestFarmland can consume a queued crop before a separate
        // queue consumer reaches it. Revalidate queued work before assigning
        // a cell lease so stale entries cannot become custom work targets.
        for (VillageWorkCell cell : new ArrayList<>(workCells.values())) {
            for (BlockPos position : cell.getFarmlandRepairPositions()) {
                refreshRepairCover(level, position);
            }
            for (BlockPos position : new ArrayList<>(cell.getMatureCropWorkPositions())) {
                validateMatureCropWork(level, position);
            }
            for (BlockPos position : new ArrayList<>(cell.getAttachedPumpkinPositions())) {
                validateAttachedPumpkinWork(level, position);
            }
        }

        List<VillageWorkCell> readyCells = new ArrayList<>();
        for (VillageWorkCell cell : workCells.values()) {
            if (cell.isEmpty()) {
                continue;
            }
            if (cell.getWorkReadySince() == Long.MIN_VALUE) {
                cell.markWorkReady(gameTime);
            }
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null && lease.isExpired(gameTime)) {
                releaseLeaseAndClaims(cell, lease.farmerId());
                lease = null;
            }
            if (lease != null && !farmerRoster.contains(lease.farmerId())) {
                releaseLeaseAndClaims(cell, lease.farmerId());
            }
            if (cell.canLease(gameTime)) {
                readyCells.add(cell);
            }
        }
        if (readyCells.isEmpty()) {
            return 0;
        }

        List<Villager> farmers = eligibleFarmers(level);
        readyCells.sort(Comparator
                .comparingInt(this::leastFailures)
                .thenComparing(Comparator.comparingInt(VillageWorkCell::getPendingWorkCount).reversed())
                .thenComparingLong(cell -> -workAge(cell, gameTime))
                .thenComparing(cell -> cell.getKey().chunkX())
                .thenComparing(cell -> cell.getKey().chunkZ()));

        int assigned = 0;
        for (VillageWorkCell cell : readyCells) {
            Villager farmer = selectFarmerForCell(cell, farmers, gameTime);
            if (farmer == null) {
                continue;
            }
            cell.assignLease(farmer.getUUID(), gameTime, FARMER_WORK_LEASE_TICKS);
            EmeraldCapitalism.LOGGER.debug(
                    "[ECAP][FarmerWork] LEASE village={} farmer={} cell={} repairs={} crops={} pumpkins={} gameTime={}",
                    owner.getVillageId(), farmer.getUUID(), cell.getKey(), cell.getPendingRepairCount(),
                    cell.getPendingCropWorkCount(), cell.getPendingPumpkinCount(), gameTime);
            assigned++;
        }
        return assigned;
    }

    /**
     * Ensures the caller can make progress when a task runs before the next
     * manager dispatch slice. This still selects through the same roster and
     * cell lease path.
     */
    public boolean ensureFarmerWorkLease(ServerLevel level, Villager farmer, long gameTime) {
        if (!isEligibleFarmer(farmer)) {
            return false;
        }
        refreshFarmerRoster(farmer);
        if (getWorkCellLeasedTo(farmer.getUUID()) != null) {
            return true;
        }
        dispatchFarmerWork(level, gameTime);
        return getWorkCellLeasedTo(farmer.getUUID()) != null;
    }

    private long workAge(VillageWorkCell cell, long gameTime) {
        long readySince = cell.getWorkReadySince();
        return readySince == Long.MIN_VALUE ? 0L : Math.max(0L, gameTime - readySince);
    }

    /**
     * Every eligible loaded farmer of this village: the roster first, then one query of the
     * village's bounds for any farmer a lifecycle event has not rostered yet.
     */
    private List<Villager> eligibleFarmers(ServerLevel level) {
        Map<UUID, Villager> farmers = new LinkedHashMap<>();
        for (UUID farmerId : farmerRoster) {
            if (level.getEntity(farmerId) instanceof Villager villager && isEligibleFarmer(villager)) {
                farmers.put(farmerId, villager);
            }
        }
        for (Villager villager : level.getEntitiesOfClass(Villager.class, owner.getBoundingBox(),
                this::isEligibleFarmer)) {
            if (farmers.putIfAbsent(villager.getUUID(), villager) == null) {
                farmerRoster.add(villager.getUUID());
            }
        }
        return new ArrayList<>(farmers.values());
    }

    @Nullable
    private Villager selectFarmerForCell(VillageWorkCell cell, List<Villager> farmers, long gameTime) {
        Villager best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Villager farmer : farmers) {
            UUID farmerId = farmer.getUUID();
            if (getWorkCellLeasedTo(farmerId) != null || !isAvailableForCustomWork(farmer)
                    || !hasUnheldWork(farmerId, cell, gameTime)) {
                continue;
            }
            BlockPos workPosition = nearestPendingWorkPosition(cell, workAnchor(farmer));
            if (workPosition == null) {
                continue;
            }
            double distance = workAnchor(farmer).distSqr(workPosition);
            if (best == null || distance < bestDistance
                    || (distance == bestDistance
                    && farmerId.toString().compareTo(best.getUUID().toString()) < 0)) {
                best = farmer;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** Where a farmer's work is measured from: its job site, or where it stands without one. */
    private static BlockPos workAnchor(Villager farmer) {
        GlobalPos jobSite = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        return jobSite != null && jobSite.dimension() == farmer.level().dimension()
                ? jobSite.pos() : farmer.blockPosition();
    }

    @Nullable
    private BlockPos nearestPendingWorkPosition(VillageWorkCell cell, BlockPos origin) {
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Set<BlockPos> positions : List.of(cell.getFarmlandRepairPositions(),
                cell.getMatureCropWorkPositions(), cell.getAttachedPumpkinPositions())) {
            for (BlockPos position : positions) {
                double distance = origin.distSqr(position);
                if (distance < nearestDistance) {
                    nearest = position;
                    nearestDistance = distance;
                }
            }
        }
        return nearest;
    }

    /**
     * The nearest pending item in the cell leased to {@code farmerId} that nobody holds and the
     * caller accepts, among the kinds in {@code kinds}; ties go to the order of {@code kinds}.
     * Distance is from {@code origin}, with no range limit: the lease already bounds the search
     * to one chunk-aligned cell.
     */
    @Nullable
    public WorkItem nextWorkItem(UUID farmerId, BlockPos origin, List<WorkItem.Kind> kinds,
                                 java.util.function.Predicate<WorkItem> acceptable) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(origin, "origin");
        VillageWorkCell cell = getWorkCellLeasedTo(farmerId);
        if (cell == null) {
            return null;
        }
        WorkItem best = null;
        double bestDistance = Double.MAX_VALUE;
        int bestFailures = Integer.MAX_VALUE;
        for (WorkItem.Kind kind : kinds) {
            Set<BlockPos> positions = switch (kind) {
                case FARMLAND_REPAIR -> cell.getFarmlandRepairPositions();
                case MATURE_CROP -> cell.getMatureCropWorkPositions();
                case ATTACHED_PUMPKIN -> cell.getAttachedPumpkinPositions();
            };
            Set<BlockPos> held = claimSet(kind);
            for (BlockPos position : positions) {
                WorkItem item = new WorkItem(kind, position.asLong());
                if (held.contains(position) || !isPending(item) || !acceptable.test(item)) {
                    continue;
                }
                double distance = origin.distSqr(position);
                int failures = workItemFailures(farmerId, item);
                if (failures > bestFailures) {
                    continue;
                }
                if (failures < bestFailures || distance < bestDistance) {
                    best = item;
                    bestDistance = distance;
                    bestFailures = failures;
                }
            }
        }
        return best;
    }

    /** Leaves farmers at or walking to their assigned job site for vanilla work. */
    private boolean isAvailableForCustomWork(Villager farmer) {
        if (!(farmer.level() instanceof ServerLevel level)) {
            return false;
        }
        if (farmer.getBrain().hasMemoryValue(MemoryModuleType.INTERACTION_TARGET)
                || farmer.getBrain().hasMemoryValue(MemoryModuleType.BREED_TARGET)) {
            return false;
        }
        GlobalPos jobSite = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElse(null);
        if (jobSite == null || jobSite.dimension() != level.dimension()) {
            return true;
        }
        Long lastWorkedAtPoi = farmer.getBrain().getMemory(MemoryModuleType.LAST_WORKED_AT_POI).orElse(null);
        if (lastWorkedAtPoi != null && level.getGameTime() - lastWorkedAtPoi <= 1L) {
            return false;
        }
        WalkTarget walkTarget = farmer.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        return walkTarget == null
                || !walkTarget.getTarget().currentBlockPosition().equals(jobSite.pos())
                || jobSite.pos().closerToCenterThan(farmer.position(), 1.73D);
    }

    private void pruneFarmerRoster(ServerLevel level) {
        Iterator<UUID> iterator = farmerRoster.iterator();
        while (iterator.hasNext()) {
            UUID farmerId = iterator.next();
            if (!(level.getEntity(farmerId) instanceof Villager farmer) || !isEligibleFarmer(farmer)) {
                iterator.remove();
                for (VillageWorkCell cell : workCells.values()) {
                    releaseLeaseAndClaims(cell, farmerId);
                }
            }
        }
    }

    private boolean isEligibleFarmer(Villager villager) {
        return villager.isAlive()
                && !villager.isRemoved()
                && !villager.isBaby()
                && villager.getVillagerData().getProfession() == VillagerProfession.FARMER
                && owner.hasMember(villager.getUUID())
                && containsPos(villager.blockPosition())
                && !isBankEmployee(villager);
    }

    /**
     * Bank employment excludes a villager from queued farmer work. Roster refresh,
     * nearby-farmer selection, and lease assignment all go through
     * {@link #isEligibleFarmer}, so this one check covers all three.
     */
    private boolean isBankEmployee(Villager villager) {
        return villager.level() instanceof ServerLevel level
                && BankEmployeeLookup.isEmployeeOfVillageBank(level, owner, villager.getUUID());
    }

    // ------------------------------------------------------------------ attached pumpkins

    /**
     * Adds an attached pumpkin as a village work item. A second sighting of the same block
     * changes nothing. Pumpkins are transient: they are found again from the world, never saved.
     */
    public boolean addAttachedPumpkinWork(BlockPos position, long gameTime) {
        Objects.requireNonNull(position, "position");
        if (!containsPos(position)) {
            return false;
        }
        BlockPos immutablePosition = position.immutable();
        VillageWorkCell cell = workCells.computeIfAbsent(
                VillageWorkCell.Key.from(immutablePosition), VillageWorkCell::new);
        cell.markWorkReady(gameTime);
        cell.addAttachedPumpkin(immutablePosition);
        return pumpkinWork.add(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, immutablePosition.asLong()));
    }

    public boolean removeAttachedPumpkinWork(BlockPos position) {
        Objects.requireNonNull(position, "position");
        releasePumpkinPositionClaim(position);
        boolean changed = pumpkinWork.remove(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, position.asLong()));
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        if (cell != null && cell.removeAttachedPumpkin(position)) {
            changed = true;
            cell.clearWorkStateIfEmpty();
            if (cell.isEmpty()) {
                workCells.remove(cell.getKey(), cell);
            }
        }
        return changed;
    }

    /**
     * Revalidates one pumpkin against the live world: it must still be a pumpkin with an attached
     * stem facing it, in a ready chunk. An invalid entry is removed. Returns true if it was removed.
     */
    public boolean validateAttachedPumpkinWork(ServerLevel level, BlockPos position) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(position, "position");
        if (!containsPos(position)
                || !VillageRecord.isChunkReady(level, position.getX() >> 4, position.getZ() >> 4)
                || !isAttachedPumpkin(level, position)) {
            return removeAttachedPumpkinWork(position);
        }
        return false;
    }

    /** A pumpkin counts only while an attached stem on one of its sides faces it. */
    public static boolean isAttachedPumpkin(ServerLevel level, BlockPos pumpkinPos) {
        if (!level.hasChunk(pumpkinPos.getX() >> 4, pumpkinPos.getZ() >> 4)
                || !level.getBlockState(pumpkinPos).is(Blocks.PUMPKIN)) {
            return false;
        }
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos stemPos = pumpkinPos.relative(direction);
            if (!level.hasChunk(stemPos.getX() >> 4, stemPos.getZ() >> 4)) {
                continue;
            }
            BlockState stemState = level.getBlockState(stemPos);
            if (stemState.is(Blocks.ATTACHED_PUMPKIN_STEM)
                    && stemState.getValue(HorizontalDirectionalBlock.FACING) == direction.getOpposite()) {
                return true;
            }
        }
        return false;
    }

    /** Called when a stem has just grown: queues the pumpkin its attached stem now faces. */
    public boolean noteStemGrowth(ServerLevel level, BlockPos stemPos, long gameTime) {
        BlockState state = level.getBlockState(stemPos);
        if (!state.is(Blocks.ATTACHED_PUMPKIN_STEM)) {
            return false;
        }
        // The attached stem faces the block that holds its fruit.
        BlockPos pumpkin = stemPos.relative(state.getValue(HorizontalDirectionalBlock.FACING));
        return isAttachedPumpkin(level, pumpkin) && addAttachedPumpkinWork(pumpkin, gameTime);
    }

    /**
     * Rediscovers attached pumpkins one loaded chunk at a time inside the village bounds, so
     * pumpkins that grew while unloaded, or were placed by a structure or command, still enter
     * the village's work. The chunk's palettes reject a chunk without pumpkins before any block
     * is read. Returns the number of pumpkins newly queued.
     */
    public int discoverAttachedPumpkins(ServerLevel level, int chunkBudget, long gameTime) {
        Objects.requireNonNull(level, "level");
        AABB box = owner.getBoundingBox();
        int minChunkX = (int) Math.floor(box.minX) >> 4;
        int maxChunkX = (int) Math.floor(box.maxX) >> 4;
        int minChunkZ = (int) Math.floor(box.minZ) >> 4;
        int maxChunkZ = (int) Math.floor(box.maxZ) >> 4;
        int width = maxChunkX - minChunkX + 1;
        int total = width * (maxChunkZ - minChunkZ + 1);
        if (total <= 0) {
            return 0;
        }
        int found = 0;
        int levelMinY = WorldHeightCompat.min(level);
        int minY = Math.max(levelMinY, (int) Math.floor(box.minY));
        int maxY = Math.min(levelMinY + level.getHeight() - 1, (int) Math.ceil(box.maxY));
        int start = Math.floorMod(pumpkinSweepCursor, total);
        int visits = Math.min(Math.max(chunkBudget, 0), total);
        for (int offset = 0; offset < visits; offset++) {
            int index = (start + offset) % total;
            int chunkX = minChunkX + index % width;
            int chunkZ = minChunkZ + index / width;
            if (!VillageRecord.isChunkReady(level, chunkX, chunkZ)) {
                continue;
            }
            LoadedChunkComposition composition = LoadedChunkComposition.find(level,
                    chunkX << 4, (chunkX << 4) + 15,
                    minY, maxY,
                    chunkZ << 4, (chunkZ << 4) + 15,
                    state -> state.is(Blocks.PUMPKIN));
            if (composition.isEmpty()) {
                continue;
            }
            for (BlockPos position : BlockPos.betweenClosed(
                    chunkX << 4, minY, chunkZ << 4, (chunkX << 4) + 15, maxY, (chunkZ << 4) + 15)) {
                if (composition.mayContain(position) && isAttachedPumpkin(level, position)
                        && addAttachedPumpkinWork(position, gameTime)) {
                    found++;
                }
            }
        }
        pumpkinSweepCursor = (start + visits) % total;
        return found;
    }

    /** Revalidates a bounded number of queued pumpkins, discarding the ones no longer valid. */
    public boolean verifyAttachedPumpkinWork(ServerLevel level, int budget) {
        Objects.requireNonNull(level, "level");
        if (budget <= 0 || pumpkinWork.count(WorkItem.Kind.ATTACHED_PUMPKIN) == 0) {
            return false;
        }
        List<WorkItem> items = pumpkinWork.all(WorkItem.Kind.ATTACHED_PUMPKIN);
        int start = Math.floorMod(pumpkinVerificationCursor, items.size());
        int checks = Math.min(budget, items.size());
        boolean changed = false;
        for (int offset = 0; offset < checks; offset++) {
            WorkItem item = items.get((start + offset) % items.size());
            changed |= validateAttachedPumpkinWork(level, positionOf(item));
        }
        pumpkinVerificationCursor = (start + checks) % items.size();
        return changed;
    }

    public Set<BlockPos> getAttachedPumpkinWork() {
        Set<BlockPos> positions = new HashSet<>();
        for (WorkItem item : pumpkinWork.all(WorkItem.Kind.ATTACHED_PUMPKIN)) {
            positions.add(positionOf(item));
        }
        return Collections.unmodifiableSet(positions);
    }

    public Set<BlockPos> getClaimedPumpkinPositions() {
        return Collections.unmodifiableSet(claimedPumpkinPositions);
    }

    public int getPendingPumpkinCount() {
        return pumpkinWork.count(WorkItem.Kind.ATTACHED_PUMPKIN);
    }

    /** Adds mature-crop work without introducing claims or farmer assignment state. */
    public boolean addMatureCropWork(BlockPos position) {
        return addMatureCropWork(position, 0L);
    }

    /** Adds mature-crop work and records when its cell became ready. */
    public boolean addMatureCropWork(BlockPos position, long gameTime) {
        Objects.requireNonNull(position, "position");
        if (!containsPos(position)) {
            return false;
        }
        BlockPos immutablePosition = position.immutable();
        VillageWorkCell cell = workCells.computeIfAbsent(
                VillageWorkCell.Key.from(immutablePosition), VillageWorkCell::new);
        cell.markWorkReady(gameTime);
        cell.addMatureCropWork(immutablePosition);
        return matureCropWorkQueue.add(immutablePosition);
    }

    public boolean removeMatureCropWork(BlockPos position) {
        Objects.requireNonNull(position, "position");
        releaseMatureCropPositionClaim(position);
        boolean changed = matureCropWorkQueue.remove(position);
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        if (cell != null && cell.removeMatureCropWork(position)) {
            changed = true;
            cell.clearWorkStateIfEmpty();
            if (cell.isEmpty()) {
                workCells.remove(cell.getKey(), cell);
            }
        }
        return changed;
    }

    /**
     * Validates one mature-crop index entry against the live server state.
     * The queue is only a fast work index; this method is the authoritative
     * gate immediately before a future crop-work consumer acts on an entry.
     */
    public boolean validateMatureCropWork(ServerLevel level, BlockPos position) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(position, "position");
        if (!matureCropWorkQueue.contains(position)) {
            return removeMatureCropWork(position);
        }
        if (!containsPos(position)
                || !VillageRecord.isChunkReady(level, position.getX() >> 4, position.getZ() >> 4)
                || !isMatureCropOnFarmland(level, position)) {
            return removeMatureCropWork(position);
        }
        workCells.computeIfAbsent(
                VillageWorkCell.Key.from(position), VillageWorkCell::new)
                .addMatureCropWork(position);
        return false;
    }

    /**
     * Revalidates a bounded number of mature-crop entries without loading
     * chunks. Entries in unloaded chunks are discarded because their cached
     * world state is no longer valid for work dispatch.
     */
    public VillageRecord.MatureCropVerificationResult verifyMatureCropWork(ServerLevel level, int budget) {
        Objects.requireNonNull(level, "level");
        if (budget <= 0) {
            return new VillageRecord.MatureCropVerificationResult(false, 0);
        }

        List<BlockPos> positions = new ArrayList<>();
        for (VillageWorkCell cell : workCells.values()) {
            positions.addAll(cell.getMatureCropWorkPositions());
        }
        int total = positions.size();
        if (total == 0) {
            matureCropVerificationCursor = 0;
            return new VillageRecord.MatureCropVerificationResult(false, 0);
        }

        int start = Math.floorMod(matureCropVerificationCursor, total);
        int checks = Math.min(budget, total);
        boolean changed = false;
        for (int offset = 0; offset < checks; offset++) {
            changed |= validateMatureCropWork(level, positions.get((start + offset) % total));
        }
        matureCropVerificationCursor = (start + checks) % total;
        return new VillageRecord.MatureCropVerificationResult(changed, checks);
    }

    static boolean isMatureCropOnFarmland(ServerLevel level, BlockPos position) {
        BlockState cropState = level.getBlockState(position);
        return cropState.getBlock() instanceof CropBlock crop
                && crop.isMaxAge(cropState)
                && level.getBlockState(position.below()).getBlock() instanceof FarmBlock;
    }

    /** Returns an unmodifiable flattened view for presentation and diagnostics. */
    public Set<BlockPos> getMatureCropWorkQueue() {
        return Collections.unmodifiableSet(matureCropWorkQueue);
    }

    /** Returns mature-crop positions currently claimed by active farmer leases. */
    public Set<BlockPos> getClaimedMatureCropPositions() {
        return Collections.unmodifiableSet(claimedMatureCropPositions);
    }

    /** Returns an unmodifiable view of the repair queue. */
    public Set<BlockPos> getRepairQueue() {
        return Collections.unmodifiableSet(repairQueue);
    }

    /** Returns an unmodifiable view of claimed positions. */
    public Set<BlockPos> getClaimedPositions() {
        return Collections.unmodifiableSet(claimedPositions);
    }

    /**
     * Reconciles the repair queue after a full scan. Positions still in the
     * farmland registry (already farmland again) are removed from the queue.
     * Positions with tillable blocks (dirt/grass) are kept and re-added to
     * the registry. All other positions are stale and removed.
     */
    void reconcileRepairQueue(ServerLevel level) {
        Iterator<BlockPos> it = repairQueue.iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next();
            if (owner.farmlandPositions().contains(pos)) {
                // Already farmland again: no longer needs repair
                it.remove();
            } else {
                BlockState state = level.getBlockState(pos);
                if (state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)) {
                    // Tillable: keep in repair queue and track in registry
                    owner.farmlandPositions().add(pos.immutable());
                } else {
                    // Non-tillable (stone, air, etc.): truly stale
                    it.remove();
                }
            }
        }
        claimedPositions.retainAll(repairQueue);
        synchronizeRepairCells();
    }

    /** Adds a position to the repair queue if it is in the farmland registry. */
    public boolean addToRepairQueue(BlockPos pos) {
        return addToRepairQueue(pos, 0L);
    }

    /** Adds repair work and records when its cell became ready. */
    public boolean addToRepairQueue(BlockPos pos, long gameTime) {
        Objects.requireNonNull(pos, "pos");
        if (!owner.farmlandPositions().contains(pos) || !containsPos(pos)) {
            return false;
        }
        if (repairQueue.contains(pos)) {
            VillageWorkCell cell = workCells.computeIfAbsent(
                    VillageWorkCell.Key.from(pos), VillageWorkCell::new);
            cell.markWorkReady(gameTime);
            cell.addFarmlandRepair(pos);
            return false;
        }
        addRepairQueuePosition(pos);
        workCells.get(VillageWorkCell.Key.from(pos)).markWorkReady(gameTime);
        return true;
    }

    /**
     * Rechecks whether a queued repair lies under a block. A covered repair stays queued, so it
     * is offered again once uncovered, but no farmer is sent to it meanwhile.
     */
    public boolean refreshRepairCover(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return coveredRepairs.contains(pos);
        }
        if (Blocks.FARMLAND.defaultBlockState().canSurvive(level, pos)) {
            coveredRepairs.remove(pos);
            return false;
        }
        coveredRepairs.add(pos.immutable());
        return true;
    }

    /** Removes a position from the repair queue. */
    public void removeFromRepairQueue(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        coveredRepairs.remove(pos);
        releaseRepairPositionClaim(pos);
        repairQueue.remove(pos);
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(pos));
        if (cell != null) {
            cell.removeFarmlandRepair(pos);
            cell.clearWorkStateIfEmpty();
            if (cell.isEmpty()) {
                workCells.remove(cell.getKey(), cell);
            }
        }
    }

    /**
     * Claims a repair queue position for a farmer. Returns true if the position
     * was unclaimed and in the repair queue.
     */
    public boolean claimPosition(BlockPos pos) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(pos));
        // Retain this compatibility API for non-farmer repair callers, but do
        // not create an unowned claim on a cell already leased to a farmer.
        if (repairQueue.contains(pos) && !claimedPositions.contains(pos)
                && (cell == null || cell.getActiveLease() == null)) {
            claimedPositions.add(pos.immutable());
            return true;
        }
        return false;
    }

    /** Claims a queued repair position for the farmer's active work lease. */
    public boolean claimRepairPosition(UUID farmerId, BlockPos position) {
        return claimWorkItem(farmerId,
                new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, position.asLong())).isPresent();
    }

    /** Claims a queued mature crop position for the farmer's active work lease. */
    public boolean claimMatureCropPosition(UUID farmerId, BlockPos position) {
        return claimWorkItem(farmerId,
                new WorkItem(WorkItem.Kind.MATURE_CROP, position.asLong())).isPresent();
    }

    /** Claims an attached pumpkin for the farmer's active work lease. */
    public boolean claimAttachedPumpkin(UUID farmerId, BlockPos position) {
        return claimWorkItem(farmerId,
                new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, position.asLong())).isPresent();
    }

    /** Releases one repair claim owned by the farmer's active lease. */
    public boolean releaseRepairPositionClaim(UUID farmerId, BlockPos position) {
        return releaseLeasePositionClaim(farmerId,
                new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, position.asLong()));
    }

    /** Releases one mature-crop claim owned by the farmer's active lease. */
    public boolean releaseMatureCropPositionClaim(UUID farmerId, BlockPos position) {
        return releaseLeasePositionClaim(farmerId,
                new WorkItem(WorkItem.Kind.MATURE_CROP, position.asLong()));
    }

    /** Releases an attached-pumpkin claim owned by the farmer's active lease. */
    public boolean releaseAttachedPumpkinClaim(UUID farmerId, BlockPos position) {
        return releaseLeasePositionClaim(farmerId,
                new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, position.asLong()));
    }

    /**
     * Claims one pending item for the farmer whose lease covers its cell. The claim is
     * village-, farmer-profession-, kind- and target-scoped in the village's {@link ClaimLedger}
     * and carries a generation; a second farmer, or the same farmer through a stale claim,
     * cannot take or release it.
     */
    public Optional<ClaimLedger.Claim> claimWorkItem(UUID farmerId, WorkItem item) {
        Objects.requireNonNull(farmerId, "farmerId");
        Objects.requireNonNull(item, "item");
        BlockPos position = positionOf(item);
        if (!isPending(item)) {
            return Optional.empty();
        }
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return Optional.empty();
        }
        Set<BlockPos> claims = claimSet(item.kind());
        if (claims.contains(position)) {
            return Optional.empty();
        }
        Optional<ClaimLedger.Claim> claim =
                owner.getClaimLedger().tryClaim(item.claimKey(owner.getVillageId()), farmerId);
        if (claim.isEmpty()) {
            return Optional.empty();
        }
        if (!lease.claimPosition(position)) {
            owner.getClaimLedger().release(claim.get());
            return Optional.empty();
        }
        claims.add(position.immutable());
        heldClaims.put(item, claim.get());
        return claim;
    }

    /** Releases exactly the claim a task was given; a stale generation releases nothing. */
    public boolean releaseWorkItem(UUID farmerId, WorkItem item, ClaimLedger.Claim claim) {
        if (!owner.getClaimLedger().isCurrent(claim)) {
            return false;
        }
        return releaseLeasePositionClaim(farmerId, item);
    }

    /** Whether this exact claim is still the current one on its target. */
    public boolean isClaimCurrent(ClaimLedger.Claim claim) {
        return owner.getClaimLedger().isCurrent(claim);
    }

    /** One farmer's failed item; another farmer may still be able to reach it. */
    private record HeldItem(UUID farmerId, WorkItem item) {
    }

    /**
     * Holds back, for one farmer, an item that farmer could not do, and counts the failure. The
     * count ranks the item behind untried work after the hold ends, so a target that stays
     * unreachable cannot keep the farmer from farther items. Both are village state because
     * dispatch must see them.
     */
    public void holdWorkItem(UUID farmerId, WorkItem item, long gameTime) {
        HeldItem key = new HeldItem(Objects.requireNonNull(farmerId, "farmerId"),
                Objects.requireNonNull(item, "item"));
        if (holdFailures.size() >= MAX_TRACKED_HOLDS) {
            holdFailures.clear();
            heldUntil.clear();
        }
        holdFailures.merge(key, 1, Integer::sum);
        heldUntil.put(key, gameTime + FAILED_ITEM_HOLD_TICKS);
    }

    public int workItemFailures(UUID farmerId, WorkItem item) {
        return holdFailures.getOrDefault(new HeldItem(farmerId, item), 0);
    }

    /** The fewest failures any farmer has had with any of the cell's items. */
    private int leastFailures(VillageWorkCell cell) {
        int least = Integer.MAX_VALUE;
        for (Map.Entry<WorkItem.Kind, Set<BlockPos>> entry : Map.of(
                WorkItem.Kind.FARMLAND_REPAIR, cell.getFarmlandRepairPositions(),
                WorkItem.Kind.MATURE_CROP, cell.getMatureCropWorkPositions(),
                WorkItem.Kind.ATTACHED_PUMPKIN, cell.getAttachedPumpkinPositions()).entrySet()) {
            for (BlockPos position : entry.getValue()) {
                WorkItem item = new WorkItem(entry.getKey(), position.asLong());
                int failures = 0;
                for (Map.Entry<HeldItem, Integer> failed : holdFailures.entrySet()) {
                    if (failed.getKey().item().equals(item)) {
                        failures = Math.max(failures, failed.getValue());
                    }
                }
                least = Math.min(least, failures);
            }
        }
        return least == Integer.MAX_VALUE ? 0 : least;
    }

    public boolean isWorkItemHeld(UUID farmerId, WorkItem item, long gameTime) {
        if (item.kind() == WorkItem.Kind.FARMLAND_REPAIR
                && coveredRepairs.contains(BlockPos.of(item.target()))) {
            return true;
        }
        return workItemHeldUntil(farmerId, item) > gameTime;
    }

    /** The game time until which the item is held back from the farmer, or 0. */
    public long workItemHeldUntil(UUID farmerId, WorkItem item) {
        return heldUntil.getOrDefault(new HeldItem(farmerId, item), 0L);
    }

    /** Forgets every farmer's failures with the item: it was done, or it is gone. */
    public void clearWorkItemHolds(WorkItem item) {
        heldUntil.keySet().removeIf(key -> key.item().equals(item));
        holdFailures.keySet().removeIf(key -> key.item().equals(item));
    }

    private boolean hasUnheldWork(UUID farmerId, VillageWorkCell cell, long gameTime) {
        return hasUnheld(farmerId, WorkItem.Kind.FARMLAND_REPAIR, cell.getFarmlandRepairPositions(), gameTime)
                || hasUnheld(farmerId, WorkItem.Kind.MATURE_CROP, cell.getMatureCropWorkPositions(), gameTime)
                || hasUnheld(farmerId, WorkItem.Kind.ATTACHED_PUMPKIN, cell.getAttachedPumpkinPositions(), gameTime);
    }

    private boolean hasUnheld(UUID farmerId, WorkItem.Kind kind, Set<BlockPos> positions, long gameTime) {
        for (BlockPos position : positions) {
            if (!isWorkItemHeld(farmerId, new WorkItem(kind, position.asLong()), gameTime)) {
                return true;
            }
        }
        return false;
    }

    private boolean isPending(WorkItem item) {
        BlockPos position = positionOf(item);
        return switch (item.kind()) {
            case FARMLAND_REPAIR -> repairQueue.contains(position);
            case MATURE_CROP -> matureCropWorkQueue.contains(position);
            case ATTACHED_PUMPKIN -> pumpkinWork.contains(item);
        };
    }

    private Set<BlockPos> claimSet(WorkItem.Kind kind) {
        return switch (kind) {
            case FARMLAND_REPAIR -> claimedPositions;
            case MATURE_CROP -> claimedMatureCropPositions;
            case ATTACHED_PUMPKIN -> claimedPumpkinPositions;
        };
    }

    private static BlockPos positionOf(WorkItem item) {
        return BlockPos.of(item.target());
    }

    private boolean releaseLeasePositionClaim(UUID farmerId, WorkItem item) {
        Objects.requireNonNull(farmerId, "farmerId");
        BlockPos position = positionOf(item);
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        VillageWorkCell.WorkLease lease = cell == null ? null : cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        boolean released = lease.releaseClaim(position);
        released |= claimSet(item.kind()).remove(position);
        dropLedgerClaim(item);
        return released;
    }

    private void dropLedgerClaim(WorkItem item) {
        ClaimLedger.Claim held = heldClaims.remove(item);
        if (held != null) {
            owner.getClaimLedger().release(held);
        }
    }

    private boolean releaseLeaseAndClaims(VillageWorkCell cell, UUID farmerId) {
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        if (lease == null || !lease.farmerId().equals(farmerId)) {
            return false;
        }
        releaseClaimsForLease(cell, lease);
        return cell.releaseLease(farmerId);
    }

    private void releaseClaimsForLease(VillageWorkCell cell, VillageWorkCell.WorkLease lease) {
        for (BlockPos position : lease.claimedPositions()) {
            if (cell.getFarmlandRepairPositions().contains(position)) {
                claimedPositions.remove(position);
                dropLedgerClaim(new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, position.asLong()));
            }
            if (cell.getMatureCropWorkPositions().contains(position)) {
                claimedMatureCropPositions.remove(position);
                dropLedgerClaim(new WorkItem(WorkItem.Kind.MATURE_CROP, position.asLong()));
            }
            if (cell.getAttachedPumpkinPositions().contains(position)) {
                claimedPumpkinPositions.remove(position);
                dropLedgerClaim(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, position.asLong()));
            }
        }
    }

    private void releaseRepairPositionClaim(BlockPos position) {
        claimedPositions.remove(position);
        dropLedgerClaim(new WorkItem(WorkItem.Kind.FARMLAND_REPAIR, position.asLong()));
        releasePositionFromActiveLeases(position, WorkItem.Kind.FARMLAND_REPAIR);
    }

    private void releaseMatureCropPositionClaim(BlockPos position) {
        claimedMatureCropPositions.remove(position);
        dropLedgerClaim(new WorkItem(WorkItem.Kind.MATURE_CROP, position.asLong()));
        releasePositionFromActiveLeases(position, WorkItem.Kind.MATURE_CROP);
    }

    private void releasePumpkinPositionClaim(BlockPos position) {
        claimedPumpkinPositions.remove(position);
        dropLedgerClaim(new WorkItem(WorkItem.Kind.ATTACHED_PUMPKIN, position.asLong()));
        releasePositionFromActiveLeases(position, WorkItem.Kind.ATTACHED_PUMPKIN);
    }

    private void releasePositionFromActiveLeases(BlockPos position, WorkItem.Kind kind) {
        VillageWorkCell cell = workCells.get(VillageWorkCell.Key.from(position));
        if (cell == null || !cell.containsPosition(position)) {
            return;
        }
        VillageWorkCell.WorkLease lease = cell.getActiveLease();
        boolean inCell = switch (kind) {
            case FARMLAND_REPAIR -> cell.getFarmlandRepairPositions().contains(position);
            case MATURE_CROP -> cell.getMatureCropWorkPositions().contains(position);
            case ATTACHED_PUMPKIN -> cell.getAttachedPumpkinPositions().contains(position);
        };
        if (lease != null && inCell) {
            lease.releaseClaim(position);
        }
    }

    /** Unclaims a position so another farmer can take it. */
    public void unclaimPosition(BlockPos pos) {
        releaseRepairPositionClaim(pos);
    }

    /** Clears all claimed positions. Called on server load. */
    public void clearClaimed() {
        claimedPositions.clear();
        claimedMatureCropPositions.clear();
        claimedPumpkinPositions.clear();
        releaseAllHeldClaims();
        for (VillageWorkCell cell : workCells.values()) {
            VillageWorkCell.WorkLease lease = cell.getActiveLease();
            if (lease != null) {
                for (BlockPos position : new ArrayList<>(lease.claimedPositions())) {
                    if (cell.getFarmlandRepairPositions().contains(position)
                            || cell.getMatureCropWorkPositions().contains(position)
                            || cell.getAttachedPumpkinPositions().contains(position)) {
                        lease.releaseClaim(position);
                    }
                }
            }
        }
    }

    private void releaseAllHeldClaims() {
        for (ClaimLedger.Claim claim : heldClaims.values()) {
            owner.getClaimLedger().release(claim);
        }
        heldClaims.clear();
    }

    /**
     * Returns the nearest unclaimed repair queue entry within the given range
     * of the specified position, or null if none found.
     */
    public BlockPos getNearestUnclaimedRepair(BlockPos origin, double maxRange) {
        return getNearestUnclaimedRepair(origin, maxRange, ignored -> true);
    }

    /** Returns the nearest unclaimed repair accepted by the supplied predicate. */
    @Nullable
    public BlockPos getNearestUnclaimedRepair(
            BlockPos origin, double maxRange, java.util.function.Predicate<BlockPos> acceptable) {
        return getNearestUnclaimedRepair(origin, maxRange, null, acceptable);
    }

    /** Returns the nearest acceptable repair restricted to one leased work cell. */
    @Nullable
    public BlockPos getNearestUnclaimedRepair(
            BlockPos origin, double maxRange, @Nullable VillageWorkCell.Key allowedCell,
            java.util.function.Predicate<BlockPos> acceptable) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(acceptable, "acceptable");
        double maxRangeSq = maxRange * maxRange;
        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;

        int minX = (int) Math.floor(origin.getX() - maxRange);
        int maxX = (int) Math.floor(origin.getX() + maxRange);
        int minZ = (int) Math.floor(origin.getZ() - maxRange);
        int maxZ = (int) Math.floor(origin.getZ() + maxRange);
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                VillageWorkCell.Key cellKey = new VillageWorkCell.Key(chunkX, chunkZ);
                if (allowedCell != null && !allowedCell.equals(cellKey)) {
                    continue;
                }
                VillageWorkCell cell = workCells.get(cellKey);
                if (cell == null) {
                    continue;
                }
                for (BlockPos pos : cell.getFarmlandRepairPositions()) {
                    if (!repairQueue.contains(pos)
                            || claimedPositions.contains(pos)
                            || !acceptable.test(pos)) {
                        continue;
                    }
                    double distSq = origin.distSqr(pos);
                    if (distSq <= maxRangeSq && distSq < nearestDistSq) {
                        nearestDistSq = distSq;
                        nearest = pos;
                    }
                }
            }
        }
        return nearest;
    }

    /** Returns the nearest acceptable queued crop in one leased work cell. */
    @Nullable
    public BlockPos getNearestUnclaimedMatureCrop(
            BlockPos origin, double maxRange, @Nullable VillageWorkCell.Key allowedCell,
            java.util.function.Predicate<BlockPos> acceptable) {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(acceptable, "acceptable");
        double maxRangeSq = maxRange * maxRange;
        BlockPos nearest = null;
        double nearestDistSq = Double.MAX_VALUE;

        int minX = (int) Math.floor(origin.getX() - maxRange);
        int maxX = (int) Math.floor(origin.getX() + maxRange);
        int minZ = (int) Math.floor(origin.getZ() - maxRange);
        int maxZ = (int) Math.floor(origin.getZ() + maxRange);
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                VillageWorkCell.Key cellKey = new VillageWorkCell.Key(chunkX, chunkZ);
                if (allowedCell != null && !allowedCell.equals(cellKey)) {
                    continue;
                }
                VillageWorkCell cell = workCells.get(cellKey);
                if (cell == null) {
                    continue;
                }
                for (BlockPos pos : cell.getMatureCropWorkPositions()) {
                    if (!matureCropWorkQueue.contains(pos)
                            || claimedMatureCropPositions.contains(pos)
                            || !acceptable.test(pos)) {
                        continue;
                    }
                    double distSq = origin.distSqr(pos);
                    if (distSq <= maxRangeSq && distSq < nearestDistSq) {
                        nearestDistSq = distSq;
                        nearest = pos;
                    }
                }
            }
        }
        return nearest;
    }

    /** Returns the materialized non-empty work cells owned by this village. */
    public Collection<VillageWorkCell> getWorkCells() {
        return Collections.unmodifiableCollection(workCells.values());
    }

    /** Returns a materialized cell for a position, or {@code null} when it is empty or out of bounds. */
    @Nullable
    public VillageWorkCell getWorkCell(BlockPos position) {
        Objects.requireNonNull(position, "position");
        if (!containsPos(position)) {
            return null;
        }
        return workCells.get(VillageWorkCell.Key.from(position));
    }

    /** Returns the current village-edge view of a cell's stable chunk-aligned rectangle. */
    public AABB getWorkCellBounds(VillageWorkCell.Key key) {
        Objects.requireNonNull(key, "key");
        return new VillageWorkCell(key).getBounds(owner.getBoundingBox());
    }

    public int getPendingRepairCount() {
        return repairQueue.size();
    }

    public int getPendingCropWorkCount() {
        return matureCropWorkQueue.size();
    }
}

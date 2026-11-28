package com.orangevillager61.emeraldcapitalism.entity.ai;

import com.orangevillager61.emeraldcapitalism.navigation.ClaimLedger;
import com.orangevillager61.emeraldcapitalism.world.forestry.FurnacePool;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRecord;
import com.orangevillager61.emeraldcapitalism.world.village.VillageRegistryData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tree claims for lumberjacks: one {@link ClaimLedger.Kind#TREE} claim per log on the
 * lumberjack's village ledger, plus the standing position used to work the tree. A lumberjack
 * with no village claims on a ledger kept for the level. Village ranges overlap in the wild, so a
 * log is taken if any of these ledgers holds it. A lumberjack holds at most one tree.
 *
 * <p>Nothing here is saved; a lumberjack claims again when it selects work.
 */
public final class LumberjackTreeClaims {

    private static final UUID NO_VILLAGE = new UUID(0L, 0L);
    private static final int WORK_POSITION_EXCLUSION_RADIUS = 2;
    private static final Map<ServerLevel, LevelClaims> CLAIMS = new IdentityHashMap<>();

    private LumberjackTreeClaims() {
    }

    /** Claims every log and the work position, or nothing. Any tree already held is released first. */
    static boolean tryClaim(ServerLevel level, UUID owner, @Nullable VillageRecord village,
                            Collection<BlockPos> logs, @Nullable BlockPos workPosition) {
        giveUp(level, owner);
        if (isClaimedByOther(level, owner, logs)) {
            return false;
        }
        LevelClaims existing = CLAIMS.get(level);
        if (workPosition != null && existing != null && existing.isWorkPositionTaken(workPosition)) {
            return false;
        }
        LevelClaims claims = CLAIMS.computeIfAbsent(level, ignored -> new LevelClaims());
        ClaimLedger ledger = village == null ? claims.unaffiliated : village.getClaimLedger();
        UUID villageId = village == null ? NO_VILLAGE : village.getVillageId();
        List<ClaimLedger.Claim> taken = ledger.tryClaimAll(
                logs.stream().map(log -> key(villageId, log)).toList(), owner).orElse(null);
        if (taken == null) {
            return false;
        }
        claims.held.put(owner, new Held(ledger, taken, workPosition == null ? null : workPosition.immutable()));
        return true;
    }

    /** True from the moment {@code owner} selects a tree until it finishes or gives it up. */
    static boolean holdsTree(ServerLevel level, UUID owner) {
        LevelClaims claims = CLAIMS.get(level);
        return claims != null && claims.held.containsKey(owner);
    }

    /** Prunes departed owners, then checks the logs. */
    static boolean isClaimedByOther(ServerLevel level, UUID owner, Collection<BlockPos> logs) {
        prune(level);
        return logs.stream().anyMatch(log -> isLogClaimedByOther(level, owner, log));
    }

    /** Fast check for a scan that already pruned departed owners. */
    static boolean isLogClaimedByOther(ServerLevel level, UUID owner, BlockPos log) {
        LevelClaims claims = CLAIMS.get(level);
        if (claims == null) {
            return false;
        }
        if (isHeldByOther(claims.unaffiliated, key(NO_VILLAGE, log), owner)) {
            return true;
        }
        for (VillageRecord village : VillageRegistryData.get(level).getVillages().values()) {
            if (isHeldByOther(village.getClaimLedger(), key(village.getVillageId(), log), owner)) {
                return true;
            }
        }
        return false;
    }

    /** Releases the tree {@code owner} holds in this level, for session cleanup. */
    static void releaseOwner(ServerLevel level, UUID owner) {
        LevelClaims claims = CLAIMS.get(level);
        if (claims == null) {
            return;
        }
        Held held = claims.held.remove(owner);
        if (held != null) {
            held.release();
        }
        if (claims.held.isEmpty()) {
            CLAIMS.remove(level);
        }
    }

    /** A lumberjack gives up the tree it holds, finished or not. */
    static void giveUp(ServerLevel level, UUID owner) {
        releaseOwner(level, owner);
    }

    /** Releases the claims of owners no longer in the level, and forgets claims taken back. */
    static void prune(ServerLevel level) {
        LevelClaims claims = CLAIMS.get(level);
        if (claims == null) {
            return;
        }
        Iterator<Map.Entry<UUID, Held>> iterator = claims.held.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Held> entry = iterator.next();
            Held held = entry.getValue();
            if (level.getEntity(entry.getKey()) == null
                    || held.claims().stream().noneMatch(held.ledger()::isCurrent)) {
                held.release();
                iterator.remove();
            }
        }
        if (claims.held.isEmpty()) {
            CLAIMS.remove(level);
        }
    }

    public static void clear(ServerLevel level) {
        LevelClaims claims = CLAIMS.remove(level);
        if (claims != null) {
            claims.held.values().forEach(Held::release);
        }
    }

    public static void clearAll() {
        CLAIMS.values().forEach(claims -> claims.held.values().forEach(Held::release));
        CLAIMS.clear();
    }

    private static ClaimLedger.Key key(UUID villageId, BlockPos log) {
        return new ClaimLedger.Key(villageId, FurnacePool.PROFESSION, ClaimLedger.Kind.TREE, log.asLong());
    }

    private static boolean isHeldByOther(ClaimLedger ledger, ClaimLedger.Key key, UUID owner) {
        return ledger.holder(key).filter(holder -> !holder.equals(owner)).isPresent();
    }

    private record Held(ClaimLedger ledger, List<ClaimLedger.Claim> claims, @Nullable BlockPos workPosition) {
        private void release() {
            ledger.releaseAll(claims);
        }
    }

    private static final class LevelClaims {
        private final ClaimLedger unaffiliated = new ClaimLedger();
        private final Map<UUID, Held> held = new HashMap<>();

        private boolean isWorkPositionTaken(BlockPos workPosition) {
            int radius = WORK_POSITION_EXCLUSION_RADIUS;
            return held.values().stream().anyMatch(other -> other.workPosition() != null
                    && other.workPosition().distSqr(workPosition) <= (double) radius * radius);
        }
    }
}

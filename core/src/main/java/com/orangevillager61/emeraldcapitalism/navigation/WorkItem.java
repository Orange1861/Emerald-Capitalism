package com.orangevillager61.emeraldcapitalism.navigation;

import java.util.Objects;
import java.util.UUID;

/**
 * One exact unit of village work, named by what it is and where it is. It carries no behavior:
 * the task that executes it lives in the Brain behavior, and the claim that reserves it lives in
 * the village's {@link ClaimLedger}.
 *
 * <p>{@code target} is a packed block position ({@code BlockPos.asLong()}). The block is the
 * work block itself: the mature crop, the attached pumpkin, or the farmland to repair.
 */
public record WorkItem(Kind kind, long target) {

    /** The profession farm work is dispatched to; claims are scoped by it. */
    public static final String FARMER = "farmer";

    /** The kinds of village work a farmer is given. */
    public enum Kind {
        MATURE_CROP(ClaimLedger.Kind.MATURE_CROP),
        ATTACHED_PUMPKIN(ClaimLedger.Kind.ATTACHED_PUMPKIN),
        FARMLAND_REPAIR(ClaimLedger.Kind.FARMLAND_REPAIR);

        private final ClaimLedger.Kind claimKind;

        Kind(ClaimLedger.Kind claimKind) {
            this.claimKind = claimKind;
        }

        public ClaimLedger.Kind claimKind() {
            return claimKind;
        }

        public String profession() {
            return FARMER;
        }
    }

    public WorkItem {
        Objects.requireNonNull(kind, "kind");
    }

    public int chunkX() {
        return blockX(target) >> 4;
    }

    public int chunkZ() {
        return blockZ(target) >> 4;
    }

    /** The claim that reserves this item for one village's farmers. */
    public ClaimLedger.Key claimKey(UUID villageId) {
        return new ClaimLedger.Key(villageId, kind.profession(), kind.claimKind(), target);
    }

    /** Same layout as {@code BlockPos.asLong()}. */
    public static int blockX(long packed) {
        return (int) (packed >> 38);
    }

    public static int blockZ(long packed) {
        return (int) (packed << 26 >> 38);
    }

    public static int blockY(long packed) {
        return (int) (packed << 52 >> 52);
    }
}

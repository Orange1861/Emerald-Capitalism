package com.orangevillager61.emeraldcapitalism.world.forestry;

/**
 * Platform-free allocation rules for a lumberjack's log-to-charcoal production.
 *
 * <p>Market rates are expressed as item units per emerald. The reciprocal is
 * therefore the item's value in emeralds, so the charcoal-to-log value ratio is
 * {@code logRate / charcoalRate}.</p>
 */
public final class CharcoalProductionPolicy {
    public static final double DEFAULT_SHARE = 0.50D;
    public static final double MIN_SHARE = 0.20D;
    public static final double MAX_SHARE = 0.80D;
    public static final double MAX_PENDING_QUOTA = 1_000_000.0D;
    public static final int MIN_CHARCOAL_BATCH_LOGS = 8;
    /** Harvesting never raises a quota above two batches. */
    public static final double QUOTA_CAP = 2.0D * MIN_CHARCOAL_BATCH_LOGS;
    /** Charcoal a lumberjack never sells, so the next batch has fuel. */
    public static final int SPARE_CHARCOAL = 1;

    private static final double SHARE_SENSITIVITY = 0.20D;
    private static final double LOG_TWO = Math.log(2.0D);

    private CharcoalProductionPolicy() {
    }

    /**
     * Returns the fraction of newly harvested logs assigned to charcoal.
     * Equal prices produce 50%; a two-to-one charcoal premium produces 70%.
     */
    public static double charcoalShare(double logRate, double charcoalRate) {
        if (!isPositiveFinite(logRate) || !isPositiveFinite(charcoalRate)) {
            return DEFAULT_SHARE;
        }

        double valueRatio = logRate / charcoalRate;
        if (!isPositiveFinite(valueRatio)) {
            return DEFAULT_SHARE;
        }

        double share = DEFAULT_SHARE + SHARE_SENSITIVITY * (Math.log(valueRatio) / LOG_TWO);
        return clamp(share, MIN_SHARE, MAX_SHARE);
    }

    /**
     * Adds newly harvested logs to the persistent whole-log conversion quota, up to
     * {@link #QUOTA_CAP}. Quota already above the cap is kept, not cut. Logs beyond the cap are
     * ordinary logs.
     */
    public static double accrueQuota(double pendingQuota, int newlyHarvestedLogs, double share) {
        double safeQuota = sanitizeQuota(pendingQuota);
        if (newlyHarvestedLogs <= 0) {
            return safeQuota;
        }

        double safeShare = isFinite(share) ? clamp(share, MIN_SHARE, MAX_SHARE) : DEFAULT_SHARE;
        double accrued = safeQuota + newlyHarvestedLogs * safeShare;
        return Math.min(accrued, Math.max(safeQuota, QUOTA_CAP));
    }

    /**
     * Owes {@code conversions} again after loaded logs were lost before smelting. Each counts in
     * full: the market share applies only to newly harvested logs.
     */
    public static double refundConversions(double pendingQuota, int conversions) {
        double safeQuota = sanitizeQuota(pendingQuota);
        if (conversions <= 0) {
            return safeQuota;
        }
        return clampFinite(safeQuota + conversions, 0.0D, MAX_PENDING_QUOTA);
    }

    /** Returns the number of complete log conversions currently owed. */
    public static int wholeConversions(double pendingQuota, int availableLogs) {
        if (availableLogs <= 0 || !isFinite(pendingQuota) || pendingQuota <= 0.0D) {
            return 0;
        }
        return Math.min(availableLogs, (int) Math.min(MAX_PENDING_QUOTA, Math.floor(pendingQuota)));
    }

    /** Returns assigned conversions only when a complete charcoal batch can start. */
    public static int readyBatchConversions(double pendingQuota, int availableLogs) {
        int conversions = wholeConversions(pendingQuota, availableLogs);
        return conversions >= MIN_CHARCOAL_BATCH_LOGS ? conversions : 0;
    }

    /**
     * Logs withheld from sale for the next batch only: up to eight owed logs, plus one to burn
     * as planks when there is no charcoal to fuel it.
     */
    public static int logsReservedForNextBatch(double pendingQuota, int heldLogs, int heldCharcoal) {
        int nextBatch = Math.min(MIN_CHARCOAL_BATCH_LOGS, wholeConversions(pendingQuota, heldLogs));
        if (nextBatch == 0) {
            return 0;
        }
        return Math.min(heldLogs, heldCharcoal > 0 ? nextBatch : nextBatch + 1);
    }

    /** Whole logs that wooden planks can smelt: each plank burns for one and a half. */
    public static int conversionsFromPlanks(int planks) {
        return planks <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, planks * 3L / 2L);
    }

    /** Removes successfully completed conversions from the pending quota. */
    public static double afterConversions(double pendingQuota, int convertedLogs) {
        double safeQuota = sanitizeQuota(pendingQuota);
        if (convertedLogs <= 0) {
            return safeQuota;
        }
        return Math.max(0.0D, safeQuota - convertedLogs);
    }

    /** Returns whether a quota can be accepted by the persisted schema. */
    public static boolean isValidQuota(double quota) {
        return isFinite(quota) && quota >= 0.0D && quota <= MAX_PENDING_QUOTA;
    }

    /** Clamps malformed or out-of-range persisted quota values safely. */
    public static double sanitizeQuota(double quota) {
        return clampFinite(quota, 0.0D, MAX_PENDING_QUOTA);
    }

    private static boolean isPositiveFinite(double value) {
        return isFinite(value) && value > 0.0D;
    }

    private static boolean isFinite(double value) {
        return Double.isFinite(value);
    }

    private static double clampFinite(double value, double min, double max) {
        return !isFinite(value) ? min : clamp(value, min, max);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}

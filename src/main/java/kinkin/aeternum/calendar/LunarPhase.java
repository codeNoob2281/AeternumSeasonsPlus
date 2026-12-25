package kinkin.aeternum.calendar;

/**
 * 月相枚举（按世界日期的八等分循环）。
 */
public enum LunarPhase {
    FULL_MOON,
    WANING_GIBBOUS,
    LAST_QUARTER,
    WANING_CRESCENT,
    NEW_MOON,
    WAXING_CRESCENT,
    FIRST_QUARTER,
    WAXING_GIBBOUS;

    private static final LunarPhase[] CYCLE = values();

    /**
     * 按世界总时间（tick）计算月相。
     */
    public static LunarPhase atFullTime(long fullTime) {
        long worldDay = Math.floorDiv(fullTime, 24000L);
        return CYCLE[Math.floorMod(worldDay, CYCLE.length)];
    }
}

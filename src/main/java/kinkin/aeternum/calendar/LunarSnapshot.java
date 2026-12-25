package kinkin.aeternum.calendar;

import java.util.UUID;

/**
 * 某个世界当前时刻的月相快照。
 *
 * @param world    世界 UUID
 * @param worldDay 世界日序号（{@code floorDiv(fullTime, 24000)}）
 * @param phase    月相
 */
public record LunarSnapshot(UUID world, long worldDay, LunarPhase phase) {

    /**
     * 按世界 UUID 与当前世界总时间构造月相快照。
     */
    public static LunarSnapshot from(UUID world, long fullTime) {
        return new LunarSnapshot(world, Math.floorDiv(fullTime, 24000L), LunarPhase.atFullTime(fullTime));
    }
}

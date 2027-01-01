package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.calendar.CalendarChannel;
import kinkin.aeternum.calendar.Season;

/**
 * 适配层日历快照（对应上游 {@code calendar.CalendarSnapshot} 的 8 字段 record）。
 *
 * <p>crops 包只消费 {@link #season()} 与 {@code Optional.isPresent()}，其余字段按当前
 * {@code SeasonService} 状态尽力填充。</p>
 *
 * @param channel           日历频道
 * @param day               当前周期内的第几天（从 1 开始）
 * @param year              当前年份（从 1 开始）
 * @param season            当前季节
 * @param periodId          当前周期标识；月份模式为月份 id，否则为小写季节名
 * @param periodDisplayName 当前周期显示名；月份模式为月份显示名，否则为季节名
 * @param periodDays        当前周期（季节或月份）的天数
 * @param absoluteDay       按年份与当前周期天数折算的连续天数
 */
public record CalendarSnapshot(
        CalendarChannel channel,
        int day,
        int year,
        Season season,
        String periodId,
        String periodDisplayName,
        int periodDays,
        long absoluteDay) {
}

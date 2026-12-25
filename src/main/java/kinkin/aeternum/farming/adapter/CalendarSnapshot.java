package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.calendar.CalendarChannel;
import kinkin.aeternum.calendar.Season;

/**
 * 适配层日历快照（对应上游 {@code calendar.CalendarSnapshot} 的 8 字段 record）。
 *
 * <p>crops 包只消费 {@link #season()} 与 {@code Optional.isPresent()}，其余字段按当前
 * {@code SeasonService} 状态尽力填充。</p>
 */
public record CalendarSnapshot(CalendarChannel channel, int day, int year, Season season, String periodId, String periodDisplayName, int periodDays, long absoluteDay) {
}

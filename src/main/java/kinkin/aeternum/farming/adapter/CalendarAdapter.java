package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.calendar.CalendarChannel;
import kinkin.aeternum.calendar.CalendarState;
import kinkin.aeternum.calendar.LunarSnapshot;
import kinkin.aeternum.calendar.Season;
import kinkin.aeternum.calendar.SeasonService;
import org.bukkit.World;

import java.util.Locale;
import java.util.Optional;

/**
 * 适配上游 {@code calendar.CalendarService} 的日历访问门面。
 *
 * <p>把当前 {@link SeasonService} 的频道状态桥接为农业模块所需的查询：
 * {@link #snapshot(World)} 将启用频道的状态封装为 8 字段 {@link CalendarSnapshot}；
 * {@link #lunar(World)} 仅在主世界环境且频道为 {@link CalendarChannel#OVERWORLD} 时返回
 * {@link LunarSnapshot#from} 的结果；{@link #channel(World)} 返回
 * {@link SeasonService#resolveChannel} 的结果；{@link #getStateCopy(World)} 直接透传。</p>
 */
public final class CalendarAdapter {
    private final SeasonService seasons;

    /**
     * 创建日历适配器。
     *
     * @param seasons 当前日历服务
     */
    public CalendarAdapter(SeasonService seasons) {
        this.seasons = seasons;
    }

    /**
     * 返回世界所属频道的日历快照。
     *
     * <p>世界为 {@code null}、无法解析频道或频道未启用时返回空。月份模式下优先使用
     * 月份标识/显示名，否则回退为小写季节名/季节名。</p>
     *
     * @param world 目标世界
     * @return 当前日历快照；世界不可用或频道未启用时为空
     */
    public Optional<CalendarSnapshot> snapshot(World world) {
        if (world == null) {
            return Optional.empty();
        }

        CalendarChannel channel = this.seasons.resolveChannel(world);
        if (channel == null || !this.seasons.isChannelEnabled(channel)) {
            return Optional.empty();
        }

        CalendarState state = this.seasons.getStateCopy(world);
        int periodDays = this.seasons.getDaysPerSeason(channel);
        String monthId = this.seasons.getCurrentMonthId(channel);
        String monthDisplay = this.seasons.getCurrentMonthDisplayName(channel);
        String periodId = monthId != null ? monthId : state.season.name().toLowerCase(Locale.ROOT);
        String periodDisplayName = monthDisplay != null ? monthDisplay : state.season.name();
        // 按周期天数把“年 + 周期内天数”折算为从 1 开始的连续天数，年、日至少按 1 计。
        long absoluteDay = (long) (Math.max(1, state.year) - 1) * Math.max(1, periodDays)
                + Math.max(1, state.day);
        return Optional.of(new CalendarSnapshot(channel, state.day, state.year, state.season,
                periodId, periodDisplayName, periodDays, absoluteDay));
    }

    /**
     * 返回世界解析到的日历频道；无法解析或世界为 {@code null} 时为空。
     */
    public Optional<CalendarChannel> channel(World world) {
        return Optional.ofNullable(this.seasons.resolveChannel(world));
    }

    /**
     * 返回世界当前日历状态的副本（与 {@link SeasonService#getStateCopy(World)} 一致）。
     */
    public CalendarState getStateCopy(World world) {
        return this.seasons.getStateCopy(world);
    }

    /**
     * 返回世界的月相快照。
     *
     * <p>仅主世界环境且解析到主世界频道时可用；下界、末地或未启用主世界频道时返回空。</p>
     */
    public Optional<LunarSnapshot> lunar(World world) {
        if (world == null || world.getEnvironment() != World.Environment.NORMAL) {
            return Optional.empty();
        }

        if (this.seasons.resolveChannel(world) != CalendarChannel.OVERWORLD) {
            return Optional.empty();
        }

        return Optional.of(LunarSnapshot.from(world.getUID(), world.getFullTime()));
    }

    /**
     * 当前世界所处的季节（无频道时按 {@link Season#SPRING} 兜底，与 {@code getStateCopy} 一致）。
     */
    public Season season(World world) {
        return this.seasons.getStateCopy(world).season;
    }
}

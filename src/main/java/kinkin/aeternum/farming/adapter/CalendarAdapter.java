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
 * <p>{@code snapshot(World)} → 当前 {@link SeasonService} 频道状态包成 8 字段
 * {@link CalendarSnapshot}；{@code lunar(World)} → 仅主世界频道 + 主世界环境时返回
 * {@link LunarSnapshot#from}；{@code channel(World)} → {@link SeasonService#resolveChannel}；
 * {@code getStateCopy(World)} 透传。</p>
 */
public final class CalendarAdapter {
    private final SeasonService seasons;

    public CalendarAdapter(SeasonService seasons) {
        this.seasons = seasons;
    }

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
        long absoluteDay = (long) (Math.max(1, state.year) - 1) * Math.max(1, periodDays) + Math.max(1, state.day);
        return Optional.of(new CalendarSnapshot(channel, state.day, state.year, state.season, periodId, periodDisplayName, periodDays, absoluteDay));
    }

    public Optional<CalendarChannel> channel(World world) {
        return Optional.ofNullable(this.seasons.resolveChannel(world));
    }

    public CalendarState getStateCopy(World world) {
        return this.seasons.getStateCopy(world);
    }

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

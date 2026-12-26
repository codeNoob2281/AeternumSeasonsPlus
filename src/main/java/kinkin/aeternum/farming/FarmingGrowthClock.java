package kinkin.aeternum.farming;

import java.util.Set;
import kinkin.aeternum.calendar.Season;

/**
 * 农业生长时钟：不直接操作方块，只根据传入的植物状态与配置计算一个调度间隔后的阶段和阶段内进度。
 *
 * <p>{@link #advance(FarmingChunkData.Plant, FarmingSettings.Plant, int, Season, boolean, boolean, double)}
 * 先按季节倍率把间隔换算为有效 tick，再交给通用推进函数做溢出保护与阶段校验；若中途某阶段被
 * {@link FarmingSettings.Plant#allowsStage(int, Season, boolean)} 禁止，会停在进入该阶段之前，
 * 并把进度补到上一阶段末尾。所有计算只依赖传入参数，不访问世界状态或随机源。
 */
final class FarmingGrowthClock {
    private FarmingGrowthClock() {
    }

    /** 按默认倍率 1.0 推进，等价于传入 {@code multiplier = 1.0} 的重载。 */
    static State advance(FarmingChunkData.Plant plant, FarmingSettings.Plant species, int interval, Season season, boolean greenhouse, boolean conditions) {
        return advance(plant, species, interval, season, greenhouse, conditions, 1.0);
    }

    /**
     * 从已保存的植物状态推进一个调度间隔。
     *
     * <p>先沿用保存的阶段，并把进度上限截到 {@code growthTicks - 1}；再按有效 tick 推进，
     * 最后逐阶段检查 {@code allowsStage}。一旦某个阶段不允许进入，返回该阶段的前一阶段
     * 并把进度置为阶段末尾（{@code ticks - 1}），而不保留部分推进结果。
     */
    static State advance(FarmingChunkData.Plant plant, FarmingSettings.Plant species, int interval, Season season, boolean greenhouse, boolean conditions, double multiplier) {
        long ticks = species.growthTicks();
        State current = new State(plant.stage(), Math.min(ticks - 1L, plant.progressTicks()));
        State next = advance(
                current,
                species.stages(),
                ticks,
                Math.round(species.observedTicks(interval, season, greenhouse) * multiplier),
                season,
                species.seasons(),
                greenhouse,
                conditions,
                true);

        for (int stage = current.stage() + 1; stage <= next.stage(); stage++) {
            if (!species.allowsStage(stage, season, greenhouse)) {
                return new State(stage - 1, ticks - 1L);
            }
        }
        return next;
    }

    /**
     * 通用推进函数：校验输入后，把观察到的 tick 累加到当前阶段进度；跨过阶段边界时进位，
     * 达到最终阶段时进度归零。只有连续观察、条件有效且处于温室或当前季节允许时才推进，
     * 否则原样返回 {@code current}。
     *
     * <p>剩余阶段所需 tick 的乘法与累计 tick 的加法都做了 {@link Long} 溢出保护：
     * 溢出时钳制为 {@link Long#MAX_VALUE}，使进度比较保持单调而不回绕成负数。
     *
     * @throws IllegalArgumentException 任一输入不满足阶段、tick 或进度范围约束
     */
    static State advance(State current, int finalStage, long ticksPerStage, long observedTicks, Season season, Set<Season> allowedSeasons, boolean greenhouse, boolean conditionsValid, boolean continuouslyObserved) {
        if (finalStage < 0
                || ticksPerStage <= 0L
                || observedTicks < 0L
                || current.stage() < 0
                || current.stage() > finalStage
                || current.progressTicks() < 0L
                || current.progressTicks() >= ticksPerStage) {
            throw new IllegalArgumentException();
        }

        if (!continuouslyObserved
                || !conditionsValid
                || !(greenhouse || allowedSeasons.contains(season))
                || current.stage() == finalStage) {
            return current;
        }

        long remainingStages = finalStage - current.stage();
        long needed = remainingStages > Long.MAX_VALUE / ticksPerStage
                ? Long.MAX_VALUE
                : remainingStages * ticksPerStage;
        long progress = observedTicks > Long.MAX_VALUE - current.progressTicks()
                ? Long.MAX_VALUE
                : current.progressTicks() + observedTicks;
        if (progress >= needed) {
            return new State(finalStage, 0L);
        }
        return new State(current.stage() + (int)(progress / ticksPerStage), progress % ticksPerStage);
    }

    /**
     * 生长状态快照：{@code stage} 为当前阶段下标，{@code progressTicks} 为该阶段内已累计的 tick。
     * 推进到最终阶段时进度归零；未推进时可能原样保留调用方传入的进度。
     */
    record State(int stage, long progressTicks) {
    }
}

package kinkin.aeternum.farming;

import kinkin.aeternum.calendar.LunarPhase;
import kinkin.aeternum.calendar.Season;

/**
 * 作物生长与骨粉可用性的判定策略。
 *
 * <p>综合 {@link CropSettings} 中的倍率配置、{@link CropRule} 的光照门槛与
 * {@link Context} 描述的环境（季节、天气、月相、光照），把一次随机数结果换算为
 * 是否取消生长以及额外提升的年龄阶段数。除构造时注入的只读配置外不保存可变状态，可被并发调用。</p>
 */
final class CropGrowthPolicy {
    private final CropSettings settings;

    CropGrowthPolicy(CropSettings settings) {
        this.settings = settings;
    }

    /**
     * 评估一次作物生长。
     *
     * @param random 调用方提供的 [0, 1) 随机数；仅在速度小于 1 或需要判定小数部分时参与比较
     * @return 取消标记与额外年龄数
     */
    Decision evaluate(CropRule rule, Context context, double random) {
        if (freezesAtNight(context)) {
            return new Decision(true, 0);
        }

        double speed = 0.0;
        switch (context.environment()) {
            case GREENHOUSE -> {
                speed = 1.0;
                if (context.light() < rule.requiredLight()) {
                    speed *= this.settings.lowLightMultiplier();
                }
                if (context.season() == Season.WINTER) {
                    speed += this.settings.greenhouse().winterBonus();
                }
            }
            case UNDERGROUND -> {
                // 地下光照不足时直接停止生长，而不是像露天/温室那样只减速。
                if (context.light() < rule.undergroundLight()) {
                    return new Decision(true, 0);
                }
                speed = this.settings.undergroundSlowMultiplier();
            }
            case OUTDOOR -> {
                speed = context.seasonAllowed() ? 1.0 : this.settings.offSeasonGrowthChance();
                if (context.light() < rule.requiredLight()) {
                    speed *= this.settings.lowLightMultiplier();
                }
                if (context.seasonAllowed() && context.raining()) {
                    speed += this.settings.rainGrowthBonus();
                }
            }
        }

        if (context.night() && context.moon() == LunarPhase.FULL_MOON) {
            speed += this.settings.moon().fullGrowthBonus();
        }

        if (speed <= 0.0) {
            return new Decision(true, 0);
        }
        if (speed < 1.0) {
            // 速度不足 1 时，以该速度作为概率决定本次是否照常生长一级。
            return new Decision(random >= speed, 0);
        }

        // 速度超过 1 时，整数部分必定增长，小数部分再概率性地多增长一级。
        double extra = speed - 1.0;
        int ages = (int) Math.floor(extra);
        if (random < extra - ages) {
            ages++;
        }
        return new Decision(false, ages);
    }

    /**
     * 判断当前是否可使用骨粉。
     *
     * @param random 仅露天反季节时用于与 {@code bone_meal_off_season_chance} 比较
     */
    boolean boneMealAllowed(CropRule rule, Context context, double random) {
        if (freezesAtNight(context)) {
            return false;
        }
        if (context.environment() == CropEnvironment.GREENHOUSE) {
            return true;
        }
        if (context.environment() == CropEnvironment.UNDERGROUND) {
            return context.light() >= rule.undergroundLight();
        }
        return context.seasonAllowed() || random < this.settings.boneMealOffSeasonChance();
    }

    /**
     * 新月夜晚是否完全冻结生长（骨粉同样失效）。
     *
     * <p>先判断夜晚与月相、再读取配置开关，保持与原始判定一致的短路顺序。</p>
     */
    private boolean freezesAtNight(Context context) {
        return context.night()
                && context.moon() == LunarPhase.NEW_MOON
                && this.settings.moon().newMoonFreezesAtNight();
    }

    /**
     * 判定所需的生长上下文快照。
     *
     * @param pestRefuge 是否处于害虫避难所附近（由调用方结合配置计算）
     */
    record Context(CropEnvironment environment, Season season, boolean seasonAllowed, int light, boolean raining, boolean night, LunarPhase moon, boolean pestRefuge) {
    }

    /**
     * 生长判定结果。
     *
     * @param cancel    是否取消本次生长
     * @param extraAges 额外增加的年龄阶段数
     */
    record Decision(boolean cancel, int extraAges) {
    }
}

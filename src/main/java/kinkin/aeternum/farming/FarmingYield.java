package kinkin.aeternum.farming;

import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import org.bukkit.block.Block;

/**
 * 成熟作物的产量解析器。
 *
 * <p>把 {@link FarmingSettings.Plant} 的收获配置与当前日历季节、温室状态结合，
 * 换算为 {@link FarmingHarvestPolicy.Species}（携带本次可收获数量），供
 * {@link FarmingHarvestPolicy} 决定掉落物与植株后续状态。</p>
 *
 * <p>非成熟阶段直接以 0 产量构造，不读取日历也不做温室检测，避免多余的随机数与方块查询。</p>
 */
record FarmingYield(CalendarAdapter calendar, GreenhouseDetector greenhouse) {
    FarmingHarvestPolicy.Species resolve(Block block, FarmingSettings.Plant species, int stage) {
        if (stage != species.stages()) {
            return species.harvestPolicy(0);
        }

        boolean inSeason = this.calendar.snapshot(block.getWorld())
                .map(date -> species.fruitSeasons().contains(date.season()))
                .orElse(false);
        Rules rules = species.harvest();
        // 当季且 optimal 与 greenhouse 区间相同时，无需做温室检测（结果必然一致）。
        boolean checkRoof = !inSeason || !rules.optimal().equals(rules.greenhouse());
        int amount = rules.mature(inSeason, checkRoof && this.greenhouse.isGreenhouse(block, species), ThreadLocalRandom.current());
        return species.harvestPolicy(amount);
    }

    /**
     * 闭区间产量范围。
     */
    record Range(int min, int max) {
        int roll(RandomGenerator random) {
            return this.min == this.max ? this.min : random.nextInt(this.min, this.max + 1);
        }

        String label() {
            return this.min == this.max ? String.valueOf(this.min) : this.min + "-" + this.max;
        }
    }

    /**
     * 各情形下的单次收获产量规则。
     *
     * @param early      提前一阶段收获时的产量
     * @param offSeason  露天反季节时的固定产量
     * @param optimal    露天当季的产量区间
     * @param greenhouse 温室内的产量区间
     */
    record Rules(int early, int offSeason, Range optimal, Range greenhouse) {
        int mature(boolean inSeason, boolean sheltered, RandomGenerator random) {
            if (sheltered) {
                return this.greenhouse.roll(random);
            }
            return inSeason ? this.optimal.roll(random) : this.offSeason;
        }
    }
}

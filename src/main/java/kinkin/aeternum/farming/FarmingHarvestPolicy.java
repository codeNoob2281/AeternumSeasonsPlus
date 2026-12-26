package kinkin.aeternum.farming;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 自定义作物的收获与破坏规则（纯函数策略）。
 *
 * <p>根据物种定义与当前阶段计算掉落物、是否移除植株以及下一阶段：成熟阶段按
 * {@link Species#matureProduce()} 产出，提前一阶段按 {@link Species#earlyProduce()} 产出，
 * 其余阶段无产出。可重复收获的作物成熟采摘后回到 {@link Species#regrowthStage()}，
 * 不可重复收获的作物则按破坏处理（掉落种子与当前产量）。</p>
 */
final class FarmingHarvestPolicy {
    private FarmingHarvestPolicy() {
    }

    private static int amount(Species species, int stage) {
        if (stage == species.matureStage()) {
            return species.matureProduce();
        }
        return stage == species.matureStage() - 1 ? species.earlyProduce() : 0;
    }

    /**
     * 破坏植株：总是掉落种子，并在有产量时合并同类掉落物。
     */
    static Result breakPlant(Species species, int stage) {
        checkStage(species, stage);
        LinkedHashMap<String, Integer> drops = new LinkedHashMap<>();
        drops.merge(species.seed(), species.seedsOnBreak(), Integer::sum);
        int produce = amount(species, stage);
        if (produce > 0) {
            drops.merge(species.produce(), produce, Integer::sum);
        }
        return new Result(Map.copyOf(drops), true, 0);
    }

    /**
     * 收获植株：无产量时不移除也不改变阶段；可重复收获的作物保留植株并回到再生阶段。
     */
    static Result harvest(Species species, int stage) {
        checkStage(species, stage);
        int produce = amount(species, stage);
        if (produce == 0) {
            return new Result(Map.of(), false, stage);
        }
        if (!species.reusable()) {
            return breakPlant(species, stage);
        }
        return new Result(Map.of(species.produce(), produce), false, species.regrowthStage());
    }

    static void checkStage(Species species, int stage) {
        if (stage < 0 || stage > species.matureStage()) {
            throw new IllegalArgumentException();
        }
    }

    /**
     * 单种作物的收获参数（由 {@link FarmingSettings.Plant#harvestPolicy(int)} 构造）。
     *
     * @param seed          种子物品 id（破坏时掉落）
     * @param produce       产物物品 id
     * @param matureStage   成熟阶段
     * @param seedsOnBreak  破坏时掉落的种子数量（至少 1）
     * @param matureProduce 本次成熟收获的产量
     * @param reusable      是否可重复收获（采摘后不破坏植株）
     * @param regrowthStage 重复收获后回退到的阶段，必须小于 {@code matureStage}
     * @param earlyProduce  提前一阶段收获的产量（可为 0）
     */
    record Species(String seed, String produce, int matureStage, int seedsOnBreak, int matureProduce, boolean reusable, int regrowthStage, int earlyProduce) {
        Species {
            if (seed == null || seed.isBlank() || produce == null || produce.isBlank()
                    || earlyProduce < 0 || matureStage < 1 || seedsOnBreak < 1 || matureProduce < 0
                    || regrowthStage < 0 || regrowthStage >= matureStage) {
                throw new IllegalArgumentException();
            }
        }
    }

    /**
     * 一次收获/破坏的计算结果。
     *
     * @param drops       物品 id 到数量的掉落表
     * @param removePlant 是否需要从区块数据中移除植株
     * @param nextStage   不移除时植株进入的阶段
     */
    record Result(Map<String, Integer> drops, boolean removePlant, int nextStage) {
    }
}

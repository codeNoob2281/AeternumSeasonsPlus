package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.legacy.farming.CompostService;
import org.bukkit.block.Block;

/**
 * 适配上游 {@code farming.CompostService} 的堆肥增益查询。
 *
 * <p>保留当前（legacy）{@link CompostService} 实体：{@code growthMultiplier}/{@code extraAges}
 * 仅当方块位于已登记成熟堆肥（READY_LAND）影响范围内时生效；{@code start()/stop()} 代理
 * {@link CompostService#register()}/{@link CompostService#unregister()}。</p>
 */
public final class CompostAdapter {
    private final CompostService compost;
    private final double growthMultiplier;

    public CompostAdapter(CompostService compost, double growthMultiplier) {
        this.compost = compost;
        this.growthMultiplier = growthMultiplier;
    }

    /**
     * 成熟堆肥（施肥土）的成长倍率；不在影响范围时 1.0。
     */
    public double growthMultiplier(Block block) {
        return this.compost != null && this.compost.isMatureCompostNear(block) ? this.growthMultiplier : 1.0;
    }

    /**
     * 成熟堆肥（施肥土）的额外年龄步数；不在影响范围时 0。
     */
    public int extraAges(Block block) {
        return this.compost != null && this.compost.isMatureCompostNear(block) ? 1 : 0;
    }

    public void start() {
        if (this.compost != null) {
            this.compost.register();
        }
    }

    public void stop() {
        if (this.compost != null) {
            this.compost.unregister();
        }
    }
}

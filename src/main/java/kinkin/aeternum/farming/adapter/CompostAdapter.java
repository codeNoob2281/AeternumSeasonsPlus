package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.legacy.farming.CompostService;
import org.bukkit.block.Block;

/**
 * 适配上游 {@code farming.CompostService} 的堆肥增益查询。
 *
 * <p>保留当前（legacy）{@link CompostService} 实体：{@link #growthMultiplier(Block)} 与
 * {@link #extraAges(Block)} 仅在方块位于已登记成熟堆肥（READY_LAND）影响范围内时生效；
 * {@link #start()}/{@link #stop()} 分别代理 {@link CompostService#register()}/
 * {@link CompostService#unregister()}。</p>
 */
public final class CompostAdapter {
    private final CompostService compost;
    private final double growthMultiplier;

    /**
     * 创建堆肥适配器。
     *
     * @param compost          当前 legacy 堆肥服务；可为 {@code null}，此时不提供增益且启停为空操作
     * @param growthMultiplier 成熟堆肥范围内的成长倍率
     */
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

    /**
     * 注册堆肥服务；未提供 {@link CompostService} 时为空操作。
     */
    public void start() {
        if (this.compost != null) {
            this.compost.register();
        }
    }

    /**
     * 注销堆肥服务；未提供 {@link CompostService} 时为空操作。
     */
    public void stop() {
        if (this.compost != null) {
            this.compost.unregister();
        }
    }
}

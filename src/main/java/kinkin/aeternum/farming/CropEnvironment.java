package kinkin.aeternum.farming;

/**
 * 作物所处的生长环境分类。
 *
 * <p>由 {@link GreenhouseDetector} 判定，{@link CropGrowthPolicy} 与
 * {@code SeasonalCropService} 据此选择生长速度、光照门槛与骨粉可用性规则。</p>
 */
public enum CropEnvironment {
    /** 露天：能看到天空，受季节、降雨与月相影响。 */
    OUTDOOR,
    /** 温室：上方有配置的玻璃屋顶，可越冬并获得冬季加成。 */
    GREENHOUSE,
    /** 地下：被非玻璃方块遮蔽，生长缓慢且需要满足地下光照门槛。 */
    UNDERGROUND
}

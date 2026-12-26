package kinkin.aeternum.farming;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;

/**
 * 单个作物的季节种植规则。
 *
 * <p>由 {@link CropSettings#load(java.io.File)} 从 {@code seasonal_crops.crops} 解析生成，
 * 记录作物与种子物品、可种植季节以及露天/地下的光照门槛。{@code allowedSeasons}
 * 在构造时复制为不可变的枚举集合，防止外部修改影响共享规则。</p>
 *
 * @param crop             作物方块材质
 * @param seed             种子物品材质
 * @param allowedSeasons   允许生长的季节（不可变、非空）
 * @param requiredLight    露天与温室下的最低光照等级
 * @param undergroundLight 地下生长所需的最低光照等级
 */
public record CropRule(Material crop, Material seed, Set<Season> allowedSeasons, int requiredLight, int undergroundLight) {
    public CropRule {
        allowedSeasons = Collections.unmodifiableSet(EnumSet.copyOf(allowedSeasons));
    }
}

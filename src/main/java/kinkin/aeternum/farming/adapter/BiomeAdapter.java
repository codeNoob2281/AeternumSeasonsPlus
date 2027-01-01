package kinkin.aeternum.farming.adapter;

import kinkin.aeternum.world.BiomeSpoofAdapter;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;

/**
 * 适配上游 {@code world.BiomeSpoofAdapter} 的原始群系查询。
 */
public final class BiomeAdapter {
    private final BiomeSpoofAdapter biomeSpoof;

    /**
     * 创建原始群系查询适配器。
     *
     * @param biomeSpoof 上游群系伪装适配器；为 {@code null} 时只读取 Bukkit 当前群系
     */
    public BiomeAdapter(BiomeSpoofAdapter biomeSpoof) {
        this.biomeSpoof = biomeSpoof;
    }

    /**
     * 返回方块位置的原始群系 key（{@code minecraft:plains} 形式）。
     *
     * <p>优先 {@link BiomeSpoofAdapter#getOriginalBiomeApproxOrNull}；为 null 时回退为当前群系。</p>
     */
    public String originalBiomeKey(Block block) {
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        Biome biome = this.biomeSpoof == null
                ? null
                : this.biomeSpoof.getOriginalBiomeApproxOrNull(world, x, y, z);
        if (biome == null) {
            biome = world.getBiome(x, y, z);
        }
        return biome.getKey().toString();
    }
}

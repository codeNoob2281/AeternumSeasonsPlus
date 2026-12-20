package kinkin.aeternum.frost;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.world.BiomeSectionBridge;
import kinkin.aeternum.world.BiomeSectionData;
import kinkin.aeternum.world.ChunkBiomeBackup;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;

/**
 * 永霜世界生物群系修正器。
 *
 * <p>监听区块加载事件，仅在 {@code aeternum_frost} 世界中生效：若某列（以世界最低点为准）
 * 的生物群系不是寒冷类群系，则把该列整列重写为 {@link Biome#SNOWY_PLAINS}（26.4 起群系按方块存储，
 * 通过 {@link BiomeSectionBridge} 按 16×16×16 区块段整段写入），
 * 以保证永霜世界整体呈现一致的雪原环境。依赖插件实例完成事件注册。</p>
 */
public final class FrostBiomeFixer implements Listener {
    private static final String FROST_WORLD_NAME = "aeternum_frost";
    private final AeternumSeasonsPlugin plugin;

    public FrostBiomeFixer(AeternumSeasonsPlugin plugin) {
        super();
        this.plugin = plugin;
    }

    public void register() {
        this.plugin.getServer().getPluginManager().registerEvents(this, this.plugin);
    }

    public void unregister() {
        HandlerList.unregisterAll(this);
    }

    /**
     * 处理区块加载：对非寒冷群系的列，逐列向下重写为雪原群系。
     */
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        World world = event.getWorld();
        if (!"aeternum_frost".equalsIgnoreCase(world.getName())) {
            return;
        }
        Chunk chunk = event.getChunk();
        ChunkBiomeBackup<Biome> current = BiomeSectionBridge.captureChunk(world, chunk.getX(), chunk.getZ());
        if (current == null) {
            return;
        }
        int baseX = chunk.getX() << 4;
        int baseZ = chunk.getZ() << 4;
        int minY = current.minY();
        boolean[] replaceColumn = new boolean[256];
        boolean anyReplace = false;
        for (int lx = 0; lx < 16; ++lx) {
            for (int lz = 0; lz < 16; ++lz) {
                Biome lowest = current.biomeAt(baseX + lx, minY, baseZ + lz);
                if (lowest != null && !this.isColdBiome(lowest)) {
                    replaceColumn[(lz << 4) | lx] = true;
                    anyReplace = true;
                }
            }
        }
        if (!anyReplace) {
            return;
        }
        BiomeSectionData<Biome>[] target = new BiomeSectionData[current.sectionCount()];
        Biome[] cells = new Biome[BiomeSectionData.CELL_COUNT];
        for (int i = 0; i < current.sectionCount(); ++i) {
            BiomeSectionData<Biome> section = current.section(i);
            if (section == null || (section.isUniform() && section.paletteEntry(0) == Biome.SNOWY_PLAINS)) {
                continue;
            }
            section.fillBiomes(cells);
            boolean changed = false;
            for (int index = 0; index < cells.length; ++index) {
                int lx = index & 15;
                int lz = (index >> 4) & 15;
                if (replaceColumn[(lz << 4) | lx] && cells[index] != Biome.SNOWY_PLAINS) {
                    cells[index] = Biome.SNOWY_PLAINS;
                    changed = true;
                }
            }
            if (changed) {
                target[i] = BiomeSectionData.ofCells(cells);
            }
        }
        BiomeSectionBridge.writeSections(world, chunk.getX(), chunk.getZ(), target);
    }

    /**
     * 判断给定生物群系是否属于寒冷类别（雪原、雪林、冻河、冻洋等）。
     */
    private boolean isColdBiome(Biome biome) {
        return biome == Biome.SNOWY_PLAINS
                || biome == Biome.SNOWY_TAIGA
                || biome == Biome.GROVE
                || biome == Biome.SNOWY_SLOPES
                || biome == Biome.JAGGED_PEAKS
                || biome == Biome.FROZEN_PEAKS
                || biome == Biome.FROZEN_RIVER
                || biome == Biome.FROZEN_OCEAN
                || biome == Biome.DEEP_FROZEN_OCEAN;
    }
}

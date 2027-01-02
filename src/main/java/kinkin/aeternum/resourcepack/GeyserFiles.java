package kinkin.aeternum.resourcepack;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 本机 Geyser-Spigot 的基岩资源文件检查、补装与冲突保护。
 *
 * <p>数据目录通过插件管理器中找到的 {@code Geyser-Spigot} 实例获取，不写死绝对路径。
 * 安装前先检查源与两个目标：完全一致则跳过；仅缺项且已有项与内置版本一致则补缺；
 * 任一已有文件内容不同（或目标不是普通文件）则整组不动。写入使用同目录临时文件与
 * 不覆盖的移动；失败时只清理本次创建且内容未被改动的目标文件。</p>
 */
public final class GeyserFiles {
    public static final String GEYSER_PLUGIN_NAME = "Geyser-Spigot";
    public static final String MCPACK_FILE_NAME = "AeternumSeasons-Farming.mcpack";
    public static final String MAPPING_FILE_NAME = "aeternumseasons-farming.json";
    private static final String MCPACK_TARGET = "packs/" + MCPACK_FILE_NAME;
    private static final String MAPPING_TARGET = "custom_mappings/" + MAPPING_FILE_NAME;

    private GeyserFiles() {
    }

    /**
     * Geyser 文件安装结果分类。
     */
    public enum Outcome {
        /** 未找到 Geyser-Spigot 插件。 */
        NO_GEYSER,
        /** 两个目标已存在且都与内置版本一致。 */
        UNCHANGED,
        /** 两个目标均不存在，已写入两者。 */
        INSTALLED,
        /** 原本缺一项或两项，已有项一致，已补齐缺失项。 */
        FILLED_MISSING,
        /** 至少一个目标存在且内容不同或不是普通文件，整组未改动。 */
        CONFLICT,
        /** 读取源或写入失败；已尽量回滚本次创建的文件。 */
        FAILED
    }

    /**
     * 安装结果与供日志使用的可读说明。
     */
    public record Result(Outcome outcome, String detail) {
    }

    /**
     * 从插件管理器定位 Geyser-Spigot 并安装 JAR 内置的一对文件。
     */
    public static Result installForPlugin(JavaPlugin plugin) {
        Plugin geyser = Bukkit.getPluginManager().getPlugin(GEYSER_PLUGIN_NAME);
        if (geyser == null) {
            return new Result(Outcome.NO_GEYSER, "Geyser-Spigot is not installed");
        }
        byte[] mcpack;
        byte[] mapping;
        try {
            mcpack = readResource(plugin, PackAssets.GEYSER_MCPACK_PATH);
            mapping = readResource(plugin, PackAssets.GEYSER_MAPPING_PATH);
        } catch (IOException error) {
            return new Result(Outcome.FAILED, "could not read bundled Geyser resources: "
                    + error.getMessage());
        }
        if (mcpack == null || mapping == null) {
            return new Result(Outcome.FAILED, "bundled Geyser resource files are missing from the JAR");
        }
        return install(geyser.getDataFolder().toPath(), mcpack, mapping);
    }

    private static byte[] readResource(JavaPlugin plugin, String path) throws IOException {
        try (InputStream input = plugin.getResource(path)) {
            return input == null ? null : input.readAllBytes();
        }
    }

    /**
     * 纯文件系统安装逻辑，便于单元测试。
     *
     * @param dataFolder Geyser 数据目录；不存在时按需创建目标父目录
     * @param mcpack     内置 mcpack 字节
     * @param mapping    内置 custom_mappings JSON 字节
     */
    public static Result install(Path dataFolder, byte[] mcpack, byte[] mapping) {
        if (dataFolder == null) {
            return new Result(Outcome.FAILED, "Geyser data folder is unavailable");
        }
        if (mcpack == null || mcpack.length == 0 || mapping == null || mapping.length == 0) {
            return new Result(Outcome.FAILED, "bundled Geyser resource content is empty");
        }
        Target packTarget = new Target(dataFolder.resolve(MCPACK_TARGET), mcpack);
        Target mappingTarget = new Target(dataFolder.resolve(MAPPING_TARGET), mapping);
        Target[] targets = {packTarget, mappingTarget};

        try {
            for (Target target : targets) {
                if (Files.exists(target.path, LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(target.path, LinkOption.NOFOLLOW_LINKS)
                            || !Arrays.equals(Files.readAllBytes(target.path), target.data)) {
                        return new Result(Outcome.CONFLICT,
                                "existing files differ from the bundled Geyser pack; compare with the "
                                        + "same-batch Geyser-Farming-2.0.zip; no files were changed");
                    }
                    target.presentAndMatching = true;
                }
            }
        } catch (IOException error) {
            return new Result(Outcome.FAILED, "could not inspect existing Geyser files: "
                    + describe(error));
        }

        boolean allPresent = true;
        for (Target target : targets) {
            if (!target.presentAndMatching) {
                allPresent = false;
            }
        }
        if (allPresent) {
            return new Result(Outcome.UNCHANGED,
                    MCPACK_TARGET + ", " + MAPPING_TARGET);
        }

        List<Path> tempFiles = new ArrayList<>();
        List<Target> createdTargets = new ArrayList<>();
        try {
            for (Target target : targets) {
                if (target.presentAndMatching) {
                    continue;
                }
                Path parent = target.path.getParent();
                Files.createDirectories(parent);
                Path temp = Files.createTempFile(parent, ".aeternum-pack-", ".tmp");
                tempFiles.add(temp);
                Files.write(temp, target.data);
                // 不传 REPLACE_EXISTING：目标若在检查后被并发创建，移动失败并进入回滚。
                Files.move(temp, target.path);
                tempFiles.remove(temp);
                createdTargets.add(target);
            }
            return new Result(createdTargets.size() == targets.length
                    ? Outcome.INSTALLED : Outcome.FILLED_MISSING,
                    MCPACK_TARGET + ", " + MAPPING_TARGET);
        } catch (IOException | RuntimeException error) {
            for (Path temp : tempFiles) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 清理临时文件失败不能掩盖主错误。
                }
            }
            for (Target created : createdTargets) {
                try {
                    if (Files.isRegularFile(created.path, LinkOption.NOFOLLOW_LINKS)
                            && Arrays.equals(Files.readAllBytes(created.path), created.data)) {
                        Files.deleteIfExists(created.path);
                    }
                } catch (IOException ignored) {
                    // 仅清理本次创建且内容未被改动的文件。
                }
            }
            return new Result(Outcome.FAILED, "could not write Geyser resource files: "
                    + describe(error));
        }
    }

    private static String describe(Exception error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null || message.isBlank()
                ? "" : ": " + message);
    }

    /**
     * 一个目标文件的路径、期望内容与检查状态。
     */
    private static final class Target {
        private final Path path;
        private final byte[] data;
        private boolean presentAndMatching;

        private Target(Path path, byte[] data) {
            this.path = path;
            this.data = data;
        }
    }
}

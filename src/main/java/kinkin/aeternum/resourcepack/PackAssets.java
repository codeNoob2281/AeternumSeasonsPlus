package kinkin.aeternum.resourcepack;

import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStream;

/**
 * JAR 内置材质包资源与清单的读取工具。
 *
 * <p>清单按需读取；Java ZIP 只在自己托管服务启动时读取一次并核对长度与 SHA-1。
 * 校验失败抛出 {@link PackManifest.PackException}，由模块暂停依赖该资源的来源并记录原因。
 * 工具类：私有构造，全部为静态方法。</p>
 */
public final class PackAssets {
    public static final String MANIFEST_PATH = "resourcepacks/manifest.properties";
    public static final String JAVA_ZIP_PATH = "resourcepacks/java/AeternumSeasons-Farming.zip";
    public static final String GEYSER_MCPACK_PATH = "resourcepacks/geyser/AeternumSeasons-Farming.mcpack";
    public static final String GEYSER_MAPPING_PATH = "resourcepacks/geyser/aeternumseasons-farming.json";

    private PackAssets() {
    }

    /**
     * 读取并校验 JAR 内置清单（不读取 Java ZIP）。
     */
    public static PackManifest loadManifest(Plugin plugin) throws PackManifest.PackException {
        String expectedVersion = plugin.getDescription().getVersion();
        try (InputStream input = plugin.getResource(MANIFEST_PATH)) {
            return PackManifest.parse(input, expectedVersion);
        } catch (IOException error) {
            throw new PackManifest.PackException("could not close resourcepack manifest stream: "
                    + error.getMessage());
        }
    }

    /**
     * 从 JAR 读取一次 Java ZIP，并核对长度与 SHA-1 是否与清单一致。
     */
    public static byte[] loadVerifiedJavaZip(Plugin plugin, PackManifest manifest)
            throws PackManifest.PackException {
        byte[] javaZip;
        try (InputStream input = plugin.getResource(JAVA_ZIP_PATH)) {
            if (input == null) {
                throw new PackManifest.PackException("bundled Java resource pack ZIP is missing");
            }
            javaZip = input.readAllBytes();
        } catch (IOException error) {
            throw new PackManifest.PackException("could not read bundled Java resource pack ZIP: "
                    + error.getMessage());
        }
        if (javaZip.length != manifest.javaSize()) {
            throw new PackManifest.PackException("bundled Java resource pack ZIP size " + javaZip.length
                    + " does not match manifest java.size " + manifest.javaSize());
        }
        String actualSha1 = PackManifest.sha1Hex(javaZip);
        if (!actualSha1.equals(manifest.javaSha1())) {
            throw new PackManifest.PackException("bundled Java resource pack ZIP SHA-1 " + actualSha1
                    + " does not match manifest java.sha1 " + manifest.javaSha1());
        }
        return javaZip;
    }
}

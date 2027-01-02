package kinkin.aeternum.resourcepack;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * JAR 内只读材质包清单（{@code resourcepacks/manifest.properties}）的解析与校验。
 *
 * <p>开发版只记录本次 Java ZIP 的 SHA-1 与长度；正式版额外记录标签与 GitHub Release
 * 下载地址。清单版本必须与运行中的插件版本一致；未知 schema、字段缺失、类型/哈希/
 * 地址格式错误都会导致解析失败，从而暂停依赖该清单的分发。</p>
 */
public final class PackManifest {
    private static final Pattern SHA1_LOWER = Pattern.compile("^[0-9a-f]{40}$");
    private static final Pattern HEX_40 = Pattern.compile("^[0-9a-fA-F]{40}$");
    private static final Pattern TAG = Pattern.compile("^[A-Za-z0-9._+-]+$");

    private final String channel;
    private final String version;
    private final String tag;
    private final String javaUrl;
    private final String javaSha1;
    private final long javaSize;

    private PackManifest(String channel, String version, String tag, String javaUrl, String javaSha1,
                         long javaSize) {
        this.channel = channel;
        this.version = version;
        this.tag = tag;
        this.javaUrl = javaUrl;
        this.javaSha1 = javaSha1;
        this.javaSize = javaSize;
    }

    /**
     * 从 JAR 资源流解析清单；流由调用方关闭。
     *
     * @param input           清单输入流，可为 null（视为缺失）
     * @param expectedVersion 当前插件版本
     * @throws PackException 清单缺失或任意字段无效
     */
    public static PackManifest parse(InputStream input, String expectedVersion) throws PackException {
        if (input == null) {
            throw new PackException("bundled resourcepack manifest is missing");
        }
        Properties properties = new Properties();
        try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | IllegalArgumentException error) {
            throw new PackException("could not read resourcepack manifest: " + error.getMessage());
        }

        String schema = properties.getProperty("schema");
        if (!"1".equals(schema)) {
            throw new PackException("unsupported resourcepack manifest schema: " + schema);
        }
        String channel = properties.getProperty("channel");
        if (!"development".equals(channel) && !"release".equals(channel)) {
            throw new PackException("resourcepack manifest has an invalid channel: " + channel);
        }
        String version = properties.getProperty("version");
        if (version == null || version.isBlank()) {
            throw new PackException("resourcepack manifest is missing version");
        }
        if (!version.equals(expectedVersion)) {
            throw new PackException("resourcepack manifest version '" + version
                    + "' does not match plugin version '" + expectedVersion + "'");
        }
        String sha1 = properties.getProperty("java.sha1");
        if (sha1 == null || !SHA1_LOWER.matcher(sha1).matches()) {
            throw new PackException("resourcepack manifest java.sha1 must be a 40-character lowercase hexadecimal SHA-1");
        }
        String sizeText = properties.getProperty("java.size");
        long size;
        if (sizeText == null || !sizeText.matches("^[0-9]+$")) {
            throw new PackException("resourcepack manifest java.size must be a positive integer");
        }
        try {
            size = Long.parseLong(sizeText);
        } catch (NumberFormatException error) {
            throw new PackException("resourcepack manifest java.size is out of range");
        }
        if (size <= 0 || size > Integer.MAX_VALUE) {
            throw new PackException("resourcepack manifest java.size is out of range");
        }

        String tag = properties.getProperty("tag");
        String javaUrl = properties.getProperty("java.url");
        if ("development".equals(channel)) {
            if (tag != null || javaUrl != null) {
                throw new PackException("development resourcepack manifest must not contain tag or java.url");
            }
        } else {
            if (tag == null || tag.isBlank() || !TAG.matcher(tag).matches()) {
                throw new PackException("release resourcepack manifest requires a valid tag");
            }
            validateReleaseUrl(javaUrl);
        }
        return new PackManifest(channel, version, tag, javaUrl, sha1, size);
    }

    private static void validateReleaseUrl(String url) throws PackException {
        if (url == null || url.isBlank()) {
            throw new PackException("release resourcepack manifest requires java.url");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException error) {
            throw new PackException("resourcepack manifest java.url is invalid: " + error.getMessage());
        }
        if (uri.getScheme() == null || !(uri.getScheme().equalsIgnoreCase("https")
                || uri.getScheme().equalsIgnoreCase("http"))) {
            throw new PackException("resourcepack manifest java.url must use http or https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new PackException("resourcepack manifest java.url must include a host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new PackException("resourcepack manifest java.url must not contain user information");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new PackException("resourcepack manifest java.url must not contain a query or fragment");
        }
        if (uri.getRawPath() == null || uri.getRawPath().isBlank() || uri.getRawPath().endsWith("/")) {
            throw new PackException("resourcepack manifest java.url must point to a file");
        }
    }

    public String channel() {
        return this.channel;
    }

    public String version() {
        return this.version;
    }

    /**
     * 正式版的发布标签；开发版为 null。
     */
    public String tag() {
        return this.tag;
    }

    /**
     * 正式版的 GitHub Release 下载地址；开发版为 null。
     */
    public String javaUrl() {
        return this.javaUrl;
    }

    public String javaSha1() {
        return this.javaSha1;
    }

    public long javaSize() {
        return this.javaSize;
    }

    public boolean isRelease() {
        return "release".equals(this.channel);
    }

    /**
     * 计算字节数组的小写十六进制 SHA-1。
     */
    public static String sha1Hex(byte[] data) {
        try {
            return toHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-1 is unavailable", error);
        }
    }

    /**
     * 把 40 位十六进制字符串解码为 20 字节。
     */
    public static byte[] hexToBytes(String hex) {
        if (hex == null || !HEX_40.matcher(hex).matches()) {
            throw new IllegalArgumentException("SHA-1 must be 40 hexadecimal characters");
        }
        byte[] result = new byte[20];
        for (int i = 0; i < result.length; i++) {
            int high = Character.digit(hex.charAt(i * 2), 16);
            int low = Character.digit(hex.charAt(i * 2 + 1), 16);
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
        }
        return hex.toString();
    }

    /**
     * 清单或内置资源包资源无效。
     */
    public static final class PackException extends Exception {
        public PackException(String message) {
            super(message);
        }
    }
}

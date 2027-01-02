package kinkin.aeternum.resourcepack;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 材质包分发策略（{@code resourcepack.yml}）的解析与校验结果。
 *
 * <p>把服主配置解析为不可变设置：语法或字段类型错误返回解析失败，供启动阶段跳过
 * Geyser 安装与默认值合并；字段缺失时使用 JAR 内默认值。来源隔离：只读取并校验
 * 当前 {@code source} 需要的嵌套配置，未知来源、必要字段缺失、哈希或地址格式不正确
 * 返回校验失败并携带可读原因。成功解析的策略不包含任何发布坐标之外的运行期状态。</p>
 */
public final class ResourcePackSettings {
    /**
     * Java 下载来源。
     */
    public enum Source {
        GITHUB_RELEASE("github_release"),
        SELF_HOSTED("self_hosted"),
        CUSTOM("custom");

        private final String configName;

        Source(String configName) {
            this.configName = configName;
        }

        /**
         * 配置文件中使用的来源名称。
         */
        public String configName() {
            return this.configName;
        }

        /**
         * 按配置值匹配来源；未知值返回 null。
         */
        static Source fromConfig(String value) {
            for (Source source : values()) {
                if (source.configName.equals(value)) {
                    return source;
                }
            }
            return null;
        }
    }

    /**
     * 自托管 HTTP 服务参数；{@code publicUrl} 已去掉末尾的单个斜杠。
     */
    public record SelfHosted(String bindAddress, int port, String publicUrl, int workerThreads,
                             int maxConcurrentDownloads, int maxPendingRequests) {
        /**
         * 按内容寻址的固定下载路径。
         */
        public String downloadPath(String sha1) {
            return "/packs/" + sha1 + ".zip";
        }

        /**
         * 发给玩家的完整下载地址。
         */
        public String downloadUrl(String sha1) {
            return this.publicUrl + this.downloadPath(sha1);
        }
    }

    /**
     * 自定义镜像参数；URL 为 HTTPS 文件直链，哈希已规范化为小写。
     */
    public record Custom(String url, String sha1) {
    }

    private static final Pattern SHA1_HEX = Pattern.compile("^[0-9a-fA-F]{40}$");

    private final boolean enabled;
    private final boolean autoSend;
    private final boolean required;
    private final boolean notifyAdmins;
    private final int delayTicks;
    private final boolean installGeyser;
    private final Source source;
    private final SelfHosted selfHosted;
    private final Custom custom;

    private ResourcePackSettings(boolean enabled, boolean autoSend, boolean required, boolean notifyAdmins,
                                 int delayTicks, boolean installGeyser, Source source,
                                 SelfHosted selfHosted, Custom custom) {
        this.enabled = enabled;
        this.autoSend = autoSend;
        this.required = required;
        this.notifyAdmins = notifyAdmins;
        this.delayTicks = delayTicks;
        this.installGeyser = installGeyser;
        this.source = source;
        this.selfHosted = selfHosted;
        this.custom = custom;
    }

    public boolean enabled() {
        return this.enabled;
    }

    public boolean autoSend() {
        return this.autoSend;
    }

    public boolean required() {
        return this.required;
    }

    public boolean notifyAdmins() {
        return this.notifyAdmins;
    }

    public int delayTicks() {
        return this.delayTicks;
    }

    public boolean installGeyser() {
        return this.installGeyser;
    }

    public Source source() {
        return this.source;
    }

    /**
     * 当前来源为 self_hosted 时的参数，否则为 null。
     */
    public SelfHosted selfHosted() {
        return this.selfHosted;
    }

    /**
     * 当前来源为 custom 时的参数，否则为 null。
     */
    public Custom custom() {
        return this.custom;
    }

    /**
     * 启动阶段只读取两个开关；解析失败时 {@code ok()} 为 false 且错误可读。
     */
    public static final class SwitchState {
        private final boolean ok;
        private final boolean enabled;
        private final boolean installGeyser;
        private final String error;

        private SwitchState(boolean ok, boolean enabled, boolean installGeyser, String error) {
            this.ok = ok;
            this.enabled = enabled;
            this.installGeyser = installGeyser;
            this.error = error;
        }

        static SwitchState success(boolean enabled, boolean installGeyser) {
            return new SwitchState(true, enabled, installGeyser, null);
        }

        static SwitchState failure(String error) {
            return new SwitchState(false, false, false, error);
        }

        public boolean ok() {
            return this.ok;
        }

        public boolean enabled() {
            return this.enabled;
        }

        public boolean installGeyser() {
            return this.installGeyser;
        }

        public String error() {
            return this.error;
        }
    }

    /**
     * 完整策略加载结果：区分语法/类型解析失败与字段校验失败。
     */
    public static final class LoadResult {
        private final ResourcePackSettings settings;
        private final String error;
        private final boolean parseError;

        private LoadResult(ResourcePackSettings settings, String error, boolean parseError) {
            this.settings = settings;
            this.error = error;
            this.parseError = parseError;
        }

        static LoadResult success(ResourcePackSettings settings) {
            return new LoadResult(settings, null, false);
        }

        static LoadResult invalid(String error) {
            return new LoadResult(null, error, false);
        }

        static LoadResult parseFailure(String error) {
            return new LoadResult(null, error, true);
        }

        public boolean ok() {
            return this.settings != null;
        }

        public ResourcePackSettings settings() {
            return this.settings;
        }

        public String error() {
            return this.error;
        }

        /**
         * 是否为 YAML 语法或字段类型错误（此时不应合并默认值或安装 Geyser 文件）。
         */
        public boolean parseFailed() {
            return this.parseError;
        }
    }

    /**
     * 严格解析启动安装所需的总开关与基岩安装开关。
     *
     * @param file         数据目录下的 resourcepack.yml
     * @param defaultYaml  JAR 内默认配置流（由方法负责关闭）
     */
    public static SwitchState parseSwitches(File file, InputStream defaultYaml) {
        try {
            YamlConfiguration defaults = loadDefault(defaultYaml);
            ConfigurationSection defaultRoot = requireDefaultRoot(defaults);
            ConfigurationSection root = readFileRoot(file);
            boolean enabled = readBoolean(root, defaultRoot, "enabled", "resource_pack.enabled");
            boolean install = readBoolean(root, defaultRoot, "install_geyser", "resource_pack.install_geyser");
            return SwitchState.success(enabled, install);
        } catch (ConfigException error) {
            return SwitchState.failure(error.getMessage());
        }
    }

    /**
     * 解析完整策略。文件不存在时使用内置默认值；只校验当前来源需要的字段。
     */
    public static LoadResult load(File file, InputStream defaultYaml) {
        try {
            YamlConfiguration defaults = loadDefault(defaultYaml);
            ConfigurationSection defaultRoot = requireDefaultRoot(defaults);
            ConfigurationSection root = readFileRoot(file);

            boolean enabled = readBoolean(root, defaultRoot, "enabled", "resource_pack.enabled");
            String sourceName = readString(root, defaultRoot, "source", "resource_pack.source");
            boolean autoSend = readBoolean(root, defaultRoot, "auto_send", "resource_pack.auto_send");
            boolean required = readBoolean(root, defaultRoot, "required", "resource_pack.required");
            boolean notifyAdmins = readBoolean(root, defaultRoot, "notify_admins", "resource_pack.notify_admins");
            int delayTicks = readInt(root, defaultRoot, "delay_ticks", "resource_pack.delay_ticks");
            boolean installGeyser = readBoolean(root, defaultRoot, "install_geyser", "resource_pack.install_geyser");

            Source source = Source.fromConfig(sourceName);
            if (source == null) {
                return LoadResult.invalid("unknown resource_pack.source '" + sourceName
                        + "' (expected github_release, self_hosted or custom)");
            }
            if (delayTicks < 1 || delayTicks > 1200) {
                return LoadResult.invalid("resource_pack.delay_ticks must be between 1 and 1200, got " + delayTicks);
            }

            SelfHosted selfHosted = null;
            Custom custom = null;
            try {
                switch (source) {
                    case SELF_HOSTED -> selfHosted = readSelfHosted(root, defaultRoot);
                    case CUSTOM -> custom = readCustom(root, defaultRoot);
                    case GITHUB_RELEASE -> {
                    }
                }
            } catch (ValidationException error) {
                return LoadResult.invalid(error.getMessage());
            }
            return LoadResult.success(new ResourcePackSettings(enabled, autoSend, required, notifyAdmins,
                    delayTicks, installGeyser, source, selfHosted, custom));
        } catch (ConfigException error) {
            return LoadResult.parseFailure(error.getMessage());
        }
    }

    private static SelfHosted readSelfHosted(ConfigurationSection root, ConfigurationSection defaultRoot)
            throws ConfigException, ValidationException {
        ConfigurationSection section = section(root, defaultRoot, "self_hosted");
        ConfigurationSection defaults = section(null, defaultRoot, "self_hosted");
        String bindAddress = readString(section, defaults, "bind_address", "resource_pack.self_hosted.bind_address");
        int port = readInt(section, defaults, "port", "resource_pack.self_hosted.port");
        String publicUrl = readString(section, defaults, "public_url", "resource_pack.self_hosted.public_url");
        int workers = readInt(section, defaults, "worker_threads", "resource_pack.self_hosted.worker_threads");
        int maxConcurrent = readInt(section, defaults, "max_concurrent_downloads",
                "resource_pack.self_hosted.max_concurrent_downloads");
        int maxPending = readInt(section, defaults, "max_pending_requests",
                "resource_pack.self_hosted.max_pending_requests");

        if (bindAddress.isBlank() || bindAddress.length() > 255 || containsWhitespace(bindAddress)) {
            throw new ValidationException("resource_pack.self_hosted.bind_address must be a non-blank host or address");
        }
        if (port < 1 || port > 65535) {
            throw new ValidationException("resource_pack.self_hosted.port must be between 1 and 65535, got " + port);
        }
        String normalizedUrl = normalizePublicUrl(publicUrl);
        if (maxConcurrent < 1) {
            throw new ValidationException("resource_pack.self_hosted.max_concurrent_downloads must be at least 1");
        }
        if (maxPending < 1) {
            throw new ValidationException("resource_pack.self_hosted.max_pending_requests must be at least 1");
        }
        if (workers < 1 || workers > maxConcurrent) {
            throw new ValidationException("resource_pack.self_hosted.worker_threads must be at least 1 and not exceed max_concurrent_downloads");
        }
        return new SelfHosted(bindAddress, port, normalizedUrl, workers, maxConcurrent, maxPending);
    }

    private static Custom readCustom(ConfigurationSection root, ConfigurationSection defaultRoot)
            throws ConfigException, ValidationException {
        ConfigurationSection section = section(root, defaultRoot, "custom");
        ConfigurationSection defaults = section(null, defaultRoot, "custom");
        String url = readString(section, defaults, "url", "resource_pack.custom.url");
        String sha1 = readString(section, defaults, "sha1", "resource_pack.custom.sha1");
        validateCustomUrl(url);
        if (!SHA1_HEX.matcher(sha1).matches()) {
            throw new ValidationException("resource_pack.custom.sha1 must be a 40-character hexadecimal SHA-1");
        }
        return new Custom(url, sha1.toLowerCase(Locale.ROOT));
    }

    /**
     * 校验 public_url：只允许 HTTP(S)、主机与可选端口，允许末尾一个斜杠。
     */
    static String normalizePublicUrl(String raw) throws ValidationException {
        if (raw == null || raw.isBlank()) {
            throw new ValidationException("resource_pack.self_hosted.public_url must not be blank");
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException error) {
            throw new ValidationException("resource_pack.self_hosted.public_url is not a valid URL: " + error.getMessage());
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new ValidationException("resource_pack.self_hosted.public_url must use http or https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new ValidationException("resource_pack.self_hosted.public_url must include a host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new ValidationException("resource_pack.self_hosted.public_url must not contain user information");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new ValidationException("resource_pack.self_hosted.public_url must not contain a query or fragment");
        }
        String path = uri.getRawPath();
        if (path != null && !path.isEmpty() && !path.equals("/")) {
            throw new ValidationException("resource_pack.self_hosted.public_url must not contain a sub-path (only one trailing / is allowed)");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) {
            throw new ValidationException("resource_pack.self_hosted.public_url has an invalid port: " + port);
        }
        if ("0.0.0.0".equals(uri.getHost()) || "[::]".equals(uri.getHost())) {
            throw new ValidationException("resource_pack.self_hosted.public_url must not use a wildcard bind address as the player-facing host");
        }
        return raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
    }

    private static void validateCustomUrl(String raw) throws ValidationException {
        if (raw == null || raw.isBlank()) {
            throw new ValidationException("resource_pack.custom.url must not be blank");
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException error) {
            throw new ValidationException("resource_pack.custom.url is not a valid URL: " + error.getMessage());
        }
        if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase("https")) {
            throw new ValidationException("resource_pack.custom.url must use https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new ValidationException("resource_pack.custom.url must include a host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new ValidationException("resource_pack.custom.url must not contain credentials");
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty() || path.equals("/") || path.endsWith("/")) {
            throw new ValidationException("resource_pack.custom.url must be a direct link to a file");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) {
            throw new ValidationException("resource_pack.custom.url has an invalid port: " + port);
        }
    }

    private static boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static ConfigurationSection readFileRoot(File file) throws ConfigException {
        if (!file.isFile()) {
            return null;
        }
        YamlConfiguration yaml;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            yaml = YamlConfiguration.loadConfiguration(reader);
        } catch (IOException error) {
            throw new ConfigException("could not read resourcepack.yml: " + error.getMessage());
        } catch (RuntimeException error) {
            throw new ConfigException("resourcepack.yml is not valid YAML: " + firstLine(error.getMessage()));
        }
        return optionalRoot(yaml, false);
    }

    private static YamlConfiguration loadDefault(InputStream defaultYaml) throws ConfigException {
        if (defaultYaml == null) {
            throw new ConfigException("bundled resourcepack.yml defaults are missing");
        }
        try (Reader reader = new InputStreamReader(defaultYaml, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (IOException error) {
            throw new ConfigException("could not read bundled resourcepack.yml defaults: " + error.getMessage());
        } catch (RuntimeException error) {
            throw new ConfigException("bundled resourcepack.yml defaults are invalid: " + firstLine(error.getMessage()));
        }
    }

    private static ConfigurationSection requireDefaultRoot(YamlConfiguration defaults) throws ConfigException {
        ConfigurationSection root = optionalRoot(defaults, true);
        if (root == null) {
            throw new ConfigException("bundled resourcepack.yml defaults are missing resource_pack");
        }
        return root;
    }

    private static ConfigurationSection optionalRoot(YamlConfiguration yaml, boolean failIfMissing)
            throws ConfigException {
        if (yaml == null || !yaml.contains("resource_pack")) {
            if (failIfMissing) {
                throw new ConfigException("bundled resourcepack.yml defaults are missing resource_pack");
            }
            return null;
        }
        Object value = yaml.get("resource_pack");
        if (value instanceof ConfigurationSection section) {
            return section;
        }
        throw new ConfigException("resource_pack must be a mapping");
    }

    private static ConfigurationSection section(ConfigurationSection root, ConfigurationSection defaults,
                                                String key) throws ConfigException {
        Object value = null;
        if (root != null && root.contains(key)) {
            value = root.get(key);
        } else if (defaults != null && defaults.contains(key)) {
            value = defaults.get(key);
        }
        if (value instanceof ConfigurationSection section) {
            return section;
        }
        if (value == null) {
            throw new ConfigException("bundled defaults for resource_pack." + key + " are missing");
        }
        throw new ConfigException("resource_pack." + key + " must be a mapping");
    }

    private static Object value(ConfigurationSection root, ConfigurationSection defaults, String key, String path)
            throws ConfigException {
        if (root != null && root.contains(key)) {
            return root.get(key);
        }
        if (defaults != null && defaults.contains(key)) {
            return defaults.get(key);
        }
        throw new ConfigException("bundled default " + path + " is missing");
    }

    private static boolean readBoolean(ConfigurationSection root, ConfigurationSection defaults, String key,
                                       String path) throws ConfigException {
        Object value = value(root, defaults, key, path);
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw new ConfigException(path + " must be a boolean");
    }

    private static int readInt(ConfigurationSection root, ConfigurationSection defaults, String key, String path)
            throws ConfigException {
        Object value = value(root, defaults, key, path);
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            long number = ((Number) value).longValue();
            if (number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE) {
                return (int) number;
            }
        }
        throw new ConfigException(path + " must be an integer");
    }

    private static String readString(ConfigurationSection root, ConfigurationSection defaults, String key,
                                     String path) throws ConfigException {
        Object value = value(root, defaults, key, path);
        if (value instanceof String text) {
            return text;
        }
        throw new ConfigException(path + " must be a string");
    }

    private static String firstLine(String message) {
        if (message == null || message.isBlank()) {
            return "syntax error";
        }
        int newline = message.indexOf('\n');
        String line = newline >= 0 ? message.substring(0, newline) : message;
        return line.length() > 200 ? line.substring(0, 200) : line;
    }

    /**
     * 解析或类型错误，仅在内部用于组装结果。
     */
    private static final class ConfigException extends Exception {
        ConfigException(String message) {
            super(message);
        }
    }

    /**
     * 字段取值不符合约束，仅在内部用于组装校验失败结果。
     */
    private static final class ValidationException extends Exception {
        ValidationException(String message) {
            super(message);
        }
    }
}

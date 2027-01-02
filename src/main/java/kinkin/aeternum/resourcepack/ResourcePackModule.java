package kinkin.aeternum.resourcepack;

import kinkin.aeternum.AeternumSeasonsPlugin;
import kinkin.aeternum.lang.LanguageManager;
import kinkin.aeternum.util.YamlDefaults;
import org.bukkit.event.HandlerList;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 材质包自动分发模块的生命周期入口。
 *
 * <p>与 {@code FarmingModule} 无关，包含指南书和旧物品模型，独立启停。启动阶段在
 * {@code onLoad} 释放默认配置并只解析两个开关后安装本机 Geyser 文件；{@code onEnable}
 * 合并缺失默认键、读取并校验内置清单与 ZIP 快照、注册一次监听器并准备当前来源。
 * 重载只重读策略与替换语言引用，不重复注册监听器、不重发在线玩家请求、不重装 Geyser；
 * 停服释放监听端口与调度任务，不删除已安装文件、不移除其他插件的资源包。</p>
 */
public final class ResourcePackModule {
    private final AeternumSeasonsPlugin plugin;
    private final ResourcePackDelivery delivery;
    private boolean switchesParsed;
    private boolean listenerRegistered;
    private PackManifest manifest;
    private String manifestError;
    private boolean manifestAttempted;
    private SelfHostedPackServer server;
    private ServerKey serverKey;

    public ResourcePackModule(AeternumSeasonsPlugin plugin) {
        this.plugin = plugin;
        this.delivery = new ResourcePackDelivery(plugin);
    }

    /**
     * 启动早期：释放默认配置、严格解析总开关与基岩安装开关并安装 Geyser 文件。
     */
    public void onLoad() {
        File configFile = this.configFile();
        this.ensureConfigReleased(configFile);
        ResourcePackSettings.SwitchState switches;
        try (InputStream defaults = this.plugin.getResource("resourcepack.yml")) {
            switches = ResourcePackSettings.parseSwitches(configFile, defaults);
        } catch (Throwable failure) {
            switches = null;
            this.plugin.getLogger().warning("[AeternumSeasons] Could not parse resourcepack.yml; "
                    + "Geyser resource pack installation skipped: " + failure.getMessage());
        }
        if (switches == null || !switches.ok()) {
            this.switchesParsed = false;
            if (switches != null) {
                this.plugin.getLogger().warning("[AeternumSeasons] Could not parse resourcepack.yml; "
                        + "Geyser resource pack installation skipped: " + switches.error());
            }
            return;
        }
        this.switchesParsed = true;
        if (switches.enabled() && switches.installGeyser()) {
            this.installGeyserFiles();
        }
    }

    /**
     * 启用阶段：补全可解析配置的默认值、加载内置资源包、注册监听器并准备当前来源。
     */
    public void onEnable() {
        if (this.switchesParsed) {
            YamlDefaults.merge(this.plugin, "resourcepack.yml");
        }
        if (!this.listenerRegistered) {
            this.plugin.getServer().getPluginManager().registerEvents(this.delivery, this.plugin);
            this.listenerRegistered = true;
        }
        this.applyConfigSafely(this.plugin.lang);
    }

    /**
     * 重载：取消旧延迟发送，读取新策略并切换到新的语言服务；不重装 Geyser。
     */
    public void onReload(LanguageManager lang) {
        this.applyConfigSafely(lang);
    }

    /**
     * 停服：注销本模块监听器、取消延迟任务并关闭自托管服务与线程池。
     */
    public void onDisable() {
        if (this.listenerRegistered) {
            HandlerList.unregisterAll(this.delivery);
            this.listenerRegistered = false;
        }
        this.delivery.shutdown();
        this.stopServer();
    }

    private void applyConfigSafely(LanguageManager lang) {
        // 先取消旧延迟任务并暂停发送，避免重载/重建服务期间按旧地址发出请求。
        this.delivery.pause(lang);
        try {
            this.applyConfig(lang);
        } catch (Throwable failure) {
            this.stopServer();
            this.delivery.reload(ResourcePackDelivery.SendState.disabled(lang));
            this.plugin.getLogger().log(Level.SEVERE,
                    "[AeternumSeasons] Resource pack distribution paused after an unexpected error: "
                            + failure.getMessage(), failure);
        }
    }

    private synchronized void applyConfig(LanguageManager lang) {
        ResourcePackSettings.LoadResult loaded;
        try (InputStream defaults = this.plugin.getResource("resourcepack.yml")) {
            loaded = ResourcePackSettings.load(this.configFile(), defaults);
        } catch (IOException failure) {
            this.stopServer();
            this.delivery.reload(ResourcePackDelivery.SendState.disabled(lang));
            this.plugin.getLogger().warning("[AeternumSeasons] Resource pack distribution paused: "
                    + "could not read resourcepack.yml: " + failure.getMessage());
            return;
        }
        if (loaded == null || !loaded.ok()) {
            String reason = loaded == null ? "could not load resourcepack.yml defaults" : loaded.error();
            this.stopServer();
            this.delivery.reload(ResourcePackDelivery.SendState.disabled(lang));
            this.plugin.getLogger().warning("[AeternumSeasons] Resource pack distribution paused: "
                    + reason);
            return;
        }
        ResourcePackSettings settings = loaded.settings();
        if (!settings.enabled()) {
            this.stopServer();
            this.delivery.reload(new ResourcePackDelivery.SendState(false, false, settings.required(),
                    settings.notifyAdmins(), settings.delayTicks(), null, null, null, false, lang));
            this.plugin.getLogger().info("[AeternumSeasons] Resource pack module disabled by resourcepack.yml.");
            return;
        }
        if (!settings.autoSend()) {
            this.stopServer();
            this.delivery.reload(new ResourcePackDelivery.SendState(true, false, settings.required(),
                    settings.notifyAdmins(), settings.delayTicks(), null, null, null, false, lang));
            if (settings.source() == ResourcePackSettings.Source.SELF_HOSTED) {
                this.plugin.getLogger().info("[AeternumSeasons] Resource pack source is self_hosted, "
                        + "but auto_send is false; the built-in HTTP server is not started.");
            } else {
                this.plugin.getLogger().info("[AeternumSeasons] Resource pack auto_send is false; "
                        + "no Java resource pack requests will be sent.");
            }
            return;
        }

        String url = null;
        String sha1 = null;
        String readinessError = null;
        switch (settings.source()) {
            case GITHUB_RELEASE -> {
                this.stopServer();
                PackManifest current = this.ensureManifest();
                if (current == null) {
                    readinessError = "bundled resource pack manifest is invalid: " + this.manifestError
                            + ". Rebuild the plugin JAR with mvn package.";
                } else if (!current.isRelease()) {
                    readinessError = "resource_pack.source github_release requires a release build "
                            + "with a GitHub Release download URL, but this is a development build. "
                            + "Sending is skipped; set source to self_hosted or custom in resourcepack.yml.";
                } else {
                    url = current.javaUrl();
                    sha1 = current.javaSha1();
                }
            }
            case CUSTOM -> {
                this.stopServer();
                url = settings.custom().url();
                sha1 = settings.custom().sha1();
            }
            case SELF_HOSTED -> {
                PackManifest current = this.ensureManifest();
                if (current == null) {
                    this.stopServer();
                    readinessError = "bundled resource pack manifest is invalid: " + this.manifestError
                            + ". Rebuild the plugin JAR with mvn package.";
                } else if (settings.selfHosted().port() == this.plugin.getServer().getPort()) {
                    this.stopServer();
                    readinessError = "resource_pack.self_hosted.port " + settings.selfHosted().port()
                            + " conflicts with the Minecraft server port; choose a different port.";
                } else {
                    String bundledSha1 = current.javaSha1();
                    ServerKey desiredKey = new ServerKey(settings.selfHosted());
                    if (this.server != null && this.server.isRunning() && desiredKey.equals(this.serverKey)) {
                        url = settings.selfHosted().downloadUrl(bundledSha1);
                        sha1 = bundledSha1;
                    } else {
                        this.stopServer();
                        byte[] zip = null;
                        try {
                            zip = PackAssets.loadVerifiedJavaZip(this.plugin, current);
                        } catch (Throwable failure) {
                            String reason = failure.getMessage() == null
                                    ? failure.getClass().getSimpleName() : failure.getMessage();
                            readinessError = "bundled Java resource pack ZIP is invalid: " + reason
                                    + ". Rebuild the plugin JAR with mvn package.";
                            this.plugin.getLogger().warning("[AeternumSeasons] " + readinessError);
                        }
                        if (readinessError == null) {
                            SelfHostedPackServer created = null;
                            try {
                                created = new SelfHostedPackServer(
                                        settings.selfHosted().bindAddress(),
                                        settings.selfHosted().port(),
                                        settings.selfHosted().workerThreads(),
                                        settings.selfHosted().maxConcurrentDownloads(),
                                        settings.selfHosted().maxPendingRequests(),
                                        bundledSha1,
                                        zip,
                                        this.plugin.getLogger());
                                this.startServer(created);
                                this.server = created;
                                this.serverKey = desiredKey;
                                url = settings.selfHosted().downloadUrl(bundledSha1);
                                sha1 = bundledSha1;
                            } catch (Throwable failure) {
                                if (created != null) {
                                    created.stop();
                                }
                                this.server = null;
                                this.serverKey = null;
                                String reason = failure.getMessage() == null
                                        ? failure.getClass().getSimpleName() : failure.getMessage();
                                readinessError = "could not start self_hosted HTTP server on "
                                        + settings.selfHosted().bindAddress() + ":" + settings.selfHosted().port()
                                        + " (" + reason + "). Check whether the address/port is already in use "
                                        + "or switch source in resourcepack.yml.";
                                this.plugin.getLogger().log(Level.SEVERE,
                                        "[AeternumSeasons] " + readinessError, failure);
                            }
                        }
                    }
                }
            }
        }

        if (url == null || sha1 == null) {
            this.delivery.reload(new ResourcePackDelivery.SendState(true, true, settings.required(),
                    settings.notifyAdmins(), settings.delayTicks(), null, null, null, false, lang));
            this.plugin.getLogger().warning("[AeternumSeasons] Resource pack distribution paused: "
                    + (readinessError == null ? "source is not ready" : readinessError));
            return;
        }

        byte[] hashBytes = PackManifest.hexToBytes(sha1);
        this.delivery.reload(new ResourcePackDelivery.SendState(true, true, settings.required(),
                settings.notifyAdmins(), settings.delayTicks(), url, hashBytes, sha1, true, lang));
        this.logEffectiveSource(settings, url, sha1);
    }

    private PackManifest ensureManifest() {
        if (this.manifestAttempted) {
            return this.manifest;
        }
        this.manifestAttempted = true;
        try {
            this.manifest = PackAssets.loadManifest(this.plugin);
        } catch (Throwable failure) {
            this.manifest = null;
            this.manifestError = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            this.plugin.getLogger().warning("[AeternumSeasons] Bundled resource pack manifest is invalid: "
                    + this.manifestError);
        }
        return this.manifest;
    }

    private void logEffectiveSource(ResourcePackSettings settings, String url, String sha1) {
        String sizeText = settings.source() == ResourcePackSettings.Source.CUSTOM || this.manifest == null
                ? "unknown" : String.valueOf(this.manifest.javaSize());
        Logger logger = this.plugin.getLogger();
        switch (settings.source()) {
            case GITHUB_RELEASE -> logger.info("[AeternumSeasons] Resource pack source github_release: url="
                    + url + ", sha1=" + sha1 + ", size=" + sizeText + " bytes");
            case CUSTOM -> logger.info("[AeternumSeasons] Resource pack source custom: url=" + url
                    + ", sha1=" + sha1 + ", size=" + sizeText + " bytes");
            case SELF_HOSTED -> logger.info("[AeternumSeasons] Resource pack source self_hosted: listening on "
                    + settings.selfHosted().bindAddress() + ":" + settings.selfHosted().port()
                    + ", public_url=" + settings.selfHosted().publicUrl()
                    + ", download path=" + settings.selfHosted().downloadPath(sha1)
                    + ", url=" + url + ", sha1=" + sha1 + ", size=" + sizeText + " bytes");
        }
    }

    /**
     * 启动自托管服务；旧实例的异步关闭可能尚未完成监听释放，对同端口重建做短暂重试。
     */
    private void startServer(SelfHostedPackServer candidate) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                candidate.start();
                return;
            } catch (BindException error) {
                if (attempt >= 8) {
                    throw error;
                }
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw error;
                }
            }
        }
    }

    private void installGeyserFiles() {
        Logger logger = this.plugin.getLogger();
        try {
            GeyserFiles.Result result = GeyserFiles.installForPlugin(this.plugin);
            switch (result.outcome()) {
                case NO_GEYSER -> logger.info("[AeternumSeasons] Geyser-Spigot not found; "
                        + "skipped Bedrock resource pack installation.");
                case UNCHANGED -> logger.info("[AeternumSeasons] Geyser Bedrock resource pack files "
                        + "are already up to date: " + result.detail());
                case INSTALLED -> logger.info("[AeternumSeasons] Installed Geyser Bedrock resource pack files: "
                        + result.detail() + ". Restart Geyser to apply them.");
                case FILLED_MISSING -> logger.info("[AeternumSeasons] Completed missing Geyser Bedrock "
                        + "resource pack files: " + result.detail() + ". Restart Geyser to apply them.");
                case CONFLICT -> logger.warning("[AeternumSeasons] Existing Geyser Bedrock resource pack "
                        + "files were left unchanged: " + result.detail());
                case FAILED -> logger.warning("[AeternumSeasons] Could not install Geyser Bedrock resource "
                        + "pack files: " + result.detail());
            }
        } catch (Throwable failure) {
            logger.log(Level.WARNING, "[AeternumSeasons] Geyser Bedrock resource pack installation failed: "
                    + failure.getMessage(), failure);
        }
    }

    private void ensureConfigReleased(File configFile) {
        if (configFile.isFile()) {
            return;
        }
        try {
            File folder = this.plugin.getDataFolder();
            if (!folder.exists() && !folder.mkdirs()) {
                this.plugin.getLogger().warning("[AeternumSeasons] Could not create plugin data folder "
                        + folder + ".");
            }
            this.plugin.saveResource("resourcepack.yml", false);
        } catch (Throwable failure) {
            this.plugin.getLogger().warning("[AeternumSeasons] Could not release resourcepack.yml: "
                    + failure.getMessage());
        }
    }

    private File configFile() {
        return new File(this.plugin.getDataFolder(), "resourcepack.yml");
    }

    private void stopServer() {
        SelfHostedPackServer old = this.server;
        this.server = null;
        this.serverKey = null;
        if (old != null) {
            old.stop();
            this.plugin.getLogger().info("[AeternumSeasons] Stopped self-hosted resource pack HTTP server.");
        }
    }

    /**
     * 自托管 HTTP 实例复用键：监听地址、端口与线程/队列配置。
     */
    private record ServerKey(String bindAddress, int port, int workerThreads,
                             int maxConcurrentDownloads, int maxPendingRequests) {
        private ServerKey(ResourcePackSettings.SelfHosted settings) {
            this(settings.bindAddress(), settings.port(), settings.workerThreads(),
                    settings.maxConcurrentDownloads(), settings.maxPendingRequests());
        }
    }
}

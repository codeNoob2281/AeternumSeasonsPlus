# AGENTS.md

本文件面向在本仓库工作的 AI 代理与贡献者，记录项目约定、构建方式与容易踩坑的地方。改动前请先读完。

## 项目概览

- **AeternumSeasonsPlus**：Aeternum Seasons 4.7 反编译重建后的二次开发版（Maven 单模块插件）。
- 目标服务端：**Paper/Spigot >= 26.4.1**（`plugin.yml` 的 `api-version: '26.4'`）。**只支持 Java 25**，不再兼容 1.21.x；Bedrock/Geyser 支持保留。
- 版本号同时写在 `pom.xml` 的 `<version>` 与 `src/main/resources/plugin.yml` 的 `version`，**两处必须同步**。当前为 `5.0.0`。
- 主类：`kinkin.aeternum.AeternumSeasonsPlugin`；产物：`target/AeternumSeasons-<version>.jar`。

## 构建与测试

本机默认 `java` 为 Zulu 25.0.1，Maven 已配置本地离线依赖仓库，因此可离线构建。**不要**为这个项目切到 JDK 21 或更早版本。
完整打包还需要 **Python 3**（仅用标准库，供 `scripts/build-packs.py` 与 `scripts/prepare-pack-resources.py` 使用）。

```powershell
mvn -o -q -DskipTests compile     # 日常编译检查（最快）
mvn -o test                       # 单元测试（JUnit 5）
mvn -o clean package              # 测试 + 构建双端材质包 + 打包完整 JAR
mvn -o clean package -DskipTests  # 跳过测试，仍构建并校验材质包
mvn -o clean package "-Dpack.python=python3"  # Linux 等环境指定 Python 解释器（PowerShell 下带点属性请加引号）
```

- `mvn package` 在 `prepare-package` 阶段用固定版本 `exec-maven-plugin 3.1.0` 调用 `scripts/prepare-pack-resources.py`：先版本核对，再调用现有 `scripts/build-packs.py` 生成三个 `dist/` 产物，最后把 Java ZIP、同批 Geyser mcpack/映射与 `manifest.properties` 写入 `target/classes/resourcepacks/` 并逐字节复核，随 `maven-jar-plugin` 打入 JAR。`compile`、`test` 不执行材质包脚本。
- 打包渠道默认 `development`：清单只记录 Java ZIP 的 SHA-1 与大小。只有显式传 `-Dpack.channel=release -Dpack.serverUrl=<url> -Dpack.repository=<owner/repo> -Dpack.tag=v<version>-release` 且全部通过校验才写入正式标签与下载地址；版本/标签/坐标不匹配时构建失败。开发清单不得残留 `tag`/`java.url`，切换渠道后即使不加 `clean` 也会整体重写。
- 打包后用 `python scripts/verify-jar.py`（或 `python3`）交叉校验最终 JAR 与外部产物：JAR 内 Java ZIP 与 `dist/AeternumSeasons-Farming.zip` 逐字节一致、清单哈希/长度正确、Geyser mcpack 与映射同源；CI 在 Maven 之后执行。发布后由 `scripts/verify-public-download.py` 匿名下载并验证公开 Java ZIP。
- 依赖版本固定在 `pom.xml`，且全部是 `provided`：`paper-api 26.4.1.build.76-alpha`、`worldguard-bukkit 7.0.17`、`worldedit-bukkit 7.4.2`、`placeholderapi 2.11.7`、`custom-crops 3.6.40`。
- WorldGuard / WorldEdit 暂不升级（新版未经兼容性验证），升级前先确认服务端行为。
- CI（`.github/workflows/build.yml`）：push/PR 到 `master` 用 Zulu JDK 25 只执行一次 `mvn clean package -Dpack.python=python3`，校验后上传 `aeternum-seasons-jar` 与 `aeternum-seasons-packs`（不再在 Maven 后二次打包材质包）；push `v*-release` tag 才以正式参数构建并创建 Release，发布作业下载、复核并发布四个附件（JAR、Java ZIP、Geyser ZIP、独立 mcpack）。重跑遇到已存在 Release 只下载已发布附件核对完整性与相互匹配，不覆盖、不盲目跳过；发布后匿名下载验证公开 Java ZIP。只有发布作业拥有 `contents: write`，版本降级检查只在 `master` push 时执行。发布正式版前需先联网预取 `exec-maven-plugin` 依赖；本地离线仓库已缓存 3.1.0 版本。
- 单元测试在 `src/test/java`，目前覆盖季节指南布局、旧版作物迁移器、旧版兑换表、生物群系备份编解码、生物群系分区数据、作物生长策略、农业视觉配置、材质包物品模型一致性、热饮配方与效果、语言文件键一致性、`/season farming` 子命令权限分类，以及材质包分发配置/清单解析、自托管 HTTP 协议与过载/停止、Geyser 文件安装与冲突回滚；改动相关逻辑时补测试并跑 `mvn -o test`。脚本纯函数与校验逻辑可用 `python scripts/test-distribution-scripts.py` 运行（不触发材质包构建）。

## 协作规则

- **除非用户明确说「提交」/「推送」，否则不要 `git commit` / `git push`**；改完把变更留在工作区并汇报即可。
- 每次改动要**当次清理孤儿代码与过时文档**：被改动废弃、失去调用方的方法/字段/常量/配置/语言键/翻译文件要一并删除；过时的 Javadoc、README、AGENTS.md 描述要同步更新。
- 提交信息风格沿用 Conventional Commits（`feat:`、`fix:`、`refactor:`、`style:`、`chore:`、`ci:`、`build:`），描述用中文。
- 不要手改 `target/`、`dist/`（生成物，已 gitignore）；日志 `*.log` 也不入库。

## 权限控制准则

- **默认拒绝**：命令子命令与受权限保护的操作默认按管理权限处理（`aeternum.command.base` 或对应的专属权限节点），只有**明确列入只读白名单**的子命令/操作才允许仅凭低权限（如 `aeternum.command.info`）执行。新增子命令一律默认需要管理权限，除非显式加入白名单（例如 `SeasonCommand.FARMING_INFO_SUBCOMMANDS`）。
- 白名单与权限判断在命令执行和 Tab 补全中共用同一处逻辑，避免补全暴露未授权子命令；修改权限规则时同步更新 `plugin.yml` 的权限默认值与单元测试。

## 目录结构

```
src/main/java/kinkin/aeternum/
├── AeternumSeasonsPlugin.java   # 插件入口：合并默认配置 → 装配服务 → 注册命令/监听器
├── farming/                     # 农业与食物模块（见下）
│   ├── adapter/                 # 适配层：把上游 API 桥接到本项目的日历/调度/语言/领地/群系
│   └── guide/                   # 游戏内农业指南与菜单
├── calendar/                    # 季节/月份日历、季节切换事件
├── crafting/                    # SeasonCraft 特殊物品（锄、斧、靴、火把、灯笼、铃等）
├── events/                      # 季节随机事件（血月、热浪、寒潮、节日……）
├── frost/ heat/ dimension/      # 霜界、热界两个自定义维度及其环境/怪物/传送门
├── fauna/                       # 鱼笼、生物生成器、马厩、动物 AI
├── legacy/                      # 旧版食物/堆肥兼容层（LegacyFoodCatalog/LegacyFoodListener/LegacyExchangeNpc、CompostService）
├── items/ weather/ temperature/ hud/ portal/ world/ lang/ util/ compat/ command/
├── resourcepack/               # 材质包自动分发：配置/清单、玩家会话调度、自托管 HTTP、Geyser 文件安装
src/main/resources/
├── config.yml calendar.yml climate.yml crops.yml farming.yml crafting.yml
├── events.yml fauna.yml hud.yml lang.yml resourcepack.yml survival.yml visual.yml plugin.yml
└── lang/en_US.yml lang/zh_CN.yml
src/test/java/                   # JUnit 5 单元测试
resource-packs/                  # 材质包「源」（Java 版 farming-java、Bedrock 版 farming-bedrock）
scripts/
├── build-packs.py|.sh           # 由材质包源重建 dist/ 下可发布 zip（仅用 Python 标准库）
├── prepare-pack-resources.py    # Maven prepare-package：校验版本、生成 dist、准备 JAR 资源与清单
├── verify-jar.py                # 交叉校验 JAR 与外部材质包产物
├── verify-public-download.py    # 发布后匿名下载公开 Java ZIP 并校验
└── test-distribution-scripts.py # 分发脚本纯逻辑测试
dist/                            # 材质包生成物（gitignore）
```

- 配置文件由 `kinkin.aeternum.util.Configs` 加载并作为 public 字段暴露（`plugin.cfg.crops` 等）；**`lang.yml` 由 `LanguageManager` 单独读取**。
- `onEnable()` 通过 `YamlDefaults.merge(this, "<file>.yml")` 把 jar 内默认值**补全**到服务端数据目录（不覆盖已有值）。**新增配置文件或语言文件时必须把它加入 `onEnable()` 的合并列表**（语言文件现在按 `LanguageManager.SUPPORTED_LANGUAGES` 循环合并）。
- `resourcepack.yml` 是例外：由 `ResourcePackModule` 在 `onLoad()` 缺失时释放并严格解析开关；`onEnable()` 仅在配置可解析（语法/类型正确）时调用 `YamlDefaults.merge` 补缺键，避免把损坏 YAML 当空文件改写。不要把它再放进主类无条件的合并列表。

## 语言与文案约定

- **语言文件只维护两种**：`src/main/resources/lang/en_US.yml`（英文）与 `zh_CN.yml`（简体中文）。新增文案**必须同时加到这两个文件**，不要重新引入其他语言文件；服务端 `lang/` 目录里的旧语言文件不会再被加载。
- `LanguageManager.SUPPORTED_LANGUAGES` 是唯一的内置语言清单；`lang.yml` 的 `enabled` 只列这两种，`default: auto` 表示按客户端语言匹配，未支持的语言回退到 `en_US`。加载时会忽略旧 `lang.yml` 中残留的已下线语言代码（老服务端无需手动清理）。
- 玩家语言解析顺序：精确匹配 → 同主语言前缀匹配（如 `zh_TW` → `zh_CN`）→ `default` → `en_US`。缺失键回退 `en_US`，再缺失则返回键名本身。
- 农业配方用 `ExactChoice` 匹配多语言自定义物品变体，`FarmingRecipeService.recipeLanguages()` 直接按 `LanguageManager.SUPPORTED_LANGUAGES` 覆盖全部受支持语言（`en_US`、`zh_CN`）；增删语言时只需维护该清单与对应语言文件。对可可豆等原版种子，匹配时只在副本上去掉插件写入的季节提示和标记，其他元数据仍须与原版一致。
- 材质包内的语言 JSON 同样只有 `resource-packs/farming-java/assets/aeternumseasons/lang/en_us.json` 与 `zh_cn.json`。
- **`src/main/resources/` 下所有 YAML 配置注释一律使用英文**（包括整行注释与行尾注释），不要写西班牙语/中文/双语对照。注释只描述行为、单位、取值范围、默认值含义，不要改配置键和值。改注释后用 YAML 解析器比较修改前后数据一致（注释不影响解析结果）。
- `plugin.yml` 里的 description 等字符串是历史遗留值，不是注释；除非需求明确要求，不要顺手改动。

## 农业模块（`kinkin.aeternum.farming`）

- 入口 `FarmingModule`：构造时读取 `farming.yml`（`FarmingSettings`、`FarmingItemRegistry`、`FarmingFoodCatalog`、`FarmingRecipeCatalog`），创建并接线各服务；`start()` 注册监听器/配方/调度，`stop()` 逆序注销。`enabled: false` 时整个模块不启动。
- 主要组成：
  - 配置与目录：`FarmingSettings`（植物/生长/收获规则校验）、`FarmingItemRegistry`（自定义物品与模型）、`FarmingFoodCatalog`/`FarmingFoodService`、`FarmingRecipeCatalog`/`FarmingRecipeService`（合成配方）、`CropSettings`（`crops.yml` 的作物/温室/害虫规则）、`SeasonalBoneMealSettings`。
  - 生长运行时：`FarmingGrowthService`（周期调度、预算）、`FarmingGrowthClock`（阶段/进度推进）、`FarmingStageService`（设置阶段）、`FarmingDisplays`（作物展示实体）、`FarmingNaturalService`（野生作物生成）、`SeasonalCropService`（原版作物季节规则）、`SeasonalFloraService`（骨粉催生植被）。
  - 果树与树苗：`FarmingTreeFruitService`、`FarmingSaplings`。
  - 监听器：`FarmingPlantListener`、`FarmingBreakListener`、`FarmingHarvestListener`、`FarmingFertilizerListener`、`FarmingWorldMutationListener`、`CropLoreListener`。
  - 指南与菜单：`FarmingGuide`、`FarmingFoodService` 配套的 `guide/GuideMenu`、`GuideMenuListener`、`CropLoreService`、`VillagerCropInventory`。
  - 值对象/策略：`FarmingYield`、`FarmingHarvestPolicy`、`FarmingPlantLifecycle`、`FarmingWildCrop`、`FarmingInteraction`、`CropRule`、`CropGrowthPolicy`、`GreenhouseDetector`、`CropPosition`、`CropEnvironment`、`FarmingChunkData`、`FarmingChunkStore`。
- 适配层 `farming.adapter.*`：`CalendarAdapter`（季节快照）、`PluginSettingsAdapter`（世界开关）、`SchedulerAdapter`（Paper/Folia 区域调度，**不要直接假设全局线程**）、`LandAccessAdapter`（WorldGuard 等领地权限）、`BiomeAdapter`、`CompostAdapter`、`LangAdapter`（逐玩家翻译，`withViewer` 设置当前查看者）、`BedrockAdapter`、`CalendarSnapshot`。
- `FarmingModule` 对外 API（`openGuide`、`enabled`、`itemIds`、`speciesIds`、`speciesSeasons`、`speciesStages`、`stats`、`info`、`generate`、`spawn`、`createItem`、`itemStackLimit`、`owns`、`setStage`、`importLegacyPlant`、`start`、`stop`）由主类/命令调用；改签名前先全局搜索调用方。`CropDataMigrator`（`/seasonfood migratelegacy confirm`，按玩家 60 秒窗口二次确认）是一次性旧数据迁移入口；`/seasonfood legacy_exchange_npc summon|remove` 通过 `LegacyExchangeNpc` 召唤/移除附近旧物兑换村民（旧版种子种植由 `LegacyFoodListener` 拦截）。
- 农业配置：`farming.yml` 管自定义植物/物品/食物/配方/战利品/视觉模型（注释里说明字段含义）；`crops.yml` 管原版作物季节规则、温室、月光、害虫、骨粉植被与旧版堆肥配置。改配置键时要同步 `FarmingSettings`/`CropSettings` 的读取路径与默认值。
- 旧版食物不再注册任何工作台配方，只有新版农业配方（`farming.yml` 的 `recipes`）可以合成；旧版菜肴仅保留食用、展示与兑换兼容。食物的 `effect` 与 `secondary_effect` 共用一次加成冷却，`clear_freezing` 仅解除当前冻结，不受冷却限制。
- **源码风格**：本模块已从反编译代码整理为源码风格，后续改动保持这一标准：
  - 4 空格缩进、K&R 大括号、`if (`/`for (`/`catch (` 带空格；
  - 不允许出现反编译痕迹：`varNNN`/`var10000`、`$FF: synthetic`、`$values()`、为方法引用而生成的 `Objects.requireNonNull` 临时变量、合成布尔/switch 临时变量、raw type、多余强转、`(double) 0.0F` 之类；
  - 每个类/枚举/record 有简体中文 Javadoc（职责、在模块中的角色、关键协作对象/不变量），非显而易见的方法/常量/边界条件/“为什么”写中文注释；不要逐行复述代码；
  - 重构只做等价变换：不改逻辑、常量、字符串/翻译键、配置键、事件优先级、注册/注销顺序、随机数调用顺序、异常类型与抛出时机；不顺手“优化”或修 bug。

## 资源包（材质包）

- `resource-packs/` 只存解包后的源（JSON/PNG/`pack.mcmeta` 等）；`dist/` 下的 zip/mcpack 由 `mvn package` 自动调用 `scripts/prepare-pack-resources.py` / `scripts/build-packs.py` 生成（单独运行 `python scripts/build-packs.py` 或 `scripts/build-packs.sh` 仍可用于仅构建材质包），**不要手改生成物**。
- 完整 JAR 内置 `resourcepacks/manifest.properties`、`resourcepacks/java/AeternumSeasons-Farming.zip`、`resourcepacks/geyser/AeternumSeasons-Farming.mcpack` 与 `resourcepacks/geyser/aeternumseasons-farming.json`；清单只在 JAR 内读取，不释放到数据目录。
- 目录布局、安装、`CustomModelData` 兼容约定（指南书封面 22001–22004）与上游来源见 `resource-packs/README.md`。
- 农业自定义物品的视觉模型 ID 属于资源包（见 `farming.yml` 的 `visuals` 与 `items`），改 ID 时同步改资源包并重建。

## 材质包自动分发（`kinkin.aeternum.resourcepack`）

- 独立于 `FarmingModule` 启停（材质包还包含指南书和旧物品模型）。模块入口 `ResourcePackModule`，主类 `onLoad()` / `onEnable()` / `reloadEverything()` / `onDisable()` 已接线。
- `ResourcePackSettings` 解析 `resourcepack.yml`（来源默认 `github_release`，另有 `self_hosted`、`custom`）并只校验当前来源需要的嵌套字段；`PackManifest` 解析 JAR 内清单并校验 schema/渠道/版本/哈希/大小/发布坐标；`PackAssets` 按需读取清单，仅自托管启动时读取一次 Java ZIP 并核对长度与 SHA-1（ZIP 只由自托管服务常驻缓存）。无效配置、清单或 ZIP 只暂停受影响的分发，不影响季节与农业；`custom` 不依赖内置清单或内置 Java ZIP（只使用服主提供的 URL 与哈希）。
- `ResourcePackDelivery`：进服按 `delay_ticks`（1–1200）通过 `PlatformScheduler.runForEntityLater`（Paper/Folia `EntityScheduler`，传统 Bukkit 回退主线程）延迟发送；每次连接独立会话，退服/快速重连/重载取消旧任务；发送前复查开关、在线、`NPC` 元数据、`BedrockPlayers.isBedrock`，追加请求（`addResourcePack`）并仅在本模块 UUID 的状态事件上写日志（`notify_admins`），不重试、不踢人、不移除其他插件的资源包。
- `SelfHostedPackServer`：仅当 `enabled && auto_send && source: self_hosted` 时启动；HTTP 解析交给 JDK `com.sun.net.httpserver.HttpServer`，交换处理运行在虚拟线程上，真正的 ZIP 响应写入提交到有界 `ThreadPoolExecutor`（`worker_threads` 核心、`max_concurrent_downloads` 最大、`max_pending_requests` 队列）；队列满提交被拒时由持有 `HttpExchange` 的处理线程直接返回 503，避免让 HttpServer 执行器直接拒单导致断连。固定路径 `/packs/<sha1>.zip` 的 `GET`/`HEAD`，其他方法 405 + `Allow: GET, HEAD`；成功响应带 `Content-Type: application/zip`、`Content-Length`、带引号 ETag 与长期缓存头，404/405/503 使用 `Cache-Control: no-store`，HEAD 无正文。`stop()` 在后台调用 `HttpServer.stop(5)` 收尾并释放缓存/线程，不阻塞游戏主线程；模块对同端口重建时的 `BindException` 做短暂重试。
- 重载只重读策略并替换语言引用：取消旧延迟发送、不重发在线玩家、不重装 Geyser；同一监听地址/端口/线程配置可复用 HTTP 实例，切换来源/关闭/更换监听参数时先停旧服务释放端口。`/season reload` 不会重新打包源码或替换运行中的 JAR。
- `GeyserFiles`：`onLoad()` 在开关允许时定位本机 `Geyser-Spigot` 插件数据目录，把 JAR 内 mcpack/映射写入 `packs/` 与 `custom_mappings/`；完全一致跳过、缺项且已有项一致则补齐、任一已有文件不同或非普通文件则整组不动并告警；写入用同目录临时文件 + 无覆盖移动，失败只清理本次创建且未被改动的文件。插件不代改 Geyser 配置。

## 常见坑

- 语言/配置默认值只在数据目录缺失键时补全，**不会覆盖服务器已有值**；改了 jar 内 `lang/*.yml` 后，服务器 `plugins/AeternumSeasons/lang/*.yml` 仍是旧文案时需覆盖文件或删除后重启，再 `/season reload`。
- `mvn -o` 离线构建可用；如果新增依赖，需先下载到本地 Maven 仓库。`mvn package` 需要 Python 3；Python 缺失时会直接构建失败，不会静默沿用旧 ZIP。
- 改完 Java 后至少跑 `mvn -o -q -DskipTests compile`；改动农业/配置/语言相关逻辑时再跑 `mvn -o test`。
- 改了 `resource-packs/` 源后必须重新 `mvn package` 并停服替换 JAR 重启；自托管直接用新 JAR 的新哈希路径，GitHub 模式需发布同版本 Release。Geyser 已有文件冲突或基岩贴图更新时，按 `resource-packs/README.md` 处理并完整重启 Geyser。
- 不要在多个进程里并发 `mvn compile`（会争用 `target/`）。
- 指南书、配方、菜单文案通过 `LanguageManager`/`LangAdapter` 按玩家语言渲染；需要玩家上下文时用 `LangAdapter.withViewer(player, ...)` 或带 `Player` 的重载。

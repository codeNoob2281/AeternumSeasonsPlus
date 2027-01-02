# Aeternum Seasons

*一套为 Minecraft 生存打造的动态、拟真季节系统 | 开箱即用*

[English](README.md) | 中文

> **非官方重建声明**：本仓库是插件 `AeternumSeasons-4.7.jar` 的 **反编译可构建重建版**，仅用于个人学习与研究。
> **Aeternum Seasons 的一切权利归原作者 [Kinkin](https://github.com/KinkinxD12/Aeternum-Seasons) 与 MD (salvador)
所有。**
> 原项目：https://github.com/KinkinxD12/Aeternum-Seasons
> 如果你觉得这个插件不错，请支持原作者：https://www.paypal.com/paypalme/KinkinxD

---

## 🌱 关于

Aeternum Seasons 为原版 Minecraft 带来温馨的、星露谷物语式的年度循环—— **并且不拖累 TPS**。

看你的世界随 **春夏秋冬**四季缓慢变化：

- 生物群系颜色平滑过渡
- 冬天积雪覆盖大地
- 秋天森林染成金黄
- 天空与天气跟随季节变化

所有效果都经过充分优化，并分散在时间轴上执行，避免卡顿尖峰。

---

## 🔥❄️ 两个可选冒险位面

- **霜寒位面（Frost Realm）**——萤石传送门。暴风雪、低能见度、冰冻地形，以及会减速并冻结你的冰系变异生物。
- **炽热/炼狱位面（Heat Realm）**——下界疣传送门。灼热高温、危险地形，以及更耐打、攻击附带燃烧的火系生物。

每个位面都有独立的风险、氛围与成长线——让生存世界变成一个迷你冒险 RPG，同时保持原版风味。

---

## ✨ 特性

- **动态原版风格四季**：天气、天空、生物群系着色随季节变化
- **秋季森林**：云杉叶与白桦叶在秋天变为温暖的金合欢色
- **高度优化**：地形变化分散到多天完成，避免卡顿
- **两个可选维度**：霜寒与炽热，带主题地形与变异生物
- **完全可配置**：功能开关、维度、天气规则等均可配置
- **开箱即用**：支持 Paper / Spigot 26.4+
- **支持 PlaceholderAPI**：可用于 HUD、计分板、菜单等
- **内置 2 种语言**（`lang/`）：en_US（英文）、zh_CN（简体中文）

---

## 🛠 构建本重建版

- **JDK 25**（`--release 25`）、Maven，目标服务器 **Paper/Spigot >= 26.4**（26.x 起最低 Java 25）
- 完整打包需要 **Python 3**（`mvn package` 用标准库构建双端材质包）

```powershell
$env:JAVA_HOME = 'C:\Program Files\Zulu\zulu-25'   # 按你的 JDK 25 路径调整
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn clean package
# 运行测试、构建并内嵌双端材质包，产物: target/AeternumSeasons-<版本号>.jar
# Linux / CI：mvn -B clean package -Dpack.python=python3
```

`mvn compile`、`mvn test` 不会执行材质包脚本；`mvn package` 每次都会重建并校验材质包。
正式发布构建额外传入 `-Dpack.channel=release -Dpack.serverUrl=<url> -Dpack.repository=<owner/repo> -Dpack.tag=v<版本号>-release`，只有正式构建才写入 GitHub Release 地址；本地与 PR 构建保持开发渠道，不会猜测或残留发布地址。

依赖版本：

| 依赖              | 版本                  | 说明                                    |
|-------------------|-----------------------|-----------------------------------------|
| paper-api         | 26.4.1.build.76-alpha | provided；冻尸（Frostbite）自 26.4 才有 |
| worldguard-bukkit | 7.0.17                | provided（未升级，见下）                |
| worldedit-bukkit  | 7.4.2                 | provided（未升级，见下）                |
| placeholderapi    | 2.11.7                | provided                                |
| custom-crops      | 3.6.40                | provided                                |

> WorldGuard / WorldEdit 仍固定在 7.0.17 / 7.4.2：这两个版本按 Java 21 字节码发布，编译期无碍。升级到 JDK 25 后 7.0.18+ / 7.4.3+（Java 25 字节码）已可读，但未做兼容性验证，故暂不跟进。

---

## 🧰 材质包管理

代码和材质包**分开管理、同一次 Maven 打包一起产出**：git 里只保存解包后的材质包源；`mvn package` 生成 Java 包、Geyser 分发包与独立基岩 `.mcpack` 到 `dist/`，并将 Java ZIP、Geyser 资源与只读 `manifest.properties` 内置进插件 JAR。发 Release 时上述四个附件一起发布。

```bash
scripts/build-packs.sh   # 可单独构建材质包；等价于 python3 scripts/build-packs.py
# 产出：dist/AeternumSeasons-Farming.zip、dist/Geyser-Farming-2.0.zip、dist/packs/*.mcpack
```

**自动分发**：插件数据目录的 `resourcepack.yml` 控制整个模块。Java 玩家进服后经服务器协议（`addResourcePack`）收到请求：

- `source: github_release`（默认）：使用正式构建 JAR 内嵌的 Release 下载地址；开发构建没有发布地址，会跳过发送并提示切换来源。
- `source: self_hosted`：插件启动内置 HTTP 服务，从 `bind_address:port` 提供内置 Java ZIP；`public_url` 填玩家电脑可访问的基础地址（同机、局域网、公网端口或 HTTPS 反代），整个过程不访问 GitHub。
- `source: custom`：使用服主自己的 HTTPS 文件直链与 40 位 SHA-1（`custom.url` / `custom.sha1`）。

启动时若 `install_geyser: true`，插件还会把内置的基岩 `.mcpack` 与映射补装到本机 `Geyser-Spigot` 数据目录；已有内容不同则整组不动并告警，修改后需完整重启 Geyser。`/season reload` 只重读策略，不会重新打包 JAR、不会向在线玩家重发、也不会重装 Geyser 文件；更新贴图需停服替换 JAR 重启。

四本指南书现已拥有专属封面（`CustomModelData` 22001–22004），可用 `/seasonguide`、`/seasonguide food`、`/seasonguide frost`、`/seasonguide heat` 获取。

目录结构、构建方式、安装与自动分发说明、`CustomModelData` 兼容约定与上游来源见 [resource-packs/README.md](resource-packs/README.md)。

---

## 🧩 重建说明（反编译修复）

源码使用 IntelliJ Fernflower 反编译恢复，随后修复使其可重新编译：

1. 删除 36 处 record 紧凑构造器中非法的 `super();`。
2. `Attribute.GENERIC_*` 常量更名（1.21.3+ 已移除旧常量）。
3. 补回反编译器丢失的泛型（raw 集合、sort lambda、强转等）。
4. `Biome` 的 enum switch 改为 `==` 判断——1.21.11 中 `Biome` 是接口（OldEnum）。
5. 清理重复局部变量、lambda 捕获非终态变量、`orElse((Object)null)` 等反编译痕迹。

未经修改的 Fernflower 原始输出留档于 `AeternumSeasons-4.7-sources.jar`。 构建产物与原版 jar 的差异仅为一个 switch 合成类（
`FrostBiomeFixer$1`）和 Maven 元数据。

---

## 📄 版权与致谢

- **Aeternum Seasons** © **Kinkin** & **MD (salvador)** —— 一切权利归原作者所有。
- 原项目与更新：https://github.com/KinkinxD12/Aeternum-Seasons
- 支持原作者：https://www.paypal.com/paypalme/KinkinxD
- 本重建版仅用于 **个人学习/研究**，不得用于商业用途。如原作者对本仓库有异议，收到请求后将立即移除。

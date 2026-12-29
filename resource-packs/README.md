# 材质包管理 / Resource packs

本目录存放 Aeternum Seasons 配套材质包的**源**。中文说明见下，English summary at the end.

## 原则

- **代码和材质包分开管理、同一个版本一起发布。**
- git 里只保存解包后的文本/贴图（`pack.mcmeta`、`assets/`、`custom_mappings/`、`manifest.json`），
  zip / mcpack 都是**生成物**，放在 `dist/` 并由 `.gitignore` 忽略。
- 这样单个物品模型、贴图或映射的改动都能 diff / review，而发布时仍然提供开箱即用的 zip。

## 目录结构

```
resource-packs/
├── farming-java/                       # Java 版资源包源（解包后）
│   ├── pack.mcmeta                     # pack_format 34，兼容 34–104
│   ├── pack.png
│   └── assets/aeternumseasons/...      # 物品模型定义（26.4 新物品模型格式）
├── farming-bedrock/                    # Geyser / Bedrock 包源
│   ├── custom_mappings/
│   │   └── aeternumseasons-farming.json
│   └── packs/AeternumSeasons-Farming/  # mcpack 解包后的源
│       ├── manifest.json               # 资源包 2.0.0，min_engine 1.21.0
│       ├── pack_icon.png
│       └── textures/items/...
└── README.md                           # 本文件
```

## 构建

```bash
scripts/build-packs.sh           # 薄封装；等价于 python3 scripts/build-packs.py
```

产出（均在 `dist/`，已 gitignore）：

| 产物 | 来源 | 用途 |
|------|------|------|
| `AeternumSeasons-Farming.zip` | `farming-java/` | Java 版服务器资源包 |
| `Geyser-Farming-2.0.zip` | `farming-bedrock/` | Geyser 分发包：`custom_mappings/` + `packs/*.mcpack` |
| `packs/AeternumSeasons-Farming.mcpack` | `farming-bedrock/packs/.../` | 独立的 Bedrock 资源包 |

构建脚本只用 Python 标准库，固定时间戳与条目顺序，因此**同一份源可复现出相同哈希**。
CI 在每次 push / PR 都会构建材质包；打 `v*-release` tag 时，插件 jar 与上述材质包一起附加到 GitHub Release。

## 安装

- **Java 版**：把 `AeternumSeasons-Farming.zip` 作为服务器资源包启用（`server.properties` 的
  `resource-pack` 或插件自带机制），客户端需接受资源包。
- **Geyser / Bedrock**：把 `Geyser-Farming-2.0.zip` 解包，将 `packs/*.mcpack` 放到
  `plugins/Geyser-*/packs/`，`custom_mappings/*.json` 放到 `plugins/Geyser-*/custom_mappings/`，
  并在 Geyser 配置里开启 `enable-custom-content: true`，然后**完全重启 Geyser**。
  Java 包和 Bedrock 包是两个不同资产，不要把 Java 的 zip 放进 Geyser 的 `packs/`。

## 版本与兼容性

**材质包必须与插件一起升级。** 物品模型依赖插件写入的 `CustomModelData`：

- Java 现代物品定义：新农业物品在 `assets/minecraft/items/<底材>.json` 用 `range_dispatch` 匹配
  `custom_model_data` `20101–20134`，指向 `aeternumseasons:item/farming/<id>` 模型；`visuals.item_models`
  开启（默认）时写入该 CMD，材质包未加载时回退原版底材，关闭时不写 CMD、只显示底材。之前的
  `item_model = aeternumseasons:farming/<id>` 定义仍保留，兼容已创建的旧物品；legacy 季节食物保留
  `2301–2313` 的 `range_dispatch`；
- Bedrock `custom_mappings` 使用 `20101+` 段（含 `custom_model_data` 条目），并保留 2301–2313 的 `legacy` 条目；
- 插件端 `LegacyFoodCatalog` 等类也写死了 CMD（如 `2301–2313`、旧作物显示棒 `990100+`）；
- 四本指南书使用 `22001–22004`（见下）。

> 路线 A（26.4 起）已**整体删除 `legacy/` overlay**：不再维护 pack_format 34–42 的旧格式 `overrides`。

任何一端调整 ID 而另一端没跟上，物品就会显示成原版模型。因此：

- 同一个 tag（如 `v5.0.0`）同时发布插件 jar 与两个材质包，不要混用不同 tag 的产物。
- 升级时先按上面的 CMD 段位核对，再改 `pack.mcmeta` 的描述与 manifest 版本号。

| 插件版本 | Java 包 | Bedrock 包 | 备注 |
|----------|---------|------------|------|
| 5.0.0（当前 `dev`） | `AeternumSeasons-Farming`（pack_format 34） | `AeternumSeasons-Farming` 2.0.0 | 在上游基础上补充物品模型、贴图及兼容映射 |
| 上游 1.0-BETA | 同包 | 同包 | 原作者分发版本，见下方来源 |

## 四本指南书封面

四本成书都基于原版 `written_book` 的 16×16 轮廓绘制了专属封面，靠 `CustomModelData` 区分：

| CMD | 书 | 封面 | 贴图 |
|-----|----|------|------|
| 22001 | 季节指南书 | 森林绿 + 金色罗盘 | `item/guide/season_guide.png` |
| 22002 | 食物配方书 | 暖棕 + 金色麦穗 | `item/guide/food_guide.png` |
| 22003 | 霜寒世界指南 | 冰蓝 + 白色冰晶 | `item/guide/frost_guide.png` |
| 22004 | 炽热世界指南 | 暗红 + 橙色火焰 | `item/guide/heat_guide.png` |

- 贴图：`assets/aeternumseasons/textures/item/guide/*.png`
- 模型：`assets/aeternumseasons/models/item/guide/*.json`
- 现代格式（1.21.5+）：`assets/minecraft/items/written_book.json` 用 `range_dispatch` 匹配
  `custom_model_data` 的 `floats[0]`，`22001–22004` 各用一张封面，`>=22005` 及无 CMD 回退到
  原版 `minecraft:item/written_book`。
因此**只有这四本书变样，其他成书仍是原版外观**；客户端没装材质包时也会回退到原版成书。

### 获取指令

`/seasonguide` 无子命令发放季节指南书，另有三个子命令可在任意世界主动索取：

| 指令 | 获得的书 | 对应 CMD |
|------|----------|----------|
| `/seasonguide` | 季节指南书 | 22001 |
| `/seasonguide food` | 食物配方书 | 22002 |
| `/seasonguide frost` | 霜寒世界指南 | 22003 |
| `/seasonguide heat` | 炽热世界指南 | 22004 |

原有的自动获取方式仍然保留：食物配方书来自指定战利品箱随机掉落；霜寒/炽热指南在首次进入
对应维度时自动发放（PDC 标记 `frost_guide_given` / `heat_guide_given`）。命令发放会同时置上
领取标记，避免再次自动发放。

## 季节食物与作物外观（5.0.0）

新版经典拿铁（物品 ID `coffee`）和热巧克力使用 `potion` 底材，CMD 分别为 `20133`、`20134`。
经典拿铁与旧版咖啡共用 `coffee` 模型，贴图改为带褐白拉花的热饮（参考热可造型），
不再与香蕉奶昔同色。旧版饮品仍按下表中的 `honey_bottle` 映射显示。

`LegacyFoodCatalog` 写入的是 `CustomModelData 2301–2313`，与上游 1.0-BETA 包的 `201xx` 段不同。
1.21.4+ 客户端只读 `assets/minecraft/items/<底材>.json` 或 `item_model` 组件，不再读取
`legacy/` 里的 `overrides`，所以为 6 种底材补充了按 `custom_model_data` 分派的现代物品定义：

| 底材 | CMD → 模型（`aeternumseasons:item/farming/<名称>`） |
|------|------------------------------------------------------|
| `beetroot_seeds` | 2301 番茄 `tomato`；2303 稻米 `rice_seed` |
| `wheat_seeds` | 2302 洋葱 `onion` |
| `mushroom_stew` | 2304 番茄沙拉 `tomato_salad` |
| `bread` | 2305 蔬菜面包 `vegetable_bread`；2306 肉三明治 `meat_sandwich` |
| `rabbit_stew` | 2307 牛肉炖饭 `beef_rice_stew` |
| `honey_bottle` | 2310 咖啡 `coffee`；2311 草本茶 `herbal_tea`；2312 能量饮料 `energy_drink`；2313 热巧克力 `hot_chocolate` |

- 现代格式：`assets/minecraft/items/<底材>.json` 用 `range_dispatch` 匹配 `custom_model_data`，
  未匹配的 CMD 回退原版模型（与指南书封面同一套机制）；
- 旧格式 overlay 已随路线 A 整体删除；仅保留现代 `range_dispatch` 的 2301–2313 分派；
- Bedrock：`custom_mappings/aeternumseasons-farming.json` 追加对应的 `legacy` 条目
  （`custom_model_data` 2301–2313），并补齐 `textures/items/aeternum_*.png` 与 `item_texture.json`；
- 新增菜品贴图位于 `assets/aeternumseasons/textures/item/farming/`，由包内既有美术改名/调色得到；
- 作物外观 `ItemDisplay` 的纸片使用 `custom_model_data` `20201–20238`（按物种分块），由
  `assets/minecraft/items/paper.json` 的 `range_dispatch` 指向 `aeternumseasons:item/farming/plants/*`
  模型；未加载材质包时回退原版纸片。

## 来源与版权

材质包源基于上游分发包 `Aeternum-Seasons-main.zip` 解包后修改。

- 上游项目：https://github.com/KinkinxD12/Aeternum-Seasons
- 原始 zip SHA-256：`b4af8efd66e23290db81da211690defd5340295f904f9976274a2b717a0cbc44`
- 上游 jar 版本为 `1.0-BETA`，而本仓库是 `5.0.0` 的反编译重建版；两者版本口径不同，
  不要据此推断材质包与重建版代码已逐项验证兼容。
- 所有权利归原作者 **Kinkin** 与 **MD (salvador)** 所有。本重建版仅供个人学习/研究，
  材质包同样不应二次分发或商用。

> 后续如贴图数量增长、仓库体积变大，可用 Git LFS 跟踪 `*.png`；当前体积很小，暂不需要。

---

English summary: only unpacked pack sources are tracked in git; `scripts/build-packs.py`
rebuilds `dist/AeternumSeasons-Farming.zip` and `dist/Geyser-Farming-2.0.zip` (plus a
standalone `.mcpack`) deterministically. CI attaches all of them to each `v*-release`.
Plugin and packs must be upgraded together because `CustomModelData` IDs are a shared contract.

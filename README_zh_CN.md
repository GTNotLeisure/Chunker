# Chunker

[English](README.md) | **简体中文**

Chunker 是 [Chunky](https://github.com/pop4959/Chunky) 的 Minecraft Forge 1.7.10 移植版，支持区块预生成和可选的远景地形同步。本模组同时支持单人存档与专用服务器，可将远景地形按需同步至 Roxy（搭配 Voxy）或 Distant Horizons 客户端渲染器。

## 快速上手

- [安装说明](#安装说明)
- [区块预生成](#区块预生成)
- [地图类模组](#地图类模组)
- [远景地形](#远景地形)
- [命令参考](#命令参考)
- [离线裁剪](#离线裁剪)
- [区域文件无损压缩](#区域文件无损压缩)

### 安装说明

Chunker 依赖 Minecraft Forge `10.13.4.1614`、GTNHLib `0.11.58` 及以上版本和 UniMixins。在 GT New Horizons 2.9.2 环境中可直接沿用整合包内置依赖；Java 17–26 版本已在 Java 25 环境下完成验证。

| 使用场景 | 放入 `mods/` 目录的文件 |
| --- | --- |
| 单人游戏 | `chunker-1.0.0.jar` |
| 专用服务器 | `chunker-1.0.0.jar` |
| 联机客户端 | 可选；如需使用游戏内控制面板或接收远景地形，请安装 `chunker-1.0.0.jar`。 |
| 客户端渲染方案一：Roxy + Voxy | `roxy-0.4.4-gtnh-alpha.jar` + [`voxy-0.2.16-beta+1.21.11.jar`](https://modrinth.com/mod/voxy/version/H3w2nVdU) |
| 客户端渲染方案二：Distant Horizons | [`DistantHorizons-3.4.1.1-GTNH.jar`](https://github.com/GTNewHorizons/DistantHorizons/releases/tag/3.4.1.1-GTNH) |

客户端至多选用一种远景地形渲染器：

- **Roxy + Voxy**：要求 Java 21 及以上版本、LWJGL3ify，以及启用 **OpenGL** 渲染后端的 Angelica。请自行下载原版 Voxy JAR 并保持原始文件名不变。
- **Distant Horizons（GTNH 版）**：要求 LWJGL3ify `3.0.15` 及以上版本。
- **专用服务器**：仅需安装 Chunker 及其必需依赖库，切勿在服务端安装客户端远景渲染器模组。

配置文件位于 `config/chunker.cfg`，也可在游戏内通过 **模组 → Chunker → 配置** 打开配置界面进行调整。若在外部手动编辑了服务端配置文件，请执行 `/chunker reload` 使修改生效。联机模式下，各客户端独立维护自身的远景接收偏好。

### 区块预生成

> **提示：** 手动预生成任务始终执行完整的世界生成逻辑，并将新区块写入存档磁盘。启动大规模任务前，请务必备份存档。

在单人存档中，即使未开启作弊，存档房主同样拥有预生成任务管理权限。在专用服务器中，可通过服务端控制台或拥有 2 级命令权限的管理员执行相关命令。

进入世界后，可执行 `/chunkerpanel` 或 `/chunkerlod panel` 打开控制面板，或在 **控制 → 打开 Chunker 控制面板** 中绑定快捷键。以下示例命令将在主世界出生点周围配置并启动一个 9 × 9 区块的正方形预生成任务：

```text
/chunker world 0
/chunker spawn
/chunker shape square
/chunker radius 4c
/chunker pattern ring
/chunker selection
/chunker start
/chunker progress 0
```

每个维度同一时间仅支持运行一个任务。默认情况下，重新加载存档时此前处于运行状态的任务将自动恢复，而手动暂停的任务仍保持暂停状态；执行 `/chunker continue 0` 可恢复主世界任务。需要注意的是，Forge 在执行区块填充（Population）时可能会连带生成目标周边的邻近区块。

### 地图类模组

在客户端和服务端安装相同版本的 Chunker。客户端可安装以下任意地图类模组，多个模组合装时共用一次地表传输。在 **模组 → Chunker → 配置 → 地图类模组** 或 `config/chunker.cfg` 的 `maps` 分组设置共享权限、接收、覆盖和限速。从仅支持 JourneyMap 的旧配置升级时，已关闭的共享、接收和实时更新会保持关闭，仅限管理员的访问限制也会保留。已明确设置的 `maps` 选项优先。请单独检查限速和覆盖设置。

- **JourneyMap 5 或 6** 使用对应版本的原生地表渲染器。两代选装其一，默认分别保护昼夜图层。
- **Wayfarer’s Map** 使用原生二维扫描器绘制地表和生物群系。地下与三维图层不参与同步。
- **Xaero’s World Map** 写入当前可写的地表地图。**Xaero’s Minimap** 启用世界地图数据时直接复用它，独立运行时用地图色补全玩家附近的空白地表，不建立全维度存档。

同步独立于远景接收。主机扫描当前维度已保存且已填充的区块，包括旧存档和预生成区域，并持续推送新保存区块和已加载区域的地表变化。地图同步不会生成或强制加载区块。邻区缺失、深层透明方块或依赖方块实体的材质可能影响外观。

> **隐私提示：** 地图共享与接收均**默认开启**。联机玩家可查看所在维度的全部已映射地表，包括其他玩家的建筑及尚未保存的地表变化。如需保密，请在向他人开放存档前，于 `config/chunker.cfg` 中设置 `maps.enabled=false` 或 `maps.operatorsOnly=true`。关闭共享仅停止后续传输，客户端已接收的地图仍会保留。

| 操作者 | 命令 | 效果 |
| --- | --- | --- |
| 主机或管理员 | `/chunker map status`、`/chunker map on`、`/chunker map off` | 查看订阅人数与已发送区块数，开启或关闭地图共享。 |
| 主机或管理员 | `/chunker map operatorsOnly on` | 仅允许拥有 `/chunker` 执行权限的玩家接收地图；使用 `off` 恢复向所有人共享。 |
| 主机或管理员 | `/chunker map sendPerTick 32`、`/chunker map bytesPerTick 65536` | 设置服务端每刻向每名玩家发送的上限：1–128 个区块、4,096–1,048,576 字节（示例为默认值）。 |
| 主机或管理员 | `/chunker map refreshSeconds 10`、`/chunker map refreshPerTick 8` | 设置已加载区域的目标巡检间隔（1–3,600 秒；设为 `0` 关闭实时刷新）及全维度共享的每刻采样上限（1–64 个区块）。方块放置与破坏优先处理，TPS 保护可能使巡检延后。 |
| 客户端 | `/chunkermap status`、`/chunkermap off`、`/chunkermap on` | 查看同步进度，或开关全局地图接收偏好（写入 `maps.receiveMap`，对所有世界生效）。 |
| 客户端 | `/chunkermap refresh off`、`/chunkermap refresh on` | 单独开关实时刷新，同时保留已保存区块的地图同步（`maps.refreshMap`）。 |
| 客户端 | `/chunkermap renderPerTick 32` | 设置客户端每刻处理的区块上限（1–128，对应 `maps.renderPerTick`）。 |
| 客户端 | `/chunkermap rescan`、`/chunkermap overwrite on` | 重新扫描当前维度。默认按图层保护已绘制区块；开启覆盖后会触发全新扫描。使用 `/chunkermap overwrite off` 恢复保护（`maps.overwriteMap`）。 |

### 远景地形

单人游戏中，只要受支持的远景渲染器处于活动状态，Chunker 便会自动接入。连接至兼容的专用服务器时，任意玩家均可使用 `/chunkerlod on` 开启远景接收、`/chunkerlod status` 查看传输状态，或使用 `/chunkerlod off` 关闭接收。上述命令仅对当前连接有效。如需在兼容服务器上默认自动接收远景，请开启 **模组 → Chunker → 配置 → 客户端 → 默认接收联机远景**。

> **真实生成会增加存档体积和服务器负载。** 主机会将已订阅玩家周围的地形、植被和建筑写入存档。已有配置保留原模式。执行 `/chunker auto real` 可为当前实例内的全部存档启用真实生成。

| 主机 / 管理员命令 | 说明 |
| --- | --- |
| `/chunker auto` | 查看当前模式、半径上限、平均每刻耗时（MSPT）和传输统计，不修改配置。 |
| `/chunker auto real` | **真实生成（默认）。** 在已订阅玩家周围执行完整的世界生成和装饰流程，并将新区块保存至存档。 |
| `/chunker auto preview` | 读取已保存的区块并对缺失区域进行地形采样，不向磁盘写入新区块。 |
| `/chunker auto off` | 关闭自动远景地形传输，不影响已有的手动预生成任务。 |
| `/chunker auto radius 64` | 设置服务端远景半径上限（单位：区块，有效范围 `1`–`512`，默认 `128`）。实际可见范围同时受客户端渲染器视距约束。 |

预览采样支持 RWG2、原版主世界、超平坦、下界及末地地形。由于预览不执行完整的结构与模组装饰回调，玩家接近后实际生成的建筑、植被与模组地物可能与预览存在差异。对于未提供预览适配器的世界生成器，远景系统仅传输已保存的区块数据。

如需查看半径 256 区块的远景，请在主机或服务端执行 `/chunker auto radius 256`，并在客户端执行 `/roxy distance 256`（或在 Distant Horizons 中将视距设为 `256`）。半径为 256 区块的圆形区域共覆盖 205,861 个区块。在 `real` 模式下，建议先以较小半径验证负载后再逐步扩大，以免完整地形生成与邻近区块加载占用过多资源。

在安装 Distant Horizons 的单人世界中，远景生成由 Chunker 统一调度，Distant Horizons 内置生成器将保持停用状态，以避免预览触发额外的磁盘写入。在多后端代理网络环境中，Chunker 会在 `<存档目录>/chunker/world.id` 中维护存档标识，使客户端渲染器能够按后端隔离缓存目录。常规恢复备份时请保留该文件；若将存档复制为独立运行的新后端服务器，请在首次启动前删除离线副本中的 `world.id`。

### 命令参考

以下命令均以 `/chunker`（或别名 `/chunky`）开头；在服务端控制台输入时无需前置斜杠。坐标与手动任务半径默认以方块为单位，支持附加后缀 `c`（16 方块）、`r`（512 方块）和 `k`（1,000 方块）。

| 命令 | 用途 |
| --- | --- |
| `world <维度>`、`spawn`、`center [x z]` | 指定目标维度，并将选区中心设为出生点、指定坐标或当前位置。 |
| `radius <x> [z]`、`corners <x1> <z1> <x2> <z2>` | 按半径或对角顶点坐标定义选区范围。 |
| `worldborder` | 选取 1.7.10 完整的坐标边界范围；启动前请务必核对区块总量。 |
| `shape <形状>`、`pattern <遍历方式>`、`selection` | 设置选区几何形状与遍历顺序，或查看当前选区配置。 |
| `start [维度 [形状 [x z [r [rz]]]]]` | 启动当前选区任务，或直接通过参数指定选区。`start *` 作用于全部已加载维度。 |
| `progress [维度]`、`pause [维度]`、`continue [维度]`、`cancel [维度]` | 查询、暂停、恢复或取消任务；省略维度参数时作用于**全部活动任务**。 |
| `confirm` | 在 30 秒内确认取消任务或启动大规模选区。取消任务后会保留已生成的区块。 |
| `limit <区块/秒>` | 设置所选维度的任务速率上限。`0` 表示解除单任务限速，但仍受服务端每刻工作预算约束。 |
| `tps [配置项 [值]]`、`performance [配置项 [值]]` | 查看实测 TPS 与全部性能设置，查询单个配置项，或立即修改并保存新值（支持按 Tab 自动补全，例如 `/chunker tps minTPS 16`）。 |
| `quiet <秒>`、`silent [true/false]` | 设置定期进度汇报间隔，或切换是否输出定期进度报告。 |
| `debug`、`reload`、`help` | 查看远景与刻耗时统计信息、重新加载 `config/chunker.cfg` 或显示帮助摘要。 |

- **支持的形状：** `square`、`rectangle`、`circle`、`ellipse`（`oval`）、`diamond`、`triangle`、`pentagon`、`hexagon`、`star`
- **支持的遍历方式：** `ring`、`spiral`、`concentric`、`strip`、`loop`、`region`、`world`、`csv`

`pattern world` 仅选取范围内已保存的区块。`pattern csv <名称>` 从 `config/chunker/data/<名称>.csv`（UTF-8 编码，每行一组 `x,z`）读取**区块坐标**，且跳过几何选区过滤。如需恢复按几何区域预生成，请切换回 `pattern ring`。

### 离线裁剪

为避免重启后 Chunker 重新生成已裁剪的区块，请在关闭游戏或服务器前暂停目标维度正在运行的手动任务，例如执行 `/chunker pause 0` 暂停主世界任务。如果自动远景使用 `real` 模式，还需执行 `/chunker auto preview` 或 `/chunker auto off`。模式变更对当前实例内的全部存档生效。

> **警告：** 运行离线裁剪工具前，请务必完全关闭游戏客户端与服务器。

请在 `mods/` 目录之外使用 Java 25 运行独立的裁剪工具 JAR，并将示例中的 `World` 替换为包含 `level.dat` 的主世界存档根目录。以下命令以预览模式运行，统计主世界原点向四周延伸 2,048 方块的正方形选区之外的待裁剪区块：

```text
java -jar chunker-1.0.0-trim.jar "World" --dimension 0 --center 0 0 --radius 2048
```

添加 `--inside` 参数可将裁剪目标反转为选区内部。确认预览统计无误后，再附加 `--apply` 参数写入修改。执行替换前，工具会自动将所有受影响的 `.mca` 区域文件完整备份至 `<存档目录>/chunker/backups/`。传入 `--help` 可查看按修改时间（`--older-than-days`）与玩家驻留刻数（`--inhabited`）筛选的完整参数说明。

### 区域文件无损压缩

在完全关闭游戏客户端与服务器后，可使用同一款 Java 25 离线工具估算指定维度可无损节省的磁盘空间（请将示例中的 JAR 文件名替换为实际下载的版本）：

```text
java -jar chunker-1.1.1-journeymap-trim.jar "World" --dimension 0 --compact
```

添加 `--apply` 参数后，仅会重写体积确实缩小的区域文件。无损压缩会完整保留所有区块数据与时间戳，回收空闲扇区，并对接近扇区边界的记录尝试更高压缩率的 zlib 压缩。每条重新压缩的记录都会经过解压校验，确保与原始 NBT 逐字节一致；超大区块则原样复制。`--compact` 不可与选区或删除参数混用。

运行前请为暂存文件和备份预留足够的磁盘空间。工具汇报的节省量仅统计当前区域文件，`<存档目录>/chunker/backups/` 下的备份在移走或清理前仍会额外占用空间。在线区块生成将继续沿用服务端原有的压缩配置。

## 故障排查与支持

- 若**未显示远景地形**，请在客户端执行 `/chunkerlod status` 查看接收状态，并请主机或管理员执行 `/chunker auto` 核对模式和半径上限。
  - 使用 **Roxy** 时，执行 `/roxy status` 查看渲染状态。若渲染已关闭，请执行 `/roxy on`。原版视距应低于 Roxy 的远景视距。
  - 使用 **Distant Horizons** 时，请确认已启用远景渲染，当前维度未被忽略，且远景视距高于原版视距。
- 若**预生成任务停滞**，请执行 `/chunker progress` 与 `/chunker tps` 进行排查。启用 `tpsProtection` 时，实测 TPS 低于 `minTPS` 或平均每刻耗时达到 `msptLimit` 均会暂停调度新步骤。若需将 `targetTPS` 调至低于当前 `minTPS`，请先降低 `minTPS`。关闭 `tpsProtection` 可能导致服务器卡顿，但 `workMillis` 与 `chunksPerTick` 上限仍会生效。
- **问题反馈：** 提交问题时，请附带运行环境版本（Java、Forge、GTNHLib、Chunker 及客户端渲染器）、目标维度、执行命令与相关日志片段。

## 致谢

Chunker 的区块预生成设计源自 pop4959 及 [Chunky](https://github.com/pop4959/Chunky) 贡献者；感谢 RasaNovum 与 fenflow 维护的 [Roxy](https://github.com/fenflow/Roxy)、Cortex 开发的 [Voxy](https://modrinth.com/mod/voxy)、[Distant Horizons](https://github.com/GTNewHorizons/DistantHorizons) 贡献者，以及 GT New Horizons 社区对 1.7.10 生态与构建工具链的持续维护。

## 许可证

Chunker 与 Chunky 一致，采用 [GNU General Public License v3.0](LICENSE) 开源许可证。外部模组各自保留原有许可证并单独分发。

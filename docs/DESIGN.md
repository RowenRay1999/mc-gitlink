# GitLink 架构设计

> mc-gitlink · 版本 0.2.0 · 2026-12-19

## 1. 目标

GitLink 是一个 Fabric mod（**同一个 jar 同时安装在服务端和客户端**），解决"服务端装了一堆 mod，玩家客户端要一个个手动找、下载、放进 mods 文件夹"的痛点：

- 服务端管理员执行一条命令 `/gitlink publish`，GitLink 扫描服务端的 `mods/`、`config/`、`resourcepacks/`、`shaderpacks/`，生成清单，推送到一个 git 远端仓库（GitHub）。
- 玩家进服时，客户端 GitLink 自动比对清单，从同一个仓库增量拉取缺失/过期的文件，放到正确目录，提示重启生效。
- 玩家自己装的客户端 mod（小地图、UI 类等）不受影响；只有 GitLink 管理的文件会被增删改。

### 非目标（v0.x 不做）

- 不同步存档、世界数据、白名单、OP 列表等运行时数据。
- 不做热加载：mod jar 的变更必须重启客户端才生效（JVM 限制）。
- 不自动安装 Fabric Loader / Fabric API 本体（客户端需自行用启动器装好 Fabric 26.4；Fabric API 本身作为一个普通 mod 被同步）。
- 不内置 HTTP 服务器做分发（见第 12 节"后续方向"）。

## 2. 已确认的约束与现状

| 项目 | 结论 | 影响 |
|---|---|---|
| 服务端平台 | Fabric，Minecraft 26.4，Loader 0.20.1 | 插件 = Fabric 服务端 mod；客户端配套 mod 也是 Fabric |
| 目标系统 | Ubuntu，需兼容 20.04 / 22.04 / 24.04 等主流版本 | 核心逻辑全部纯 Java（JGit），**不调用系统 git** |
| 生产环境 | Ubuntu 24.04，MC 跑在 Docker 容器里，容器内 Temurin Java 25，宿主机无 Java | 只依赖容器内 Java 25；所有路径相对游戏目录 |
| 远端仓库 | GitHub | 远端 URL 可配置，天然兼容 Gitee / GitLab / 自建 |
| 工具链 | Loom 1.19、Gradle 9.8.x、Java 25、无 Yarn | 见 `gradle.properties` |
| 服务器资源 | 4 核 / 3.6 GB 内存（MC 已用 3 GB）/ 磁盘剩 14 GB | Git 操作异步执行、浅克隆、限制并发；仓库工作区通常 < 100 MB |

服务器当前 `mods/` 里的 20 个 mod 全部声明 `environment: "*"`，且"是否带 client 入口"无法区分服务端性能 mod 与双端 mod（lithium 无 client 入口，krypton 反而有），因此 **mod 分类必须依赖内置名单 + 配置覆盖**，不能只靠元数据启发式。

## 3. 总体架构

```
       服务端（Docker, Ubuntu）                       GitHub 仓库（dist 分支）                 玩家客户端（Windows 为主）
 ┌─────────────────────────────┐                ┌──────────────────────┐              ┌──────────────────────────────┐
 │  mods/ config/ …            │   /gitlink     │  manifest.json       │   git fetch  │  .gitlink/                  │
 │  gitlink/ (JGit 工作区) ────┼── publish ───► │  mods/*.jar          │ ◄────────────┼─ repos/<server>/ (JGit)      │
 │                             │   HTTPS + PAT  │  config/**  …        │   只读       │        │ 计算 diff           │
 │  进服时发送 SyncInfoPayload  │                └──────────────────────┘              │        ▼                    │
 │  （仓库地址 + 清单哈希）      ├──────────────── MC 连接（可信信道）──────────────────►│  mods/ resourcepacks/ …      │
 └─────────────────────────────┘                                                      │  .gitlink/managed.json      │
                                                                                      │  .gitlink/backup/<时间>/    │
                                                                                      └──────────────────────────────┘
```

三个关键设计决定：

1. **一个 jar，两端通用。** 服务端和客户端装同一个 `gitlink.jar`。网络协议、清单格式、JGit 封装都在同一个 jar 里，天然不会出现"服务端 v1 客户端 v2"的协议错位。服务端逻辑放在 `main` 入口（内部判断运行环境），客户端逻辑放在 `client` 入口，专用服务端永远不加载客户端类。
2. **git 负责传输，MC 连接负责信任。** 服务端进服时通过自定义 payload 把"仓库地址 + 清单内容哈希"告诉客户端。客户端从 GitHub 拉到的每个文件都要用清单里的 SHA-256 校验，而清单本身的哈希来自服务器直连——即使 GitHub 仓库被篡改或用了镜像站，客户端也不会安装被改过的文件。
3. **纯 Java 实现 git。** 使用 JGit，不调用系统 `git`，避免 Ubuntu 版本差异（git 版本、glibc、PATH）带来的问题；宿主机有没有 git 都无所谓。
4. **两种客户端入口，一套引擎。** 游戏内 mod（进服自动同步，信任链 = MC 连接）与独立桌面 GUI（玩家手动配置仓库与实例目录，预览后一键导入，信任链 = 玩家自己填写的仓库）。两者都只是 `core` 同步引擎的薄封装，清单格式、校验、`managed.json` 规则完全一致，可以混用。

## 4. 核心数据模型

### 4.1 分发仓库布局

```
<repo>@dist
├── manifest.json          # 唯一的"真相"，见 4.2
├── mods/*.jar             # 需要客户端安装的 mod（服务端专用 mod 不进仓库）
├── config/**              # 可选：与服务端一致的 mod 配置
├── resourcepacks/*.zip
└── shaderpacks/*.zip
```

### 4.2 `manifest.json`

```json
{
  "schemaVersion": 1,
  "gitlinkVersion": "0.1.0",
  "mcVersion": "26.4",
  "loaderVersion": "0.20.1",
  "generatedAt": "2026-12-19T15:30:00+08:00",
  "contentHash": "9f2c…(sha256，见下)",
  "mods": [
    {
      "id": "jei", "name": "Just Enough Items", "version": "32.5.0.10",
      "file": "mods/jei-26.4-fabric-32.5.0.10.jar",
      "sha256": "…", "size": 7166278,
      "environment": "*", "side": "BOTH"
    }
  ],
  "resourcepacks": [ { "file": "resourcepacks/xxx.zip", "sha256": "…", "size": 123 } ],
  "shaderpacks":  [ { "file": "shaderpacks/yyy.zip", "sha256": "…", "size": 456 } ],
  "configs":      [ { "file": "config/jade/jade.json", "sha256": "…", "size": 789 } ]
}
```

- 四个数组的条目结构相同（`ManifestEntry`），`file` 始终是相对于客户端游戏目录的 `/` 分隔相对路径，只允许出现在 `mods/`、`config/`、`resourcepacks/`、`shaderpacks/` 四个顶层目录下（安全校验，防路径穿越）。
- `contentHash` = SHA-256(所有条目按 `file` 排序后的 `file + "\0" + sha256` 拼接)。不含时间戳等易变字段，所以内容不变时哈希不变，客户端可以直接用"本地记录的 contentHash == 服务器下发的 contentHash"判断是否需要同步。
- `side` 由服务端分类得出：`BOTH`（双端都要，会进仓库）、`CLIENT`（客户端 mod 但服务端也装了，进仓库）、`SERVER_ONLY`（不进仓库，只在清单里留痕便于排错）。

### 4.3 客户端本地状态 `.gitlink/`

```
.gitlink/
├── managed.json           # GitLink 上次安装的文件：{ "contentHash": "…", "files": { "mods/jei….jar": "sha256", … } }
├── repos/<serverKey>/     # 该服务器的 JGit 工作区（<serverKey> 取自仓库 URL 的 sha256 前 16 位）
└── backup/<yyyyMMdd-HHmmss>/   # 每次应用变更前被覆盖/删除的文件备份，保留最近 3 份（keepBackups）
```

`managed.json` 是删除策略的依据：**只有记录在其中的文件才会被 GitLink 覆盖或删除**（唯一例外：`mods/` 里与清单中某个 mod id 重复的玩家自带 jar，会被备份后移除，否则客户端会因重复 mod 崩溃）。玩家手动放进 `mods/` 的其他 mod 永远不动。

## 5. 同步流程

### 5.1 服务端：`/gitlink publish`

```
1. 扫描   遍历 mods/*.jar，读取 jar 内 fabric.mod.json → id/name/version/environment/entrypoints
2. 分类   ModClassifier：environment=server → SERVER_ONLY
                            内置名单（lithium, ferritecore, krypton, servercore, chunky, …）→ SERVER_ONLY
                            配置 forceClient / forceServerOnly 覆盖 → 最终 side
                            其余 "*" 一律 BOTH（宁多勿缺：客户端多一个服务端 mod 通常无害，少一个则进服报错）
3. 收集   config/（按 ignore 列表过滤）、resourcepacks/、shaderpacks/ → 计算 SHA-256
4. 写清单 生成 manifest.json（含 contentHash）
5. 同步   JGit：把以上文件复制进 gitlink/repo 工作区，删除工作区里不在清单中的旧文件，
         git add -A → commit → push（默认快照模式，见第 6 节）
6. 缓存   把 manifest 读回内存，供进服时下发
```

全部在异步线程执行（服务器主线程只负责调度），完成后在控制台/聊天里汇报：新增/更新/删除各多少、仓库大小、推送耗时。三条子命令：`/gitlink check` 只做 1–3 步并打印将要生成的清单（dry-run，不碰 git）；`/gitlink publish` 执行完整发布；`/gitlink status` 显示配置、本地工作区状态与上次发布结果。

### 5.2 客户端：进服 → 比对 → 拉取 → 应用 → 重启

```
玩家进服
  │  S2C SyncInfoPayload { repoUrl, branch, contentHash, mcVersion, required }
  ▼
contentHash == managed.json 里的 contentHash？
  ├─ 相同 → 静默结束
  └─ 不同 → 聊天栏提示"正在同步服务端 mod…"
             后台线程：JGit 浅克隆 / fetch + checkout 到 .gitlink/repos/<serverKey>
                       逐文件 SHA-256 校验（不匹配则中止并报错）
                       SyncPlanner 计算 diff：新增 / 更新 / 删除（删除仅限 managed.json 内的文件 + 与清单 mod id 重复的 jar）
                       非 managed.json 记录却被覆盖的文件记为 REPLACE_UNMANAGED（同样先备份）
                       FileApplier 应用：备份 → 写入 mods/ config/ resourcepacks/ shaderpacks/
             主线程：聊天栏汇报"已更新 N 个文件，请重启游戏生效"
```

**为什么能"一次重启生效"而不是两次**：Fabric 在启动时一次性扫描 `mods/`，之后不再读取。在 Windows 上，已被 JVM 打开的 jar 不能覆盖但**可以重命名**。FileApplier 采用"先把旧文件改名为 `*.jar.gitlink-old`，再写入新文件"的方式，当前会话继续使用旧文件（句柄仍指向被改名的文件），下次启动直接加载新文件；启动时清理上次遗留的 `.gitlink-old`。Linux/macOS 直接覆盖即可。

游戏内 mod 默认自动应用（`autoApply=true`）；需要"先看变更再决定"的场景由桌面 GUI 客户端承担（§5.4）。

### 5.4 桌面 GUI 客户端：检查更新 → 预览 → 确认 → 导入

```
玩家在 GUI 里配置：仓库地址 / 分支 / 只读 Token、游戏实例目录、缓存目录
  │  点「检查更新」或「拉取并导入」
  ▼
prepare()：clone/fetch 到 缓存目录/<urlHash>/（工作区即缓存，可多实例复用）
           清理上次遗留的 *.gitlink-old
           读 manifest.json —— 没有服务器下发的哈希，改为校验清单自洽
           （contentHash == 由清单条目重算的哈希），再逐文件 SHA-256
           SyncPlanner 计算 diff → 表格预览（新增 / 更新 / 替换 / 移除）
  │
  ├─ 「检查更新」：到此为止
  └─ 「拉取并导入」：apply()
        有 REMOVE / REPLACE_UNMANAGED → 弹窗确认
        FileApplier 应用（备份 → 写入）→ 写 managed.json → 提示是否需要重启
```

`ClientSynchronizer` 为此拆成 `prepare`（不碰实例目录）与 `apply` 两个阶段；游戏内 mod 仍走一气呵成的 `sync()`。
GUI 不依赖 Minecraft 任何类，用 Swing 实现，打包成单文件 fat jar（core + JGit + JavaEWAH + gson + slf4j，约 4.4 MB），
GUI 与 core 以 Java 17 字节码编译（JGit 7.8.x）。**发行包自带 Java 运行时**：`gui/build.gradle` 从 Adoptium API 下载 Temurin JDK 17（sha256 校验，缓存在 `gui/build/jdk/`），用 jlink 裁成约 43 MB 的镜像（`java.desktop` + jdeps 分析出的模块 + `jdk.crypto.ec` 等 TLS 依赖，`--include-locales=en,zh`）放进压缩包的 `runtime/`，玩家机器不需要安装 Java。默认目标 `-PruntimeTarget=windows-x64`（另有 linux-x64 / mac-x64 / mac-aarch64 / none）；jlink 必须与目标 JDK 同版本运行，所以目标平台 ≠ 构建平台时再下载一份本平台 JDK 17 作为 jlink 工具。启动脚本优先使用包内 `runtime/`，没有时才在 PATH、JAVA_HOME 与官方 / PCL / HMCL 启动器的运行时目录里寻找 Java 17+。启动脚本为纯 ASCII 的 .bat（避免 cmd 解码 UTF-8 出错），用 `start /wait` 等待进程并以 errorlevel 判断失败；`GitLinkGui.main` 捕获所有异常，写入 `%APPDATA%\GitLink\error.log` 并弹出错误窗口，避免 javaw 下静默失败。fabric 模块单独把 release 提到 25。

### 5.3 进服检测：玩家没装 GitLink 怎么办

经核实 fabric-api 0.169.4 源码：**26.4 的 Fabric 已没有经典的"服务端有、客户端没有就拒绝连接"检查**，mod 一致性只通过 `fabric-mod-protocol-api-v1` 做且为 opt-in。因此：

- 服务端配置 `requireClient=false`（默认）：原版客户端和未装 GitLink 的 Fabric 客户端都能进服，只是不会自动同步。GitLink 在玩家进服时通过 Mod Protocol 查询客户端是否带 GitLink，没有就每 30 秒发一次聊天提示（含仓库地址/下载说明），可关闭。
- `requireClient=true`：服务端启动时调用 `ModProtocolRegistry.register(gitlink:gitlink, "GitLink", <version>, ">=0.1.0", "")`，缺少或版本过低的客户端会在连接阶段被拦截，并显示"需要 GitLink >= 0.1.0"的提示，比进服后再踢体验更好。

## 6. git 策略（JGit）

| 主题 | 决定 | 说明 |
|---|---|---|
| 实现 | JGit 7.8.x（纯 Java） | 与 Ubuntu 版本无关；容器内有系统 git 也只作为排错手段。选 7.x 而非 8.x 是因为 JGit 8 要求 Java 25，而 7.x 仍面向 Java 17，桌面 GUI 才能在玩家的任何 Java 17+ 运行时上启动 |
| 认证（服务端推送） | 细粒度 PAT，仅授予该仓库 Contents 读写 | 推荐环境变量 `GITLINK_TOKEN`（Docker `-e`），其次 `config/gitlink/token`（权限 600）；URL 中不嵌 token |
| 认证（客户端拉取） | 公开仓库只读 | 私有仓库：客户端配置里填只读 token（文档提示风险），服务端不下发 token |
| 分支 | `dist`（可配置） | 与源码分支隔离 |
| 历史 | 默认 **快照模式**：每次 publish 重写为单个提交并强推 | 仓库体积永远 ≈ 当前内容，GitHub 不会因历史膨胀；客户端仍只下载变化的文件（git 按 object id 协商，未变化的 jar 不重传） |
| 历史（可选） | 增量模式：普通追加提交 | 便于回滚到旧版本；超过 N 次提交后自动 gc/重建 |
| 浅克隆 | 客户端 `depth=1` | 首次拉取量最小 |
| 大文件 | 不使用 LFS | 单文件 < 100 MB（GitHub 硬限制），当前 mods 总计 ~35 MB |
| 校验 | 检出后逐文件 SHA-256 对照清单 | 不依赖传输层可信 |
| 失败处理 | 客户端 fetch/校验失败保留旧状态并提示，校验在任何文件写入之前完成；服务端 push 失败记入日志与 `/gitlink status`（自动重试列入 0.2） | 绝不留下半更新 |

## 7. 代码结构

```
mc-gitlink/
├── settings.gradle / build.gradle / gradle.properties / gradle wrapper（Gradle 9.8.2）
├── core/                           纯 Java 库，不依赖 Minecraft（21 个单测）
│   └── src/main/java/dev/gitlink/core/
│       ├── manifest/   SyncManifest, ManifestEntry, ManifestCodec（gson）, EntrySide
│       ├── modmeta/    FabricModMetadata, ModMetadataReader（读 jar 内 fabric.mod.json）, ModClassifier
│       ├── hashing/    Hashing（SHA-256 流式）
│       ├── git/        GitTransport（JGit：open / cloneShallow / fetchAndReset / stageAll / commit(amend) / push）, GitTransportException
│       ├── sync/       ClientSynchronizer（prepare / apply / sync）, SyncPlanner, SyncPlan/Action, LocalState（managed.json）, FileApplier, TargetFolder, SyncException
│       ├── publish/    ManifestBuilder（扫描 + 分类 + 清单）, Publisher（暂存到工作区 + 提交 + 推送）
│       └── util/       SafePaths（相对路径校验）, GitLinkLog（SLF4J 适配）
├── gui/                           独立桌面客户端（Swing，不依赖 Minecraft；10 个单测）
│   ├── build.gradle                   fatJar（单文件 jar）+ packageDist/distZip（解压即用压缩包）
│   ├── scripts/                       GitLink.bat / GitLink.sh（优先用包内 runtime/，否则寻找 Java 17+）、README.txt
│   ├── build.gradle                   downloadTargetJdk / downloadHostJdk / runtimeImage（jlink）、packageDist、distZip、distZipPlain
│   └── src/main/java/dev/gitlink/gui/
│       ├── GitLinkGui.java            入口（--screenshot / --demo 供构建截图）
│       ├── MainFrame.java             唯一窗口：表单、变更表、日志、进度；后台单线程执行同步
│       ├── SyncService.java           prepare → 确认 → apply 的编排；错误信息中文化；实例目录启发式检查
│       ├── GuiConfig.java             配置文件（%APPDATA%/GitLink/gui.json 或 ~/.config/gitlink/gui.json）
│       └── Platform.java              各系统的配置 / 缓存 / 默认实例目录、打开目录
└── fabric/                         Fabric mod，两端通用 jar
    ├── src/main/java/dev/gitlink/
    │   ├── GitLink.java                 main 入口：注册 payload；仅专用服务端初始化 ServerSync
    │   ├── GitLinkConfig.java           服务端配置 config/gitlink.json
    │   ├── net/SyncInfoPayload.java     S2C payload + StreamCodec
    │   └── server/                      ServerSync（JOIN 下发、提醒、异步 publish）, GitLinkCommand（/gitlink）
    └── src/client/java/dev/gitlink/client/
        ├── GitLinkClient.java           client 入口（配置、清理 .gitlink-old、注册接收器）
        ├── ClientConfig.java            config/gitlink-client.json
        └── ClientSync.java              接收 payload → 后台同步 → 聊天反馈
```

依赖：`fabric` 模块通过 Loom `include` 把 `core` 与 JGit（及其依赖 JavaEWAH）以 Jar-in-Jar 形式打进 `gitlink.jar`；gson / slf4j 由 Minecraft 自带，仅 `compileOnly`。

## 8. 网络协议

S2C play payload `gitlink:sync_info`（`StreamCodec.composite` 二进制编码：VAR_INT / UTF-8 字符串 / bool；新增字段只能在末尾追加并提升 `protocolVersion`）。注意 26.4 的 `CustomPacketPayload.createType(String)` 只接受路径并强制 `minecraft` 命名空间，所以 `Type` 用 `new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("gitlink", "sync_info"))` 构造，注册用 `PayloadTypeRegistry.clientboundPlay()`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `protocolVersion` | int | 当前 1；客户端遇到更高版本只提示升级 GitLink，不尝试解析 |
| `repoUrl` | string | `https://github.com/<owner>/<repo>.git` |
| `branch` | string | 默认 `dist` |
| `contentHash` | string | 清单内容哈希 |
| `mcVersion` / `gitlinkVersion` | string | 用于提示与诊断 |
| `required` | bool | 服务端是否要求客户端安装 |

服务端在 `ServerPlayConnectionEvents.JOIN` 时发送；客户端用 `ClientPlayNetworking.registerGlobalReceiver` 接收。没有 C2S payload（v0.x 不需要）。

## 9. 配置

服务端 `config/gitlink.json`：

```json
{
  "repoUrl": "https://github.com/<owner>/<repo>.git",
  "branch": "dist",
  "tokenFile": "config/gitlink/token",
  "requireClient": false,
  "remindMissingClient": true,
  "remindIntervalSeconds": 30,
  "historyMode": "SNAPSHOT",
  "syncConfigs": true,
  "configIgnores": ["servercore/*", "chunky/*", "skinrestorer/*", "pingwheel.server.json"],
  "syncResourcepacks": true,
  "syncShaderpacks": true,
  "modIgnores": [],
  "forceClient": [],
  "forceServerOnly": [],
  "autoPublishOnStart": false,
  "repoDir": ".gitlink/repo"
}
```

`config/gitlink/**`（含 token 文件）、`gitlink.json`、`gitlink-client.json`、`*.token`、`*.local.*` 永远不会被同步。`modIgnores` 按 `mods/<文件名>` glob 排除；`repoDir` 是服务端本地的发布工作区。

客户端 `config/gitlink-client.json`：`enabled=true`、`autoApply=true`（false 时只提示不改动）、`readToken`（私有仓库用，服务端不下发）、`mirrorPrefix`（把 `https://github.com/` 替换为镜像前缀）、`keepBackups=3`、`shallowFetch=true`、`repoDir=.gitlink/repos`。按服务器地址的覆盖（`serverOverrides`）列入 0.2。

## 10. Ubuntu 多版本兼容策略

- 运行时唯一要求是 **Java 25**（Minecraft 26.4 本身的要求）。Ubuntu 20.04/22.04/24.04 无论是裸机还是 Docker，只要有 Java 25 即可；推荐沿用现有的 Docker 部署，基础镜像升级不受 GitLink 影响。
- **不依赖系统 git、不调用 shell**：JGit 纯 Java；路径操作全部用 `java.nio.file`，兼容不同文件系统与权限模型。
- 所有路径相对 `FabricLoader.getGameDir()`，无绝对路径假设；工作区放在游戏目录内的 `gitlink/`，不需要写系统目录。当前部署中 `mods/` 属主为 root、数据目录属主为 ubuntu，GitLink 对 `mods/` 只读，不会触碰这个权限差异。
- HTTPS 走 JDK 自带证书链（Temurin 已含），支持标准 `-Dhttps.proxyHost/Port` 代理属性，便于国内服务器经代理访问 GitHub。
- 日志走 SLF4J（MC 自带），无额外日志框架；不在 jar 内打包任何本地库。

## 11. 安全

- 推送 token 只存在于服务端，绝不写入清单、不下发给客户端。
- 客户端只从清单列出的路径读写，且拒绝 `..`、绝对路径、符号链接逃逸；写入前逐文件校验 SHA-256，清单哈希来自可信的 MC 连接。
- 删除/覆盖仅限 `.gitlink/managed.json` 记录的文件，操作前备份。
- 公开仓库会暴露所用 mod 列表与配置——这是预期行为；若配置含敏感信息（如 API key），通过 `configIgnores` 排除。
- 远端 URL 可配置，但游戏内客户端只信任服务器下发的 URL；镜像前缀只能由玩家本人在客户端配置。
- 桌面 GUI 没有服务器这一信任来源：信任锚点是玩家自己填写的仓库地址（可选填服务器公示的快照哈希做额外固定）。清单自洽校验与逐文件 SHA-256 只能发现损坏/半截发布，不能抵御仓库所有者作恶——仓库所有者本来就能决定玩家装什么。
- GUI 的只读 Token 默认只在内存中；勾选「记住令牌」才以明文写入本机配置文件。

## 12. 里程碑与后续方向

| 版本 | 内容 |
|---|---|
| 0.1 ✅ 2026-12-19 | 项目骨架；core 清单/分类/JGit/同步规划器及单测；服务端 publish/status/check；客户端进服自动同步；Mod Protocol 可选强制 |
| 0.2 ✅ 2026-12-19 | 独立桌面 GUI 客户端（配置仓库/实例目录、检查更新、预览变更、确认导入、日志与进度）；`ClientSynchronizer` 拆分 prepare/apply；解压即用压缩包与自动寻找 Java 的启动脚本 |
| 0.3 | 游戏内确认界面与进度条；增量模式自动 gc；push 重试；多服务器配置覆盖；GUI 多档案管理（多服务器 ↔ 多实例） |
| 0.4 | 统计（进服同步成功率）、Gitee 镜像支持验证、jpackage 原生安装包 |

验证记录（2026-12-19）：`./gradlew build` 通过（Loom 1.19.7 / Gradle 9.8.2 / JDK 25），21 个 core 单测全部通过；用真实 26.4 + Loader 0.20.1 + fabric-api 0.169.4 服务端启动验证 `/gitlink status|check|publish`，推送到本地裸仓库（1 个快照提交），再用 core 模拟全新客户端同步：校验通过、2 个文件落盘、二次同步为空操作。产物 `gitlink-0.1.0.jar`（3.4 MB，Jar-in-Jar：core、JGit、JavaEWAH）。

验证记录（2026-12-19，0.2.0）：`./gradlew build` 通过，core 21 + gui 10 个单测全部通过（GUI 测试对本地裸仓库做真实的 prepare → 确认 → apply，覆盖拒绝、二次拉取、固定哈希不符、仓库不自洽、错误信息映射）。用 fat jar 对真实服务端发布过的裸仓库做端到端：prepare 得到 2 个新增、apply 落盘、二次拉取 alreadyCurrent、managed.json 正确写入。GUI 在 Xvfb 下无头启动并截图核对（`docs/images/gitlink-gui.png`）。重建的 mod `gitlink-0.2.0.jar` 在真实 26.4 服务端上 `status` / `check` 正常。产物 `release/GitLink-0.2.0.zip`（4.0 MB：`GitLink.jar` 4.4 MB + 启动脚本 + 说明）。随后用户反馈“无法启动 GUI”，无法在 Windows 上复现，于是把 core/gui 降到 Java 17 字节码并换用 JGit 7.8.1，启动脚本改纯 ASCII + `start /wait`，`GitLinkGui.main` 捕获异常写 `error.log`；并在 JDK 17.0.21 上实跑 E2E 与截图。再按用户要求**把 Java 运行时打进包里**：`release/GitLink-0.2.0-windows-x64.zip`（约 43 MB，含 jlink 裁剪的 Temurin 17）+ 精简版 `release/GitLink-0.2.0.zip`；用同一任务产出的 Linux 运行时包在无头环境实跑 `GitLink.sh`、E2E（本地裸仓库与 GitHub HTTPS 克隆）验证模块集完整。

后续方向：服务器自带 HTTP 分发作为 GitHub 不可达时的回退（同一清单，传输层可插拔）；服务端同时把 `gitlink.jar` 本体放进仓库，客户端可从仓库自更新。

## 13. 待决问题

1. GitHub 在国内的可达性：服务器推送一般没问题（可走代理），玩家拉取可能慢。v0.1 先提供镜像前缀配置，v0.3 评估 HTTP 回退。
2. `requireClient` 默认值：当前建议 `false`，避免原版玩家无法进服；正式服再开启。
3. 是否同步 `config/`：默认开启但需维护 `configIgnores`；可根据实际 mod 调整。

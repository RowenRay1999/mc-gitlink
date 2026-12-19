# GitLink

Minecraft **26.4 / Fabric** 服务端 mod：服务端装好依赖后执行 `/gitlink publish`，把客户端需要的
mod、资源包、光影包、配置推送到一个 git 远端仓库（GitHub）；玩家进服时配套的客户端 mod
自动比对、拉取并应用，重启一次即可。不想装 mod 的玩家可以用 **GitLink 桌面客户端**：填好仓库地址和
游戏实例目录，点「拉取并导入」即可。

- 一个 jar 两端通用（`gitlink.jar` 放服务端和客户端的 `mods/` 即可）
- 另附解压即用的桌面客户端（Swing，单文件 jar；Windows 包自带 Java 运行时，电脑上不用装 Java）
- 纯 Java（JGit），不依赖系统 git，Ubuntu 20.04 / 22.04 / 24.04 与 Docker 表现一致
- 信任链走 MC 连接：服务端下发 `contentHash`，客户端先校验清单再逐文件校验 SHA-256，不信任仓库本身
- 快照分支：默认 `dist` 分支只有一个提交，每次 publish 重写并强推，仓库体积 ≈ 当前内容

架构与设计决策见 [docs/DESIGN.md](docs/DESIGN.md)。

## 项目结构

```
core/     纯 Java 同步引擎（清单、哈希、mod 分类、JGit 封装、差量规划、文件应用）
fabric/   Fabric mod（服务端：发布 + /gitlink 命令；客户端：接收 sync_info 并同步）
gui/      桌面客户端（Swing）：配置仓库与实例目录，预览变更后一键导入
docs/     设计文档
release/  已打包的桌面客户端压缩包
```

## 构建

要求 JDK 25。

```bash
./gradlew build            # core / gui 单测 + fabric mod jar + 桌面客户端压缩包
./gradlew :core:test       # 只跑同步引擎测试
./gradlew :gui:build      # 只打包桌面客户端（默认 Windows x64 包，自带 Java 运行时）
```

打包时会从 Adoptium 下载 Temurin JDK 17（校验 sha256，缓存在 `gui/build/jdk/`），用 jlink 裁剪出约 45 MB 的
运行时放进压缩包的 `runtime/`。换目标平台：`-PruntimeTarget=linux-x64` / `mac-x64` / `mac-aarch64`；
`-PruntimeTarget=none` 则只出不带运行时的包。构建机不是 Windows 时会多下载一份本平台的 JDK 17 来提供 jlink。

产物：

- `fabric/build/libs/gitlink-<version>.jar`：服务端/客户端 mod（已 Jar-in-Jar 打包 core、JGit、JavaEWAH）
- `gui/build/distributions/GitLink-<version>-windows-x64.zip`：桌面客户端，自带 Java 运行时，解压即用（约 43 MB）
- `gui/build/distributions/GitLink-<version>.zip`：桌面客户端精简版（约 4 MB），需要电脑上有 Java 17+

## 服务端使用

1. 把 jar 放进服务端 `mods/`，启动一次生成 `config/gitlink.json`。
2. 填写 `repoUrl`（如 `https://github.com/<you>/<repo>.git`），分支默认 `dist`。
3. 提供一个对该仓库有 **Contents 读写** 权限的 GitHub 细粒度 PAT：`docker -e GITLINK_TOKEN=…`，
   或写入 `config/gitlink/token`（该文件不会被同步）。
4. 游戏内执行 `/gitlink check` 预览清单，`/gitlink publish` 发布，`/gitlink status` 查看状态。

常用配置：

| 键 | 默认 | 说明 |
|---|---|---|
| `requireClient` | `false` | `true` 时未装 GitLink 的客户端在登录阶段被拒绝 |
| `remindMissingClient` | `true` | 未装 GitLink 的玩家进服后每 30 秒收到提示 |
| `historyMode` | `SNAPSHOT` | `APPEND` 为每次发布追加一个提交 |
| `syncConfigs` / `syncResourcepacks` / `syncShaderpacks` | `true` | 要同步的目录 |
| `configIgnores` | 服务端专用配置 | 不同步的 config 路径（glob） |
| `forceServerOnly` / `forceClient` | `[]` | 手动指定某 mod 的下发策略 |
| `autoPublishOnStart` | `false` | 服务端启动后自动发布 |

mod 是否下发的判定：`fabric.mod.json` 的 `environment` → 内置的服务端专用 mod 列表（lithium、ferritecore、krypton…）→ 管理员覆盖；未知 mod 默认下发。

## 客户端使用

装同一个 jar 即可。首次进服自动拉取；`config/gitlink-client.json` 可关闭自动应用（`autoApply`）、
设置私有仓库只读 token（`readToken`）或镜像前缀（`mirrorPrefix`）。旧版本文件会备份到 `.gitlink/backup/`，
只覆盖由 GitLink 自己写入的文件（记录在 `.gitlink/managed.json`），玩家自己的 mod 与配置不会被删。

## 桌面客户端（GUI）

![GitLink 桌面客户端](docs/images/gitlink-gui.png)

面向不想在游戏里装 mod 的玩家，或者想在进服前就把实例准备好的场景。

1. 下载并完整解压 `GitLink-<version>-windows-x64.zip`（自带 Java 运行时，不用安装 Java；精简版 `GitLink-<version>.zip`
   则需要 Java 17+，脚本会自动在 PATH、JAVA_HOME 和 Minecraft 启动器自带的运行时里寻找）。
   Windows 双击 `GitLink.bat`，Linux / macOS 运行 `sh GitLink.sh`。若启动失败，会弹出错误窗口，详细信息在
   `%APPDATA%\GitLink\error.log`（macOS `~/Library/Application Support/GitLink/`，Linux `~/.config/gitlink/`）。
2. 填写服主给的仓库地址（`https://github.com/<用户名>/<仓库>.git`）、分支（默认 `dist`）；
   私有仓库在「访问令牌」填只读 GitHub Token（默认不保存，勾选「记住令牌」才会写入本机配置）。
3. 选择游戏实例目录（`.minecraft` 或启动器的版本隔离目录）和缓存目录（默认在系统缓存目录，可多实例共用）。
4. 「检查更新」只预览变更；「拉取并导入」下载到缓存、校验 SHA-256、预览变更表后导入实例。
   涉及移除/替换已有文件时会弹窗确认；被替换的文件备份到 `实例/.gitlink/backup/`。
5. 导入模组后（重新）启动游戏。建议导入前先关闭游戏；若文件被占用会先改名，关闭游戏后再拉取一次即可清理。

GUI 与游戏内 mod 共用同一套同步引擎（`core`）：同样的清单、同样的校验、同样的 `managed.json` 规则，
两种方式可以混用。区别在于信任来源：游戏内 mod 的清单哈希来自服务器连接，GUI 的信任来源是玩家自己填写的仓库地址。

## 许可证

MIT。桌面客户端内置的 Java 运行时来自 Eclipse Temurin（GPL v2 + Classpath Exception），许可见包内 `runtime/legal/`。

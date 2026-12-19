GitLink 客户端（解压即用）
========================

用途：配置服务端发布的 GitHub 仓库和本地游戏实例目录，点一下「拉取并导入」，
把服务端的模组 / 资源包 / 光影 / 配置同步进你的游戏实例。

运行
----
Windows：双击 GitLink.bat
Linux / macOS：sh GitLink.sh（或 chmod +x 后 ./GitLink.sh）

Java：
- 压缩包文件名带平台（如 GitLink-0.2.0-windows-x64.zip）时，包内已自带 Java 运行时
  （runtime 目录，Eclipse Temurin 17），电脑上不需要安装任何 Java，直接运行即可。
- 不带 runtime 目录的包需要 Java 17 或更高版本（Minecraft 1.18+ 的运行时都可以，26.4 自带 Java 25）；
  启动脚本会自动在 PATH、JAVA_HOME 和 Minecraft 启动器（官方 / PCL / HMCL）的 Java 运行时里寻找，
  找不到才会提示安装（https://adoptium.net）。
- 请把整个压缩包解压出来再运行，不要在压缩软件里直接双击。

若启动失败，会弹出错误窗口，详细信息同时写入 error.log：
- Windows：%APPDATA%\GitLink\error.log
- macOS：~/Library/Application Support/GitLink/error.log
- Linux：~/.config/gitlink/error.log

使用
----
1. 仓库地址：服主提供的 GitHub 仓库地址（https://github.com/<用户名>/<仓库>.git）。
   私有仓库请在「访问令牌」填写对该仓库有读取权限的 GitHub Token。
2. 分支：默认 dist，与服主一致即可。
3. 实例目录：游戏实例（.minecraft 或启动器的版本隔离目录，里面有 mods、config 等）。
4. 缓存目录：保存下载内容，默认在系统缓存目录，多个实例可共用。
5. 点「检查更新」只查看变更；点「拉取并导入」下载并写入实例。
   会移除/替换已有文件时会先弹窗确认；被替换的旧文件备份到 实例/.gitlink/backup/。

提示：导入模组前请先关闭游戏；若游戏正在运行，被占用的旧 jar 会改名，
关闭游戏后再点一次「拉取并导入」即可清理。

安全说明
--------
只会写入实例内的 mods/、config/、resourcepacks/、shaderpacks/ 四个目录，
且只会覆盖/删除由 GitLink 导入过的文件（记录在 .gitlink/managed.json）；
唯一例外：与仓库内模组同名的重复 jar 会被移除（会先备份），否则游戏会因重复模组崩溃。
令牌默认不保存；勾选「记住令牌」后会以明文写入本机配置文件。

许可证：MIT（LICENSE）。内置开源组件（JGit、JavaEWAH、Gson、SLF4J）的许可见 jar 内 META-INF/third-party/；
内置 Java 运行时为 Eclipse Temurin（GPL v2 + Classpath Exception），许可见 runtime/legal/。

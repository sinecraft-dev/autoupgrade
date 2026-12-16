# AutoUpgrade

AutoUpgrade 是一个客户端模组：把整个实例打包成 `.zip`，在升级 Minecraft 版本后重新解析并下载适配的模组/资源包/光影包，让整合包迁移和更新变成一键操作；同时支持**服务器向客户端同步 mod 清单**（兼容 AutoModpack v5 HTTP 协议）。

## 安装

1. 下载对应 Minecraft 版本与加载器的 jar，放入实例的 `mods/` 目录。每个实例只放一个 AutoUpgrade：
   - `autoupgrade-1.0.0.jar` — 26.4 Fabric
   - `autoupgrade-neoforge-1.0.0.jar` — 26.4 NeoForge
   - `autoupgrade-forge-1.0.0.jar` — 26.4 Forge
   - `autoupgrade-<mc>-<loader>-1.0.0.jar` — 1.20.1 / 1.20.4 / 1.20.6 / 1.21.1 对应版本
2. 启动游戏即可使用，不强制依赖 Fabric API 或 ModMenu。
3. 如需要快捷键：**选项 → 控制 → 按键绑定 → AutoUpgrade**，默认全部未绑定，按自己习惯设置。

| 支持的 Minecraft | 加载器 |
| --- | --- |
| 26.4 | Fabric、NeoForge、Forge |
| 1.21.1 / 1.20.6 / 1.20.4 | Fabric |
| 1.20.1 | Fabric、NeoForge、Forge |

> 服务端同步功能在专用服务器上运行；客户端功能在单人/客户端实例上运行。

## 客户端怎么用

打开 AutoUpgrade 设置界面（快捷键或模组菜单）后：

- **检查更新 / 一键更新**：检查已跟踪的模组、资源包、光影包是否有适配当前版本的新版并下载安装。
- **数据包管理**：把当前实例（存档、配置、mods、资源包、光影包、`options.txt` 等）导出成一个 `.zip`；在另一个实例或升级后的版本里导入它，AutoUpgrade 会自动按当前 MC 版本和加载器重新解析并下载。
- **重启游戏**：安装完新文件后，点重启并确认，游戏会自动重开使改动生效。
- **从服务器同步（AutoModpack 协议）**：见下面的“服务器同步”。

安装或更新完成的文件需要重启游戏后才会加载；界面会给出提示并列出待重启项目。

## 服务器同步怎么用

服务端和客户端都装对应版本的 AutoUpgrade，然后：

**服务端**

1. 启动一次专用服务器。AutoUpgrade 会生成 `config/autoupgrade-server.json`，默认监听 `0.0.0.0:25570`，并自动把 `mods`、`config`、`defaultconfigs`、`resourcepacks`、`shaderpacks`、`scripts`、`kubejs` 打包发布。
2. 在防火墙/安全组放行该端口（或在前面挂反向代理）。
3. 修改服务端 mod/配置后，重启服务器（或重新发布）即可生成新版本清单。

需要鉴权时，给服务端设置环境变量 `AUTOUPGRADE_SERVER_SYNC_SECRET=你的密钥`。

**客户端**

在 `config/autoupgrade.json` 中填写服务器同步地址，或在设置界面点 **“从服务器同步（AutoModpack 协议）”**：

```json
{
  "serverSyncUrl": "http://你的服务器地址:25570",
  "serverSyncAutoCheckOnStartup": true,
  "serverSyncAutoInstall": false
}
```

- 客户端读取服务端清单，对比本地文件后弹出确认框，显示将安装/更新/移除的数量。
- 确认后才下载；每个文件都做 SHA-1 校验，被替换的旧文件先备份到 `autoupgrade/backups/`，服务器已移除的文件也会从客户端移除。
- 如果服务端启用了密钥，客户端设置环境变量 `AUTOUPGRADE_SERVER_SYNC_TOKEN=同一个密钥`。
- 把 `serverSyncAutoInstall` 设为 `true` 可跳过确认直接安装（只建议在自己的可信实例上这样做）。

> 说明：只兼容 AutoModpack v5 的 HTTP 清单/对象协议（`/head`、`/journal`、`/objects/<sha1>`），不包含其证书签名/置顶校验、`HOLEPUNCH`/`MAGIC` 连接方式。使用 HTTP 地址即可在 AutoUpgrade 客户端与服务端之间同步。

## 常用配置

配置文件位于 `config/autoupgrade.json`，在设置界面修改后会立即保存：

| 配置项 | 默认值 | 作用 |
| --- | --- | --- |
| `autoCheckOnStartup` | `true` | 客户端启动后自动检查更新 |
| `autoDownload` | `true` | 检查到更新时自动下载安装 |
| `backupOldFiles` | `true` | 覆盖旧文件前备份到 `autoupgrade/backups/` |
| `includeResourcePacksAndShaders` | `true` | 资源包/光影包也参与更新 |
| `autoInstallRequiredDependencies` | `true` | 自动安装新版本所需的必需依赖 |
| `enableGitHubSource` | `true` | 从 GitHub Releases 识别来源 |
| `enableCurseForgeSource` | `true` | 启用 CurseForge 来源（需设置 `CURSEFORGE_API_KEY`） |
| `githubRepositories` | `{}` | 手动指定 `modId → owner/repo`，如 `{"sodium":"CaffeineMC/sodium"}` |
| `serverSyncUrl` | `""` | 服务器同步地址；留空则不启用 |
| `serverSyncAutoCheckOnStartup` | `true` | 启动时自动检查服务器清单 |
| `serverSyncAutoInstall` | `false` | 跳过确认框直接安装服务器 mod（默认关闭） |

可选环境变量：`CURSEFORGE_API_KEY`（CurseForge 查询）、`GITHUB_TOKEN` / `GH_TOKEN`（GitHub 更高的 API 限额）、`AUTOUPGRADE_SERVER_SYNC_SECRET`（服务端同步密钥）、`AUTOUPGRADE_SERVER_SYNC_TOKEN`（客户端同步密钥）。这些密钥不会写入配置、状态或日志。

## 文件位置

路径均相对实例/游戏目录：

| 路径 | 说明 |
| --- | --- |
| `config/autoupgrade.json` | 客户端配置 |
| `config/autoupgrade-server.json` | 专用服务器同步配置 |
| `autoupgrade/bundles/` | 导出的数据包 `.zip` |
| `autoupgrade/backups/` | 被替换旧文件的备份 |
| `autoupgrade/reports/last-report.json` | 最近一次操作报告 |
| `autoupgrade/state.json` | 已跟踪的更新条目与待重启列表 |
| `autoupgrade/automodpack-host/` | 服务端发布的同步包（`head`、`journal`、`objects/`） |
| `autoupgrade/server-sync-state.json` | 客户端服务器同步记录 |
| `autoupgrade/staging/` | 临时下载/暂存目录（操作完成后自动清理） |

## 注意事项

- 数据包包含存档、配置和本地文件；分享前请确认不含隐私内容。
- 本地 mod 会校验其声明的 Minecraft / 加载器 / Java 版本约束，通过后才会启用；不兼容或无法校验的文件会保存为 `.jar.disabled` 并在报告中说明。
- 本地光影包只恢复文件，需在 Iris/Oculus 中自行选择；本地资源包会校验 `pack.mcmeta` 格式。
- 更新时若无适配当前版本的版本会跳过并在报告中列出，不影响其他条目。

## 构建（开发者）

需要 JDK 25 和首次依赖解析的网络。根项目：

```powershell
.\gradlew.bat test --console=plain
.\gradlew.bat build --console=plain
```

其他平台/版本模块在各自目录下运行 `.\gradlew.bat build`（`platforms/neoforge`、`platforms/forge`、`versions/<mc>-<loader>`）。

## License

MIT © 2026 sinecraft-dev. See [LICENSE](LICENSE).

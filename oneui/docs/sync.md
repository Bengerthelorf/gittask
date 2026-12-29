# 同步与备份

GitTask 在本机保存完整仓库，首次安装不会自动上传。每个仓库的历史位置与外部清单独立选择。例如，可以用 WebDAV 同步全部分支，同时在 Google Drive 和 OneDrive 保留备份，日常待办只接 Microsoft To Do。不需要 GitTask 账号或自建中转服务。

| 历史位置多选 | 本地模式 |
| --- | --- |
| ![多位置示例](screenshots/sync.png) | ![深色界面](screenshots/dark-sync.png) |

截图由 Android 14 Robolectric 原生图形测试渲染。左图使用模拟的连接状态，没有登录云账号。

## 先连接历史

1. 在仓库菜单或「设置 → 同步与备份」打开页面。有多个仓库时，点顶部仓库名切换。
2. 选择第一个历史位置，核对仓库与账号，确认上传。这一处负责设备间的双向同步。应用进程启动、仓库变更后及点「立即同步」时检查版本。离线编辑仍然保存在本机。系统关闭应用后不保证继续传输。
3. 勾选第二、第三个位置，为每处生成可单独恢复的版本。主位置发布成功后再复制，单处失败不会回滚其他位置。断线恢复后点「立即同步」重试。
4. 如需切换主位置，先在其他设备完成同步并暂停编辑，再点已选位置的名称，选择「设为主同步位置」。目标必须有本机最后确认的版本，且内容和本机一致。逐台切换到同一主位置。停用只停止后续写入，已有文件仍保留。停用所有位置即回到本地模式。
5. 换机后先在「从备份恢复」中选服务和版本，检查仓库名、分支数、提交数和任务数。已有相同 ID 时会添加独立副本。恢复后默认为本地模式，需单独启用历史位置和重新授权清单。仅有外部清单无法找回未合并的分支。

**隐私与空间**　版本文件为明文 JSON，包含全部历史、历史中已删除的内容和任务关联。使用私有目录，避免将工作仓库复制到个人网盘。每次变化保留完整版本，单文件上限 32 MiB，目前不会自动清理。不要单独移走当前主版本。请另外保留本地导出文件。授权凭据仅在设备上使用 Android Keystore 密钥加密保存，不写入版本或文件选择器导出。右上角「管理连接」可重新授权。若要忘记连接，先在各仓库停用该服务。

## 任务清单

每个仓库可选一张清单。建议先使用空清单或另建测试清单。每台设备的每种连接使用一个账号或 DAV 地址。切换服务前请先解除已有绑定。解除绑定不会清空任一侧的数据，解绑再重连可能重复导入。

- 只有主分支的当前任务参与同步。非主分支任务需合并后才会发布。在外部修改会在主分支产生普通任务提交。标题和备注保持可读，无隐藏字符。
- 点「立即同步」先读取外部变化，按字段和上次确认值比较。预览导入与写出数量，解决同字段冲突后确认。写入前再次读取外部状态。每张清单由一台已授权设备对接。换机接管前，先让原设备完成同步并停止写入，随后在新设备选择相同清单。
- Google 只有两个状态。仅改标题时，未勾选的「进行中」仍为「进行中」。Microsoft 和 CalDAV 支持三态。富文本、部分特殊状态、重复项和内含闹钟的复杂日历对象可能跳过。标题、纯文本备注和状态之外的字段不主动修改。
- 删除操作不联动，同名任务不自动匹配。清单中失踪的项目保留关联，不推断用户删除。创建请求结果不明时先暂停。确认外部没有新建才可清除待核对状态。若外部已创建，先导出备份、核对两侧记录，再处理绑定，避免盲目重发。

## 账号和服务配置

| 连接 | 授权与范围 |
| --- | --- |
| WebDAV | 已存在的私有 HTTPS 文件夹，支持 Basic、PROPFIND、GET、PUT 及条件创建 |
| CalDAV | 直接填写支持 VTODO 的 HTTPS 日历集合地址，要求 REPORT、GET、带 ETag 的条件 PUT。使用应用专用密码 |
| Google Drive | `drive.appdata`，应用的隐藏数据目录 |
| Google Tasks | `tasks`，应用仅操作用户选定的清单 |
| OneDrive | Microsoft Graph 委托权限 `Files.ReadWrite.AppFolder`，使用用户可见的 `Apps/GitTask` |
| Microsoft To Do | Microsoft Graph 委托权限 `Tasks.ReadWrite` |

DAV 地址需要设备信任的 HTTPS 证书。不得在地址中嵌入用户名、密码、查询令牌或片段。直接使用最终路径。客户端不会将凭据跟随重定向转发。

### Google

在同一 Google Cloud 项目启用 [Tasks API](https://developers.google.com/workspace/tasks/auth) 和 [Drive API](https://developers.google.com/workspace/drive/api/guides/appdata)。设置 OAuth 同意屏幕及测试用户。为每个包名和签名 SHA-1 组合创建 Android OAuth 客户端。GitHub 发布的个人安装包为 `io.gittask.app.qa`，原应用包名为 `io.gittask.app`。可用 `./gradlew :app:signingReport` 核对本机构建，也可用 `apksigner verify --print-certs` 核对实际安装包。用户设备需安装可用的 Google Play 服务。仅登录任务清单不会触发网盘上传。

### Microsoft

在 Entra 注册公共客户端，选择所需的组织和个人账号范围，开启公共客户端流，添加上表中的委托权限。授权采用[设备代码流程](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)，请求 `offline_access` 用于续期。首次连接时可输入公开的 Application (client) ID，也可在构建时传入 `-PgitTaskMicrosoftClientId=<应用 ID>` 或设置 `GITTASK_MICROSOFT_CLIENT_ID`。勿加入 client secret。Microsoft 的[应用文件夹权限](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder)和设备代码登录可能受到组织策略限制。

## 版本与一致性

云文件为 `io.gittask.history.v1`，其中 `catalog` 包含一个 `io.gittask.catalog.v1` 仓库，`binding` 可选。文件名按顺序使用 `gittask_仓库ID_发布ID_毫秒时间_父发布ID.json`，首版无父发布 ID，并发合并可有两个父发布 ID。发布 ID 与任务提交 ID 分开使用。客户端用发布关系识别最新版本，文件时间只用于显示。历史文件按版本新增，写入后读回验证。不同步移动端凭据，使用普通 JSON 手工导出时也不携带服务关联。

设备前后版本可直接推进时会沿用较新版本。同一分支出现并行修改时，会保留一个 `-offline-N` 分支供用户检查和合并。存在超过两个并行版本、同名分支不兼容、同一属性冲突或已确认版本缺失时停止写入。先保留本地导出和云端副本，核对后再继续。不同服务没有共同事务，也没有后台常驻服务器。

## 发布前验证

在 `oneui` 目录运行 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PgitTaskPersonalInstall=true`。单元测试使用内存存储和本地 HTTP 测试服务器验证请求，正式连接仅使用 HTTPS。模拟器测试覆盖同步入口和凭据读写。每个实际部署仍需用注册过的测试账号检查授权、撤销、续期、网盘配额、首次恢复和双端并发。

# GitTask for One UI

GitTask 的原生 Android 版。一个仓库存放一组任务，新分支从当前进度出发。你可以放心改动两份方案，最后对比差异，再把选中的改动合回目标分支。

[下载 APK](https://github.com/Bengerthelorf/gittask/releases/latest) · [同步与备份](docs/sync.md) · [界面规范](docs/design.md) · [依赖与授权](NOTICE.md) · [Flutter 工程](../README.md)

| 仓库 | 任务 | 历史 | 合并预览 |
| --- | --- | --- | --- |
| ![仓库](docs/screenshots/home.png) | ![任务](docs/screenshots/tasks.png) | ![历史](docs/screenshots/history.png) | ![合并预览](docs/screenshots/merge.png) |

以上截图来自 Android 14 模拟器，分辨率 864 × 1872。可查看[更多页面与深色模式](docs/design.md#界面示例)。

## 体验一次合并

1. 首次启动时，轻点「添加示例仓库」并确认。已有仓库时可以从首页右上角的菜单添加。四个示例都只保存在本机，可以编辑和删除。
2. 进入「光影手记」，轻点任务正文查看说明、状态和相关提交。轻点左侧圆圈切换状态，长按后可拖到屏幕下方的三种状态之一。
3. 在「分支」里查看 `filters` 和 `export`。保持 `main` 为当前分支，轻点 `export` 右侧的「合并」。
4. 检查来源和目标。两边分别把「调整默认导出尺寸」改成了 2048 和 2560 像素。可以查看共同版本，再选择要保留的一方。「生成分享缩略图」可以单独展开预览。
5. 轻点「合并到 main」。在「历史」里查看这次合并，切回 `export` 可检查来源分支原有的内容。

## 同步与备份

从仓库右上角菜单或设置打开「同步与备份」。每个仓库可以独立选择一个主同步位置、两个额外备份和一张任务清单。所有连接默认关闭。切换主位置前请在所有设备上同步最新改动。

| 功能 | 可选服务 | 数据范围 |
| --- | --- | --- |
| 历史同步和版本备份 | WebDAV、Google Drive、OneDrive | 仓库、分支、全部提交及清单关联 |
| 任务清单 | Google Tasks、Microsoft To Do、CalDAV | 主分支的标题、纯文本备注和状态 |

历史版本以明文 JSON 存储。请使用私有存储。云端删除不会自动清除本机记录。清单同步需要点「立即同步」并确认，不会跨服务传播删除。首次绑定建议用空清单，已有同名任务会独立保留。Google 和 Microsoft 接入需要各自的应用注册。参见[账号配置、换机和验证步骤](docs/sync.md)。

## 数据与兼容性

- 不登录也可以在本地管理任务。网络权限用于可选的历史同步、备份和外部清单接入。当前版本不连接远端 Git 服务。
- 新建、编辑、删除任务和切换状态都会形成提交。每个分支记录自己的最新提交，分支之间共享历史。合并以共同祖先为基准，自动合并互不冲突的字段。同一字段的不同改动、删除与修改并存时，需要用户选择。全部选好后才可提交。来源分支保持不变。
- 应用使用私有目录下的 `catalog.json` 和 Android `AtomicFile` 保存数据。设置里可以通过系统文件选择器导出明文 JSON 备份。导入会添加独立的仓库副本，重名或相同 ID 不会覆盖已有仓库。手动导入的文件上限为 32 MiB。
- 支持读取本项目 Flutter 版写出的未加密 Hive 2 `repositories.hive`。旧版没有给合并保存完整逐项差异。迁移会保留原合并消息、去重继承的提交，并以保存的任务快照校正最终状态。无法可靠还原的旧合并连线不会被推测出来。
- GitHub 发布的 Android APK 沿用 `io.gittask.app.qa` 和原有签名，应用名称为 `GitTask`。它可覆盖安装在同签名的旧版上，也可以与 Flutter 版 `io.gittask.app` 并存。不同包名的应用无法互相读取私有数据。请先保存备份，卸载旧应用会删除它的私有文件。

## 构建与验证

在本目录运行 Gradle。需要 JDK 21、Android SDK Platform 37.1 和 Build Tools 36.0.0。最低支持 Android 8.0，目标 API 36。无需 Flutter SDK。

SESL 和 One UI Design 通过 GitHub Packages 分发。构建环境需设置 `ONEUI_MAVEN_USER` 和 `ONEUI_MAVEN_TOKEN`，后者需有 `read:packages` 权限。请通过本机凭据管理或 CI 密钥提供，不要写进源代码或 APK。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleRelease -PgitTaskPersonalInstall=true
```

| 构建 | 应用 ID | 用途 |
| --- | --- | --- |
| `release` 加 `-PgitTaskPersonalInstall=true` | `io.gittask.app.qa` | 个人安装包，开启 R8 压缩，沿用原开发机的签名密钥 |
| `debug` | `io.gittask.app.qa` | 可调试版本，适合设备测试 |
| `release` | `io.gittask.app` | 未签名的发布构建，需原签名密钥才能覆盖原版 |

个人安装包在 `app/build/outputs/apk/release/app-release.apk`。此模式使用本机的 Android debug 密钥签名，构建本身不可调试。换机器构建时，只有保留原密钥才能覆盖升级并沿用已经注册的 Google OAuth 客户端。请妥善保管密钥，切勿提交至仓库。

```sh
./gradlew :app:installRelease -PgitTaskPersonalInstall=true
# 在专用的测试设备或模拟器上运行
./gradlew :app:connectedDebugAndroidTest
```

构建后可用 Python 3 检查压缩后的主题 XML、包名、版本和权限。将 Build Tools 所在目录加入 `PATH` 或使用 `--aapt2` 指定路径。

```sh
python3 tools/check_apk.py --qa app/build/outputs/apk/release/app-release.apk
# 检查原包名的未签名构建
./gradlew :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

[单元和界面测试](app/src/test/java/io/gittask/app) 覆盖分支隔离、三方合并、历史图、实际 Flutter Hive 样本、备份校验、搜索和草稿恢复。界面测试使用 Robolectric 原生图形后端，在 Android 8.0、14 和 16 上分别执行。第一次运行会下载对应的 Android 测试运行库。[设备测试](app/src/androidTest/java/io/gittask/app/WorkflowTest.kt) 检查点击状态、提交详情、冲突确认、同步初始状态与设备密钥存储。

## 工程结构

- [model](app/src/main/java/io/gittask/app/model) 定义任务、分支、提交、合并和历史图。
- [data](app/src/main/java/io/gittask/app/data) 负责磁盘写入、备份、旧格式读取和自选示例。
- [sync](app/src/main/java/io/gittask/app/sync) 负责历史版本、清单差异、凭据存储和服务访问。
- [应用页面](app/src/main/java/io/gittask/app) 与 [界面组件](app/src/main/java/io/gittask/app/ui) 使用 Kotlin、Android Views、One UI Design 和 SESL。
- [资源](app/src/main/res) 包含英文、简体中文、繁体中文和深浅两套配色。两个包名分别注册三星主题资源。

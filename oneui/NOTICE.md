# 项目与第三方许可

GitTask 沿用 [GNU GPL v3](../LICENSE)。启动图标来自本仓库的 Flutter Android 工程。此目录下的原生应用与 Flutter 工程使用独立的构建和数据格式。

- [PikPak-Droid](https://github.com/Bengerthelorf/pikpak-droid/tree/7f081a9cbf4ca49e7fe7fc709e52a1f1f518f282) 的界面规范、Gradle 配置、SESL 依赖替换、三星调色板检测及主题注册作为参考。这里为 GitTask 修改了仓库配置、颜色与主题资源、应用 ID 和构建类型。[APK 检查工具](tools/check_apk.py) 基于该项目的 `.github/check-theme.py`，增加了版本与权限检查。[Apache License 2.0](app/src/main/assets/licenses/apache-2.0.txt)
- [One UI Design](https://github.com/tribalfs/oneui-design) 提供可折叠标题栏、搜索模式与底部面板。[MIT 许可](app/src/main/assets/licenses/oneui-design.txt)
- [One UI Icons](https://github.com/OneUIProject/oneui-icons) 提供界面图标。[MIT 许可](app/src/main/assets/licenses/oneui-icons.txt)
- [SESL AndroidX](https://github.com/tribalfs/sesl-androidx)、[SESL Material Components](https://github.com/tribalfs/sesl-material-components-android)、[AndroidX](https://developer.android.com/jetpack/androidx)、[Kotlin](https://kotlinlang.org/) 和 [Gradle Wrapper](https://gradle.org/) 使用 [Apache License 2.0](app/src/main/assets/licenses/apache-2.0.txt)。

应用内可在「设置 → 关于 GitTask → 开源许可」离线查看许可文本。

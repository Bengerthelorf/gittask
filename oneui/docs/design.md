# GitTask 界面规范

参考 [PikPak-Droid 的界面规范](https://github.com/Bengerthelorf/pikpak-droid/blob/7f081a9cbf4ca49e7fe7fc709e52a1f1f518f282/docs/design.md) 和 [One UI Design](https://github.com/tribalfs/oneui-design)。GitTask 的核心操作是完成任务、尝试另一份方案和检查改动。日常任务操作放在第一层，分支关系和合并决定按需展开。

## 信息层级

| 页面 | 默认显示 | 交互约定 |
| --- | --- | --- |
| 首页 | 可折叠的 GitTask 标题、所有主分支的未完成总数、置顶和其他仓库 | 仓库颜色只标识仓库。右上角加号建仓库，搜索同时覆盖仓库和任务。首次使用时可主动添加示例。 |
| 任务 | 当前分支、完成数、状态分布，下面按进行中、待办、已完成分组 | 按状态圈切换，长按后可拖动。点正文查看说明和历史。列表尾部的菜单独立响应，切换状态后可撤销。 |
| 分支 | 当前分支用勾选和强调色标出，其他分支显示合并入口或已合并状态 | 点行切换到该分支的任务。窄屏和大字号下通过行尾菜单合并。新分支默认从当前分支建立。 |
| 历史 | 提交摘要、分支名、时间和连线 | 节点按提交关系连接。非同时存在的分支复用图中位置。筛选后不补画不存在的父子关系。点提交查看前后差异并可复制 ID。 |
| 合并 | 来源、目标、冲突和自动合并的改动 | 明示只修改目标分支。允许交换方向和查看共同版本。全部冲突选定后才启用合并按钮。切换分支或任一最新提交变化时清除过时的选择。 |
| 同步与备份 | 存储位置多选、独立选择任务清单、恢复入口 | 标记主同步位置，按位置反馈上次成功时间。切换前校验备份，写清单前预览数量。 |
| 设置 | 外观、数据和关于 | 使用 SESL 偏好设置列表。关于页展示版本、使用指南、界面说明和第三方许可。 |

## 视觉与反馈

- 使用 [ToolbarLayout 和原生菜单](../app/src/main/java/io/gittask/app/PageActivity.kt)、[SESL 次级页签](../app/src/main/res/layout/repository.xml)、[AlertDialog 表单](../app/src/main/java/io/gittask/app/Editor.kt) 与 [SemBottomSheetDialogFragment](../app/src/main/java/io/gittask/app/DetailSheet.kt)。首页和设置首次展开，内容页首次折叠。
- [主题](../app/src/main/res/values/styles.xml) 提供画布、表面、正文、分隔线和强调色。[外观逻辑](../app/src/main/java/io/gittask/app/GitTask.kt) 区分系统调色板、应用强调色和明暗模式。三星的 SESL 资源覆盖优先。应用自选蓝色为浅色 `#315EBF`、深色 `#96B8FF`。
- [列表](../app/src/main/java/io/gittask/app/ui/Rows.kt) 两边各留 16 dp，同组仅最外侧使用 26 dp 圆角。分隔线与正文对齐，行尾菜单位置不随文字长短改变。主要行标题 17–18 sp，说明和元数据 13–15 sp。
- [状态圈](../app/src/main/java/io/gittask/app/ui/Artwork.kt) 分别使用空心、半填充和勾选，配合分组文字，不依赖颜色判断。进度条按完成、进行中、待办的数量分段。历史节点的颜色对应该仓库内的分支，仓库封面使用用户选的标签色。
- 独立按钮触控目标至少 48 × 48 dp，同时提供操作名称。并排主次按钮相隔 8 dp。窄屏或大字号下改为纵排，时间和分支名分行。标题截断时仍能从详情读取完整内容。
- 弹窗内容可以滚动。表单按钮与键盘完成共用校验，空白名称不能提交。删除前说明对象和影响范围，取消保留原数据。搜索关闭后回到原列表，切换分支分别保存滚动位置。

## 界面示例

下列图片来自同一个示例仓库「光影手记」。[分支列表](screenshots/branches.png) 中，`filters` 已经合并，`export` 还有待确认的改动。[历史连线](screenshots/graph.png) 中空心节点表示创建分支或合并，点[合并提交](screenshots/merge-commit.png) 可以逐项检查当时的改动。

| [任务详情](screenshots/task-details.png) | [查看原版](screenshots/original.png) | [选定分支](screenshots/dark-resolved.png) | [深色历史](screenshots/dark-history.png) |
| --- | --- | --- | --- |
| ![任务详情](screenshots/task-details.png) | ![查看原版](screenshots/original.png) | ![选定分支](screenshots/dark-resolved.png) | ![深色历史](screenshots/dark-history.png) |

## 验收清单

- 用浅色和深色分别查看空首页、仓库、各页签、任务与提交详情、合并预览和设置。检查导航栏对比度及手势区域遮挡。
- 在 320 dp 宽的窗口增大文字，输入较长的中英文名称。检查分支、时间、状态、行尾按钮和底部操作。横屏时要能滚动到内容末尾。
- 编辑未保存的表单、搜索、选择冲突版本后重建页面。验证草稿、关键词和仍有效的选择。切换到别的来源或目标后不应沿用原选择。
- 对同一任务分别改两个字段，验证自动合并。对同一字段做不同修改，再测试一边删除、一边修改。选择前不能合并，合并后来源内容保持原样。
- 检查读取中、读取失败、重试、无结果、已合并和空分支。文件不完整时不得覆盖原记录。应用只在用户确认后导入独立副本。

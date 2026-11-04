# dndtimetable

[![构建与测试](https://github.com/ZhYue314/dndtimetable/actions/workflows/build.yml/badge.svg)](https://github.com/ZhYue314/dndtimetable/actions/workflows/build.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/ZhYue314/dndtimetable?label=release)](https://github.com/ZhYue314/dndtimetable/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#安装)

Android 应用（应用名：**免打扰课表**）：按课表自动执行免打扰，上课自动静音、下课自动还原。三块能力：

1. **课表** —— 按周查看与管理课程表
2. **免打扰** —— 按课表自动执行，上课时静音/免打扰，下课后自动还原
3. **作业** —— 汇总待办作业，在应用内作答与提交、归档整理

- Kotlin + Jetpack Compose (Material 3) · minSdk 26 / targetSdk 35 · release 约 2.2MB

| 首页 | 周网格 | 作业 | 设置 |
| --- | --- | --- | --- |
| ![首页：当前课程与今日/明日课程](docs/screenshots/home.png) | ![周网格：单双周与休/班角标](docs/screenshots/grid.png) | ![作业：待提交与已完成](docs/screenshots/homework.png) | ![设置：免打扰总开关、学期与节次表](docs/screenshots/setting.png) |


## 课表

- **周网格视图**：单双周、本周高亮、假期「休」/ 调休「班」角标；上下滑动时日期表头吸顶，一屏显示更多节；点空位添加、复制粘贴、删除（可按周范围）
- **多课表**：新建 / 切换 / 重命名 / 删除，每张课表可有独立的节次时间表
- **节次时间表**：默认 10 节，逐节改起止时间与是否参与自动静音，可按规则（45/10/20）重排
- **学期与周次**：开学日期自动归一到周一，周次自动推算
- **特殊日期**：放假区间 / 调休补课；内置法定假期 + 联网拉取更新
- **导入**：Excel / CSV / XLS 一键导入、教务网页登录抓取、文字导入 / 分享进来、AI 生成课表
- **课表分享**：生成文字，对方粘贴即成本学期新课表
- **导出**：JSON 全量备份/恢复（换机迁移）、导入系统日历、.ics 导出
- **桌面小组件**：可缩放（1×1 到 6×6 多种排布），窄式 / 宽式随尺寸自适应

## 免打扰与提醒

- **免打扰三维可组合**：铃声静音 / 屏蔽媒体音（戴耳机自动放行）/ 系统免打扰；上下课缓冲、下课还原方式均可配
- **单门课设置**：整门 / 本学期 / 按周 / 按「日期+节次」关闭或单独指定方式；网络课默认不静音
- **通知**：常驻状态卡（上课前/上课中/课间，文案模板可编辑）、上课前提醒
- **周末默认不自动免打扰**（设置可开）

## 作业

- 在应用内登录学习通后，按课程汇总作业与截止时间；登录态与「教务网页导入」共用，可随时退出登录并清除本机缓存
- 待提交 / 已完成分组，支持归档与撤销
- 应用内打开作业详情：选择题、填空题、简答题直接作答，支持图片与附件，提交前确认
- 只读预览与历史记录；不代答、不自动提交

## 更新与排障

- **应用内更新**：关于页「检查更新」；下载显示进度，可跳过某个版本；支持切换测试通道（更新清单走 Cloudflare Pages 快通道，GitHub Releases 兜底）
- **版本历史**：更新说明与历史版本见 [Releases](https://github.com/ZhYue314/dndtimetable/releases)
- **运行自检**：权限状态、调度状态、手机实测；操作日志可导出 Markdown 反馈问题
- **崩溃日志**：本机保存最近一次崩溃信息，可一键复制
- **问题反馈**：欢迎到 [Issues](https://github.com/ZhYue314/dndtimetable/issues) 反馈，附上导出的日志更易定位

## 安装

从 [Releases](https://github.com/ZhYue314/dndtimetable/releases) 下载 APK 安装，支持 **Android 8.0 及以上**。

- 首次打开进 4 步引导；**建议授予**通知使用权 + 精确闹钟 + 通知权限，并按提示放开后台运行限制，否则上课时可能不触发
- 权限为非强制：未授权也能先使用，免打扰总开关会按有效授权状态显示
- 已装旧版可直接覆盖安装（数据保留），也可在旧版内「检查更新」升级

## 数据与隐私

- 课表、设置、作业缓存与日志都**只存本机**；应用没有账号体系，不上传课表或个人信息
- 联网仅用于：法定假期数据同步、检查与下载更新、读取本人在学习通的作业、访问本人填写的教务网页系统；请求直连对应服务，不经过第三方统计
- 学习通与教务导入的登录态保存在系统 WebView 中，仅本机；可在作业页「退出登录」一键清除
- 备份与日志只在用户主动导出时写入用户选择的位置
- 源码公开（GPL-3.0），可自行审查

## 常见问题

**上课了没静音 / 没提醒？**
依次确认通知使用权、精确闹钟、通知权限是否授予，并按引导放开后台运行限制；再到「设置 → 运行自检」查看权限与调度状态。仍不触发可导出操作日志，附在 Issues 里反馈。

**换手机怎么迁移？**
设置 →「备份与恢复」→ 导出 JSON，在新机导入即可（课表、课程、特殊日期、单门课免打扰、独立节次表）。

**假期「休 / 班」标记不准？**
设置 →「学期设置」→「假期设置」可手动补录，或一键联网同步；具体放假与调休安排以官方发布为准。

**作业读取失败 / 一直要求登录？**
先在作业页登录学习通再刷新，登录过期会重新提示；页面改版导致读取失败属已知限制（见下）。

## 已知限制

- 仅 Android（minSdk 26），**鸿蒙 / iOS 不支持**
- 后台运行受系统省电策略影响，需按提示放开限制
- 部分 ROM 的「媒体静音标记」不生效时会自动降级为音量归零，课后自动还原
- 个别 ROM 控制中心音量图标与静音标记可能不同步（系统侧行为）
- 作业页依赖其网页结构，页面改版后可能失效
- 多机型适配仍在推进

## 开发

- 环境：JDK 17、Android SDK 35，Gradle 由 wrapper 提供（8.10.2）
- 调试构建：`.\gradlew.bat assembleDebug`（macOS / Linux：`./gradlew assembleDebug`）
- 单元测试：`.\gradlew.bat testDebugUnitTest`（解析、调度等纯逻辑）
- Lint：`.\gradlew.bat lintDebug`；CI 在每次 push / PR 跑单测 + lint
- release 签名从 `local.properties` 的 `RELEASE_*` 读取（不入库），缺失时 `assembleRelease` 直接失败
- 提交前请跑通单测与 lint，欢迎 Issue / PR

## License

[GPL-3.0](LICENSE)。假期数据同步自 [NateScarlet/holiday-cn](https://github.com/NateScarlet/holiday-cn)（MIT）。

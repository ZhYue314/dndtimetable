# TODO · 开发进度记录

> 记录时间：2026-10-29 深夜（明天的待办，2026-10-30 继续）
> 应用版本：`1.1.04-test`（versionCode 1，**未升号**；正式线最新 `1.0`）
> 项目书：`docs/book/` v4.47（已同步 M93/M94，`python docs/book/check_refs.py` → `ALL REFS OK`）

---

## 一、当前状态速览

- **已装机**：M94 的 release 包已 `install -r` 到 Redmi K80（USB 序列号 `43d9caa9`）并启动成功；装完后设备被拔线，现 `adb devices` 为空，**明天先恢复设备连接**（见「五、环境与命令」）。
- **Git**：最近一次提交 `a6b3830`（M92 收口）。**M93 + M94 的改动都还在工作区未提交**（9 个文件 + 未跟踪的 `演示.md`），明天提醒用户说「git」再提交，**绝不 push**。
- **未提交文件清单**：
  - `app/src/main/assets/homework/dnd.js`、`dnd.css`
  - `app/src/main/java/com/dndtimetable/ui/HomeworkScreen.kt`
  - `app/src/main/java/com/dndtimetable/domain/ScheduleEngine.kt`
  - `app/src/main/java/com/dndtimetable/ui/CourseGridScreen.kt`
  - `app/src/main/java/com/dndtimetable/ui/MainViewModel.kt`
  - `app/src/main/java/com/dndtimetable/data/prefs/SettingsStore.kt`
  - `app/src/main/java/com/dndtimetable/ui/DevModeCard.kt`
  - `app/src/test/java/com/dndtimetable/domain/CourseDndTest.kt`
  - 未跟踪：`演示.md`（用户提供的题号动画演示说明，仓库根目录）
- **验证状态**：`testDebugUnitTest` 全 PASS（17 项，含新增 2 条免打扰规则用例）；`docs/analysis/dndui/offline_test.mjs` 46 项全 PASS；Edge headless 探针（`m94_nav_probe.js`）通过。**真机待用户自测反馈**（M94 测试流程见「三」）。

---

## 二、最近完成（M93 / M94）

### M93（2026-10-29，上一轮装机，已实现）
1. **多行题号面板底色**：由不透明 `--dnd-card` 改为和单行题号条相同的半透明 `--dnd-bar-bg`（+ 半透明边线 `--dnd-bar-line`）。
2. **作答页 ~24fps**：根因是 M92 给吸顶条加的 `backdrop-filter` 实时模糊（该 WebView 是软件层渲染，模糊每帧重算）→ 已去掉模糊、保留半透明底；详情态向系统请求屏幕最高刷新率（`preferredDisplayModeId` + `preferredRefreshRate`，退出恢复）。
3. **提交后状态同步慢 + 刷新按钮没反馈**：`/work/prompt` 结果页调 `DndBridge.markSubmitted()` → App 清 `pcWorksCache`，返回列表立刻重拉；刷新按钮加载中旋转（后又在 M94 把「后台补抓中」也算进旋转条件）。
4. **单课免打扰「今日」打开无效**（用户怀疑的「状态没保存」）：
   - 确认根因：规则模型原来只有「抑制（不静音）」语义，`dndPolicy=OFF`（网课默认）不在规则里，`effectivePeriods` 对 OFF 课直接返回空 → 单日/单周永远无法反向打开。
   - 修复：`CourseDndRule` 三态（`enabled=true` 抑制 / `enabled=false` 恢复 / 无规则看学期策略）+ 具体程度优先（带节次 > 只带日期），`ScheduleEngine.dndRuleState/dndActive`；`effectivePeriods` 改用 `dndActive`。
   - UI：「今日」「星期」开关读**最终状态**，点击时把「当前是否开启」作为新抑制值写入（开→写抑制、关→写恢复）；课表「不静音」角标同口径。新增单测 2 条。
   - 文档：02-architecture §1.3.1 已改写为三态语义。

### M94（2026-10-29 本轮，已装机待反馈）
1. **题号选择器展开/收起动画按 `演示.md` 重做**：
   - 展开：面板高度从「一行」逐帧长到最终高度，当前题所在行始终摆在面板正中 → 当前行随面板长高逐层下滑、其它行从边缘一层层露出；收起为逆过程；点题号跳转也走收起动画（`jumpTo` 去掉 `instant`）。
   - 实现：`animateNavHeight()/paintNavHeight()/navGeometryOpen()`（rAF 驱动 `maxHeight` + `scrollTop`，`applyNavLayout(true)` 返回几何信息）。
   - 附带修掉 M93 引入的问题：面板 `transition:background-color` 覆盖了 `max-height` 过渡（这是「展开动画又丢了」的直接原因）。
2. **单行题号改「按页翻」**（`演示.md` 第二段）：单行固定显示当前题所在那一页的 10 个，页内高亮移动不横滑，跨 10 才翻页；`centerNav/centerNavInstant` 改为按页对齐（`navPageLeft`）。
3. **单行/多行题框同尺寸**：`applyNavItemWidth()` 在收起态量一次容器宽，把 `floor((宽-54)/10)` 写成内联宽高（两态共用，切换不闪）；3 位数加 `.is3` 字号略降；一行固定 10 个。
4. **作业列表缺课（用户报「数字电子技术基础（2021）」不显示）**：
   - 根因确认：原逻辑只抓「课表里匹配到的课」+最多补 6 门，其它课程永远不抓。
   - 修复：首屏只抓匹配课（快），首屏后 `fetchPcExtraWorks()` 后台补抓其余课程并合并/写缓存。
   - 真机日志实测：全部 27 门课 → 首屏 9 门 36 项 → 后台补抓到 `数字电子技术基础(2021) 6 项` + `课程调查问卷 2 项` → 共 44 项。
   - 反爬实测：补抓到第 3 门就触发 202 → 已限保守：**等 8 秒、串行、间隔 1.5 秒、单次最多 4 门、6 小时只补一次**；补抓遇到反爬静默停止。
5. **硬件加速实验开关**（回答用户「用硬件如何」）：
   - 关于页 → 开发者模式 → **「作业页渲染（实验）」→「作业页用硬件加速」**（默认关）。
   - `SettingsStore.hwAccelWeb` + `MainViewModel` + `HomeworkScreen.buildWebView`（`setLayerType` 按开关）+ `LaunchedEffect` 运行时切换。
   - 背景：本机 HyperOS 4 / WebView 151 开硬件层曾整窗白屏（见 04-progress 遗留问题 C）；软件层是 24fps 的主因之一。用户实测白屏就关掉恢复。

---

## 三、待用户真机验证 / 反馈（明天跟进）

- [ ] 开发者选项「作业页用硬件加速」：打开后作业页是否白屏？滚动帧率是否明显变好？→ 根据结果决定是否完善（自动回退/默认值）。
- [ ] 作业页刷新：刷新图标是否转圈；后台补抓后「数字电子技术基础(2021)」的作业是否出现（可能落在「已完成 / 其他课程」分组，需点开）。
- [ ] 题号选择器：展开是否一层层下滑、当前行下移；收起是否反向；点题号跳转是否收起动画；100+ 题号是否完整显示；单行是否严格 10 个、页内不横滑、跨 10 才翻页。
- [ ] M93 回归：单课免打扰「今日/星期」打开是否真正生效（课表角标 + 到点静音）；提交作业返回列表状态是否即时。
- [ ] 若出现「学习通安全验证」页：属反爬正常流程，完成一次即可（我调试时触发过一次）。

---

## 四、已知问题 / 风险（明天可能被反馈的）

1. **软件渲染帧率上限**：去掉模糊后软件层仍可能只有 40~60fps；真 120Hz 需要：系统「屏幕刷新率」设高 + 硬件层可用。硬件层是否白屏待用户实测。
2. **后台补抓限制偏保守**：单次最多 4 门 / 6 小时一次，若用户还有别的课缺作业，可能仍显示不全。可优化方向：
   - 解析课程列表里的「学期/文件夹」信息，只补**当前学期**的课；
   - 或改用「用户手动触发一次补抓」入口（把反爬风险交给用户明确操作）；
   - 或把补抓结果长期缓存（已有 `pcWorksCache` 3 分钟 + 本地列表缓存，但重启后仍会重抓）。
3. **反爬副作用**：补抓触发 202 后，下一次列表刷新可能弹「安全验证」。暂未做「补抓后冷却期静默重试」逻辑（这轮时间不够）；若用户抱怨再补。
4. **半透明吸顶条/题号面板可读性**：面板内容多时下面文字会透上来（用户已要求「多行也用单行背景」）；若反馈难看，可给面板加一点 blur（只在打开时，性能影响小）。
5. **单行「按页翻」是行为改变**：以前是居中当前题；现在页内不滑动。若用户不习惯可回退（`centerNav` 改回居中）。
6. **`演示.md`** 是用户临时说明文件（仓库根目录、未跟踪）：确认是否保留/移入 `docs/analysis/`（该目录 gitignore）或提交。
7. **版本未升号**：下次「发测试版」需 `1.1.04-test → 1.1.05-test`，并带上 M90~M94 的更新说明（用户视角、3~6 条）。

---

## 五、环境与命令（明天开工先做）

1. **恢复设备连接**（USB 拔了；无线调试端口每次开关都会变）：
   ```powershell
   adb devices                              # 空的话：
   adb kill-server                          # (timeout 5000)
   adb mdns services                        # 找 _adb-tls-connect._tcp 端口
   adb connect 192.168.0.x:<端口>            # (timeout 15000)
   ```
   设备：Redmi K80，dpr 3.3875，CSS 视口约 425×857；屏幕分辨率 1440×3200（`uiautomator` 坐标按这个）。
2. **构建 / 装机**（仓库根目录，gradle timeout ≥ 600000）：
   ```powershell
   .\gradlew.bat assembleRelease --console=plain
   adb install -r app\build\outputs\apk\release\app-release.apk
   adb shell am start -n com.dndtimetable/.MainActivity
   ```
3. **真机日志**（排障作业拉取/WebView）：
   ```powershell
   adb logcat -d -v brief | Select-String -Pattern 'I/ACTION'   # AppLog.a 的 tag 是 ACTION
   ```
   常用关键字：`作业PC`（课程/列表/补抓）、`作业PC 补抓`、`作业 拉取成功`、`作业 WebView 渲染层`。
4. **UI 定位（点按钮/看当前页）**：
   ```powershell
   adb shell uiautomator dump /sdcard/ui.xml; adb pull /sdcard/ui.xml $env:TEMP\ui.xml
   ```
   底部导航（1440×3200）：首页≈(574,2980)、作业≈(282,2980)、课表≈(866,2980)、设置≈(1158,2980)。
   作业页顶部「刷新」content-desc 在 ≈(1183,257)。
5. **离线测试台**（`docs/analysis/dndui/`，本地不入库）：
   ```powershell
   # 同步资源 + 重新生成前缀 CSS
   Copy-Item app\src\main\assets\homework\dnd.js  docs\analysis\dndui\dnd.js
   Copy-Item app\src\main\assets\homework\dnd.css docs\analysis\dndui\dnd.css
   Set-Location docs\analysis\dndui; python prefix_css.py dnd.css dnd.p.css
   node offline_test.mjs                     # jsdom：真实作答页/合成页/只读页 46 项
   node preview_gen.mjs --many --dark; node edge_eval.mjs "<绝对路径>\preview.html" m94_nav_probe.js
   node edge_shot.mjs "<绝对路径>\preview.html#nav" nav.png --scroll=380
   ```
   注意：`edge_eval/edge_shot` 的路径要传**绝对路径**（否则拼成 `file:///xxx` 打不开）。
6. **项目书校验**：`python docs/book/check_refs.py` → 必须 `ALL REFS OK`；改动后按 03-standards §1.8 追加标注日期。

---

## 六、明天建议顺序

1. 先问用户真机测试结果（尤其：硬件加速是否白屏/帧率、缺课是否出现、题号动画是否满意）。
2. 有反馈 → 按反馈修；无反馈 → 自己跑一遍装机与 UI 冒烟（作业列表/作答页/乐谱无关）。
3. 视情况优化：
   - 补抓策略（当前学期过滤 / 手动触发入口）——解决「还有课缺作业」的潜在反馈；
   - 硬件层白屏检测/自动回退（若用户反馈白屏但想用硬件加速）；
   - 题号面板可选 blur（若反馈透字难看）。
4. 收尾：让用户确认后 `git add -A` + commit（格式 `ui: <中文描述>`），**不 push**；若用户说「发测试版」再升号发 Release。

---

## 七、关键代码位置备忘

| 功能 | 位置 |
|---|---|
| 作业页 WebView / 拉取 / 只读页注入 / 渲染层开关 | `app/src/main/java/com/dndtimetable/ui/HomeworkScreen.kt` |
| 作业列表抓取（首屏匹配 + 后台补抓） | 同文件 `fetchPcHomework()` / `fetchPcExtraWorks()` / `refresh()` |
| 作答页前端（题号动画/翻页/尺寸/只读预览/提交弹层） | `app/src/main/assets/homework/dnd.js` + `dnd.css` |
| 单课免打扰三级（学期/星期/今日） | `CourseGridScreen.kt`（`CourseDndDialog`）、`MainViewModel.setCourseDndRange` |
| 免打扰规则计算（三态 + 具体程度优先） | `domain/ScheduleEngine.kt`（`dndRuleState/dndActive/effectivePeriods`） |
| 硬件加速实验开关 | `DevModeCard.kt`（「作业页渲染（实验）」）、`SettingsStore.hwAccelWeb` |
| 测试台脚本 | `docs/analysis/dndui/`（`offline_test.mjs`、`preview_gen.mjs`、`m94_nav_probe.js`、`edge_eval.mjs`、`edge_shot.mjs`） |

---

## 八、硬约束再提醒

- **绝不 `git push`**（含 force push / Release / 仓库设置）；`git` 关键词 = `git add -A` + commit。
- 提交前跑 `gradlew assembleDebug`；提交格式 `<scope>: <中文描述>`。
- 用户说 **「装机」** = 构建 release → `install -r` → `am start`；说 **「发测试版」** 才升号发 Release。
- 不要截图测试；做完装机回报「测试流程」即可。
- `docs/book/`、`docs/analysis/` 均被 gitignore（本地资料，不入库）。

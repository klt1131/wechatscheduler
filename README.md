# 定时微信助手（WeChatScheduler）

按你设定的时间，自动打开微信 → 搜索指定联系人 → 进入会话 → 填入预设文本 → 点「发送」。

基于 **Android 无障碍服务（AccessibilityService）** 模拟点击，不是微信官方接口。

> ⚠️ **先读这一段**：微信《个人账号使用规范》禁止使用外挂/自动化工具操作客户端。本工具通过无障碍服务模拟人手点击，**理论上仍可能被风控识别**，存在账号被限制功能甚至封禁的风险。建议只用于给自己/家人发送低频、内容正常的提醒消息，不要用于群发、营销、批量操作。风险由使用者承担。

---

## 一、工程结构

```
WeChatScheduler/
├── settings.gradle.kts
├── build.gradle.kts                  # AGP 8.5.2 / Kotlin 1.9.24
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties   # Gradle 8.7
├── selfcheck.js                      # 静态自检脚本（无需编译器）
└── app/
    ├── build.gradle.kts              # compileSdk 34 / minSdk 26 / targetSdk 34
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/dsh/wechatscheduler/
        │   ├── MainActivity.kt              # 任务列表 + 4 项权限状态检查
        │   ├── TaskEditActivity.kt          # 新建/编辑任务
        │   ├── data/Task.kt                 # 任务模型（JSON 序列化）
        │   ├── data/TaskStore.kt            # SharedPreferences 持久化
        │   ├── alarm/AlarmScheduler.kt      # 精确闹钟调度
        │   ├── alarm/SendAlarmReceiver.kt   # 闹钟触发 → 拉起前台服务
        │   ├── alarm/BootReceiver.kt        # 开机后重排闹钟
        │   ├── service/SendForegroundService.kt  # 前台服务：亮屏 + 拉起微信 + 超时兜底
        │   ├── acs/AutomationBus.kt         # SendJob / AutomationBus / A11yBridge
        │   ├── acs/WeChatAutomationService.kt    # ★ 核心：无障碍自动化状态机
        │   ├── ui/TaskAdapter.kt
        │   └── util/Perms.kt                # 权限检测与跳转设置页
        └── res/
            ├── layout/  activity_main.xml, activity_task_edit.xml, item_task.xml
            ├── values/  strings.xml, colors.xml, themes.xml
            ├── xml/     accessibility_service_config.xml
            └── drawable/ic_app.xml
```

---

## 二、怎么编译出 APK

本工程**不含 `gradle-wrapper.jar` 等二进制文件**，需要你用下面任一种方式补齐。

### 方式 A：Android Studio 直接打开（最省事）

1. Android Studio → `File` → `Open`，选择 `WeChatScheduler` 目录（不是 app 目录）。
2. 弹窗提示缺少 Gradle wrapper 时选 **Use Gradle from: 'gradle-wrapper.properties' file** 或让它自动下载 Gradle 8.7。
3. 首次打开会提示缺少 `local.properties`，AS 会自动生成（内含 SDK 路径）。
4. 等待 Gradle Sync 完成 → 菜单 `Build` → `Build Bundle(s) / APK(s)` → `Build APK(s)`。
5. 产物在 `app/build/outputs/apk/debug/app-debug.apk`。

### 方式 B：新建空项目再覆盖（最不容易踩 SDK 版本坑）

1. AS 新建项目，模板选 **Empty Views Activity**，`Language = Kotlin`，`Minimum SDK = API 26`，包名填 `com.dsh.wechatscheduler`。
2. 用本工程的 `app/src/main/AndroidManifest.xml` 覆盖新建项目的同名文件。
3. 把本工程 `app/src/main/java/...` 和 `app/src/main/res/...` 整个覆盖过去。
4. 用本工程的 `app/build.gradle.kts` 的 `dependencies` 块替换新建项目的依赖块（保留它原有的 `plugins`/`android` 配置即可）。
5. Build APK。

### 方式 C：命令行（需要自己装 JDK 17 + Android SDK）

```bash
# 需要：JDK 17、Android SDK Platform 34 + Build-Tools 34.0.0
# 先补 wrapper（有 gradle 命令时）
gradle wrapper --gradle-version 8.7
# 然后在项目根目录
./gradlew assembleDebug
```

> 当前这台机器上 **没有 JDK、没有 Android SDK、没有 Gradle**，且 `dl.google.com` / `services.gradle.org` 连接被阻断，所以无法在此直接产出 APK。工程代码是完整的，需在具备安卓构建环境的机器上编译。

---

## 三、手机端必须完成的 5 项设置

装好 APK 后打开 App，主界面顶部「运行条件检查」会实时显示状态。四项都要变绿：

| 项目 | 怎么开 | 不开会怎样 |
|---|---|---|
| **无障碍服务** | 系统设置 → 无障碍 → 已下载的服务 → 「定时微信助手」→ 打开。部分 ROM 在手势/快捷设置里 | 完全无法操作微信，任务必然失败 |
| **精确闹钟** | Android 12+ 系统设置 → 应用 → 特殊权限 → 闹钟和提醒 → 允许 | 降级为非精确调度，可能延迟几分钟到几十分钟 |
| **通知权限** | 首次启动会弹窗申请；也可去 设置 → 通知 | 看不到执行进度与失败原因 |
| **电池优化豁免** | 点「去设置」→ 允许后台运行；国产 ROM 还要单独开「自启动」「后台弹出界面」 | 息屏后进程被杀，闹钟不触发 |
| **屏幕锁** | 建议**不设锁屏密码**，或至少关闭「锁屏时禁用通知」 | 有密码时锁屏状态无法自动解锁，自动化会卡住 |

**国产 ROM 额外项**（小米/红米、华为/荣耀、OPPO、vivo、一加常见）：
- 设置 → 应用管理 → 本应用 → 省电策略 → **无限制**
- 允许**自启动**、允许**后台弹出界面**、允许**锁屏显示**
- 关闭「智能省电」「深度睡眠」对本应用的优化
- 一加/OPPO 还需在「应用速冻」里排除本应用

> 这些不做的话，现象是：手动点「立即测试发送」能用，但到了设定时间毫无反应。

---

## 四、使用流程

1. 点右下角 **+** 新建任务：
   - **联系人名称**：必须和微信里显示的**完全一致**（含表情、空格、备注名）。建议先在微信里把对方备注改简短。
   - **消息内容**：支持多行。
   - **发送时间**：24 小时制。
   - **每天重复**：开=每天该时刻发送；关=只发一次（今天该时刻，已过则顺延明天）。
2. **先点「立即测试发送」**验证一遍！会立刻执行一次完整流程，观察微信是否被正确操作。
3. 测试通过后再保存，任务会进入闹钟调度。
4. 主界面列表里可以开关任务、点进去改、长按删除。

---

## 五、它是怎么工作的

```
AlarmManager.setExactAndAllowWhileIdle(RTC_WAKEUP)
        ↓ 到点
SendAlarmReceiver  →  先把下一次排好，再启动服务
        ↓
SendForegroundService  前台服务 + 亮屏 WakeLock
        ↓ 写入 AutomationBus.job
WeChatAutomationService  350ms 轮询微信界面，按状态机推进：
     OPEN_SEARCH   找「搜索」→ 点
     INPUT_CONTACT 找可编辑框 → ACTION_SET_TEXT 填联系人
     PICK_CONTACT  找文字匹配的联系人条目 → 点
     VERIFY_CHAT   确认进入会话（有输入框 + 标题出现联系人名）
     INPUT_TEXT    找输入框 → ACTION_SET_TEXT 填消息
     CLICK_SEND    找「发送」→ 点 → 成功
        ↓
通知栏回报「已发送给 X」或具体失败原因
```

设计上刻意做了三件事：
- **轮询优先、事件只作触发**：微信的 Window 事件时序不稳定，纯事件驱动容易漏步。
- **每步 12s、整体 80s 超时**：卡住就报错退出，不会无限等待。
- **少用 viewId、多用可见文字**：微信每个版本都改 viewId，但「搜索」「发送」这类文字相对稳定。

---

## 六、微信改版失效了怎么修

这是这类工具最常见的故障。打开 `app/src/main/java/com/dsh/wechatscheduler/acs/WeChatAutomationService.kt`，按下面顺序改：

| 失败提示 | 原因 | 改哪里 |
|---|---|---|
| 步骤「打开搜索」超时 | 搜索入口的文字/位置变了 | `openSearch()` 里 `t == "搜索"` 那一行，换成新版本界面上的实际文字；或改成按 `viewId` 找 |
| 步骤「输入联系人」超时，日志反复出现「尚未进入搜索页，暂不输入联系人」 | 搜索页识别失败。`isSearchPage()` 靠「搜索指定内容」标题和输入框 hint 里的「搜索」判断 | 改 `isSearchPage()`：把微信当前搜索页上真实存在的文字加进去 |
| 步骤「输入联系人」超时 | 搜索框不再是 EditText | `firstEditable()` 的兜底分支，把 `contains("EditText")` 换成实际 className |
| 在搜索结果里找不到联系人 | 结果条目结构变了 / 名字没完全匹配 | `pickContact()`：先确认微信里的显示名是否一致；再调整 `startsWith` 的匹配规则 |
| 步骤「确认会话」超时 | 标题栏检测失效 | `verifyChat()` 里 `TITLE_TOP_LIMIT_PX = 420` 调大；或删掉 `nodes.none { it.text == "搜索指定内容" }` 这个兜底条件 |
| 找不到「发送」按钮 | 发送按钮变成图标 / 文案变了 | `clickSend()` 里的 `t == "发送" || d == "发送"`，改用 `contentDescription` 或 `viewId` |

**已内置的防误发机制**（改代码时别删）：

- `isSearchPage()` 是硬闸门：**没确认进入搜索页就绝不输入联系人**，宁可超时失败也不发错人。
- 微信若被系统恢复到「上次未退出的某个聊天」，`openSearch()` 会检测到底部输入框并**按返回键**（最多 4 次、每次间隔 ≥1.2s）退回会话列表，再重新找搜索入口；只在没有搜索入口时才会走这条路。

**调试技巧**：把 `WeChatAutomationService` 里的 `TICK_MS` 临时改大到 2000，在每个 `advance()` 处加 `Log.i(TAG, "当前界面节点: " + nodes.joinToString { it.text?.toString() ?: "" })`，用 `adb logcat -s WeChatAcs` 看它到底看见了什么。这是排查最有效的手段。

> 注意：`AndroidManifest.xml` 里无障碍配置限制了 `android:packageNames="com.tencent.mm"`，只监听微信，既省电也更隐私。如果要做别的 App 的自动化，要同步改这里。

---

## 七、已知限制

1. **锁屏有密码时无法自动解锁**。`SendForegroundService` 只能亮屏，不能解锁。要么不设密码，要么接受「到点只在通知栏提醒」。
2. **微信首次冷启动可能弹「隐私协议/青少年模式」等对话框**，自动化不认识这些弹窗，会卡住直到超时。建议让微信常驻后台（不划掉）。
3. **同一时刻多条任务会串行排队**，前一条失败会阻塞后一条的 95s 超时。
4. **发送内容含链接/敏感词**可能触发微信风控提示，自动化无法处理确认弹窗。
5. **不适合群发**。每次都要走完整搜索+输入流程，高频操作风险与失败率都很高。
6. 本工程**没有做单元测试**，自动化部分只能真机验证（用「立即测试发送」）。

---

## 八、自检脚本

改完代码后可以跑一下（不需要 Android SDK，只要 Node）：

```bash
node selfcheck.js .
```

它会检查：
- Kotlin / XML 里所有 `R.xxx` 引用是否都存在
- XML 里 `@string/@color/@drawable/@layout/@style` 是否都有定义（库样式除外）
- Manifest 里声明的类是否有对应 `.kt`
- 每个 Kotlin 文件的括号是否配平、`package` 与目录是否一致、工程内部 `import` 是否可解析

> 这只是「写错名字」级别的检查，**不能替代真正的编译**。

---

## 九、如果你其实想要「长期稳定、不封号」

那这条路走不通，应该换官方接口：

- **企业微信「客户联系 / 应用消息」API**：服务器定时发送，不受微信客户端改版影响，合规。限制是收件人必须是你企业微信的联系人/已授权客户，且客户群发有频次限制与「需客户同意」要求。
- **微信公众号模板消息 / 订阅通知**：只能发给关注者，2020 年后限制很严。
- **手机系统级定时提醒**：到点通知你，你手动点发送（零风险，但不是全自动）。

需要我改造成企业微信 API 版本的话，告诉我，那套是纯服务端定时 + HTTP 调用，稳定性和合规性都好得多。
# 怎么把这份源码变成能安装的 APK

你现在手里的是**源码工程**，不是安装包。APK 必须用安卓工具链编译，就像 `.ps1` 脚本和 `.exe` 的关系。

**当前这台机器的实际情况**（已实测）：

| 检查项 | 结果 |
|---|---|
| JDK / javac | ❌ 没有 |
| Android SDK | ❌ 没有 |
| Gradle | ❌ 没有 |
| Android Studio | ❌ 没有 |
| adb | ❌ 没有 |
| 磁盘空间 | ✅ C 盘 70GB / D 盘 261GB 空闲 |
| 网络（命令行） | ❌ 被拦截，`SEC_E_NO_CREDENTIALS`，下载不了任何东西 |

所以**必须换一台有安卓构建环境的机器，或者先装工具链**。下面三条路，按推荐顺序排列。

---

## 路线一：Android Studio（最稳，推荐）

### 第 1 步：下载安装 Android Studio

官网：https://developer.android.com/studio

- 下载 Windows 64 位安装包（约 1.2 GB）
- 一路 Next 安装，**默认选项即可**，它会自动装上 JDK 17 和 Android SDK
- 如果官网访问慢，国内可用：https://developer.android.google.cn/studio

### 第 2 步：新建一个空工程（关键步骤，别跳过）

打开 Android Studio → `New Project` → 选 **Empty Views Activity** → `Next`，然后严格按下面填：

| 字段 | 必须填 |
|---|---|
| **Name** | `WeChatScheduler` |
| **Package name** | `com.dsh.wechatscheduler` ← **必须一字不差** |
| **Save location** | `C:\Users\klt\Desktop\deepseek\WeChatApp` |
| **Language** | `Kotlin` |
| **Minimum SDK** | `API 26 ("Oreo"; Android 8.0)` |

点 `Finish`，等它跑完 Gradle Sync（第一次要下载依赖，5~20 分钟，看网速）。

> 为什么先建空工程？因为这一步会帮你生成 `gradlew`、`gradle-wrapper.jar`、`local.properties`（含 SDK 路径）这些**二进制/本机专属文件**。我这边没有网络，生成不了它们。空工程建好，剩下的就是把我的代码灌进去。

### 第 3 步：把源码灌进去

工程建好后，跟我说一声「建好了」。

我会运行 `tools/inject-into-new-project.ps1`，它会：

1. 校验你新建工程的包名是否为 `com.dsh.wechatscheduler`
2. 用本工程的 `app/src/main/java/` 和 `app/src/main/res/` **整体替换**新工程里那两个目录
3. 覆盖 `app/src/main/AndroidManifest.xml`
4. 往 `app/build.gradle.kts` 的 `dependencies` 块补齐 4 个缺失的库（material / recyclerview / core-ktx / appcompat）
5. 把 `minSdk` 不足 26 的自动改成 26
6. 打印一份清单告诉你改了哪些文件

**也可以手动做**（不想跑脚本的话）：把 `WeChatScheduler/app/src/main/` 下的 `java`、`res`、`AndroidManifest.xml` 三样，直接拷进新工程的 `app/src/main/` 覆盖即可，再把 `app/build.gradle.kts` 的依赖补上：

```kotlin
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}
```

### 第 4 步：编译出 APK

菜单 `Build` → `Build Bundle(s) / APK(s)` → **`Build APK(s)`**

等 1~3 分钟。成功后右下角会弹通知，点 `locate` 直接定位到文件：

```
WeChatApp\app\build\outputs\apk\debug\app-debug.apk
```

这就是能装的安装包。

### 第 5 步：装到手机

- **方式 A（数据线）**：手机开「开发者选项 → USB 调试」，连电脑，Android Studio 右上角选设备，点绿色 ▶ Run 直接装。
- **方式 B（传文件）**：把 `app-debug.apk` 传到手机（微信文件传输助手 / QQ / 数据线），点开安装。需要允许「安装未知来源应用」。
- 装好后按 [README.md](README.md) 里的「三、手机端必须完成的 5 项设置」逐项开权限，**先点「立即测试发送」验证**，再依赖定时。

---

## 路线二：GitHub Actions 云编译（不装任何软件）

适合：不想装 1.2GB 的 Android Studio，但愿意注册 GitHub 账号。

1. 注册 GitHub 账号（https://github.com）
2. 新建一个 **Public** 仓库，名字随意
3. 把 `WeChatScheduler` 目录下的**所有内容**（不是这个目录本身）上传到仓库根目录，包括 `.github` 文件夹
   - 用网页版 `Add file → Upload files` 拖拽即可，注意 `.github` 是隐藏文件夹，Windows 资源管理器需先勾选「显示隐藏项目」
   - 或者装 GitHub Desktop 拖进去
4. 上传后自动触发构建，去仓库的 `Actions` 标签页看进度
5. 构建完（约 5 分钟），点进那次运行，最下方 `Artifacts` 里下载 `app-debug-apk`
6. 解压得到 `app-debug.apk`

配置文件已备好：[.github/workflows/build-apk.yml](.github/workflows/build-apk.yml)

> 注意：`app-debug.apk` 用的是 debug 签名，能正常安装使用，只是不能上架应用商店（你也不需要）。

---

## 路线三：找你身边有安卓开发环境的人

把整个 `WeChatScheduler` 文件夹发给他，让他用 Android Studio 打开：

- 若提示缺 Gradle wrapper，选 `Use Gradle from: gradle-wrapper.properties file`，AS 会自己下载 Gradle 8.7
- 若提示缺 `local.properties`，AS 会自动生成
- 直接 `Build → Build APK(s)`

工程本身是完整的：12 个 Kotlin 文件、1094 行，资源引用/类名/括号/package 全部通过静态自检。

---

## 编译时可能遇到的报错

| 报错 | 原因 | 解决 |
|---|---|---|
| `Unsupported class file major version` / `Android Gradle plugin requires Java 17` | JDK 版本不对 | AS 里 `File → Settings → Build, Execution, Deployment → Build Tools → Gradle`，`Gradle JDK` 选 **Embedded JDK (17)** |
| `Failed to find target with hash string 'android-34'` | 缺 SDK Platform 34 | `Tools → SDK Manager` → `SDK Platforms` 勾选 **Android 14.0 (API 34)** → Apply |
| `Could not find com.google.android.material:material:1.12.0` | 依赖没下下来 / 网络 | 翻墙或换阿里云镜像（在 `settings.gradle.kts` 的 repositories 里加 `maven { url = uri("https://maven.aliyun.com/repository/google") }`） |
| `Could not find or load main class org.gradle.wrapper.GradleWrapperMain` | 缺 `gradle-wrapper.jar` | 说明你直接用了本工程文件夹。改走路线一的「先建空工程」 |
| `Package name 'com.dsh.wechatscheduler' is not valid` | 包名填错 | 重命名包或重建工程，包名必须完全一致 |
| `Execution failed for task ':app:processDebugResources'` 指向某个 xml | 资源名写错 | 在工程根目录跑 `node selfcheck.js .` 定位，把输出发我 |
| 编译成功但装不上，提示「解析软件包时出现问题」 | minSdk 高于手机安卓版本 | 手机需 Android 8.0 及以上 |

**编译报错时，把 Android Studio 底部 `Build` 窗口的完整红色文字复制给我**，我直接改代码。

---

## 我不想让你白等：先确认一件事

如果你其实不想折腾编译，还有一条**完全不用编译**的路：把需求改成**企业微信官方 API 版本**。

那套是跑在服务器/电脑上的程序（Python 或 Node），定时调用企业微信接口发消息：

- ✅ 不需要 APK，不需要安卓手机，不需要编译
- ✅ 不封号、不受微信客户端改版影响、稳定
- ❌ 只能发给你的企业微信联系人 / 已授权客户，不能发给任意个人微信好友
- ❌ 需要注册企业微信（免费）并拿 `corpid` / `secret`

如果你要发的是**工作通知、给自己或同事发提醒**，这条路体验好得多。告诉我，我直接写。

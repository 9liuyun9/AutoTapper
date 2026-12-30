# 连点器（明日之后 手游 · 可调间隔）

一套**不需要 root、不需要连电脑**的安卓连点器。装好后在游戏里用悬浮面板随时调间隔、随时开始/停止。

---

## 一、它怎么工作（30 秒看懂）

```
你手指点屏幕        →  系统把触摸事件交给 App
本方案不是这样                ↓
本方案：无障碍服务 ──dispatchGesture()──→ 系统注入一个"按下-抬起"手势
                                    ↓
                              游戏收到一次真实点击
```

核心只有 `AccessibilityService` + `GestureDescription`：

| 组件 | 文件 | 职责 |
|---|---|---|
| 注入层 | `TapService.kt` | 定时调用 `dispatchGesture`，做**固定节拍漂移补偿** |
| 控制层 | `OverlayController.kt` | 悬浮面板（调间隔 / 取点 / 开始停止）+ 全屏取点层 |
| 配置层 | `MainActivity.kt` | 授权引导、参数录入、坐标文本解析 |
| 权限声明 | `res/xml/accessibility_service_config.xml` | `canPerformGestures="true"` ← **命门，删了就不点** |

**间隔的精确性靠节拍补偿**，不是 `sleep(间隔)`：

```
理论节拍 nextTick += 间隔
实际延时 = nextTick - 当前时间      ← 把上一轮的耗时吃掉，不会越跑越慢
```

`dispatchGesture` 本身是异步的，所以真实周期 ≈ `按住时长 + 间隔` 再被节拍修正；
**间隔必须 ≥ 按住 + 10ms**，否则手势重叠，`dispatchGesture` 直接返回 false 一次都不点。

---

## 二、编译成 APK

本机没有 Android SDK，需要你自己编一次（一次性工作，约 5 分钟）。

### 路线 A：Android Studio 新建工程再粘代码（最省事，推荐）

1. Android Studio → **New → New Project → Empty Views Activity**
   - Language: **Kotlin**
   - Name: `AutoTapper`
   - Package name: **`com.example.autotapper`**（必须一致，否则要改包名）
   - Minimum SDK: **API 24**
2. 把本目录的文件按下面位置覆盖进去：

| 本项目文件 | 放到 AS 工程的位置 |
|---|---|
| `app/src/main/java/com/example/autotapper/TapService.kt` | 同路径 |
| `app/src/main/java/com/example/autotapper/OverlayController.kt` | 同路径 |
| `app/src/main/java/com/example/autotapper/MainActivity.kt` | 覆盖同名文件 |
| `app/src/main/res/layout/activity_main.xml` | 覆盖 |
| `app/src/main/res/layout/overlay_panel.xml` | 新建 |
| `app/src/main/res/xml/accessibility_service_config.xml` | 新建（`res/xml` 目录可能不存在，手动建） |
| `app/src/main/res/values/strings.xml` | 把里面两条字符串拷进去 |
| `app/src/main/AndroidManifest.xml` | 把 `<service ...>` 那一段 + 三个 uses-permission 拷进去 |

3. Gradle Sync → **Build → Build App Bundle(s)/APK(s) → Build APK(s)**
4. 产物：`app/build/outputs/apk/debug/app-debug.apk`

### 路线 B：直接开本目录

本目录是完整 Gradle 工程（AGP 8.2.2 / Kotlin 1.9.22 / JDK 17）。
直接用 Android Studio **Open** 这个目录即可；若报 Gradle wrapper 缺失，
在 AS 里 File → Sync，或命令行先跑一次 `gradle wrapper`（需本机有 gradle）。

### 路线 C：GitHub Actions 云端构建（本机零环境，推荐）

不想装 Android Studio、不想下几个 G 的 SDK，就用这条路。工程里已经放好了
[`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)。

1. 把整个目录推到 GitHub 仓库（public/private 都行）
2. 推完自动开始构建，也可以到 **Actions → Build APK → Run workflow** 手动触发
3. 等 3 分钟左右，在构建页面的 **Artifacts** 里下载：
   - **`AutoTapper-install`** ← 安装压缩包（APK + INSTALL.md + README）
   - `app-debug-apk` ← 只要 APK 就下这个

**只依赖三个官方组织的 action**，没有一个第三方：

| action | 维护方 |
|---|---|
| `actions/checkout@v4` | GitHub 官方 |
| `actions/setup-java@v4` | GitHub 官方 |
| `actions/upload-artifact@v4` | GitHub 官方 |
| `gradle/actions/setup-gradle@v6` | Gradle Inc. 官方 |

版本钉在 major tag 上，没有 `@master` 这种浮动引用。
`ubuntu-latest` runner 自带 Android SDK，所以整个流程不需要装 SDK 的步骤。

debug 包用 Android 自带的 debug keystore 签名，**下载即可安装**。
想出自己的正式签名包，见 workflow 里的 `release` job（配四个 keystore secret 即可）。

---

### 路线 D：本地 release 发布（长期自用推荐）

正式包和 debug 包的区别：

| | debug | release（本路线） |
|---|---|---|
| 签名 | Android Debug 证书 | **你自己的 keystore** |
| 代码 | 不压缩 | **R8 压缩 + 资源压缩** |
| 权限 | 同上 | **只有 SYSTEM_ALERT_WINDOW，无 INTERNET** |
| 版本 | versionName 1.2.3 | 同左 |

一次性准备（本仓库已生成 keystore，密码在 `keystore.properties`，两者都在 .gitignore 里）：

```powershell
keytool -genkeypair -keystore signing\autotapper-release.jks -alias autotapper `
  -keyalg RSA -keysize 2048 -validity 10000
```

`keystore.properties`（项目根目录）：

```properties
storeFile=signing/autotapper-release.jks
storePassword=你的密码
keyAlias=autotapper
keyPassword=你的密码
```

然后一键本地构建（**完全离线，不需要 Android Studio，也不需要 GitHub**）：

```powershell
powershell -ExecutionPolicy Bypass -File .\build-local.ps1
```

产物：`dist\AutoTapper-1.2.3.apk` + `dist\AutoTapper-1.2.3-local.zip`。

> ⚠️ release 签名和之前的 debug 签名不同。手机上装着旧版的话，**必须先卸载再装**，
> 否则系统会拒绝「签名不一致」。卸载会清掉旧版保存的参数。

---

## 三、手机上怎么用

1. 安装 APK，打开 App。
2. 点 **【开启无障碍服务】** → 系统设置 → 无障碍 → 已下载的服务 → **连点器** → 打开。
   （部分国产 ROM 路径叫「无障碍 → 视觉/已安装的服务」，小米/华为还要额外允许「自启动」和「后台弹出界面」）
3. 返回 App，点 **【悬浮窗权限】** → 允许「显示在其他应用上层」。
4. 点 **【保存参数】**（间隔、按住、坐标先随便填）。
5. **进入游戏**（明日之后进到要连点的界面，例如采集、钓鱼、对话确认）。
6. 拖悬浮面板上的 **≡ 连点器 ≡** 标题条可以移动位置。
7. 点面板 **【取点】** → 屏幕变暗 → **点一下你要连点的那个位置** → 右上角 **【结束】**。
   - 可连续点多处，会记成多个坐标并**轮流点**。
   - ⚠️ **必须在游戏横屏状态下取点**，坐标系才和游戏里一致。
8. 面板上用 **− / +** 调间隔：**按住不放连续加减**（按约 0.4 秒后开始，每 50ms 跳一次，松手即停）；步长自适应（<500ms 每次 10，500~1999 每次 50，≥2000 每次 200）。按 **【▶ 开始】**。
9. 面板被【关闭面板】隐藏后：回到本 App 会自动重新显示；页面顶部也有 **【开启面板】** 按钮。状态区会显示「悬浮面板：✓ 显示中 / ✗ 未显示」。进入 App 时默认方案 1。

---

## 三点五、小米澎湃 OS（HyperOS）必做设置 ★

HyperOS 的权限比原生安卓严得多，不做下面这些，App 装好了也是白装。

### 1. 无障碍服务会被系统自己关掉（最常见）

**症状**：刚开还挺好，玩 5 分钟突然不点了，回设置一看开关自己关了。

**解决**：
- 设置 → 更多设置 → 无障碍 → 视觉 / 已安装的应用 → **连点器**
- 下面若有 **"使用时允许 / 始终允许"** → 选 **始终允许**
- 若有 **"无障碍服务自动关闭"** 提示 → 关掉（部分 HyperOS 在 无障碍 → 高级设置 里）
- 多任务界面**下拉本 App 卡片 → 点锁图标**，锁住进程

### 2. 悬浮窗权限被拆成了三项

HyperOS 把"悬浮窗"拆开了，少给一项面板就不出来：

| 要给的权限 | 路径 |
|---|---|
| 显示在其他应用上层 | 设置 → 应用设置 → 应用管理 → 连点器 → 权限管理 → 显示在其他应用上层 |
| 特殊权限（兜底入口） | 设置 → 隐私保护 → 保护隐私 → 特殊权限设置 → 显示在其他应用上层 |
| **后台弹出界面** ★最常被漏 | 设置 → 应用设置 → 应用管理 → 连点器 → 其他权限 → 后台弹出界面 |

最后一项是小米独有。漏了它会出现"服务显示已连接，但悬浮面板一闪就没"。

### 3. 省电策略必须设"无限制"

- 设置 → 应用设置 → 应用管理 → 连点器 → **省电策略 → 无限制**
- 同上位置 → **自启动 → 允许**

### 4. 游戏模式会屏蔽悬浮窗（第二常见）

HyperOS 认出明日之后后会自动进入游戏模式，**默认屏蔽第三方悬浮窗**。

- 游戏加速 / 游戏空间 → 明日之后 → 设置
- 关掉 **"屏蔽悬浮窗"** / **"防误触模式"**（版本不同叫法不同）
- 或把明日之后从游戏加速里移出

**验证**：进游戏后面板出现但点不动 = 防误触还开着；面板根本不出现 = 被屏蔽了。

另外面板别贴屏幕边缘，HyperOS 的边缘防误触会吃掉边缘的触摸。

### 5. 纯净模式拦安装

设置 → 应用设置 → 应用商店 → **纯净模式** → 关闭（或安装时选"继续安装"）。

### 6. 用 adb 直接开无障碍，省得翻菜单

HyperOS 的菜单路径每个版本都改，adb 更稳（普通 adb 权限即可，不用 root）：

```bash
# 开启
adb shell settings put secure enabled_accessibility_services com.example.autotapper/com.example.autotapper.TapService
adb shell settings put secure accessibility_enabled 1

# 关闭重授权
adb shell settings put secure accessibility_enabled 0
```

包名要和 `applicationId` 一致，改过就跟着改。执行后界面开关没同步变蓝 → 被系统拦了，还是走界面点。

### 7. HyperOS 上参数要放宽一档

小米机型（尤其天玑平台）对极短手势判定更糙：

- **按住时长 ≥ 50ms**（原生安卓 30ms 够，小米建议 50~60ms）
- **间隔 ≥ 80ms**（再快丢点击明显）

开发者选项里把三个 **动画缩放设成 0.5x**，还能再省几十毫秒的 UI 响应。

---

## 四、参数怎么调（明日之后实测参考）

| 场景 | 间隔 | 按住 | 说明 |
|---|---|---|---|
| 采集 / 敲树（长按交互） | 300~500ms | 60~80ms | 太快点不出采集条，宁慢勿快 |
| 连续对话/选项确认 | 150~250ms | 40ms | 稳定区 |
| 打怪普攻连点 | 100~150ms | 40ms | 取决于武器攻速 |
| 抢购/快速点击 UI | 60~100ms | 30~40ms | 再快多数游戏会丢帧丢点击 |
| 极限 | 50ms | 20ms | 部分机型开始丢点击，需实测 |

**规律**：`间隔` 太小 → 手感"点不出来"，因为 `dispatchGesture` 排队失败；
`按住` 太小（<20ms）→ 有些游戏识别不到按下事件。

调参顺序：**先把按住定到 40ms → 再慢慢降间隔试探下限 → 稳定后别再往下压**。

---

## 五、三个关键坑（都已在代码里处理）

1. **`canPerformGestures` 忘记写**
   症状：一切正常但屏幕上毫无反应，`dispatchGesture` 返回 false。
   原因：`accessibility_service_config.xml` 少了这个属性，服务没有注入手势的权限。

2. **间隔 < 按住时长**
   症状：点两下就停，日志里 `dispatchGesture` 一直失败。
   原因：同一时刻服务只能执行一个手势。代码里已 `coerceAtLeast(hold + 10)`。

3. **竖屏取点，横屏用**
   症状：点偏了，点到旁边去。
   原因：屏幕坐标随旋转变化。横屏游戏的坐标必须在横屏下取。
   代码里取点层用 `FLAG_LAYOUT_IN_SCREEN`，拿的是当前真实的屏幕绝对坐标。

另外：**无障碍服务被系统省电策略杀掉** 是常事。小米/华为/OPPO 需要在
「电池 → 应用启动管理」里把本 App 设为**允许后台活动**，否则打一会儿就停。

---

## 五点五、这个 App 有多安全（可以自己查）

自己编出来的东西，最该关心的是"它会不会偷偷联网传数据"。直接看清单：

```xml
<!-- AndroidManifest.xml 里总共就这三个权限，一条都没多 -->
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />   <!-- 画悬浮窗 -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />     <!-- 可选，没用到 -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />     <!-- 可选，没用到 -->
```

**没有 `android.permission.INTERNET`。**

这一条的分量比任何承诺都重：安卓上联网权限是安装时一次性授予的**普通权限**，
App 只要声明了就能联网；反过来，**没声明就物理上建立不了任何 TCP 连接**，
不管代码里写什么。所以这个 App 不存在"把数据传出去"的可能。

验证方法（装好后跑一条）：

```bash
adb shell dumpsys package com.example.autotapper | findstr -i internet
# 没有任何输出 = 确实没有联网权限
```

或者手机上看：设置 → 应用管理 → 连点器 → **流量使用** —— 没有 INTERNET 权限的 App
根本不会出现在流量统计里。

另外这些也都是零：

- 没有网络库依赖（`app/build.gradle` 里只有 androidx 的三个 UI 库）
- 没有账号、没有登录、没有云端、没有 SDK 埋点
- 数据只存在自己手机上的 `SharedPreferences`（键名 `tapper`）

---

## 六、高级功能（v3 已内置）

主界面「高级选项」里填，填 0 即关闭：

| 选项 | 范围 | 作用 |
|---|---|---|
| 间隔抖动 | 0~2000 ms | 实际间隔 = 间隔 + random(0..抖动)。只往后加、不提前，避免机械节拍 |
| 坐标偏移 | 0~100 px | 每次点击在目标坐标 ±r 像素内随机，避免同一点反复命中 |
| 点击次数 | 0~999999 | 点满 N 次自动停止（按成功次数算），0 = 无限 |
| 启动延迟 | 0~60000 ms | 点开始后等这么久才第一次点，留出切回游戏的时间 |
| 音量下键启停 | 勾选开关 | 音量下键 = 开始/停止；勾选时该键不再调音量 |
| 面板位置记忆 | 自动 | 拖到哪下次就在哪 |

### 4 个方案（间隔 + 按住）

- 主界面「④ 方案」：点「方案 N ▾」切换槽位 →「载入方案」立即生效 →「把当前间隔/按住 存为所选方案」保存
- 悬浮面板上「方案 1 2 3 4」：点一下直接切换
- 默认：1 = 100/40，2 = 200/50，3 = 500/60，4 = **10000/50**
- 间隔范围 **10 ~ 10000 ms**，按住 1 ~ 400 ms

另外两处细节：悬浮面板打开时**保持屏幕常亮**；长按 +/- 超过 15 秒会**自动停**（防触摸事件丢失时数值一直跑）。

---

## 七、备选方案：ADB（免安装，今天就能用）

不想编译，就先用 `tools/` 里的脚本：

```cmd
adb devices                        :: 确认手机已连上
tools\tap_loop.bat                 :: 改文件开头的 X / Y / INTERVAL
```

- `tap_loop.bat`：单点循环
- `multi_tap.bat`：多点轮询
- `tap.sh`：推到手机里跑，`sh /sdcard/tap.sh 540 1200 0.10`

**性能上限**：`input tap` 每次都要 fork 一个 Java 进程，单次 130~200ms，
所以实际最快约 **5~7 次/秒**。要更高的注入频率用 **minitouch**
（STF 开源的 native 注入器，通过 socket 发 `d 0 x y p` / `u 0` 指令，
可以做到 10ms 级、还支持多点同时按），但它需要手工部署对应架构的二进制，
而且换个手机/重启就要重开。日常调间隔用 APK 那套就够了。

---

## 八、文件清单

```
AutoTapper/
├─ app/src/main/
│  ├─ AndroidManifest.xml                        无障碍服务注册 + 悬浮窗权限
│  ├─ java/com/example/autotapper/
│  │  ├─ MainActivity.kt                         授权引导 / 参数 / 坐标解析
│  │  ├─ TapService.kt                           ★ 连点核心（节拍补偿）
│  │  └─ OverlayController.kt                    悬浮面板 + 全屏取点
│  └─ res/
│     ├─ xml/accessibility_service_config.xml    ★ canPerformGestures
│     ├─ layout/activity_main.xml
│     ├─ layout/overlay_panel.xml
│     └─ values/strings.xml, themes.xml
├─ tools/
│  ├─ tap_loop.bat                                ADB 单点循环
│  ├─ multi_tap.bat                               ADB 多点轮询
│  └─ tap.sh                                      设备端脚本
├─ build.gradle / settings.gradle / gradle.properties
└─ app/build.gradle
```

# HiTV 桌面守护（hitv-desktop-guard）

给荣耀盒子 Pro（HiTV-M1，Android 5.1.1，CIBN 定制固件）上一个「不会被固件杀掉」的三方桌面自启动方案。

开机自动进 HaloTV / Aerial 这类三方桌面，按 HOME 稳定回三方桌面，进程被杀或原厂桌面卡死能自愈。APK 约 148 KB，常驻内存约 10 MB。

![界面](docs/screenshot-ui.png)

## 这个软件是干什么的

一句话：**让荣耀盒子 Pro 开机能自己进第三方桌面，并且不再被系统和第三方桌面打架搞死。**

它解决的是三个具体问题：

- **开机自启动第三方桌面**：固件只认原厂的 HiTVVideo，三方桌面的自启动、默认桌面设置在这台机器上全部无效，本软件用无障碍服务绕过，开机直奔三方桌面（也可设延迟）。
- **防三方桌面和系统桌面冲突导致的假死 / 遥控失效**：两个桌面同时活着会互相抢 HOME、抢 I/O，表现就是遥控按了没反应（只剩电源键）、画面卡住不动或来回闪。本软件只维护一个目标桌面，HOME 键统一由自己接管，切换时把其它三方桌面进程关掉，并在检测到卡死特征时自愈。
- **待机（休眠）唤醒后回不到桌面**：这台机器待机回来经常停在黑屏或原厂桌面、三方桌面进程已被清掉。本软件亮屏后自动把目标桌面拉回前台。

## 适用设备（重要，先看这段）

⚠️ **本软件是按「荣耀盒子 Pro / HiTV-M1」的 CIBN 定制固件专门定制的，不是通用工具。** 桌面包名、HOME 拦截方式、固件「进原厂桌面就批量清三方应用」的行为，都是围绕这台机器的固件写的。换别的盒子（哪怕同样是 Android 5.1）大概率不生效，甚至让原本能用的自启动失效，请勿直接套用。

开发与测试全部在下面这一台机器上完成：

| 项 | 值 |
| --- | --- |
| 设备 | 荣耀盒子 Pro，型号 `HiTV-M1`（HONOR / HUAWEI，`ro.product.manufacturer=HUAWEI`） |
| 固件版本 | `HiTV-M1_2.1.1.68`（fingerprint `HONOR/HiTV-M1/hwHiTV-M1:5.1.1/HuaweiHiTV-M1/HiTV-M1_2.1.1.68:user/release-keys`） |
| 系统 | Android 5.1.1（API 22），CIBN 定制固件 |
| 芯片平台 | 海思 `bigfish`，`armeabi-v7a` |
| 内存 / 存储 | 2.0 GB RAM（MemTotal≈2049 MB）/ 数据分区约 5.6 GB 可用 |
| 屏幕 | 1920×1080，density 320 |
| 原厂桌面 | `com.huawei.acp.hitvvideo`（前台 Activity `.ui.vod.activity.MainActivity`，常驻进程 `:home`） |
| 测试用三方桌面 | HaloTV Lite 5.4（`app.halotv.launcher.lite`，HOME Activity `app.orchard.tv.lite.HomeActivity`）、Aerial 2.37（`app.orchard.tv`） |
| 调试通道 | adb over TCP `192.168.3.10:5555`（无「始终允许」授权，每次连接需在盒子上点确认） |
| 测试版本 | v4.3.1（versionCode 42），targetSdk 19 / minSdk 17 |

## 跟什么桌面配

**本软件不是桌面，也不绑定某个桌面。** 它只做三件事：把目标桌面拉起来、接管 HOME、在出问题时把目标桌面救回来——具体用哪个三方桌面由你决定。

所以判断标准只有一条：**只要那个三方桌面能在这台盒子上装上、并且能正常当桌面用，本软件就能守护它。** 目标桌面是运行时动态枚举的，不写死在代码里，换桌面不用改包。

- 实测可用：HaloTV Lite 5.4、Aerial 2.37（见上面的测试环境表）
- 其它桌面同理：装得上、能正常显示和响应遥控，就能被选成目标桌面；装不上（系统版本门槛）或者装完当不了桌面（不响应 HOME、需要新系统特性）的，本软件也救不了它

## 为什么需要它

这台盒子的固件在原厂桌面（`com.huawei.acp.hitvvideo` 的 `:home` 进程）每次进前台时，AMS 会执行一次 `kill no need app flag 1`，reason 记作 `sw user request`，把 adj 1/2/5 的三方应用连根杀掉。所以：

- 三方桌面自带的守护来不及跑就被杀，开机自启在盒子上全部失效；
- 把三方桌面设成系统默认桌面也不行，Android 5.1 没有 `pm set-home-activity`，首选 HOME 是系统应用写的，无 root 清不掉。

本项目的做法是绕开这两条路：以无障碍服务身份常驻，直接吞掉遥控器的 HOME 键，自己把目标桌面拉到前台；再用挂在 `system_server` 里的闹钟看门狗保证被杀后 5 秒内复活。

## 能做什么

- 开机自动进三方桌面，不闪原厂桌面（实测 `BOOT_COMPLETED` 后 8.7 秒到位）
- 按 HOME 稳定回三方桌面，不跳原厂
- 守护进程被 SIGKILL、无障碍被解绑、原厂桌面 I/O 卡死，都能自愈
- 回桌面后压住后台播放的声音
- 遥控语音喊「急救」或「修改」手动拉起一次
- 目标桌面运行时自动枚举，界面上点一下就能在多个桌面之间切换，不用改代码

## 做不到什么

- 不能把三方桌面设成系统默认桌面，固件层不支持
- 不能真正杀掉别的应用进程，见下方「已知限制」

## 工作原理

| 环节 | 做法 |
| --- | --- |
| 开机 | `BootReceiver` 收到 `BOOT_COMPLETED` 挂闹钟，看门狗第一轮发现无障碍没绑上就先重绑，再拉起目标桌面 |
| 按 HOME | 无障碍 `onKeyEvent` 吞掉 `KEYCODE_HOME`；同时监听 `CLOSE_SYSTEM_DIALOGS` 广播，300 ms 后闹钟补拉兜底 |
| 拉起桌面 | 不发 HOME 意图，按包名查目标桌面的 HOME Activity，用 `setClassName` 指定组件启动 |
| 看门狗 | 单发闹钟自续，每轮查 `ActivityManager.getRunningServices()` 判断守护是否真在跑，死了立刻重绑并拉起 |
| 卡死自愈 | 原厂桌面卡在 D 状态（不可中断 I/O）时遥控整机失灵，靠闹钟把前台强切到目标桌面，让卡住的进程放弃 I/O |
| 后台声音 | 回桌面后申请 `AUDIOFOCUS_GAIN`；2.5 秒后若 `isMusicActive()` 仍为真，借一次原厂桌面触发固件清场，1.2 秒后拉回 |

## 安装

```bash
adb install -r dist/hitv-desktop-guard-4.3.1.apk
```

装好后：

1. 打开「急救」，确认「目标桌面」格子指的是你要用的桌面（三方桌面自动排在前面）。
2. 进「无障碍设置」把「守护」打开。
3. 用遥控按一次 HOME 验证，应当直接落在目标桌面。
4. 在目标桌面里把它自带的守护、自启动关掉，两个守护会抢 HOME。

语音唤出按**包名**索引，不是按显示名。`com.doubao.rescue` 被语音索引收录后，喊「打开急救」才有效；卸载重装（尤其换了签名）之后要重新装一遍让它重新入库。

## 界面

一屏网格，遥控器方向键 + OK 操作：

![主界面](docs/screenshot-ui.png)

- 主功能九格：无障碍服务、启动延迟、守护模式（常驻 / 仅开机一次）、无障碍设置、系统设置（原厂）、原生设置（AOSP）、急救开关、卡死自修、开关 ADB
- 右侧竖排：系统里所有注册了 HOME 的桌面。浅绿=当前目标、淡红=其它；进程活着的三方桌面下方标「● 运行中」，原厂桌面灰化不可选
- 左侧：运行状态（守护绑定、按键过滤、心跳、看门狗）＋操作日志（只读，最多 10 行，时间只到分钟，无障碍/急救/自修这类重点条目会标色）
- 底部：当前 IP、内存、存储占用

第一次装好后要走一次系统「无障碍」设置，把「守护」打开（这个页面在盒子上是遥控操作的，别用 `settings put` 直接写，绑定不会生效）：

![无障碍设置](docs/screenshot-accessibility.png)

## 诊断

盒子 IP `192.168.3.10:5555`。

| 目的 | 命令 |
| --- | --- |
| 当前前台 | `adb shell "dumpsys window windows \| grep -m1 mCurrentFocus"` |
| 守护是否绑定 | `adb shell "dumpsys accessibility \| grep -c label=守护"`（正常为 1） |
| 运行日志 | `adb logcat -d -v time -s DoubaoGuard:*` |
| 音频焦点 | `adb shell "dumpsys audio"` 找 `pack: com.doubao.rescue` |
| 固件清理痕迹 | `adb logcat -d \| grep "kill no need app"` |
| 手动清后台 | `adb shell "am broadcast -a com.doubao.rescue.CLEAN"` |

`adb shell input keyevent 3` 注入的 HOME 不会触发按键过滤，也不能验证 HOME 行为，必须用真遥控器。

## 已知限制

- **只能关桌面进程，不能杀任意应用**：`killBackgroundProcesses` 对三方桌面（HaloTV / Aerial）实测有效，切换目标桌面后会把它以外的桌面关掉；但对普通应用和原厂桌面无效，`am kill` 同效，`forceStopPackage` 需要 `FORCE_STOP_PACKAGES`（`pm grant` 报 `not a changeable permission type`）。
- **原厂桌面会 I/O 卡死**：1 GB 级内存跑 cocos2d 桌面，重新加载资源时可能卡进 D 状态。原厂桌面进前台次数越少越安全。
- **按键过滤时灵时不灵**：真按 HOME 偶尔走不到过滤分支，这时靠广播补拉和看门狗兜底，表现为跳一下原厂再回来。
- **默认桌面改不了**：`pm set-home-activity` 在 5.1 不存在，`pm disable-user` 系统包被 SecurityException 拒绝。

更详细的机制、参数和排障见 [`docs/使用与维护文档.md`](docs/使用与维护文档.md)。

## 更新日志

**4.3.1**

- 目标桌面选择改为「按进程是否存活」判断：进急救时判定一次、3 秒后再补一次，第三方桌面进程活着就在右侧标「● 运行中」，原厂桌面不再打标记
- 进程判定用三条来源取并集（进程表、任务栈、直接扫 `/proc/<pid>/cmdline`），并把握手失败的 `targetSdk` 从 22 降到 19，解决 5.1 上只能看到自己进程的问题
- 切换桌面统一收尾：拉起/切前台目标桌面后 2.5 秒，把其它三方桌面进程关掉（原厂和自己不动），逐条写日志「关掉桌面 X」
- 点了一个已经在跑的当前桌面不再弹确认框，直接提示「正在运行，当前桌面就是它」
- 确认框改为自绘 Dialog，按钮有明确焦点样式，默认焦点在「切换」上
- 自动选目标桌面的规则重写：优先沿用上次手动选的桌面，其次唯一三方，再按稳定白名单，不再取「最近安装」
- 桌面栏去掉「设置」这类非桌面应用；原厂桌面保留占位但灰化不可点
- 待机优化：灭屏且无音频时停掉 1 秒轮询与各动作，亮屏恢复；灭屏保命闹钟放 10 分钟续命
- 左列运行状态精简为四行（守护绑定、按键过滤、心跳进度条、看门狗四点），刷新频率降到 1.5 秒
- 操作日志时间只到分钟、与正文拉开间距，只给无障碍/急救/自修/重绑这类重点条目上色
- 版本号 4.3.1，APK 约 148 KB

**4.3**

- 首个公开版本：开机自启、HOME 拦截、看门狗自愈、卡死自修、后台声音压制

## 构建

不依赖 Gradle，直接 aapt2 + ecj + d8 出包，再自签 V1 签名。三条命令就能复现：

```bash
bash build/fetch-tools.sh     # 首次拉依赖到 .tools/，约 126 MB
bash build/build.sh           # 出包
python3 build/sign.py .work/app.apk dist/hitv-desktop-guard-signed.apk
```

`fetch-tools.sh` 会下载：

| 文件 | 来源 |
| --- | --- |
| `aapt2`、`d8.jar` | Android build-tools r34（Google 官方 zip） |
| `ecj.jar` | Maven `org.eclipse.jdt:ecj:3.33.0` |
| `a22.jar` | Robolectric `android-all:5.1.1_r9`，编译期 classpath |
| `resjar.jar` | Robolectric `android-all-instrumented:5.1.1_r9`，带 `resources.arsc`，`aapt2 link` 的 `-I` 必须指向它 |

已有 Android SDK 或自己的工具链时，把文件丢进 `.tools/`（或用 `TOOLS=/path`）跳过下载也行。

签名密钥放在 `keys/`，首次运行自动生成，**不要提交到仓库**，也不要换：换密钥会导致覆盖安装失败，无障碍授权和语音入口一起丢。

## 目录

```
app/      AndroidManifest.xml、java/com/doubao/rescue/*.java、res/
build/    fetch-tools.sh（拉依赖）、build.sh（aapt2+ecj+d8）、sign.py（V1 自签）
docs/     使用与维护文档、界面截图
dist/     预编译 APK
```

## 免责声明

只在自己拥有的设备上使用。它依赖无障碍服务拦截 HOME 键，属于系统层面的 hack；刷机、改系统设置都有变砖和丢保修的风险，操作前先确认能恢复出厂。作者不对任何设备损坏负责。

## License

MIT

# INDEX — 隐雾 Mist 项目总索引（换 Agent / 换工具先读这一页）

> 目标：任何一个 AI 或协作者，只看这一页就知道「这是什么、东西在哪、怎么一条命令跑完构建与真机验证」。

## 1. 30 秒上手

| 想做什么 | 命令（在项目根目录执行） |
|---|---|
| 检查真机/工具链/驱动占用 | `python module/dev.py check` |
| **一条命令跑完：构建 → 安装 → 启动宿主 → 唤出面板 → 跑冒烟 flow → 日志/崩溃断言** | `python module/dev.py run red_panel_smoke --build --install` |
| 跑全部 flow | `python module/dev.py run all --install` |
| 边改代码边自动验证（保存即构建+装机+跑 flow） | `python module/dev.py watch red_panel_smoke` |
| 看宿主运行日志 / 崩溃日志尾部 | `python module/dev.py logs -n 60` |
| 只构建 APK | `python module/build.py` → `out/Mist-<版本>.apk` |

失败时证据自动落在 `_tmp/evidence/<时间>_<flow>_tryN/`（`screen.png`、`hierarchy.csv`、`maestro.log`、`host_log_new.txt`、`crash_new.txt`），平时**不需要截图**。

## 2. 目录地图

| 路径 | 作用 |
|---|---|
| `module/dev.py` | 真机自动化编排（构建/安装/启动/长按唤出/跑 flow/日志断言/取证，纯标准库） |
| `module/flows/*.yaml` | Maestro flow（语义定位 + 断言；不截图） |
| `module/flows/checks.json` | 每个 flow 的运行日志断言（require / forbid / crash） |
| `module/src/com/aloi/mist/` | 模块全部 Java 源码（包名 `com.aloi.mist`） |
| `module/build.py` | 免 Gradle 构建（aapt2/javac/d8/zipalign/apksigner） |
| `module/AndroidManifest.xml`、`res/`、`assets/`、`meta/` | 模块清单、图标、熄屏守护脚本、LSPosed 元数据 |
| `out/` | 历史与最新 APK（`Mist-<版本>.apk`，勿删） |
| `_tools/` | 构建工具链（aapt2、android.jar、libxposed api.jar、jadx 等，**勿删勿移**） |
| `docs/INDEX.md` | 本页（项目总索引） |
| `docs/AUTOMATION.md` | **自动化手册**：架构、锚点规范、新增 flow、踩坑 |
| `docs/CHANGELOG.md`、`docs/screenshots/` | 完整更新日志与截图 |
| `HANDOVER.md` | 交接手册（宿主混淆锚点、雷区、待办） |
| `AGENTS.md` | 目录/临时文件/git 约定 |
| `_tmp/` | 临时产物区：`evidence/`（失败取证）、`img/`、`log/`、`xml/`、`rev/` |
| `_apk_real/` | 宿主参考 APK（逆向用） |

## 3. 本机环境（已装好，换会话直接用）

| 项 | 值 |
|---|---|
| 设备 | 小米 15 `1f646cac`（24129PN74C，Android 17 / HyperOS 4，KernelSU + LSPosed） |
| ADB | `D:\platform-tools\adb.exe`（**不要加 `-P`**；设备路径命令加 `MSYS_NO_PATHCONV=1`） |
| JDK | `C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot` |
| Maestro CLI | `E:\maestro\bin\maestro.bat`（2.14.0；已按用户要求装在 **E 盘**） |
| Maestro helper APK | 设备上已装 `dev.mobile.maestro` / `dev.mobile.maestro.test`（来自 `E:\maestro\vendor\`，root 预装） |
| 签名 keystore | `C:\Users\Iss.WR\.workbuddy\keys\rgmod.jks`（alias `rgmod`，密码 `android`） |
| 模块包名 / 宿主 | `com.aloi.mist` / 红果 `com.phoenix.read`（其余见 `Hosts.java`） |

环境变量覆盖：`RG_ADB`、`RG_MAESTRO`、`RG_JAVA_HOME`、`RG_UDID`、`RG_MAESTRO_VENDOR`。缺失的 helper APK 会在 `dev.py run` 的 preflight 里从 `E:\maestro\vendor\` 自动 root 重装。

## 4. 自动化怎么工作（为什么不用截图）

```
dev.py
 ├─ preflight : 清 UiAutomation 冲突（残留 Maestro 驱动 / 节点抓取进程）、补装 helper
 ├─ build/install : module/build.py → adb push → su -c pm install -r -t（MIUI 禁 adb install）
 ├─ launch    : 点亮屏幕 → force-stop 宿主 → monkey 冷启动 → 等日志出现 wm@MainFragmentActivity
 ├─ open panel: adb shell input swipe 长按底部「首页」格中心 → 等日志 panel: shown
 ├─ maestro test flows/<name>.yaml --no-reinstall-driver
 └─ assert    : 读宿主新增日志（rgtools_log.txt）+ 崩溃文件增量（checks.json 正则）
              失败才截图 + 拖界面树 + 存日志到 _tmp/evidence/
```

- **页面定位**：模块自己给控件加了稳定 `contentDescription` 锚点（`mist.row.<key>`、`mist.sw.<开关名>`、`mist.fold.<标题>`、`mist.act.<标题>`、`mist.quick.<标题>`、`mist.btn.pick/scan/add`、`mist.back`、`mist.close`），Maestro 用这些语义锚点或可见文案点按/断言。
- **Maestro 只做点击与断言**；launch / 长按唤出 / 滑动由 `dev.py` 用 `adb shell input` 注入（原因见下）。

### 必须知道的 4 个坑（已绕过，别踩回去）

1. **MIUI 拦 `adb install`**（`INSTALL_FAILED_USER_RESTRICTED`）：更新模块走 `push /data/local/tmp` + `su -c 'pm install -r -t'`；跑 Maestro 必须带 `--no-reinstall-driver`，否则它会先卸载 helper 再 adb 安装直接失败。
2. **HyperOS 的 UiAutomation 只能一个所有者**：`dumpsys accessibility` 里 `Ui Automation` 已被占用时 Maestro 驱动起不来（`UiAutomationService already registered` / `Device server died`）。常见占用者：残留的 `dev.mobile.maestro` 驱动进程，或 root 节点抓取进程（如 `com.leaf.hyperdragshare.codex` 的 `RootNodeCaptureMain`）。`dev.py` preflight 会自动结束它们。
3. **Maestro 2.14 的 `longPressOn/swipe/launchApp` 走 dadb shell 的 `input` 会卡死**（按钮本身已生效，但命令永不返回）。所以 flow 里**不要写** `launchApp`、`longPressOn`、`swipe`、`scroll`、`back`；宿主启动和长按唤出交给 `dev.py`。`tapOn`（gRPC）和 `assertVisible/assertNotVisible`、`extendedWaitUntil` 正常。
4. **不要用顶部中央长按**：会触发宿主顶部文本选词浮条「编辑所选文本」；统一用底部「首页」格中心 `(0.18w, 0.955h)` 长按。
5. **确保屏幕点亮、别在投屏里点手机**：熄屏时手势无效且界面树读取会挂；跑 flow 时其他人在投屏里操作会切走前台导致误报（dev.py 会检测前台并重试，但仍会浪费重试次数）。

## 5. Flow 清单

| flow | 覆盖内容 |
|---|---|
| `red_panel_smoke` | 面板首屏 → 界面显示页（两个开关锚点）→ 返回 → 关闭 + 日志/崩溃断言 |
| `red_panel_tour` | 组件显隐页操作行（点选/扫描/手动添加）→ 广告拦截页三开关 → 返回关闭 |
| `mist_app_smoke` | 模块 App 主页：6 个宿主卡片与设备与版本 |

新增 flow 的步骤、锚点命名规范、`checks.json` 写法见 [AUTOMATION.md](AUTOMATION.md)。

## 6. 文档关系

- 改代码/加 hook/查宿主混淆锚点 → 先读 [HANDOVER.md](../HANDOVER.md)
- 写/改自动化 flow、排查自动化故障 → [AUTOMATION.md](AUTOMATION.md)
- 目录规范与临时文件规则 → [AGENTS.md](../AGENTS.md)
- 功能与版本说明 → [README.md](../README.md) / [CHANGELOG.md](CHANGELOG.md)

# AUTOMATION — 隐雾真机自动化手册

> 入口：`python module/dev.py ...`；总索引见 [INDEX.md](INDEX.md)。

## 1. 组成

| 文件 | 职责 |
|---|---|
| `module/dev.py` | 编排：preflight → build → install → launch → 长按唤面板 → `maestro test` → 日志/崩溃断言 → 失败取证 |
| `module/flows/*.yaml` | Maestro flow：语义点击 + 断言（**不含启动、长按、滑动、截图**） |
| `module/flows/checks.json` | flow 失败/成功的日志正则断言 |
| `_tmp/evidence/` | 失败时自动落盘：`screen.png`、`hierarchy.csv`、`maestro.log`、`host_log_new.txt`、`crash_new.txt`（2 天后自动清理） |

`dev.py` 只依赖 Python 标准库。可用环境变量：`RG_ADB` / `RG_MAESTRO` / `RG_JAVA_HOME` / `RG_UDID` / `RG_MAESTRO_VENDOR`。

## 2. 命令

```bash
python module/dev.py check                              # 环境体检（只读）
python module/dev.py run red_panel_smoke                # 跑单个 flow（默认失败重试 1 次）
python module/dev.py run red_panel_smoke --build --install
python module/dev.py run all --install                  # 跑 flows/ 下全部 yaml
python module/dev.py run red_panel_smoke --no-panel     # 不自动长按唤出面板
python module/dev.py watch red_panel_smoke              # 监听源码/flows 改动 → 构建→安装→跑
python module/dev.py logs -n 60                         # 宿主日志 + 崩溃文件尾部
```

- `--retries N`：失败后重跑次数（默认 1，卡死时自动 `force-stop dev.mobile.maestro` 再重来）。
- `--timeout S`：单次 `maestro test` 超时（默认 150s）。
- 退出码：0 全过；1 flow 失败；2 环境/设备/占用失败；3 构建失败；4 安装失败。

## 3. flow 协议（必读）

### 3.1 宿主 flow（`appId: com.phoenix.read`）

`dev.py` 会依次：点亮屏幕 → force-stop 宿主 → monkey 冷启动 → 等模块日志出现 `wm@MainFragmentActivity` → 长按底部「首页」格中心 → 等日志 `panel: shown` → 才执行 flow。因此 flow **第一条命令直接断言面板**：

```yaml
appId: com.phoenix.read
name: xxx
---
- assertVisible: "宿主精简 · 模糊块 · 多平台适配"
- tapOn:
    text: "mist.row.display"
    waitToSettleTimeoutMs: 500
- assertVisible: "mist.sw.隐藏系统状态栏"
```

### 3.2 模块 App flow（`appId: com.aloi.mist`）

`dev.py` 会 `am force-stop com.aloi.mist` 后 `am start -n com.aloi.mist/com.aloi.mist.MainActivity`，flow 直接断言页面文案。

### 3.3 允许 / 禁止的命令

| 允许 | 禁止（HyperOS 上会卡死） |
|---|---|
| `assertVisible` / `assertNotVisible` / `extendedWaitUntil` | `launchApp` / `stopApp` |
| `tapOn`（text / 锚点，建议带 `waitToSettleTimeoutMs: 500`） | `longPressOn` |
| | `swipe` / `scroll` / `scrollUntilVisible` |
| | `back` / `pressKey`（用 `mist.back` / `mist.close` 锚点） |
| | `inputText`（涉及 shell `input`，未验证） |

> 原因：Maestro 2.14 的 `launchApp/stopApp/longPressOn/swipe` 走 dadb shell 的 `input` 命令，在 HyperOS 上命令已执行但永不返回。`tapOn` 走驱动 gRPC，正常。

### 3.4 锚点命名规范（`SettingsPanel.java`）

| 前缀 | 挂在哪个 View | 示例 |
|---|---|---|
| `mist.row.<key>` | 一级入口行（`entryRow`） | `mist.row.display` / `mist.row.slots` / `mist.row.ads` / `mist.row.play` / `mist.row.speed` |
| `mist.sw.<开关文案>` | 开关本体（`switchRow` 里的 Switch） | `mist.sw.隐藏系统状态栏` / `mist.sw.拦截全部广告位` |
| `mist.fold.<标题>` | 折叠行整条 header（`foldRow`） | `mist.fold.<折叠标题>` |
| `mist.act.<标题>` | 操作行（`actionRow`） | `mist.act.<动作标题>` |
| `mist.quick.<标题>` | 直显值行（`quickRow`） | `mist.quick.默认启动页` |
| `mist.btn.pick` / `mist.btn.scan` / `mist.btn.add` | 组件显隐页固定操作行三个按钮 | — |
| `mist.back` / `mist.close` | 顶栏返回 / 关闭 | — |

新增可交互控件时同步加 `contentDescription`（勿用 `setId`，会牵运营资源）。
另：日志锚点 `panel: shown` / `panel: dismissed` 由 `SettingsPanel.show()` / `onDismiss` 写入 `rgtools_log.txt`，**不要删**（`dev.py` 依赖它判面板就绪）。

### 3.5 `checks.json`

```json
{
  "flow名（yaml 文件名去后缀）": {
    "require": ["正则数组，必须命中（对本次运行期间宿主新增日志）"],
    "forbid":  ["正则数组，命中即失败"],
    "crash": true
  }
}
```
- 日志源：`/sdcard/Android/data/com.phoenix.read/files/rgtools_log.txt`（root 读增量）。
- 崩溃源：同目录 `rgtools_crash.txt`（`crash: true` 时有新增内容即失败；仅对宿主 flow 生效）。
- 模块 App flow 只判 Maestro 结果，不读宿主日志。

## 4. 失败排查

1. 看 `_tmp/evidence/<ts>_<flow>_tryN/`：
   - `screen.png`：失败瞬间屏幕（唯一需要看图的场合）
   - `hierarchy.csv`：Maestro 看到的界面树（compact CSV，UTF-8），确认锚点/文案是否存在
   - `maestro.log`：CLI 输出（可能含失败断言步骤）
   - `host_log_new.txt`：本次运行期间宿主新日志
   - `crash_new.txt`：崩溃新增（若有）
2. 常见报错：

| 现象 | 原因 / 处理 |
|---|---|
| `UiAutomationService already registered` / `Device server died` | UiAutomation 被占：先 `am force-stop dev.mobile.maestro`；再查 `ps -A -o PID,NAME \| grep app_process` 与 `dumpsys accessibility \| grep -c 'Ui Automation'`，结束非 scrcpy 的持有者（如 `RootNodeCaptureMain`） |
| 断言 `is visible` 一直挂到超时 | 多为熄屏 / 面板没打开 / 前台被切走。先 `python module/dev.py check`，并确认没人同时在投屏里点手机 |
| `[panel] 警告: 长按底部「首页」未检测到面板出现` | 看 `host_log_new.txt` 是否有 `wm@MainFragmentActivity`；宿主未到首页或屏幕没亮。重试一次通常恢复 |
| `日志缺少必需模式: alpha audit...` | 宿主不在前台/日志没增量：多半前一步没跑起来；看证据 `host_log_new.txt` |
| 构建失败 | 直接 `python module/build.py` 看 javac 报错；无需设备 |
| `WARNING: ... not protected by signature` | LSPosed 模块元数据签名警告，忽略 |

3. 手动复现（调试用）：

```bash
# 设备/ADB
D:/platform-tools/adb.exe devices
# 宿主日志（路径涉及 /sdcard 时 git bash 必须加 MSYS_NO_PATHCONV=1）
MSYS_NO_PATHCONV=1 D:/platform-tools/adb.exe shell "su -c 'tail -c 1500 /sdcard/Android/data/com.phoenix.read/files/rgtools_log.txt'"
# 单独跑一条 flow（需先自行启动宿主/打开面板；正常请用 dev.py run）
E:/maestro/bin/maestro.bat --udid 1f646cac test module/flows/red_panel_smoke.yaml --no-reinstall-driver --no-ansi
```

## 5. 安装 / 重装 Maestro（换机或清理后）

1. CLI：下载 `https://github.com/mobile-dev-inc/maestro/releases/download/cli-2.14.0/maestro.zip` 解压到 `E:\maestro`（本机已装）。
2. helper APK 备份在 `E:\maestro\vendor\`：
   - `maestro-app.apk` → 包名 `dev.mobile.maestro`
   - `maestro-server.apk` → 包名 `dev.mobile.maestro.test`
3. 设备上用 root 预装（MIUI 不允许 adb install）：
   ```bash
   adb push E:/maestro/vendor/maestro-app.apk /data/local/tmp/maestro-app.apk
   MSYS_NO_PATHCONV=1 adb shell "su -c 'pm install -r -t /data/local/tmp/maestro-app.apk'"
   adb push E:/maestro/vendor/maestro-server.apk /data/local/tmp/maestro-server.apk
   MSYS_NO_PATHCONV=1 adb shell "su -c 'pm install -r -t /data/local/tmp/maestro-server.apk'"
   ```
4. 运行前清掉别的 UiAutomation 占用（见 §4）；`dev.py run` 的 preflight 也会自动做并补装缺失 helper。

## 6. 扩展建议 / 当前边界

- `dev.py` 目前只对**红果宿主（com.phoenix.read）**做启动+面板+日志断言；番茄/畅听/云游戏的面板 hook 尚未纳入，扩展时在 `launch_host`/`flow_app_id` 按 `appId` 加分支即可（面板入口与日志路径按宿主各自处理）。
- 模块 App 目前只覆盖主页冒烟；功能页/关于页可再加 flow。
- 需要滚动到屏外的控件时，先在 `dev.py` 加一个 `adb shell input swipe` 滚动辅助（或支持 flow 级 setup 命令），不要直接在 flow 里写 `scroll`。
- 写盘编码坑：bash 工具控制台按 GBK 显示 Maestro 输出，重定向日志里中文可能乱码；用 UTF-8 文件或以 Python 读 `errors='replace'` 处理即可，不要据此判 flow 失败。

# HANDOVER.md — 接手须知

> 给下一个接手的 AI/人。**先读本文件，再动代码。**
> 功能清单与近期变更看 `README.md`，完整历史看 `docs/CHANGELOG.md`，环境与自动化命令看 `docs/INDEX.md`。本文件只讲「怎么接手、哪里有雷」。

---

## 0. 三十秒版本

| 项 | 事实 |
|---|---|
| 项目 | **隐雾 Mist**（包名 `com.aloi.mist`）· 红果免费短剧 / 番茄小说 / 番茄畅听 / 网易云游戏的 **LSPosed 界面精简模块** |
| 形态 | 纯 Java，约 30 个类，**无 Gradle**，界面全部代码构建（无 layout XML） |
| 构建 | `python module/build.py` → `out/Mist-<版本>.apk`（`VERSION_CODE` 自动取构建日期 `YYYYMMDD`） |
| 改动风险最高 | `UiController.java` / `SettingsPanel.java` / `Config.java` / `PickerOverlay.java` |
| 三条最危险的事实 | ①`HookBuilder.setId` 一出现会让**所有** hook 静默失效 ②点选隐藏选中大范围容器会让宿主黑屏甚至进不去，只能靠模块 App「功能 → 逐应用重置」自救 ③红果 7.4 起视频容器锚点 `id=i62` 被复用成设置行标题（v3.61 已改为「先校验 id 命中，再按画面兜底」） |
| 当前状态 | **3.96 / versionCode=构建日期 YYYYMMDD（20261221），单一源码线**；v3.96 修复红果热启动开屏（`AdBlock.hookHotSplash`：直拦 `NsAdImpl.openOpeningScreenAdActivity` + `OpeningScreenADActivity` 三个 `show*View` + `BrandTopViewDisplayStrategy.c`，受「拦截开屏广告」开关控制；`POSITION_FILTER_IMPLS` 改为全部尝试 hook）、竖屏定时托盘去重与自定义输入框圆角、模块 App 黑白灰极简重做、README 精简并附 5 张截图；v3.75~v3.96 各版明细见 `docs/CHANGELOG.md` |

---

## 0. v3.62 变更速查（读代码前先看这一节）

**删掉的**
- `GrayPanel` / `GrayHook` / `GrayNames` / `GrayConfig`（1,499 行，零外部引用）
- `ModuleState`（81 行，零外部引用）
- 横屏三击打开评论区（`landscapeGesture` / `dt_land` 配置键 / 面板开关 / `needSwallow` 的吞点击路径）
- `isDimmingActive()`（"压暗生效就每轮全量"的旧兜底，已被可见性事件取代）

**新增的**
- `UiController.onViewVisibilityChanged`：`RGModule.hookViewVisibility()` 挂 `View.setVisibility`，
  这是"已有视图变可见"的唯一信号。过滤两道：已布局（宽高>0）+ 落在浮层根子树内
- 每帧可见性校准（`enforceTreeAlpha` 第二段）：只对带 `TAG_WEHID` 的隐藏项，
  对抗宿主把控件改回 VISIBLE（实测 436 次/分）
- 四套自检日志：`alpha audit`（合成透明度）、`id xcheck`（整型 vs 字符串匹配）、
  `wm@页面名`（备案号节点真实状态）、`cs-right`（右侧栏解析个数）、`perf 60s`（含 visBumps/logDrop/treeAlpha）

**性能基线（红果 7.4.7.32 播放页，全局 15%）**
- 全量重扫 50~89 → 13~26 次/分；扫描节点 282k → 90~104k/分
- 单次应用 7.5ms → 2~3ms（id 规则整数化）
- 主线程日志 I/O 峰值 64 次/秒 → 0（后台单写线程）

**改代码时最容易踩的**
- 全量路径**必须重新** `collectOverlayRoot`，不能用缓存（多页预加载会让缓存指向上一集实例）
- 「每条分支只压一层」：`applyTreeAlpha` 遇到目标层即停，`dropNestedDimTargets` 摘掉内层目标
- 判据类函数（`rightColumnHidden` / `collectTitleRows`）不要写死旧类名或只看单项 alpha，
  必须与 `SLOT_RULES` 和全局透明度保持一致 —— 这次的三个 bug 都是"判据与实际不匹配"

---

## 1. 交接物清单

| 路径 | 内容 | 入库 |
|---|---|---|
| `module/src/com/aloi/mist/` | 全部源码（唯一改代码的地方） | ✅ |
| `module/build.py` | 构建脚本（`VERSION_CODE`/`VERSION_NAME` 在第 37-38 行） | ✅ |
| `module/meta/META-INF/xposed/scope.list` | 6 个宿主包名（红果 / 红果GP / 番茄小说 / 番茄GP / 番茄畅听 / 网易云游戏） | ✅ |
| `module/meta/META-INF/xposed/module.prop` | `minApiVersion=100 targetApiVersion=101 staticScope=true` | ✅ |
| `module/res` `module/assets` | 图标、字符串资源、熄屏守护脚本 | ✅ |
| `module/dev.py` `module/flows/` | 真机自动化编排与 Maestro flow（见 `docs/AUTOMATION.md`） | ✅ |
| `docs/` | 总索引（`INDEX.md`）/ 自动化手册 / 完整更新日志 / 截图 | ✅ |
| `_tools/` | aapt2 / d8 / zipalign / apksigner / jadx / android.jar / libxposed classes.jar | ❌ gitignore，**删了构建就废** |
| `out/` | 历史 APK（2.75→3.96），**勿清理**；`ReadGuo-3.20-番茄适配.apk` 是已废弃的混合包 | ❌ |
| `.workbuddy/memory/` | 逐日工作日志（**最有价值的隐性知识**，11-20/11-21 两篇必读） | ❌ |
| 签名密钥 | `C:\Users\Iss.WR\.workbuddy\keys\rgmod.jks`，pass `android`，alias `rgmod` | ❌ 仓库外 |
| GitHub | `https://github.com/staciepomar-spec/ReadGuo`（`origin`，分支 `main`） | — |
| Gitee | `https://gitee.com/allray/ReadGuo`（镜像，已公开，分支 `master`） | — |

**不在仓库里、必须问用户要的**：GitHub token（发版用，见 §11）、宿主 APK 样本、番茄/畅听安装包。

---

## 2. 环境（实测快照 2026-12-22）

| 项 | 值 |
|---|---|
| 设备 | 在线：Xiaomi 15 序列号 `1f646cac`（Android 17 / HyperOS，KernelSU + LSPosed） |
| 宿主 | `com.phoenix.read` **7.4.7.32**；`com.dragon.read` **7.4.5.32**；`com.xs.fm` **6.7.8.32**；Play 版红果/番茄 **7.4.3.32**；`com.netease.android.cloudgame` **2.9.6** |
| 设备上模块 | `com.aloi.mist`（隐雾 Mist）**versionName 3.96 / versionCode 20261221**；旧包 `com.wodi.redguotools` 建议卸载；包名变化后需在 LSPosed 中重新启用隐雾并勾选作用域；网易云游戏 `com.netease.android.cloudgame` 需同时在 LSPosed 作用域中（测试机已通过修改 `/data/adb/lspd/config/modules_config.db` 加入并重启生效） |
| 验证状态 | 红果 **7.3.9.32 与 7.4.7.32 均已实机回归**（v3.61/v3.62）。7.4.7.32 实测：`landing applied tab 7 via p2/2`、槽位 right/plbar/plprogress/plheader/plbottom/plhot/pldanmaku/feedfull/top/feedrec 全 HIT、`press speed 2.0 -> 2.5 (来源:长按)`、`resolution 720p -> 1080p`、`sleep-timer ok ix4.l`、`alpha audit: global=60 targets=23 bad=0`、`alpha: root id=i3y/i3x/i5d`；番茄小说、畅听部分功能待回归 |
| 第 2 台真机 | Lenovo TB-9707F / Android 15（红果 7.3.6.32，未常连） |
| JDK | `C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot` |
| build-tools | `_tools/sdk_tmp_bt/android-16`；platform jar `_tools/sdk_tmp_pf/android-35/android.jar`；libxposed `_tools/aar_x/classes.jar` |
| adb | `D:/platform-tools/adb.exe`，**不要加 `-P`**（本机投屏软件占着 5037，加 -P 会永远拿不到设备） |

⚠️ README「已验证环境」表现已同时列出 7.4.7.32 与 7.3.9.32。改代码前先确认设备当前宿主版本 —— 两版差异（v3.61 已做到按签名/来源兼容）：
- 切 tab 入口：7.3.x 是 `u2`，7.4.7.32 是 `p2`（内部转 `q2` 6 参）
- 倍速长按判据：7.3.x 靠混淆栈帧（`e55.l`/`bs4.c`），7.4.7.32 靠 `PlaybackSpeedChangeSource.LONG_PRESS`
- 视频容器锚点：7.4.7.32 的 `id=i62` 被复用成设置行标题 TextView，必须走画面兜底
- 播放设置弹层：7.4 起 Compose 实现（KMP MorePanel）。v3.66 起竖屏不再浮胶囊，改由 `MorePanelInject` hook 宿主外部项提供者 `a75.c`：在 `d(uh5.m)` 返回列表追加 `sh5.b$a` 两项（slot=OPTIONS，位于「画幅设置」之后），由宿主 Compose 自己渲染成原生行「ReadGuo 设置 / 定时关闭」，点击经 `a75.c.b(sh5.a)` 回调后宿主关闭面板，模块延迟 220ms 打开设置面板 / 定时拨盘。横屏「更多」面板仍是经典 View 的 Dialog（全屏透明 + END 重力 + 标题「更多」），v3.63 起只在右上角浮定时一枚（用户明确要求横屏不加设置入口）
- 「我的」页金刚位：7.4 是 KMP Compose 页，旧 AB hook（`eggplant_my_tab_game_center.enable`）只管游戏中心且不影响 7.4 金刚位；v3.67 起 `MineTab` 额外 hook 列表构造器 `com.dragon.read.kmp.mine.page.data.m.a(...)`（7 参返回 `List`），按 `Config.mineJgMask` 位掩码（位号=JgZoneItemId.value，bit1 借给「更多功能」卡）过滤 `g96.i$b` / `g96.i$c`，Banner 等其它节点保留。配置键 `mine_jg_hide`（默认 `0x7005f` 全隐藏），旧 `hide_game_center` 读取时迁移；面板「净化 → 「我的」页金刚位」逐项开关，切走再进「我的」页或重启生效，日志 `mine: jg ... mask=...` 可核对实际条目 id
- 「更多」面板自定义隐藏：v3.68 起 `MorePanelFilter` hook `com.dragon.read.component.shortvideo.ssbiz.panel.more.a.c(uh5.m)` 返回的 `uh5.l`，按 `Config.morePanelHideItems`（位号=`MORE_PANEL_ITEM_KEYS` 下标，对应 `MoreItemKey.name()`）过滤 `b/c/d/e` 功能行，按 `Config.morePanelHiddenShares`（管道分隔 token，id 如 `wechat`/`moments`/`qq`/`copy_link`/`sys_share`）过滤 `a` 分享区的 `uh5.k$a.b` 渠道列表；重建 `uh5.l` 时保留原顺序，空分组直接丢弃，外部项（`external:rgtools.*`）不参与过滤。配置键 `more_hide_items`（默认 0 全显示）、`more_hide_shares`（默认空）；面板「净化 → 「更多」面板（长按 / ⋮）」两个折叠组逐项开关；日志 `morepanel: shares=[...] opt=[...] act=[...] mask=...` 可核对 7.4.7.32 实际条目（当前播放页 opt 含 `DISPLAY_SETTINGS`=画幅设置，act 含投屏/定时关闭/识图找同款/小窗播放/举报）
- 「我的」页右侧边栏自定义隐藏：v3.69 起 `MineSidebarFilter` hook `com.dragon.read.kmp.mine.sidebar.MineSidebarController.e()`（无参返回 `List<n>`），按 `n.a`（Integer cellType）对应 `MyTabCellType` 过滤，并缓存 Controller 实例；开关变化时 `SettingsPanel` 调 `MineSidebarFilter.refresh()` 反射执行 `controller.g()` 重算并推送 StateFlow，已打开/重开侧边栏即时生效。配置键 `mine_sidebar_hide`（位号=`MINE_SIDEBAR_IDS` 下标，默认 0 全显示），13 项顺序：添加好友 140 / 分享主页 146 / 设置 128 / 扫一扫 129 / 创作者中心 139 / 看剧偏好 130 / 我的下载 109 / 我的评论 135 / 我的钱包 124 / 我的公益 112 / 会员中心 114 / 未成年保护 144 / 用户反馈 113；底部个人信息/三方信息共享清单链接不在 `n` 模型中，不参与过滤；日志 `mine-sidebar: items=[...] mask=...`

---

## 3. 构建与安装

```bash
cd /d/CEBIANLAN/File/RedGuo
python module/build.py            # 约 40s，产出 out/Mist-<VERSION_NAME>.apk（VERSION_CODE=构建日期 YYYYMMDD）
```

构建链：`aapt2 link` → `javac`(source 8) → `d8`(走 argfile，勿改回命令行传参) → zip 塞 dex/assets/meta → `zipalign -p 4` → `apksigner`(v1+v2+v3)。签名密钥不存在时脚本会自动 `keytool` 生成。

**装到设备**（直装常被拦，走 su）：

```bash
export PATH="/usr/bin:/bin:$PATH"
A="D:/platform-tools/adb.exe"
MSYS_NO_PATHCONV=1 "$A" push out/Mist-3.96.apk /data/local/tmp/rg.apk
MSYS_NO_PATHCONV=1 "$A" shell "su -c 'pm install -r -t /data/local/tmp/rg.apk'"
MSYS_NO_PATHCONV=1 "$A" shell "monkey -p com.phoenix.read -c android.intent.category.LAUNCHER 1"
```

三个必踩的坑：

1. **版本号太低装不上**：设备上是 116，新包 `VERSION_CODE` 必须 ≥117 才能覆盖安装，否则 `INSTALL_FAILED_VERSION_DOWNGRADE`。降级只能先 `pm uninstall`（会丢 prefs，等于清配置）。发版前先确认设备当前的 versionCode。
2. **设备路径必须 `MSYS_NO_PATHCONV=1`**：否则 git bash 把 `/sdcard/...` 改写成 Windows 路径，命令**静默无效**（`rm -f` 不报错，最容易误判「已经删了」）。
3. **APK 字节数常不变**（对齐填充会吸收），别用文件大小判断是否重新打包 —— 验版看 dex 里的版本串。

---

## 4. 代码地图

### 入口与分流

`RGModule.onPackageReady()` 按包名四路分流，**互不共用**：

| 宿主 | 走的类 | 装了什么 |
|---|---|---|
| `com.phoenix.read` / `...oversea.gp`（红果） | `hookActivity` + `UiController` 等全套 | 状态栏 / 透明度 / 槽位 / 清单 / 播放器 / 去广告 / 暗色 / DPI / 定时 / 手势 / 面板 |
| `com.dragon.read`（番茄小说） | `Fanqie` + `FanqiePanel` + `FanqiePopup` + `ScanHide` | 底栏精简（返回 null 让宿主不创建）、启动浮层拦截、组件扫描隐藏 |
| `com.xs.fm`（番茄畅听 6.7.8） | `Ct` + `FanqiePanel` + `ScanHide` | 老架构 `AbsBottomTab`+`RadioGroup`，逻辑另写 |
| `com.netease.android.cloudgame`（网易云游戏 2.9.6） | `CloudGame` | 开屏广告重定向 / 广告 SDK 总闸 / 激励与嵌入广告失败回调 / 升级与自动弹窗拦截 / 首页、我的、直播、福利推广位与悬浮入口隐藏 / 被屏蔽 ViewStub 禁止 inflate |

### 文件职责

| 文件 | 行 | 职责 | 改它之前必须知道 |
|---|---|---|---|
| `UiController.java` | 3678 | 红果核心引擎：1.2 s 循环、槽位隐藏、透明度、手势、长按面板入口、扫描、日志/树导出 | 同组件多实例（ViewPager 预加载），判当前页只能用 `y∈[0,屏高)`；隐藏一律 INVISIBLE 保占位 |
| `SettingsPanel.java` | 2093 | 红果内设置面板（Dialog 卡片，92%×82%）；v3.70 一级为 iOS 分组列表（界面 / 播放 / 净化 / 交互与系统），二级页 10 个 | 返回键必须覆写 `Dialog.onBackPressed()`；固定操作行只在 `slots` 页显示（一级首页已隐藏）；新增二级页需同步 `renderGroup` 与 `groupTitleOf`；切换页面用 `sScroll.scrollTo(0,0)` 回顶 |
| `Config.java` | 811 | 全部配置读写，`rg_tools_cfg` SharedPreferences；`SLOT_RULES` 是组件显隐的锚点表 | 宿主进程与模块 App 共用；改默认值**不覆盖**设备已存值。锚点会随宿主版本变：7.4.7.32 实测 right=`id:hlg`、plbar=`id:j4t`、plprogress=`id:i97`（旧 id 全部保留做兼容），失效时用面板「扫描当前页面」重新取一条 |
| `Theme.java` / `MiUi.java` | 530/720 | 视觉层两套：宿主内面板 / 模块 App | 签名不同（`Theme.round()` ≠ `MiUi.round()`），别混用 |
| `Fanqie.java` / `Ct.java` | 458/668 | 番茄小说 / 畅听底栏精简 | 同一枚举值两边含义不同（番茄=书城，红果=剧场），策略不能共用；`FanqiePopup` 启动弹窗窗口 30s（v3.71），窗口外按内容签名拦更新弹窗与小组件引导（`promoHit`），日志 `rg_fq.txt`（番茄/畅听各自 files） |
| `CloudGame.java` | 1780+ | 网易云游戏广告/弹窗/推广位清理 + 深度精简 + 开关/会员解锁/长按入口（v3.86） | 宿主 2.9.6 混淆名锚点：`PluginAd.t0/r`、`api.ad.x` 的 `a4/x0/p/h1/l2`、`x8.d` 升级插件、`GuideService.N1`、三个推广 Presenter 的 `O/N/K`、`GameUIFragment.O/Z`、`MineBannerPresenter.G`、`LiveBannerPresenter.E`、`WelfareActivityPresenter.G/I`、`MineUIFragment.X`（会员到期提醒）；隐藏 View 同时压 1px 占位收掉 ConstraintLayout ratio 空白；v3.85 底栏过滤 hook `activity.j.e()/a(FragmentId)` 只返回 GAME/MINE（运行时字段名是短混淆名，**不能写死 jadx 的 f42466b**）；我的页隐藏 `pay_tab_view/mine_bottom_login_entry/download_manage/invite_friend/exchange` 等；自动签到在 MainActivity onCreate/onResume 后 1.8s 反射 `y5.a.g().n()` 判断登录、`d5.b.b("sign", u8.a)` 取服务、动态代理 `SimpleHttp.k/b` 先 `h5` 查当日记录再 `z0` 签到，成功后写 `b6.j.j0(AccountKey.SIGNED_TODAY,true)`；v3.86 所有判定都读 `Config.cg*` 开关；`TRACKED` 记录被隐藏 View 的原始可见性/宽高用于 `reapply` 恢复；本地会员解锁通过 `UserInfoResponse` 的 `@f1.c` 注解找 `vip`/`end_time`/`current_time`/`bluray`/`pc_bluray` 字段并合成 `UserInfoResponse$i`，toggle 关闭时还原；`MobileMenuQualityView.j` 在画质判断前补写 bluray=true 放行蓝光；`StartGameProcess.e` 拦截 msg37 绕过空 frame_tips 静默终止（转 `k(c0)` + `f(19, gameInfo, 0)`），msg11 错误 33101 且游戏码 `_gp` 结尾时反射 `b6.m.A(activity, 去掉_gp, "highspec_fallback", null)` 回落普通版；长按入口在 `Activity.dispatchTouchEvent` hook，仅 `MainActivity` 底部左半区 650ms 触发 `FanqiePanel.showCloudGame`；日志 `cloudgame: install ... vip=ok entry=ok` 与 `cloudgame: autosign ...`（宿主 files/rgtools_log.txt） |
| `FanqiePanel.java` | 900+ | 番茄+畅听共用面板（番茄长按「书城」，畅听长按「首页」左侧或顶部中央） | 与红果面板无共享代码；内容必须套 `ScrollView`，窗口固定 92%×82% |
| `ScanHide.java` | 371 | 番茄/畅听的组件扫描+隐藏引擎（900 ms 循环） | 已藏的 View 尺寸归零，**必须让 `sHidden.containsKey` 的继续参与匹配**，否则一闪一闪 |
| `PickerOverlay.java` | 832 | 悬浮球点选（红果/番茄/畅听都用） | 三重防吞触摸 `sTouching`/`sRootDown`/`insidePanel` 不可删 |
| `PlayerTweaks.java` | 528 | 播放器画质/倍速/暂停 | 速度上限 **3.0x**。v3.61：长按判据改用 `PlaybackSpeedChangeSource.LONG_PRESS`（挂 `v2.view.adapter.a#V2` 与 `d#a` 只读来源，改写仍在 `PlaybackParams.setSpeed`）。**实测 7.3.9.32 也有这个枚举，新判据在旧版同样生效**，日志 `press speed 2.0 -> 2.5 (来源:长按)`；装不上时才退回旧混淆栈帧 `isTemporarySpeed()` |
| `SleepTimer.java` | 480+ | 定时关闭 → 熄屏 + 播完本剧熄屏 | 熄屏只能 root：`input keyevent 26`，先查 `PowerManager.isInteractive()`；v3.93 优先用 `OfficialTimer` 控制器状态，归零标记优先官方同包 `.l`（`xn4.l`/`ix4.l`），播完本剧钩 `adapter.a#f5()`（GP）/`#i5()`（国内），`onSeriesFinished` 防重入 `sSeriesFired` |
| `OfficialTimer.java` | — | 反射宿主官方定时控制器（v3.93） | 候选 `ix4.i`/`xn4.i`/`yr4.i`/`vm4.i`；校验静态字段 `e` 为 `ScheduledStopPlayOptionType` 枚举、`g` 可 `onNext(Object)`、`d` 为 static long；`select(mode, seconds)` 发 `kotlin.Pair(enum, Long)` 到 `g`；`markerClassName()` = 控制器同包 + `.l` |
| `MistIcons.java` | — | Miuix 风格线性图标（v3.93 起，v3.94 扩充到 44 个） | 24 网格 / 1.75 描边 / 圆头圆角；常量 HOME=0..SEARCH=43；`view(Context,type,color,sizeDp)`、`bitmap(type,sizePx,color)`；匿名 View 的 `onDraw` 里必须写 `MistIcons.draw(...)`（否则解析成 `View.draw(Canvas)`） |
| `SheetEntry.java` 托盘部分 | — | 竖屏/横屏定时托盘与官方弹窗接管（v3.94） | `showPortraitTimerTray`（官方布局 + 自定义步进 + 两排预设 `PRESET_MINUTES`）；`tryHijackTimerDialog` 识别官方 `ScheduledStopPlaySelectedDialog`（decor 含「定时关闭/不开启/播完本剧」）后延迟 320ms 反射 `dismissNoAnim()` 再弹模块托盘（宿主 `dismiss()` 会被入场动画 `mIsAnimating` 拦掉） |
| `ConfigBackup.java` | — | 配置导出/导入（v3.92） | SAF `ACTION_CREATE_DOCUMENT`(0x4D49)/`ACTION_OPEN_DOCUMENT`(0x4D4A)，结果由 `RGModule.hookActivityResult()` 转交；导入 `clear+put+commit` 写回 `Config.prefs(a)` 并清 `rg_confirm_state` |
| `PadFullscreen.java` | — | 红果平板强制全屏（v3.91） | `e35.b.a`/`oc5.b.a` 恒 false、`enableActivityLandscape` 恒 false、`w95.d`/`n93.x`/`tk5.d`/`ig3.y` 的 `needFitPadScreen()` 恒 false、横屏页跳过 `e(Activity)`；GP 实测 `pad-fullscreen: ok hooks=6` |
| `AdBlock.java` | 329 | 广告总闸 + 四道闸门 | 别碰 `AttributionManager.hasHitAttribution()` |
| `NoUpdate.java` | 361 | 拦改版升级弹窗 | 判据是**内容签名**（hook `Dialog.show()` 后延迟一帧判文案），不是类名 |
| `Danmaku.java` | 239 | 强制显示弹幕 | 锚点用未混淆类 `com.dragon.read/video/danmaku/i#h()` |
| `DarkMode.java` / `DpiTweak.java` | 169/88 | 换肤 / 密度 | DPI 必须在 `onCreate` proceed **之前**改，改完必须 `recreate()` |
| `Hosts.java` | 127 | 5 个包名 + 运行环境快照 | **纯数据类**：`RGModule` 继承 `XposedModule`，在模块 App 进程引用会 `NoClassDefFoundError` |
| `SheetEntry.java` | 319 | 往播放设置弹层插「ReadGuo 设置」行 | ⚠️ 红果 7.4 起该弹层被重写成 Compose，**注入方式已失效**；7.3.9.32 仍可用 |
| `MainActivity.java` | 1900+ | 模块 App（主页 / 功能 / 关于三页） | 无设置页（v3.08 起唯一入口是宿主内面板）；功能页提供逐应用「重置」；`Palette` 只能在 `onCreate` 取 |
| `CrashGuard.java` | 132 | 崩溃取证（宿主+模块 App 双装） | 写 `rgtools_crash.txt`，**不吞异常** |
| `ModuleState.java` | 91 | 「模块是否激活」判定 | 只读日志 mtime（30 min 内=RUNNING），无 root 一律 UNKNOWN，禁止写死「已激活」 |
| `Names.java`(92) / `RootShell.java`(164) | — | 规则→中文名 / su 封装 | — |

---

## 5. 配置与日志（调试全靠这两处）

| 用途 | 位置 |
|---|---|
| 配置 | `/data/data/<宿主>/shared_prefs/rg_tools_cfg.xml`（红果/番茄/畅听**各自独立**） |
| 运行日志 | `/sdcard/Android/data/<宿主>/files/rgtools_log.txt` |
| 视图树 | 同目录 `rgtools_tree.txt`，长按底部「首页」→ 面板「输出日志」才会导出**完整**树（自动写的那份常只有启动首屏 137 节点） |
| 崩溃 | 同目录 `rgtools_crash.txt`；系统那份 `su -c 'cat /data/system/dropbox/data_app_crash@<ts>.txt'` |
| 用户可见导出 | `/sdcard/Documents/rgtools_log.txt`、`rgtools_tree.txt`（走 MediaStore，targetSdk 35 才落得下去） |

免 UI 改配置（调试提速）：

```bash
MSYS_NO_PATHCONV=1 adb shell "su -c 'cp /sdcard/xxx.xml /data/data/com.phoenix.read/shared_prefs/rg_tools_cfg.xml'"
# 然后强停重开 App；注意 shared_prefs 需同 uid 属主，必要时 chown
```

---

## 6. 产品线：已收敛为单一源码线

3.21 起只有一条线：`python module/build.py` → `out/Mist-<版本>.apk`，可复现构建；v3.75 起 `VERSION_CODE` 自动取构建日期 `YYYYMMDD`。

- 曾经的「补丁线」（第三方 APK + apktool 二次修改，versionCode 111）与「混合包」（`ReadGuo-3.20-番茄适配.apk`）**均已废弃**，不要再基于它们改。
- 两级折叠、编辑模式、撤销、逐应用重置等原补丁线功能，已全部用源码重写进 `SettingsPanel` / `PickerOverlay` / `EditGuard`。
- 发版只发源码构建产物；`out/` 里的旧混合包仅作历史留档。

---

## 7. 铁律（违反过，都出过线上问题）

1. **`HookBuilder.setId` 是 `@SinceApi(API_102)`**，模块 `minApiVersion=100` → 任何一处 setId 会让**该文件的 hook 全部静默失效**。现有代码里一个都不能有。
2. 隐藏一律 `INVISIBLE` 保占位（自定义清单除外，用 `GONE`）；判「真显示」用 `isShown()`，**不能看 tag**（切集复用实例、只改回 VISIBLE，tag 还在）。有效性只看实际 visibility。
3. 规则 `cls:` 后缀匹配要求长度 ≥4；`id:` **必须先全树统计出现次数**，多份就降级 `@文案`（四个顶栏标签共用 `id:cx`，用 id 会一藏一排）。点选走 `UiController.ruleForPicked()`，计数必须走全树（点中的叶子不在 `scanBlocks` 的 blocks 里）。
4. 先 `applyDesired` 再 `applyTreeAlpha`（多根：`i3y`/`i3x`/`i5d`）；透明度写入是**乘性**的 `WeakMap<View,float[]>`（`TREE_ALPHA`）。压到某一层即止 —— alpha 向下继承，父子各乘一次会变成 0.29²≈8%，底部剧名那行会暗到看不见。界面透明度滑杆走 `alphaFactor()` 开方映射（29%≈54%），改成线性会「29% 就全看不见」。**找不到根容器时不要 `restoreTreeAlpha()`**（只在关闭时还原），否则每次页面切换都闪一下。`applyAll` 会挂 `OnPreDrawListener`（`enforceTreeAlpha`）把宿主淡回的 alpha 拉回去；压暗生效期间周期循环改走全量重匹配（纵向预加载页没有挂载事件，靠缓存会漏掉新一集）。
5. 双击评论入口：优先 `id:cke`（7.4.7.32 右栏四格类名全混淆，只有评论格 id 可读），类名后缀不要写裸 `CommentLayout` —— 详情页的 `SeriesDetailPlayletCommentLayout` 会被命中，双击变成打开剧评页。`onScreen` **必须同时判横向**：Compose 横向分页把详情页挂在 x=1200，且 `isShown()=true`。
6. Compose 弹层入口（`SheetEntry.injectComposeEntry`）只能「挂在弹层自己的窗口上」，且**必须只认播放设置**：判据是 `FLAG_DIM_BEHIND` 为 0 且 `lp.width == MATCH_PARENT`（评论区带 dim、定宽 1200）。漏判就会每开一次评论飘一个「⚙ ReadGuo」。
7. 暂停期间**每轮**都要还原 slot alpha + `showHiddenForPause()` 重显；清屏模式不强制显示。清屏 `cs` 瞬时 false 用 `IDLE_CS_LOCK` 兜，onTouch 里要 remove 锁。
8. 构建时源码里的中文特殊串要写成 `"\uXXXX"`；**Edit 工具会把转义还原成真中文** → 这类改动必须用 Python 写盘。同理，`NODE_TLS_REJECT_UNAUTHORIZED` 等环境变量别乱改。
9. 宿主包名常量放 `Hosts`，**不能放 `RGModule`**（App 进程会 `NoClassDefFoundError`）。
10. 面板配色跟随宿主：`Theme.of()` → `DarkMode.hostIsNight()` → `SkinManager.isNightMode()`（宿主深色是**换肤**，不是 uiMode）。
11. 长按面板是**唯一**配置入口（模块 App 已无设置页）→ 入口宁可多放开，不可误封。判定三级：底栏第一格 → 按文案「首页」上溯可点祖先 → 底部左侧 1/5（该分支要求同屏有「剧场/我的」，否则二级页会误触进度条）。
12. **不要过度交付**：只做用户明确要求的那一件事。用户会实时改面板配置，下结论前重拉配置。

---

## 8. 已知问题 / 待办（按优先级）

| # | 问题 | 影响 | 线索 / 建议 |
|---|---|---|---|
| P1 | ~~版本线分裂~~ **已解决** | 3.21 起单一源码线，设备已覆盖安装 112→116 | 无需处理；发版只发源码构建产物 |
| P2 | **畅听仍有部分交互未回归** | `Ct` 的底栏 / 我的页已验；面板滚动、已隐藏清单、撤销待在 6.7.8 上确认 | 重点验：面板能否上下滑动、逐条恢复是否即时生效、「长按首页左侧 / 顶部中央」是否稳定 |
| P3 | ~~界面透明度失效~~ **v3.61 已修** | 原实现压「视频容器的兄弟层」，收到的全是 Decor 级全屏空壳，压了没反应 | 现改为「浮层根容器子树逐节点压暗」：定位 7.4.7.32 的 `id=i3x`（首页）/`id=i3y`+`id=i5d`（播放页，**两个平级容器**，只压前一个则底部选集/剧名永远亮），只对**叶子控件和带背景容器** setAlpha —— 容器本身的 alpha 会被宿主持续重置回 1.0，压它无效（这是老 bug 的真因）。弹幕子树整段跳过，槽位已接管的视图不重复乘 |
| P4 | ~~播放页长按注入失效（7.4）~~ **v3.61/v3.63/v3.66 已处理** | 7.4 播放设置弹层是 Compose，插行不生效 | 竖屏 v3.66 起通过 `MorePanelInject`（宿主 external provider `a75.c`）原生插入「ReadGuo 设置 / 定时关闭」两行，不再浮胶囊；横屏「更多」面板为经典 Dialog，v3.63 起只浮定时一枚 |
| P4b | ~~双击变成弹出输入评论~~ **v3.61 已修** | 7.4.7.32 评论输入框的 contentDescription 是「有趣评论千千万，不如你也来一条？」，`findByDescription("评论")` 命中了它 | 现排除 EditText / 输入框类 / 引导文案（来一条・说点什么・写评论…）；实测首页双击开评论面板、播放页进 `CSSPlayletCommentListActivity` |
| P5 | 旧计数规则不会自愈（`@10.8万` 之类） | 用户历史清单里这类规则永远匹配不到 | 面板「组件显隐 → 清空」后重扫一次即可，无法自动迁移 |
| P6 | 状态栏隐藏是周期压制（跟 1.2 s 循环） | 开关关掉时若逻辑写错会主动 show() | 已修：关闭时只恢复 `SB_HIDDEN_MARK` 记过的，绝不主动 show |
| P7 | 熄屏依赖 root + 守护进程 | 非 root 设备定时关屏只能停播 | 宿主 su 失败时写 `files/rg_guard/off.<uptime>.req`，由 `/data/adb/service.d/` 守护发键；KernelSU 只对白名单 uid 暴露 su |

---

## 9. 调试方法论（硬性）

**先拿运行时证据，再做静态分析。** 这是本项目最省时间的一条。

1. 视图树：长按底部「首页」→ 面板「输出日志（视图树+运行日志）」→ 拉 `/sdcard/Documents/rgtools_tree.txt`。**`uiautomator dump` 不可信**：播放中必失败、不含 0 尺寸节点、类名一律报 `android.widget.TextView`（自定义 TextView 子类不反映）。
2. 判类名只能靠模块自己的 `logTree`。
3. 截图：`adb exec-out screencap -p > x.png`（`shell screencap` 会因路径改写失败）；点击坐标换算 `y_full = y_thumb/980*2460`。
4. 崩溃：`rgtools_crash.txt` > dropbox > 猜。
5. 反编译：`_tools/jadx/bin/jadx.bat -d out --no-res --no-imports`（单 dex）；查字符串 `_tools/dmkw.py <kw>`；解 class_defs `_tools/dexdef.py`。
6. 卡住超过 2~3 次 → **停手先搜**（LSPosed / Frida / GitHub issue / 踩坑记录），关键词用技术特征而不是复述问题。

---

## 10. 最贵的 10 个坑（都真实踩过）

1. `setId` 让整个文件的 hook 静默失效，且没有任何日志 —— 排查了两轮。
2. `uiautomator dump` 给出的类名全是 `TextView`，据此写的规则全错。
3. `adb shell` 里的 `/sdcard/...` 被 git bash 改写 → `rm` 不生效，以为配置已清空，实际没清。
4. 隐藏「只当时有效，离开页面就回来」——根因是规则退化成了计数文案 `@10.8万`。
5. 暂停还原把清单一起撤了（`TAG_WEHID` 分不清槽位和清单）→ 新增 `TAG_LIST`。
6. 点选「关注」生成 `id:cx`，一次藏掉整排四个标签。
7. 在 `Activity` 构造器里取 `Palette` → 早于 `attachBaseContext`，直接崩。
8. `targetSdk 35` 强制 edge-to-edge，`setStatusBarColor` 失效 → 只能 `OnApplyWindowInsetsListener` 补内边距。
9. d8 用命令行传 class 列表 → Windows 8191 字符上限，必须走 `@argfile`。
10. apktool 打包 `resources.arsc` 用 deflate → targetSdk 35 装不上，必须 STORED + 4 字节对齐。

---

## 11. 发版

主仓 GitHub `staciepomar-spec/ReadGuo`，镜像 Gitee `allray/ReadGuo`（公开）。本地 git 现在是干净的，改动正常 commit 后双端推送：

```bash
git push origin main
git push https://allray:<token>@gitee.com/allray/ReadGuo.git main:master
```

**Gitee 发版**（GitHub 协议被墙时的主力渠道）：

- REST API 建 Release：`POST https://gitee.com/api/v5/repos/allray/ReadGuo/releases`（`tag_name` / `name` / `body` / `target_commitish`）
- 上传 APK：`POST https://gitee.com/api/v5/repos/allray/ReadGuo/releases/{id}/attach_files`（multipart）
- GitHub 同理：`POST https://api.github.com/repos/staciepomar-spec/ReadGuo/releases`（token 在 `mcp.json` 的 `GITHUB_PERSONAL_ACCESS_TOKEN`）
- token 从 `%APPDATA%\Trae CN\User\mcp.json` 的 `mcpServers.gitee.env.GITEE_ACCESS_TOKEN` 取，**不要写进仓库**
- Gitee「发行版列表」侧栏按版本号固定排序，接口改不了顺序；新版本创建后自然排在末尾

验包：`aapt2 dump badging` 核 versionCode/versionName + `apksigner verify` 三项全 true + 直链匿名下载核字节数。

---

## 12. 接手后的第一个动作建议

1. 读 `.workbuddy/memory/` 最近几篇（11-20 / 11-21 / 11-22），再读 `README.md` 的「更新日志」。
2. `python module/build.py` 跑一遍，确认工具链完好（不改版本号，能出包即合格）。
3. 连设备确认：宿主版本、模块版本、`rgtools_log.txt` 是否有新的 `install: ok`。
4. 改动前先看 §8 待办，尤其是畅听的待回归项。

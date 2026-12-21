package com.aloi.mist;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * 宿主进程内的界面控制：状态栏、底部导航栏、叠加组件的隐藏/透明度、长按入口、双击打开评论区。
 *
 * 关于状态栏：支持「隐藏系统状态栏 + 自绘底色横条」。
 * 早期版本还有「点击横条临时显示时间/电量数字」，该子功能已移除 ——
 * 现在横条只负责底色，不再承载任何数字与交互。
 *
 * 关于组件控制：不再写死「三个浮层」，而是
 *   内置槽位（Config.SLOT_*}）+ 用户自定义清单（Config.overlayList）
 * 统一走同一套匹配规则。默认什么都不启用 —— 也就是全部照常显示。
 */
public final class UiController {

    private static final String TAG = RGModule.TAG;

    private static final WeakHashMap<Activity, Boolean> ATTACHED = new WeakHashMap<>();
    private static final WeakHashMap<Activity, GestureDetector> DETECTORS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> CONSUME = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> SWALLOW = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Tap> TAPS = new WeakHashMap<>();
    /** 全局重应用循环只跑一份，且只作用于前台 Activity（见 startReapplyLoop）。 */
    private static volatile boolean sLoopStarted;

    /*
     * 受管视图缓存 + 工作量计数。
     *
     * 周期性重应用不再每轮全树匹配：没有新视图挂载、配置没变时，只对上次命中的
     * 那批视图重写状态（O(K)），全树匹配只在挂载/配置变化/安全兜底时做。
     * 这样「看视频不动」这种最主要的场景从 O(树) × 14 次/1.2s 降到 O(K)。
     */
    private static final WeakHashMap<View, int[]> MANAGED = new WeakHashMap<>();
    private static WeakReference<Activity> sManagedAct;
    private static float sManagedFactor = 1f;
    private static volatile long sAttachSeq;
    private static long sManagedSeq = -1;
    private static long sLastFullAt;
    /** 全树安全兜底间隔：即使没有挂载事件，也定期重新匹配一次，防止宿主原地改文案。 */
    private static final long FULL_SAFETY_MS = 30000L;
    private static int sPerfFull;
    private static int sPerfCached;
    private static int sPerfTraversals;
    private static int sPerfNodes;
    private static long sPerfSince;

    /** 工作量计数：一次递归遍历 / 一个被访问的节点（验收 100x 的度量口径）。 */
    static void perfTraversal() {
        sPerfTraversals++;
    }

    static void perfNode() {
        sPerfNodes++;
    }

    private static final WeakHashMap<Activity, Long> LAST_TOUCH = new WeakHashMap<>();
    private static final WeakHashMap<Activity, List<View>> IDLE_HIDDEN = new WeakHashMap<>();
    /** 双指缩放状态：播放页放大=清屏，缩小=恢复。 */
    private static final WeakHashMap<Activity, Pinch> PINCHES = new WeakHashMap<>();
    /** 双指触发的清屏态；只有再次双指捏合才清除（点屏幕 / 暂停 / 切集都不退出）。 */
    private static final WeakHashMap<Activity, Boolean> FORCED_CS = new WeakHashMap<>();
    /** 双指清屏下暂停时延迟恢复控件的任务（避免双击开评论区时暂停→恢复之间闪一下）。 */
    private static final WeakHashMap<Activity, Runnable> PAUSE_SHOW_TASKS = new WeakHashMap<>();
    /** 双指清屏最后一次重新收起的挂载序号：切集有新视图挂载时才重扫，稳态不重复遍历。 */
    private static final WeakHashMap<Activity, Long> FORCED_HIDE_SEQ = new WeakHashMap<>();
    /**
     * 双指清屏最近一次重藏时间。
     *
     * <p>只靠挂载序号不够：竖屏切集时宿主常**复用同一批浮层实例**，
     * 新一集上来时没有任何新 View 挂载，序号不变 → 再也不重藏，
     * 用户看到的就是「跳到下一集清屏丢了」。这里按时间兜底（见
     * {@link #FORCED_REHIDE_MS}），不依赖挂载事件。
     */
    private static final WeakHashMap<Activity, Long> FORCED_HIDE_AT = new WeakHashMap<>();
    /**
     * 强制清屏态下重藏的最小间隔。
     *
     * <p>v3.62 起这个值不再是主要触发手段：切集时宿主把新一批控件置为 VISIBLE 会被
     * {@link #onViewVisibilityChanged} 捕获，序号一变就立刻重藏（零延迟）。
     * 这里只是一个**兜底**（万一宿主改可见性走了别的路径），所以从 700ms 放宽到 5s ——
     * 700ms 意味着清屏态下每分钟还要多跑 85 次全树匹配，比不启用事件时更费。
     */
    private static final long FORCED_REHIDE_MS = 5000L;
    /** 正在向宿主补发合成 ACTION_CANCEL；这期间 dispatchTouchEvent 不能再进模块手势。 */
    private static volatile boolean sSynthCancel;

    static boolean isSynthCancel() {
        return sSynthCancel;
    }
    /** 记忆「用户开着清屏」：cs 瞬时为 false（切集重建中）不该当成用户关掉了。 */
    private static final WeakHashMap<Activity, Boolean> IDLE_CS_LOCK = new WeakHashMap<>();
    private static long LAST_IDLE_DBG;

    /** 已经为哪些页面落过「评论区入口找不到」的视图树（避免反复重写同一个文件）。 */
    private static final java.util.HashSet<String> MISS_DUMPED = new java.util.HashSet<>();

    /** 保存被我们改过的视图的原始 (visibility, alpha)，便于复原。 */
    private static final int TAG_ORIG = 0x5A5A0001;

    /** 标记「可见性是我们改成 INVISIBLE 的」—— 只有这种才允许我们再改回去。 */
    private static final int TAG_WEHID = 0x5A5A0002;

    /**
     * 「自定义清单」专用标记。
     *
     * <p>槽位和清单都用 {@code TAG_WEHID} 表示"是模块藏的"，但语义不同：
     * 槽位（控制栏/标题这些）在暂停时要还原出来给人操作；
     * 清单是用户一格格点出来、明确要藏的东西，暂停也不该冒出来。
     * 只看 TAG_WEHID 分不开两者，于是加这一个标记，{@link #showHiddenForPause} 跳过它。
     */
    private static final int TAG_LIST = 0x5A5A0003;

    /** 底部标签栏专用（与上面的浮层体系互不干扰，applyDesired 不认识它们）。 */
    private static final int TAG_BTAB_WEHID = 0x5A5A0004;

    /** 清屏隐藏专用（空闲收起 / 双指清屏）：INVISIBLE 是模块设的；空闲收起靠触摸恢复，双指清屏靠捏合恢复。 */
    private static final int TAG_IDLE_WEHID = 0x5A5A0005;

    /** 清屏空闲隐藏：无触摸多久后收起其余控件（仅二级播放页 + 清屏开启时）。
     *  秒数可在面板「清屏省心」里调，见 {@link Config#clearIdleSec}。 */
    private static final long IDLE_HIDE_MS = 10000L;

    /** 当前生效的清屏空闲阈值（毫秒）。 */
    private static long idleHideMs(Activity a) {
        return Config.clearIdleSec(a) * 1000L;
    }

    /**
     * 导航栏隐藏态标记：用 Map 而非 View tag —— 导航栏是 SystemUI 的独立窗口，
     * 模块拿不到它的 View，没有 tag 可打。
     *
     * <p>语义：值 = 本模块是否已请求隐藏。用于避免每轮循环重复调用 hide()，
     * 也用于在 App 退到后台时决定要不要还回去。
     */
    private static final WeakHashMap<Activity, Boolean> NAV_HIDDEN_MARK = new WeakHashMap<>();
    /** 「系统状态栏是本模块藏的」——只有标记在，才由我们负责恢复。 */
    private static final WeakHashMap<Activity, Boolean> SB_HIDDEN_MARK = new WeakHashMap<>();

    /**
     * 整个 App 当前是否处于前台。
     *
     * <p>用来区分「App 内部切页面」与「真的离开 App」：只有后者才恢复导航栏。
     * 计数器而非布尔 —— 页面切换时新旧 Activity 的 pause/stop 会交错。
     */
    private static int sForegroundCount = 0;

    /** 本页面见过的导航栏最大高度，供隐藏后继续使用（隐藏后 insets 会归零）。 */
    private static final WeakHashMap<Activity, Integer> NAV_BASE_H = new WeakHashMap<>();

    /** 连击计数：竖屏双击、横屏三击打开评论区。 */
    private static final class Tap {
        long lastUp;
        long downTime;
        int count;
        float downX;
        float downY;
        boolean swallow;
    }

    /** 双指缩放：记录起始两指距离，一次手势只触发一次清屏/恢复。 */
    private static final class Pinch {
        float startDist;
        boolean triggered;
        boolean ended;
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());

    /*
     * 「叠加组件透明度」不再维护自己的目标清单。
     *
     * 旧实现是按三个写死的类名去 setAlpha：
     *     com.dragon.read.widget.BottomTabFrameLayout
     *     com.dragon.read.pages.video.layers.toolbarlayer.ToolbarLayerFixed
     *     com.dragon.read.pages.video.customizelayers.CustomizeToolbarLayer
     * 这三个类在红果 7.3.9.32 里已经**全部不存在**（实测视图树命中 0 次），
     * 于是那个滑块怎么拖都不会有任何效果。
     *
     * 现在它改成**系数**：乘在「组件显隐」各项与自定义清单各自的透明度上，
     * 见 applyOverlays()。这样它作用范围明确，也不会再因为宿主改类名而静默失效。
     */

    private static volatile Activity sTop;

    /** 宿主进程 Context：供无 Activity 场景读配置（PlayerTweaks hook 回调里）。 */
    private static volatile Context sAppCtx;

    public static Context appCtx() {
        return sAppCtx;
    }

    /**
     * 由 {@code Instrumentation.callApplicationOnCreate} 钩子提前注入。
     *
     * <p>必须在 Application.onCreate 之前拿到：开屏广告的判定
     * （{@code AttributionManager.hasHitAttribution}）发生在 SplashActivity.onCreate 内，
     * 而 {@link #onActivityCreated} 要等该 Activity 的 onCreate 返回后才跑，
     * 光靠那条路径会赶不上。
     */
    public static void setAppCtx(Context c) {
        if (sAppCtx == null && c != null) {
            sAppCtx = c;
            try {
                Config.init(c);
            } catch (Throwable ignored) {
            }
        }
    }

    private UiController() {
    }

    public static Activity topActivity() {
        return sTop;
    }

    public static Activity activityOf(Object o) {
        return sTop;
    }

    /** 诊断用：当前栈顶 Activity 简名。 */
    public static String topActivitySimple() {
        Activity a = sTop;
        return a == null ? "?" : a.getClass().getSimpleName();
    }

    private static boolean isHost(Activity a) {
        return a != null && Hosts.isHost(a.getPackageName());
    }

    /** 该 Activity 是否属于红果（供 RGModule 的生命周期钩子判断，避免误统计别家 App）。 */
    public static boolean isHostActivity(Activity a) {
        return isHost(a);
    }

    private static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /* ------------------------------------------------------------------ */
    /* 文件日志：HyperOS 把 logcat 屏蔽了，关键事件落一份文件便于 adb pull    */
    /* ------------------------------------------------------------------ */

    private static final Object LOG_LOCK = new Object();

    /**
     * 日志写盘队列。
     *
     * <p><b>为什么必须异步</b>：旧实现每写一行就 {@code new FileOutputStream} + close，
     * 实测同一次页面切换里**峰值 64 行/秒**（日志时间戳按秒聚合），全部发生在主线程 ——
     * 相当于在主线程上做了 64 次 open/write/close，切页时的掉帧有它一份。
     *
     * <p>现在主线程只做一次入队（O(1)、无锁竞争、绝不阻塞），由单条守护线程
     * 批量合并后一次写盘。顺序保持（FIFO），丢日志只可能发生在队列打满时 ——
     * 那说明调用方已经在刷屏，宁可丢也不能拖慢主线程。
     */
    private static final java.util.concurrent.LinkedBlockingQueue<String> LOG_QUEUE =
            new java.util.concurrent.LinkedBlockingQueue<>(4096);
    private static volatile Thread sLogThread;
    private static volatile int sLogDropped;

    public static void logFile(String msg) {
        if (msg == null) {
            return;
        }
        // 时间戳在入队时取，保证顺序与真实发生时刻一致（写盘时刻是批量 flush 的）
        if (!LOG_QUEUE.offer(System.currentTimeMillis() + " " + msg)) {
            sLogDropped++;
            return;
        }
        if (sLogThread == null) {
            startLogThread();
        }
    }

    private static void startLogThread() {
        synchronized (LOG_LOCK) {
            if (sLogThread != null) {
                return;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    logLoop();
                }
            }, "rgtools-log");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            sLogThread = t;
            t.start();
        }
    }

    private static void logLoop() {
        StringBuilder pending = new StringBuilder(8192);
        while (true) {
            try {
                String first = LOG_QUEUE.poll(1, java.util.concurrent.TimeUnit.SECONDS);
                if (first != null) {
                    pending.append(first).append('\n');
                    // 把同一批一起写出：一次 open/close 覆盖尽量多行
                    while (pending.length() < 64 * 1024) {
                        String more = LOG_QUEUE.poll();
                        if (more == null) {
                            break;
                        }
                        pending.append(more).append('\n');
                    }
                }
                if (pending.length() == 0) {
                    continue;
                }
                if (writeLogBatch(pending.toString())) {
                    pending.setLength(0);
                } else {
                    // 启动极早期可能还没有 Context/外部目录：保留内容，稍后重试
                    if (pending.length() > 256 * 1024) {
                        pending.setLength(0);
                    }
                    Thread.sleep(300L);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean writeLogBatch(String text) {
        Context c = sTop != null ? sTop : sAppCtx;
        if (c == null) {
            return false;
        }
        File dir;
        try {
            dir = c.getExternalFilesDir(null);
        } catch (Throwable t) {
            return false;
        }
        if (dir == null) {
            return false;
        }
        synchronized (LOG_LOCK) {
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(new File(dir, "rgtools_log.txt"), true);
                fos.write(text.getBytes("UTF-8"));
                return true;
            } catch (Throwable t) {
                return false;
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /**
     * 把已捕获、未致命的异常写进崩溃文件。
     *
     * <p>护栏接住的异常不会让进程死掉，但用户视角仍是「功能没反应」，
     * 不留痕就等于没有反馈入口。统一走这里，崩溃证据集中在一份文件里。
     */
    public static void crashDump(String where, Throwable t) {
        CrashGuard.record(where, t);
    }

    private static void resetLogFile(Activity a) {
        try {
            File dir = a.getExternalFilesDir(null);
            if (dir == null) {
                return;
            }
            File f = new File(dir, "rgtools_log.txt");
            if (f.exists() && f.length() > 512 * 1024) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    /* ------------------------------------------------------------------ */
    /* 生命周期                                                            */
    /* ------------------------------------------------------------------ */

    public static void onActivityCreated(final Activity a) {
        if (!isHost(a)) {
            return;
        }
        try {
            LandingTab.maybeApply(a);
        } catch (Throwable ignored) {
        }
        sTop = a;
        if (sAppCtx == null) {
            try {
                sAppCtx = a.getApplicationContext();
            } catch (Throwable ignored) {
            }
        }
        try {
            Config.init(a);
        } catch (Throwable ignored) {
        }
        if (ATTACHED.containsKey(a)) {
            return;
        }
        ATTACHED.put(a, Boolean.TRUE);
        String ps = PlayerTweaks.status();
        if (ps != null) {
            logFile("player install: " + ps);
        }
        String us = NoUpdate.status();
        if (us != null) {
            logFile("no-update install: " + us);
        }
        String ss = SleepTimer.status();
        if (ss != null) {
            logFile("sleep-timer install: " + ss);
        }
        String ds = DarkMode.status();
        if (ds != null) {
            logFile("dark install: " + ds);
        }
        String hs = HotfixBlock.status();
        if (hs != null) {
            logFile("hotfix install: " + hs);
        }
        String as = AdBlock.status();
        if (as != null) {
            logFile("ad install: " + as);
        }
        try {
            SleepTimer.ensureGuardDir(a.getApplicationContext());
        } catch (Throwable ignored) {
        }
        resetLogFile(a);
        logFile("activity created: " + a.getClass().getName());
        View decor = a.getWindow().getDecorView();
        if (decor != null) {
            decor.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        applyStatusBar(a);
                        applyOverlays(a);
                    } catch (Throwable t) {
                        Log.e(TAG, "attach failed", t);
                    }
                }
            });
        }
    }

    public static void onActivityResumed(Activity a) {
        if (!isHost(a)) {
            return;
        }
        sTop = a;
        PINCHES.remove(a);   // 页面切换时清掉可能残留的双指状态
        logFile("activity resumed: " + a.getClass().getName());
        // 暗色模式：宿主可能按「跟随系统」把皮肤改回浅色，这里做运行时纠正
        // （状态一致时内部直接返回，无反射调用开销）
        try {
            DarkMode.apply(a);
        } catch (Throwable t) {
            Log.e(TAG, "apply dark mode failed", t);
        }
        // 弹幕强制显示：宿主可能在别处把开关拨回去，进页面时补一次
        try {
            Danmaku.apply(a);
        } catch (Throwable t) {
            Log.e(TAG, "apply danmaku failed", t);
        }
        // 前台计数 +1（与 RGModule 的 onStop 钩子配对），供导航栏「仅退出时恢复」判断
        onAppForeground(a);
        try {
            applyStatusBar(a);
            applyOverlays(a);
        } catch (Throwable t) {
            Log.e(TAG, "onActivityResumed failed", t);
        }
        startReapplyLoop();
        // 视图树落盘只在面板「输出日志」时做：自动 dump 每次 resume 都会全树遍历 +
        // 逐行 Log.i + 写文件，且实测拿到的常是启动首屏（太浅），对排障价值低。
    }

    /** 已经提示过的「规则没命中」，避免 1.2 秒一次的循环把日志刷爆。 */
    private static final java.util.HashSet<String> MISS_LOGGED = new java.util.HashSet<>();

    private static void miss(String rule, Activity a) {
        String k = rule + "@" + a.getClass().getSimpleName();
        if (MISS_LOGGED.add(k)) {
            logFile("MISS " + k);
        }
    }

    private static void hit(String label, String rule, View v, Activity a) {
        /*
         * 去重键带上 rule：换宿主版本时最需要知道的是「这个槽位到底是哪条锚点在撑着」。
         * 只按槽位去重的话，一个槽位的多条候选规则里谁生效了完全看不出来 ——
         * 实测 7.4.7.32 上 plbar/right/plprogress 的类名规则全部落空，只有 id 规则命中，
         * 这类「单点依赖」正是下次升级最可能挂掉的地方。
         */
        String k = label + (rule == null ? "" : "|" + rule) + "@" + a.getClass().getSimpleName();
        if (MISS_LOGGED.add(k)) {
            logFile("HIT " + k + " -> " + v.getClass().getName());
        }
    }

    /** 周期性重应用间隔：浮层往往比 Activity 晚一步 inflate，页面切换也会重建整棵树。 */
    private static final long REAPPLY_MS = 1200L;

    /** 「新视图挂载 → 尽快补一次应用」的防抖状态。 */
    private static volatile boolean sFastApplyPending;
    private static volatile long sLastFastApplyAt;
    private static volatile long sBurstUntil;

    /**
     * 挂载密集期（切页 / 换视频，一次 inflate 连续挂载大量视图）的最小间隔。
     * 实测单次全树应用约 13~18ms（≈1 帧），60ms 间隔的瞬时负载约 25%，可接受。
     */
    private static final long FAST_GAP_MS = 60L;
    /**
     * 平时（长列表滚动，item 持续挂载）的最小间隔。
     * 放宽到这个值是为了避免持续的全树遍历。
     */
    private static final long SLOW_GAP_MS = 250L;
    /** 距上一次挂载多久以内算「密集期」。 */
    private static final long BURST_MS = 700L;

    /**
     * 有新视图挂到窗口上时调用（RGModule hook {@code View.onAttachedToWindow} 触发）。
     *
     * <p><b>解决的问题</b>：播放页/浮层是**新 inflate** 出来的（ViewPager 每页一套实例），
     * 周期性重应用最长要等 {@link #REAPPLY_MS} 才轮到它们。这段时间里组件按宿主原样
     * （不透明）显示 —— 用户看到的就是「切一个视频，透明度又重新渲染一下」的闪一下。
     *
     * <p>把「等下一轮循环」改成「本轮消息队列立刻补一次」，并做三件事：
     * <ul>
     *   <li><b>合并</b>：一次页面 inflate 会连续挂载大量视图，用 pending 标记把它们
     *       合并成一次全树应用，避免反复遍历（否则会退化成 O(n²)）；</li>
     *   <li><b>安静期立即应用</b>：距上次应用已久（典型就是看完一段再切下一个视频），
     *       条件直接放行 —— 于是新视频挂载后**一个消息轮次内**就应用完，
     *       闪一下基本发生在页面切换动画期间、看不出来；</li>
     *   <li><b>密集期限流</b>：连续挂载时用 {@link #FAST_GAP_MS} 收紧、平时回到
     *       {@link #SLOW_GAP_MS}，避免长列表滚动时持续全树遍历（实测单次约 13~18ms）。</li>
     * </ul>
     *
     * <p>额外调用是廉价的：当没有任何隐藏/透明度设置生效时，{@link #applyOverlays} 内
     * 每个槽位都会提前 continue，一次遍历几乎不产生开销。
     */
    public static void onViewAttached() {
        // 每一处挂载都推进序号：周期循环据此判断「树是否变过」，没变就不再做全树匹配。
        sAttachSeq++;
        if (sFastApplyPending) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        long gap = (now < sBurstUntil) ? FAST_GAP_MS : SLOW_GAP_MS;
        if (now - sLastFastApplyAt < gap) {
            return;
        }
        sFastApplyPending = true;
        sBurstUntil = now + BURST_MS;
        UI.post(new Runnable() {
            @Override
            public void run() {
                sFastApplyPending = false;
                sLastFastApplyAt = SystemClock.uptimeMillis();
                Activity a = topActivity();
                if (a == null) {
                    return;
                }
                try {
                    applyOverlays(a);
                } catch (Throwable ignored) {
                }
                sFastApplyCount++;
            }
        });
    }

    /** 「可见性变化」事件计数，用于 perf 日志确认钩子频率是否可接受。 */
    private static int sPerfVisBumps;
    /** 每帧把被宿主改回可见的隐藏项重新藏起来的次数（诊断：该值高说明宿主在跟我们抢）。 */
    private static int sPerfVisEnforced;

    /**
     * 已有视图由不可见变成可见时调用（RGModule hook {@code View.setVisibility}）。
     *
     * <p><b>这是轮询架构唯一收不到、又必须知道的事件。</b>
     * 红果的剧集是纵向预加载的：下一集的控件早已 inflate 并挂载，只是 GONE；
     * 切集时宿主**复用同一批实例**、只把可见性改回 VISIBLE ——
     * 没有新视图挂载，{@link #onViewAttached} 不会被调用，
     * 于是"换了一集但界面没变过"的判断成立，模块只维护着上一集那套视图，
     * 新一集的控件就亮着（历史 bug「切集漏压 / 切下一集组件又冒出来」）。
     *
         * <p>以前只能靠「压暗生效就每轮全量重扫」兜住，代价是稳态每分钟 50~89 次全树扫描。
     * 补上这个事件后，兜底条件可以去掉：切集时序号变、下一轮立刻全量；稳态没有事件、
     * 只做 O(K) 重写。
     *
     * <p><b>必须极轻</b>：这是全进程每个 setVisibility 都会走的点。只做可见性判断、
     * 前台/尺寸快筛、父链匹配浮层根和一次序号自增；不加锁、不取 Context，
     * 稳态下不产生新对象。
     */
    public static void onViewVisibilityChanged(View v, int visibility) {
        if (visibility != View.VISIBLE) {
            return;              // 只有「变可见」才可能冒出未受管的实例
        }
        if (sTop == null) {
            return;              // 没有前台页面时不需要任何重算
        }
        /*
         * 只要「已经量过尺寸」的视图。
         *
         * 实测噪声主要来自 0x0 的节点：宿主在 inflate / 绑定数据的过程中会先把一批控件
         * 置为 VISIBLE，此时它们还没布局（ScaleTextView 0x0、VerticalFlipper 0x0、
         * DragonLoadingFrameLayout 0x0 …）。这类变化随后一定会伴随挂载或再次可见，
         * 不需要单独触发一次全量重扫。
         *
         * 真正要接住的「切集复用实例」不会漏：预加载页的控件是**已布局、只是 y 在屏外**，
         * 宽高都 > 0（实测 v.getWidth()/getHeight() 均有值）。
         */
        if (v.getWidth() <= 0 || v.getHeight() <= 0) {
            return;
        }
        /*
         * 只认「落在浮层根子树里」的可见性变化。
         *
         * 剩下的长尾噪声与模块无关：底部标签栏、点赞按钮动画、跑马灯、封面图
         * （实测 vis: BottomTabFrameLayout / ssbiz.like.ui.b / SubscribeMarqueeTextView /
         * SimpleDraweeView 1200x2670 …）。它们每 1.2 秒就会翻一次，
         * 如果都算「树变了」，全量判定会永远为真，等于没优化。
         *
         * 而真正要接住的场景恰好都在浮层根里：播放页的顶栏/右侧栏/底部信息区
         * 就是 i3y / i3x / i5d 的子树，切集时宿主复用的就是这一批实例。
         * 首页卡片靠 onAttachedToWindow（列表滚动必然有新 item 挂载）覆盖。
         */
        if (!underWatchRoot(v)) {
            return;
        }
        sPerfVisBumps++;
        // 诊断：把「是谁在翻可见性」按种类各记一行（每种一条，不会刷屏）。
        // 用来判断这个事件是有效信号还是噪声 —— 噪声太多的话全量判定要换成别的信号。
        if (VIS_SPECIES.size() < 12) {
            String cn = v.getClass().getName();
            if (VIS_SPECIES.add(cn)) {
                logFile("vis: " + cn + " " + v.getWidth() + "x" + v.getHeight());
            }
        }
        sAttachSeq++;
    }

    private static final java.util.HashSet<String> VIS_SPECIES = new java.util.HashSet<>();

    /**
     * 视图是否位于「浮层根」子树内。
     *
     * <p>浮层根（i3y / i3x / i5d）是宿主存放全部播放器界面控件的地方，
     * 也是切集时被复用、被重新显示的那一片。只有落在这里的可见性变化才值得
     * 触发一次全量重匹配；其余（底栏、点赞动画、封面图）与模块无关。
     *
     * <p>根列表还没收集到时**放行**（宁可多扫一次，也不能漏）——
     * 每页第一次应用就会把根列表填上，之后一直是精确的。
     */
    private static boolean underWatchRoot(View v) {
        List<View> roots = sRootsCache;
        if (roots == null || roots.isEmpty()) {
            return true;
        }
        View cur = v;
        for (int i = 0; i < 24 && cur != null; i++) {
            for (int k = 0, kn = roots.size(); k < kn; k++) {
                if (roots.get(k) == cur) {
                    return true;
                }
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return false;
    }

    /**
     * 周期性重应用（浮层往往比 Activity 晚一步 inflate，页面切换也会重建整棵树）。
     * 新视图挂载的即时补应用见 {@link #onViewAttached()}。
     *
     * <p><b>全局只跑一份，且只作用于前台 Activity。</b>
     * 早先是「每个 Activity 各起一个循环、各管自己那棵树」，结果是栈里的旧 Activity
     * 也在持续空跑全树遍历（日志里「周期」计数长期高于 1.2s 一次的预期就是这个原因）。
     * 现在改成单一循环服务 {@link #topActivity()}：非前台页面不再有任何遍历开销；
     * 旧 Activity 重新回到前台时会走 onResume → applyOverlays，不依赖这个循环兜底。
     */
    private static void startReapplyLoop() {
        if (sLoopStarted) {
            return;
        }
        sLoopStarted = true;
        UI.postDelayed(new Runnable() {
            @Override
            public void run() {
                long loopNow = SystemClock.uptimeMillis();
                if (loopNow - sLastPruneAt >= 10000L) {
                    sLastPruneAt = loopNow;
                    pruneDetachedCaches();
                }
                Activity fg = topActivity();
                if (fg != null && isHost(fg)) {
                    /*
                     * 设置面板开着时，宿主仍可能自己起播（feed 自动翻页、预加载引擎
                     * 接管、从二级页回来）—— 视频一响，面板就会被顶掉。所以每轮
                     * 补一次暂停，并要求面板跟着前台页面迁移，而不是留在旧页面上。
                     */
                    if (SettingsPanel.isShowing()) {
                        SettingsPanel.ensureOn(fg);
                        try {
                            PlayerTweaks.pauseAll();
                        } catch (Throwable ignored) {
                        }
                    }
                    long now = SystemClock.uptimeMillis();
                    boolean full;
                    if (pauseRestoreFor(fg)) {
                        full = true;
                    } else {
                        Activity ma = sManagedAct == null ? null : sManagedAct.get();
                        /*
                         * 全量重匹配的触发条件。
                         *
                         * <p><b>v3.62 起不再「压暗生效就每轮全量」。</b>那段兜底是为了修
                         * 「切集漏压」：红果的剧集是纵向预加载的（下一页控件早已挂载、
                         * 只是 y 在屏外），换集时没有任何新视图挂载，挂载序号不变，
                         * 于是只压到了上一集那套。
                         *
                         * <p>根因是「已有视图由不可见变成可见」这个事件收不到，只能用轮询兜。
                         * 现在补了 {@code View.setVisibility} 钩子（见 onViewVisibilityChanged），
                         * 这个事件会推进 {@link #sAttachSeq}，于是：
                         * <ul>
                         *   <li>切集 → 宿主把新一集那批控件置为 VISIBLE → 序号变 → 下一轮立刻全量；</li>
                         *   <li>稳态看视频 → 没有任何可见性变化 → 序号不变 → 只做 O(K) 重写。</li>
                         * </ul>
                         * 实测稳态从 50~89 次全量/分钟降到接近 0。
                         */
                        full = ma != fg
                                || sManagedSeq != sAttachSeq
                                || now - sLastFullAt >= FULL_SAFETY_MS;
                    }
                    try {
                        if (full) {
                            applyOverlays(fg);
                        } else {
                            // 没有新视图、配置也没变：只重写上次命中的那批视图（O(K)）。
                            applyManaged();
                            View decor = fg.getWindow() == null
                                    ? null : fg.getWindow().getDecorView();
                            refreshTreeAlpha(decor);
                            // 轻量路径也跑一次备案号自检：稳态下可能长时间没有全量，
                            // 否则「到底有没有藏住」这条证据会一直断档。
                            auditWatermark(decor, fg);
                            if (decor instanceof ViewGroup) {
                                applyIdleClear((ViewGroup) decor, fg);
                            }
                            applyNavAutoHide(fg);
                            applyStatusBarAutoHide(fg);
                        }
                    } catch (Throwable ignored) {
                    }
                    sLoopApplyCount++;
                    maybeLogPerf(now);
                    // 设置弹层若直接挂在 DecorView 上（不是 Dialog），靠这个循环兜住注入
                    try {
                        SheetEntry.tryInjectThrottled(fg, fg.getWindow().getDecorView());
                    } catch (Throwable ignored) {
                    }
                }
                UI.postDelayed(this, REAPPLY_MS);
            }
        }, REAPPLY_MS);
    }

    /** 设置面板改动后重新应用。 */
    public static void refresh(Activity a) {
        try {
            sManagedSeq = -1;   // 配置变了，下一轮必须全量重匹配
            applyStatusBar(a);
            applyOverlays(a);
        } catch (Throwable t) {
            Log.e(TAG, "refresh failed", t);
        }
    }

    /** 每分钟落一行工作量统计（验收口径：遍历次数 / 节点数 / 全量与缓存次数）。 */
    private static void maybeLogPerf(long now) {
        if (sPerfSince == 0L) {
            sPerfSince = now;
            return;
        }
        if (now - sPerfSince < 60000L) {
            return;
        }
        int full = sPerfFull;
        int cached = sPerfCached;
        int traversals = sPerfTraversals;
        int nodes = sPerfNodes;
        sPerfFull = 0;
        sPerfCached = 0;
        sPerfTraversals = 0;
        sPerfNodes = 0;
        sPerfSince = now;
        logFile("perf 60s: full=" + full + " cached=" + cached
                + " traversals=" + traversals + " nodes=" + nodes
                + " managed=" + MANAGED.size()
                + " treeAlpha=" + TREE_ALPHA.size()
                + " visBumps=" + sPerfVisBumps
                + " visEnforce=" + sPerfVisEnforced
                + " logDrop=" + sLogDropped);
        sPerfVisBumps = 0;
        sPerfVisEnforced = 0;
    }

    /**
     * 「重置所有设置」的运行时收尾。
     *
     * <p>配置清空只解决「下次读什么」，但视图上的 alpha、被隐藏的组件、底部标签栏、
     * 导航栏都是**运行时状态**，不会自己回去。这里先把层透明度与导航栏还原，
     * 再让宿主 {@code recreate()} —— 新树完全按默认值重建，不留任何残留。
     */
    public static void resetRuntime(final Activity a) {
        if (a == null || !isHost(a)) {
            return;
        }
        try {
            restoreLayerAlpha();
            MISS_LOGGED.clear();
            MISS_DUMPED.clear();
            restoreNavBar(a);
            NAV_HIDDEN_MARK.remove(a);
            if (Boolean.TRUE.equals(SB_HIDDEN_MARK.remove(a))) {
                setSystemBarVisible(a, true);
            }
            View decor = a.getWindow().getDecorView();
            decor.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        a.recreate();
                        logFile("reset: 已清空配置并重建界面");
                    } catch (Throwable t) {
                        logFile("reset recreate failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            logFile("reset failed: " + t);
        }
    }

    /**
     * 「屏幕密度」这类**改了必须重新测量**的配置，落地后重建当前 Activity。
     *
     * <p>透明度 / 显隐改完直接 {@link #refresh} 就够（写的是同一个 View 的 alpha），
     * 但 dp→px 的换算结果在布局 measure 时就定死了：不重建界面就看不到变化。
     *
     * <p>重建期间 Activity 会被销毁，挂在它上面的设置面板随之消失 —— 所以调用方
     * 要先 {@code dismiss()} 面板再调这里，否则会留下一个泄漏的窗口。
     */
    public static void recreateActivity(final Activity a) {
        if (a == null || !isHost(a) || a.isFinishing()) {
            return;
        }
        try {
            a.getWindow().getDecorView().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        a.recreate();
                        logFile("recreate: 界面已按新配置重建");
                    } catch (Throwable t) {
                        logFile("recreate failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            logFile("recreate failed: " + t);
        }
    }

    /* ------------------------------------------------------------------ */
    /* 状态栏：只隐藏系统栏，不画任何底色                                    */
    /* ------------------------------------------------------------------ */

    /**
     * 只做一件事：按配置把系统状态栏 {@code hide} 掉。
     *
     * <p><b>不再自绘任何底色横条。</b>早期版本在 DecorView 顶部铺一条
     * {@code statusBarHeight} 高的 View 来「补底色」，但那条横条的位置与宿主窗口
     * 是否铺到屏幕顶部强相关：窗口被系统让开状态栏时它落在状态栏**下面**（多出一条），
     * 窗口铺满时它又正好盖住状态栏；而「跟随」一旦取错（宿主是浅色皮肤、页面却是深色），
     * 就变成反馈里的那条白带。这块区域本来就该由宿主自己画 —— 藏掉系统栏之后露出什么，
     * 就是宿主给什么，模块不介入。
     */
    private static void applyStatusBar(Activity a) {
        if (!isHost(a)) {
            return;
        }
        if (a.getWindow() == null) {
            return;
        }
        applyStatusBarAutoHide(a);
        logStatusBar(a, Config.hideStatusBar(a));
    }

    /**
     * 「隐藏系统状态栏」的**周期压制**（跟着 1.2s 重应用循环走）。
     *
     * <p>为什么不能只在进入页面时藏一次：宿主切集、横竖屏切换、弹层获得焦点都会重新下发
     * insets，系统随即把状态栏恢复；只藏一次的话，横屏全屏播放里那条又会冒出来。
     *
     * <p>为什么开关关掉时**绝不主动 show**：横屏全屏播放本来就没状态栏，是宿主自己藏起来的。
     * 旧实现每次 resume 都无条件 {@code show(statusBars())}，等于把一条宿主没设计过的系统栏
     * 画到视频上（浅色皮肤下就是那条白条）。只有确实打过标记（本模块藏的）才由我们恢复。
     */
    private static void applyStatusBarAutoHide(Activity a) {
        if (!Config.hideStatusBar(a)) {
            if (Boolean.TRUE.equals(SB_HIDDEN_MARK.get(a))) {
                setSystemBarVisible(a, true);
                SB_HIDDEN_MARK.remove(a);
                SB_ASSERT_AT.remove(a);
            }
            return;
        }
        /*
         * 去重：只有「当前确实没藏」或「到了复查时间」才下发。
         *
         * 旧实现每 1.2 秒无条件调 setSystemBarsBehavior + hide（两个跨进程 Binder），
         * 一分钟 100 次、永不停止 —— 会持续唤醒 system_server（同机实测其 CPU 31%）。
         * 现在稳态下每分钟最多十来次；系统真把状态栏放回来时，insets 会变，
         * 下一轮立刻重新藏，不会漏。
         */
        long now = SystemClock.uptimeMillis();
        Long at = SB_ASSERT_AT.get(a);
        boolean due = (at == null) || (now - at >= BAR_ASSERT_MS);
        if (!due && statusBarHiddenNow(a)) {
            return;
        }
        setSystemBarVisible(a, false);
        SB_ASSERT_AT.put(a, now);
        SB_HIDDEN_MARK.put(a, Boolean.TRUE);
    }

    /** 复查间隔：即使自认为是隐藏态，也定期重新下发一次，防止系统静默恢复。 */
    private static final long BAR_ASSERT_MS = 5000L;
    private static final WeakHashMap<Activity, Long> SB_ASSERT_AT = new WeakHashMap<>();

    /**
     * 系统状态栏当前是否处于隐藏态。
     *
     * <p>与 {@link #navBarHiddenNow} 同一套哲学：先看归属标记（最可靠），
     * 再用 insets 兜底。不能只看 {@code isVisible} —— 隐藏后 insets 高度会归零，
     * 单看 isVisible 会在部分机型上误报。
     */
    private static boolean statusBarHiddenNow(Activity a) {
        if (Boolean.TRUE.equals(SB_HIDDEN_MARK.get(a))) {
            return true;
        }
        try {
            View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
            if (decor == null) {
                return false;
            }
            WindowInsets wi = decor.getRootWindowInsets();
            if (wi == null) {
                return false;
            }
            if (!wi.isVisible(WindowInsets.Type.statusBars())) {
                return true;
            }
            return wi.getInsets(WindowInsets.Type.statusBars()).top <= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 上一次写进日志的状态栏快照，只在变化时落盘，避免每次 onResume 都刷一行。 */
    private static String sSbLogged;

    /**
     * 记一行状态栏现状，供「隐藏没生效 / 顶部位置不对」这类反馈定位。
     *
     * <p>{@code insetTop} 是关键：> 0 说明系统仍替状态栏留着那块高度（宿主窗口没铺到顶），
     * 此时状态栏位置那块是空的，宿主自己画什么就看到什么；= 0 才是真正沉浸，宿主内容直接顶到屏幕边。
     */
    private static void logStatusBar(Activity a, boolean hide) {
        int insetTop = -1;
        try {
            Window w = a.getWindow();
            View decor = w != null ? w.getDecorView() : null;
            if (decor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsets wi = decor.getRootWindowInsets();
                if (wi != null) {
                    insetTop = wi.getInsets(WindowInsets.Type.statusBars()).top;
                }
            }
        } catch (Throwable ignored) {
        }
        // 宿主那条「状态栏底色」是 DecorView 里的 android.R.id.statusBarBackground，
        // 系统栏没藏干净时它就是那条白带 —— 高度直接说明问题出在哪一边。
        String sbBg = "?";
        try {
            Window w = a.getWindow();
            View decor = w != null ? w.getDecorView() : null;
            View v = decor != null ? decor.findViewById(android.R.id.statusBarBackground) : null;
            sbBg = v == null ? "none"
                    : v.getVisibility() == View.VISIBLE ? String.valueOf(v.getHeight()) : "gone";
        } catch (Throwable ignored) {
        }
        String s = "statusbar: hide=" + hide + " insetTop=" + insetTop + " hostBar=" + sbBg;
        if (!s.equals(sSbLogged)) {
            sSbLogged = s;
            logFile(s);
        }
    }

    private static void setSystemBarVisible(Activity a, boolean visible) {
        Window w = a.getWindow();
        if (w == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    ic.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    if (visible) {
                        ic.show(WindowInsets.Type.statusBars());
                    } else {
                        ic.hide(WindowInsets.Type.statusBars());
                    }
                    return;
                }
            }
            View decor = w.getDecorView();
            if (decor != null) {
                int flags = decor.getSystemUiVisibility();
                if (visible) {
                    flags &= ~View.SYSTEM_UI_FLAG_FULLSCREEN;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_FULLSCREEN;
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable t) {
            Log.e(TAG, "setSystemBarVisible failed", t);
        }
    }

    /* ------------------------------------------------------------------ */
    /* 组件槽位 + 自定义清单：统一匹配、隐藏与独立透明度                       */
    /* ------------------------------------------------------------------ */

    private static void applyOverlays(Activity a) {
        if (!isHost(a)) {
            return;
        }
        View decor = a.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        ViewGroup root = (ViewGroup) decor;
        int[] size = screenSize(a, decor);
        long t0 = SystemClock.uptimeMillis();

        // 首页信息流 / 二级播放页 + 开了「暂停时还原组件显示」+ 当前确实暂停：
        // 把模块改过的 alpha 还原成宿主原值、被模块隐藏的组件临时显示出来，
        // 并**整体跳过本轮应用**（不再把宿主刚淡入的控制栏压回模块透明度）。
        // 还原必须**每轮都做**：暂停中宿主仍会自己淡入/淡出控制栏，只在进入暂停
        // 那一刻还原一次守不住（v2.65 之前「暂停后组件有时不显示」的根源之一）。
        if (pauseRestoreFor(a)) {
            int n = restoreAlphaOnly(root);
            // 层级别（视频以外的浮层整体）同样要还原，否则暂停时只有槽位变回原样、
            // 其余浮层还是半透明，看起来像「还原没生效」。
            restoreLayerAlpha();
            if (!sPauseRestored) {
                sPauseRestored = true;
                logFile("pause: 进入暂停，还原 alpha " + n + " 处");
            }
            // 清屏（清屏省心）模式下不强制显示：清屏的语义就是「全都要藏」
            if (!isPlayPage(a) || !clearScreenOn(root, a, size, null)) {
                showHiddenForPause(root);
            }
            // 清单每轮补一次：暂停期间页面照样重建，新上屏的实例上没有任何标记，
            // 只靠 showHiddenForPause 的反向逻辑补不回来（而且它按语义会跳过清单项）
            applyListHideOnly(root, a, size);
            applyBottomTabs(root, a);
            applyIdleClear(root, a);
            applyNavAutoHide(a);
        applyStatusBarAutoHide(a);
            logApplyCost(SystemClock.uptimeMillis() - t0, 0);
            // 暂停还原态不是「受管状态」，缓存必须失效；恢复播放时重新全量匹配。
            MANAGED.clear();
            sManagedSeq = -1;
            sPerfFull++;
            return;
        }
        if (sPauseRestored) {
            sPauseRestored = false;
            logFile("pause: 恢复播放，重新套用设置");
        }

        // 全局叠加透明度只是一个**系数**，乘在每一项自己的透明度上：
        //     生效透明度 = 该项透明度 × 全局 / 100
        // 「整体拉低」与「单项微调」因此可以叠加，语义也和面板文案对得上。
        int global = Math.max(0, Math.min(100, Config.alphaPercent(a)));

        // 把所有「要匹配的东西」汇成一张任务表，**一次全树遍历**全部搞定。
        // 合并前是「每条规则各自遍历一遍全树」（11 个槽位 × 2~3 条规则 ≈ 20~40 次遍历），
        // 单次应用 13~19ms 主要就耗在这里。
        List<TaskGroup> groups = new ArrayList<>();
        List<Task> tasks = buildTasks(a, global, groups);

        IdentityHashMap<View, int[]> desired = new IdentityHashMap<>();
        if (!tasks.isEmpty()) {
            sIdCrosscheck = ID_CHECKED.add(a.getClass().getName());
            runMatch(root, tasks, size, desired, null, a);
            sIdCrosscheck = false;
            for (TaskGroup g : groups) {
                if (g.hits == 0) {
                    miss(g.missLabel, a);
                }
            }
        }

        /*
         * 标题行补一条「结构定位」。
         *
         * 7.4 起首页卡片的剧名换成了通用 ShortSeriesScaleTextView（整棵树 128 个
         * 实例），既没有稳定类名也没有稳定资源 id，槽位里那三条规则全部落空 ——
         * 只剩 ShortSeriesInfoHeaderView 那个 0 高度占位行命中，于是「标题透明度
         * 怎么拉都不动」。这里按布局结构补一次，见 collectTitleRows。
         */
        collectTitleRows(root, a, size, desired);

        long t1 = SystemClock.uptimeMillis();
        /*
         * 横屏默认**不参与**界面透明度。横屏是沉浸式观看场景，控件本来就少，
         * 把它们整体压到 29% 会让画面像蒙了层灰，观感明显变差。
         * 需要的人可以在设置里单独打开。
         */
        if (!Config.alphaLandscape(a) && isLandscape(a) && global < 100) {
            // 从竖屏切过来的：先把之前写进去的层透明度还原，否则会一直挂着
            restoreLayerAlpha();
            global = 100;
        }
        /*
         * 界面透明度（视频除外）：
         *
         * 旧实现按「视频容器的兄弟层」收浮层，实测两版都只收到 Decor 级全屏空壳
         * （FrameLayout 1200x2670 / NavigationView / ViewStub），压了毫无变化 ——
         * 真正要压的右侧互动栏、底部信息条根本不在视频的兄弟位置。
         *
         * 现在分两步：
         *   1) 槽位（组件显隐 / 单项透明度 / 自定义清单）照旧各自乘全局系数；
         *   2) 浮层根容器（7.4.7.32 的 i3x / i3y）子树里，**逐节点**压暗，
         *      兜住那些没有规则覆盖的自绘文字（见下面的 applyTreeAlpha）。
         */
        // 浮层根：全量路径**必须重新收集**。
        // 之前这里用了缓存，结果多页预加载时缓存可能指向上一集的实例（它对旧实例
        // 仍然是 allAttached），于是底部信息区（i5d 那棵树）根本没被压 ——
        // 用户看到的就是「剧名和选集条又变回 100%」。缓存只用于轻量路径与事件过滤。
        List<View> overlayRoots = collectOverlayRoot(root, global < 100);
        sRootsDecor = new java.lang.ref.WeakReference<>(root);
        sRootsCache = overlayRoots;
        boolean dimAny = global < 100;
        for (IdentityHashMap.Entry<View, int[]> e : desired.entrySet()) {
            int[] d = e.getValue();
            if (d[0] != 0) {
                continue;
            }
            if (global < 100) {
                // 单项透明度也是百分比，和全局一样走曲线，避免两套语义
                d[1] = Math.round(d[1] * alphaFactor(global));
            }
            if (d[1] < 100) {
                dimAny = true;   // 只设了单项透明度、全局 100% 时也要保持
            }
        }
        // 嵌套目标只保留最外层，否则父子各乘一次就是 0.775²≈0.6（见方法注释）
        dropNestedDimTargets(desired);
        applyDesiredDelta(desired);
        /*
         * 浮层区整体压暗：不能压容器本身 —— 实测宿主会持续把控制栏容器的 alpha
         * 重置回 1.0，写进去等于没写（这就是「透明度怎么拉都不动」的真正原因）。
         * 改成对容器子树里的**每个绘制节点**（叶子视图 / 有背景的容器）单独 setAlpha：
         * 这些控件的 alpha 宿主不碰，写一次就能保持。
         * 播放页有两个平级容器（i3y 顶部/右侧、i5d 底部信息与选集），都要压。
         * 弹幕子树整段跳过（弹幕有自己的透明度设置，不归这里管）。
         *
         * 关掉时才还原。**找不到根容器不还原** —— 页面切换、控件暂时收起、
         * 刚 inflate 还没量尺寸都会让本轮结果为 null，这时候把上一轮压好的
         * alpha 还回去，视觉上就是「每次返回都闪一下亮度」。
         */
        if (global >= 100) {
            restoreTreeAlpha();
        } else if (overlayRoots != null && !overlayRoots.isEmpty()) {
            float factor = alphaFactor(global);
            IdentityHashMap<View, Boolean> blocked = collectDimAncestors(desired);
            for (View r : overlayRoots) {
                applyTreeAlpha(r, factor, desired, 0, blocked);
            }
        }
        auditDimTargets(desired, global);
        auditWatermark(root, a);
        // 进入浮层后「永久固定」：绘制前校准一次，宿主自己淡入/重置也压得住。
        ensurePreDrawAlpha(root, dimAny);
        long costWrite = SystemClock.uptimeMillis() - t1;
        applyBottomTabs(root, a);
        applyIdleClear(root, a);
        applyNavAutoHide(a);
        applyStatusBarAutoHide(a);
        logApplyCost(SystemClock.uptimeMillis() - t0, costWrite);

        // 记下「这一轮到底管了哪些视图」。下一轮若没有新视图挂载，只重写这批即可。
        perfTraversal();
        MANAGED.clear();
        MANAGED.putAll(desired);
        sManagedFactor = alphaFactor(global);
        sManagedAct = new WeakReference<>(a);
        sManagedSeq = sAttachSeq;
        sLastFullAt = SystemClock.uptimeMillis();
        sPerfFull++;
    }

    /**
     * 「界面透明度」滑杆值 → 实际 alpha 系数。
     *
     * <p>直接用百分比（29% 就是 0.29）在真机上过低：底部剧名的白字只剩
     * 73/255 亮度，用户反馈「29% 完全不显示、完全看不清」。这里改开方映射 ——
     * 0 仍然是完全隐藏、100% 不变，中间段整体抬高：
     * 29% → 约 54%，50% → 约 71%，既明显变淡又保证可读。
     */
    private static float alphaFactor(int v) {
        if (v >= 100) {
            return 1f;
        }
        if (v <= 0) {
            return 0f;
        }
        return (float) Math.sqrt(v / 100.0);
    }

    /**
     * 把所有要匹配的东西汇成任务表：内置槽位 + 自定义清单。
     * 全量与子树应用共用，保证两边的匹配语义完全一致。
     */
    private static List<Task> buildTasks(Activity a, int global, List<TaskGroup> groups) {
        List<Task> tasks = new ArrayList<>();
        for (int i = 0; i < Config.SLOT_KEYS.length; i++) {
            String key = Config.SLOT_KEYS[i];
            boolean hide = Config.overlayHide(a, key);
            int alpha = Config.overlayAlpha(a, key);
            if (!hide && alpha >= 100 && global >= 100) {
                continue;   // 没勾隐藏、自身不透明、全局也没拉低 → 保持宿主原样
            }
            TaskGroup g = new TaskGroup("[slot]" + key,
                    "[slot]" + key + " " + join(Config.SLOT_RULES[i]));
            groups.add(g);
            // 全局系数**不在这里乘**：命中视图可能已经被「浮层区逐节点压暗」压过一次
            // （见 applyTreeAlpha），在这里再乘会平方。统一放到命中后的
            // allocateGlobal 里按「是否已由槽位接管」分配。
            int eff = alpha;
            // 同款商品入口 / 直播卡片用 GONE：它们都是独立整块，
            // 保留 INVISIBLE 占位会在信息流里留出一道空白。
            boolean goneSlot = "seedentry".equals(key) || "live".equals(key);
            for (String rule : Config.SLOT_RULES[i]) {
                addTask(tasks, g, rule, hide, eff, goneSlot);
            }
        }

        for (String[] it : Config.overlayList(a)) {
            boolean hide = "1".equals(it[1]);
            int alpha = 100;
            try {
                alpha = Integer.parseInt(it[2]);
            } catch (Throwable ignored) {
            }
            if (!hide && alpha >= 100 && global >= 100) {
                continue;
            }
            TaskGroup g = new TaskGroup("[list]" + it[0], "[list]" + it[0]);
            groups.add(g);
            // 自定义清单项用 GONE：用户单独挑出来要藏的就是小件，
            // 藏了还留一块占位空缺会看着别扭（v2.67 用户反馈）。
            addTask(tasks, g, it[0], hide, alpha, true);
        }
        return tasks;
    }

    /**
     * 记录一次全树应用的耗时（限流：3 秒最多一条）。
     * 用于确认「新视图挂载即时补应用」的限流间隔是否安全 ——
     * 单次若已达十几毫秒，就说明不能把间隔压得太小。
     */
    private static volatile long sLastCostLogAt;
    /** 自上次落盘以来，由「新视图挂载」触发的即时补应用次数（诊断用）。 */
    private static volatile int sFastApplyCount;
    /** 自上次落盘以来，周期性重应用的次数（诊断用）。 */
    private static volatile int sLoopApplyCount;

    private static void logApplyCost(long cost, long costWrite) {
        long now = SystemClock.uptimeMillis();
        if (now - sLastCostLogAt < 3000L) {
            return;
        }
        sLastCostLogAt = now;
        int fast = sFastApplyCount;
        int loop = sLoopApplyCount;
        sFastApplyCount = 0;
        sLoopApplyCount = 0;
        // 只在「有挂载触发的补应用」时落盘 —— 纯观看期间不会有补应用，
        // 这样既能看到切页时的补应用频率，又不会每分钟刷几十行日志。
        if (fast <= 0) {
            return;
        }
        logFile("apply cost " + cost + "ms (其中写状态 " + costWrite
                + "ms / 3s 内: 挂载触发 " + fast + " 次 / 周期 " + loop + " 次)");
    }

    /* ------------------------------------------------------------------ */
    /* 底部标签栏：按标签文字单独隐藏 BottomTabBarLayout 的直接子节点          */
    /* ------------------------------------------------------------------ */

    /** 收集底部标签容器。每个 tab 是 BottomTabBarLayout 的直接子节点，
     *  内含 ScaleTextView id=gbx 显示标签文字（首页/剧场/我的…）。 */
    private static List<View> bottomTabItems(ViewGroup root) {
        List<View> out = new ArrayList<>();
        try {
            List<View> bars = collectByClassSuffix(root, "com.dragon.read.widget.BottomTabBarLayout");
            for (View bar : bars) {
                if (!(bar instanceof ViewGroup)) {
                    continue;
                }
                ViewGroup g = (ViewGroup) bar;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c != null && firstText(c, 6) != null) {
                        out.add(c);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 供面板枚举当前底部标签文字（去重、保序）。 */
    public static List<String> bottomTabLabels(Activity a) {
        List<String> out = new ArrayList<>();
        if (!isHost(a)) {
            return out;
        }
        View decor = a.getWindow().getDecorView();
        if (decor instanceof ViewGroup) {
            for (View v : bottomTabItems((ViewGroup) decor)) {
                String t = firstText(v, 6);
                if (t != null && !out.contains(t)) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    /**
     * 按配置隐藏底部标签。这里用 **GONE** 而不是浮层的 INVISIBLE ——
     * 标签栏要的是「腾地方」，剩下的标签自动摊满整行；两种语义相反是刻意的。
     * 可见性归属规则与 applyDesired 相同：只在「我们要藏」与
     * 「恢复我们自己藏过的」两种情况下动手，宿主自己的行为一律不碰。
     */
    /** 底部标签缓存：容器与 tab 实例稳定，重建（实例摘下窗口）后才重新解析。 */
    private static final WeakHashMap<ViewGroup, List<View>> TAB_CACHE = new WeakHashMap<>();

    private static boolean allAttached(List<View> views) {
        if (views == null || views.isEmpty()) {
            return false;
        }
        for (View v : views) {
            if (v == null || !v.isAttachedToWindow()) {
                return false;
            }
        }
        return true;
    }

    private static void applyBottomTabs(ViewGroup root, Activity a) {
        List<View> tabs = TAB_CACHE.get(root);
        if (!allAttached(tabs)) {
            tabs = bottomTabItems(root);
            TAB_CACHE.put(root, tabs);
        }
        if (tabs.isEmpty()) {
            return;
        }
        HashSet<String> hide = new HashSet<>();
        for (String s : Config.hiddenBottomTabs(a).split("\\|")) {
            s = s.trim();
            if (!s.isEmpty()) {
                hide.add(s);
            }
        }
        for (View tab : tabs) {
            String label = firstText(tab, 6);
            boolean want = label != null && hide.contains(label);
            boolean weHid = Boolean.TRUE.equals(tab.getTag(TAG_BTAB_WEHID));
            if (want && !weHid) {
                if (tab.getVisibility() == View.VISIBLE) {
                    // 只藏宿主正常显示的；原值必然是 VISIBLE，恢复时直接置回即可
                    tab.setTag(TAG_BTAB_WEHID, Boolean.TRUE);
                    tab.setVisibility(View.GONE);
                    hit("[btab]" + label, "btab:" + label, tab, a);
                }
            } else if (!want && weHid) {
                tab.setTag(TAG_BTAB_WEHID, null);
                tab.setVisibility(View.VISIBLE);
            }
        }
    }

    /** 供面板显示导航栏状态（诊断用）。全部基于 insets 实测，不靠推断。 */
    public static String navBarStatus(Activity a) {
        if (a == null || !isHost(a)) {
            return "（未在红果内）";
        }
        try {
            StringBuilder sb = new StringBuilder();
            int h = navBarHeight(a);
            boolean vis = !navBarHiddenNow(a);
            sb.append("导航栏高度 ").append(h).append("px")
                    .append(" · 当前").append(vis ? "可见" : "已隐藏");
            sb.append(" · ").append(Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(a))
                    ? "本模块已接管" : "未接管");
            try {
                int m = android.provider.Settings.Secure.getInt(
                        a.getContentResolver(), "navigation_mode");
                sb.append(" · ").append(m == 2 ? "手势导航" : (m == 0 ? "三键导航" : "mode=" + m));
            } catch (Throwable ignored) {
            }
            if (h <= 0) {
                sb.append("（本机未上报导航栏 insets，暂不可控）");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }

    /** 供面板显示：开关是否处于「App 内已生效」状态。 */
    public static String navBarEnableState() {
        if (sForegroundCount <= 0) {
            return "（App 不在前台，导航栏已恢复）";
        }
        return "已生效 · 红果内全程隐藏，退出红果时自动恢复";
    }

    /* ------------------------------------------------------------------ */
    /* 清屏 + 空闲 10 秒：自动收起其余控件，触摸即恢复（仅二级播放页）          */
    /* ------------------------------------------------------------------ */

    /** 仅二级短剧播放页（竖屏）。横屏是另一个 Activity，天然不参与。 */
    private static boolean isPlayPage(Activity a) {
        return a.getClass().getName().endsWith(".shortvideo.impl.ShortSeriesActivity");
    }

    /**
     * 清屏是否开着：参考「清屏会藏、平时常驻」的控件（弹幕入口 / 热评行 / 标题行）。
     * 实测（7.3.9.32）宿主清屏时这些视图**自身的 visibility 仍是 VISIBLE**，
     * 被藏掉的是公共祖先容器 —— 所以必须用 isShown()（沿祖先链）判断，
     * 配合「屏幕内坐标」排除页外预 inflation 实例。
     */
    /** 清屏参考视图缓存：实例仍挂在窗口上就直接复用，不再每轮做全树解析。 */
    private static final WeakHashMap<ViewGroup, List<View>> CS_REFS = new WeakHashMap<>();
    private static final WeakHashMap<ViewGroup, List<View>> CS_RIGHT = new WeakHashMap<>();
    /** 右侧栏解析时的挂载序号：空结果也缓存，避免每轮重复做 4 次全树扫描。 */
    private static final WeakHashMap<ViewGroup, Long> CS_RIGHT_SEQ = new WeakHashMap<>();
    /** 右侧栏上次解析时刻（空结果重试用）。 */
    private static final WeakHashMap<ViewGroup, Long> CS_RIGHT_AT = new WeakHashMap<>();
    /** 清屏探测节流：清屏状态变化是秒级操作，5 秒探测一次足够。 */
    private static final WeakHashMap<Activity, Long> CS_PROBE_AT = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Boolean> CS_PROBE_LAST = new WeakHashMap<>();

    /**
     * 直接读宿主自己的「清屏播放」状态（lv4.g.X() → sc5.h.f504623a）。
     *
     * <p>7.4.7.32 上宿主无操作一段时间会把**全部**浮层（包括右侧互动栏）一起自动收起，
     * 旧的「参考视图 + 右侧栏都不可见 = 清屏」判据会被这种正常自动隐藏骗到 ——
     * 表现就是「没点清屏却自己进入清屏、点一下屏幕又恢复」（v3.88 用户反馈）。
     * 宿主 MorePanel 自己也是用这个状态在「清屏播放 / 退出清屏」之间切换，
     * 所以直接读它最准确。取不到（旧版本/类名变化）返回 null，交回旧判据兜底。
     */
    private static Boolean hostClearScreenState(Activity a) {
        try {
            Object fm = a.getClass().getMethod("getSupportFragmentManager").invoke(a);
            if (fm == null) {
                return null;
            }
            int w = a.getResources().getDisplayMetrics().widthPixels;
            int h = a.getResources().getDisplayMetrics().heightPixels;
            return findHostClearState(fm, w, h, 0);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Boolean findHostClearState(Object fm, int w, int h, int depth) {
        if (fm == null || depth > 4) {
            return null;
        }
        try {
            Object listObj = fm.getClass().getMethod("getFragments").invoke(fm);
            if (!(listObj instanceof List)) {
                return null;
            }
            Boolean fallback = null;
            for (Object f : (List<?>) listObj) {
                if (f == null) {
                    continue;
                }
                if (f.getClass().getName().endsWith("ShortSeriesSingleFragment")) {
                    boolean resumed = false;
                    try {
                        resumed = Boolean.TRUE.equals(
                                f.getClass().getMethod("isResumed").invoke(f));
                    } catch (Throwable ignored) {
                    }
                    boolean onScreen = false;
                    try {
                        Object v = f.getClass().getMethod("getView").invoke(f);
                        if (v instanceof View) {
                            int[] loc = new int[2];
                            ((View) v).getLocationOnScreen(loc);
                            onScreen = ((View) v).getWidth() > 0
                                    && loc[0] > -w && loc[0] < w
                                    && loc[1] > -h && loc[1] < h;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (onScreen || resumed) {
                        Object r = f.getClass().getMethod("X").invoke(f);
                        if (r instanceof Boolean) {
                            if (onScreen) {
                                return (Boolean) r;
                            }
                            if (fallback == null) {
                                fallback = (Boolean) r;
                            }
                        }
                    }
                }
                try {
                    Object child = f.getClass().getMethod("getChildFragmentManager").invoke(f);
                    Boolean sub = findHostClearState(child, w, h, depth + 1);
                    if (sub != null) {
                        return sub;
                    }
                } catch (Throwable ignored) {
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean clearScreenOn(ViewGroup root, Activity a, int[] size, StringBuilder dbg) {
        Boolean hostCs = hostClearScreenState(a);
        if (hostCs != null) {
            if (dbg != null) {
                dbg.append(" hostCs=").append(hostCs);
            }
            return hostCs;
        }
        /*
         * 「清屏是否开启」不能只看控制栏那几条参考视图是否 !isShown()。
         *
         * 宿主自己在**播放中无操作几秒后就会把控制栏收起**，此时弹幕输入条 /
         * 热评行 / 标题行同样变成 !isShown() —— 于是被误判成「清屏已开」，
         * 模块随之把组件整层藏掉。用户看到的就是「停留时间长组件自己消失，
         * 有时候又不消失」（取决于有没有一直点屏幕），而他从没开过清屏。
         *
         * 区分办法：干净的清屏会把**所有**浮层收起，**包括右侧互动栏**；
         * 而「控制栏自动隐藏」只收起顶部/底部那一条，右侧互动栏照旧可见。
         * 所以把「右侧互动栏也不可见」作为**必要条件**。
         * 找不到右侧互动栏（如首页某些卡片）时返回 false，即不认为是清屏 —— 宁可不隐藏。
         */
        boolean rightHidden = rightColumnHidden(root, size, dbg);
        /*
         * 参考视图按「是否仍挂在窗口上」缓存：页面没有重建时，每轮只做 O(1) 的
         * isShown() 读取；只有实例被摘下窗口才重新解析。原实现每 1.2 秒做 4 次全树遍历。
         */
        List<View> refs = CS_REFS.get(root);
        if (!allAttached(refs)) {
            refs = new ArrayList<>();
            resolveInto(root, "cls:com.dragon.read.component.shortvideo.danmaku.PublishDanmakuEntranceView",
                    size, refs);
            resolveInto(root, "cls:com.dragon.read.component.shortvideo.impl.comment.view.InfoPanelHotCommentView",
                    size, refs);
            resolveInto(root, "id:g41", size, refs);
            CS_REFS.put(root, refs);
        }
        for (View v : refs) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            boolean onScreen = loc[0] > -v.getWidth() && loc[0] < size[0]
                    && loc[1] > -v.getHeight() && loc[1] < size[1];
            if (dbg != null) {
                dbg.append(' ').append(simpleName(v.getClass().getName()))
                        .append("@").append(loc[1])
                        .append(":v").append(v.getVisibility())
                        .append("/s").append(v.isShown() ? 1 : 0)
                        .append("/a").append(String.format(Locale.US, "%.2f", v.getAlpha()))
                        .append(onScreen ? "*" : "");
            }
            if (onScreen && !v.isShown()) {
                // 控制栏那几条参考视图被收起时**还必须**右侧互动栏也不可见，才算清屏 ——
                // 否则只是宿主的控制栏自动隐藏（那不该触发清屏式的整层隐藏）
                return rightHidden;
            }
        }
        return false;
    }

    /**
     * 右侧互动栏是否不可见 —— 作为「清屏已开」的必要条件。
     * 依据见 {@link #clearScreenOn} 的注释：控制栏自动隐藏不会带走右侧互动栏
     * （7.3.9.32 实测：清屏关 + 控制栏自动隐藏 62s 后，ShortSeriesRightView 仍 isShown=true）。
     *
     * <p><b>「当前页」判定只能用纵向坐标。</b>
     * 清屏把右侧栏 GONE 后横向几何不可靠：v2.62 用
     * {@code loc[0] > -v.getWidth()} 直接恒假（右侧栏被清屏后 onScreen 全灭，
     * 清屏判定整体失效）；v2.63 首版放宽为 {@code >= 0} 赌 left 清零，实机仍失败。
     * 而 y 实测保留完好（三份 -234/2436/5106），见方法体内注释。
     */
    private static boolean rightColumnHidden(ViewGroup root, int[] size, StringBuilder dbg) {
        List<View> bars = CS_RIGHT.get(root);
        Long cachedSeq = CS_RIGHT_SEQ.get(root);
        Long cachedAt = CS_RIGHT_AT.get(root);
        long now = SystemClock.uptimeMillis();
        /*
         * 空结果不能只按挂载序号缓存：进页面那一刻右侧栏往往还没挂上，
         * 一旦把「空」缓存下来、而之后又没有任何挂载事件，就会永远解析不到
         * （实测 idle dbg 的 cs 恒为 false，就是这么来的）。
         * 这里对空结果加 3 秒重试，既不会每轮全树扫描，又能自愈。
         */
        boolean stale = cachedAt == null || now - cachedAt >= 3000L;
        if (!allAttached(bars) && (cachedSeq == null || cachedSeq.longValue() != sAttachSeq || stale)) {
            CS_RIGHT_SEQ.put(root, sAttachSeq);
            CS_RIGHT_AT.put(root, now);
            /*
             * 必须和「右侧互动栏」槽位用同一套锚点。
             *
             * <p>这里原先写死旧类名 {@code ShortSeriesRightView}，7.4.7.32 上
             * 该类仍在包里但**已不出现在视图树**（槽位实际靠 {@code id:hlg} 命中）。
             * 于是 collectByClassSuffix 永远返回空 → 本方法恒 false →
             * {@link #clearScreenOn} 恒 false → 「清屏 10 秒自动收起」永远不触发。
             * 这就是「清屏省心看着失效」的真正原因：判据和匹配规则脱节了。
             */
            List<View> all = new ArrayList<>();
            for (int i = 0; i < Config.SLOT_KEYS.length; i++) {
                if (!"right".equals(Config.SLOT_KEYS[i])) {
                    continue;
                }
                for (String rule : Config.SLOT_RULES[i]) {
                    List<View> one = new ArrayList<>();
                    try {
                        resolveInto(root, rule, size, one);
                    } catch (Throwable ignored) {
                    }
                    for (View v : one) {
                        if (!all.contains(v)) {
                            all.add(v);
                        }
                    }
                }
                break;
            }
            bars = all;
            CS_RIGHT.put(root, bars);
            // 一次性证据：右侧栏到底解析到几个实例。0 说明锚点又和宿主脱节了。
            logFile("cs-right: n=" + bars.size() + " @" + size[0] + "x" + size[1]);
        }
        for (View v : bars) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            /*
             * 「当前页」判定只用纵向位置：v2.63 首版曾把 x 下界放宽为 >= 0
             * （赌清屏 GONE 后 left 清零），实机仍判不出 —— 说明横向几何
             * 被清成的不是 0（具体值未知）。而 y 实测保留完好
             * （清屏后三份 y = -234 / 2436 / 5106，屏高 2670）：
             * 当前页那份落在 [0, 屏高) 内，上下页实例一负一超，天然区分。
             */
            boolean onScreen = loc[1] >= 0 && loc[1] < size[1];
            if (dbg != null) {
                dbg.append(" right@").append(loc[0]).append(',').append(loc[1])
                        .append(':').append(v.getWidth()).append('x').append(v.getHeight())
                        .append(":s").append(v.isShown() ? 1 : 0)
                        .append(onScreen ? "*" : "");
            }
            if (onScreen && !v.isShown()) {
                return true;
            }
        }
        return false;
    }

    /** 触摸即时恢复（onTouch 在 ACTION_DOWN 时调用，不等周期循环）。 */
    private static void restoreIdleHidden(Activity a) {
        FORCED_CS.remove(a);
        FORCED_HIDE_SEQ.remove(a);
        FORCED_HIDE_AT.remove(a);
        List<View> hid = IDLE_HIDDEN.remove(a);
        if (hid == null || hid.isEmpty()) {
            return;
        }
        int n = 0;
        for (View v : hid) {
            if (Boolean.TRUE.equals(v.getTag(TAG_IDLE_WEHID))) {
                v.setTag(TAG_IDLE_WEHID, null);
                v.setVisibility(View.VISIBLE);
                n++;
            }
        }
        if (n > 0) {
            logFile("idle: touch -> restore " + n);
        }
    }

    /**
     * 清扫空闲隐藏记录，剔除已经失效的条目，**并返回剔除条数**。
     *
     * <p><b>为什么需要清扫：</b>切到下一集时宿主会重建（或复用）组件视图 ——
     * 旧实例要么被销毁摘下窗口，要么被 {@code setVisibility(VISIBLE)} 重新显示。
     * 这两种情况下旧的 {@link #IDLE_HIDDEN} 都不能再代表「当前处于隐藏态」，
     * 否则 {@link #applyIdleClear} 每轮都在提前 return，新一页的组件永远没人管
     * （用户看到的正是「切下一集，组件又冒出来了」）。
     *
     * <p><b>有效性只看两件事：</b>还挂在窗口上、且可见性仍是我们设的 INVISIBLE。
     * 刻意**不判屏幕坐标** —— 预加载的相邻页实例本来就带着 INVISIBLE 留在树上，
     * 它们不是「失效」，把它们一并清掉反而会让触摸恢复漏掉这些视图。
     *
     * <p>失效条目按「解除本模块干预」处理：清标记 + 恢复成 VISIBLE。
     * 与 {@link #restoreIdleHidden}（触摸恢复，用户明确要看回来）不同，
     * 这里可能是宿主自己改成 GONE 的，不能无条件点亮。
     */
    private static int sweepIdleRecord(Activity a) {
        List<View> hid = IDLE_HIDDEN.remove(a);
        if (hid == null || hid.isEmpty()) {
            return 0;
        }
        List<View> kept = new ArrayList<>(hid.size());
        int dropped = 0;
        for (int i = 0, n = hid.size(); i < n; i++) {
            View v = hid.get(i);
            if (v == null) {
                dropped++;
                continue;
            }
            if (v.isAttachedToWindow() && v.getVisibility() == View.INVISIBLE
                    && Boolean.TRUE.equals(v.getTag(TAG_IDLE_WEHID))) {
                kept.add(v);
                continue;
            }
            dropped++;
            if (Boolean.TRUE.equals(v.getTag(TAG_IDLE_WEHID))) {
                v.setTag(TAG_IDLE_WEHID, null);
                // 只解除「本模块把它藏起来」这一层：INVISIBLE 复原成 VISIBLE。
                // 若当前是 GONE，那是宿主自己收起的（清屏行为），**不能点亮** ——
                // 点亮等于把宿主的清屏状态顶掉。
            }
            if (v.getVisibility() == View.INVISIBLE) {
                v.setVisibility(View.VISIBLE);
            }
        }
        if (!kept.isEmpty()) {
            IDLE_HIDDEN.put(a, kept);
        }
        if (dropped > 0) {
            // 只在真的发生（切集/宿主重建视图）时才落一行，1.2s 一轮的循环不刷屏
            logFile("idle: stale record " + dropped + "/" + hid.size() + " dropped (episode switch");
        }
        return dropped;
    }

    /**
     * 周期调用：清屏开着且超过 {@link #IDLE_HIDE_MS} 无触摸 →
     * 把槽位 + 自定义清单命中的、当前可见的实例整层收起（INVISIBLE，保留占位）。
     * 与清屏的宿主行为互不冲突：宿主藏的我们不动，我们藏的靠触摸恢复。
     */
    private static void applyIdleClear(ViewGroup root, Activity a) {
        /*
         * 双指清屏是用户的持久意图：切集/宿主重建整层视图后，新冒出来的控件
         * 必须继续收起，直到用户缩小或轻点恢复。这里按挂载序号做增量重扫：
         * 没有新视图挂载时不做任何全树遍历，切集（有新视图）时才重扫一次。
         */
        if (Boolean.TRUE.equals(FORCED_CS.get(a))) {
            /*
             * 双指清屏下暂停 → 临时显示控件（用户明确要求「暂停会恢复」）；
             * 继续播放后由 onPlayStateChanged 重置序号，这里会立刻重新收起。
             */
            if (PlayerTweaks.isPaused() && hasVideoOverlay(a)) {
                return;
            }
            /*
             * 两个触发条件，缺一不可：
             *   1) 有新的视图挂载（宿主重建整层浮层）→ 立刻重藏，零延迟；
             *   2) 距上次重藏超过 FORCED_REHIDE_MS → 兜底。
             * 第 2 条是修「切下一集清屏丢了」的关键：切集时宿主通常只把
             * 复用实例的可见性改回 VISIBLE，不会触发任何挂载事件。
             */
            Long seq = FORCED_HIDE_SEQ.get(a);
            Long at = FORCED_HIDE_AT.get(a);
            long now = SystemClock.uptimeMillis();
            boolean newViews = seq == null || seq.longValue() != sAttachSeq;
            boolean stale = at == null || now - at >= FORCED_REHIDE_MS;
            if (newViews || stale) {
                /*
                 * 先清扫失效记录：连续追剧几十集时宿主会不断换掉整页实例，
                 * 不扫的话 IDLE_HIDDEN 会一直强引用已摘下的旧视图（内存泄漏）。
                 * 这一步只判「还挂着 + 仍是我们设的 INVISIBLE」，开销 O(K)。
                 */
                sweepIdleRecord(a);
                int n = hideControlsNow(a, root);
                FORCED_HIDE_SEQ.put(a, sAttachSeq);
                FORCED_HIDE_AT.put(a, now);
                if (n > 0) {
                    logFile("pinch: re-hide " + n);
                }
            }
            return;
        }
        if (!isPlayPage(a)) {
            return;
        }
        if (!Config.idleHideOn(a)) {
            // 双指清屏是独立意图，不因「清屏后自动收起」关闭而被撤销
            if (!Boolean.TRUE.equals(FORCED_CS.get(a))) {
                restoreIdleHidden(a);
            }
            return;
        }
        List<View> hid = IDLE_HIDDEN.get(a);
        if (hid != null && !hid.isEmpty()) {
            /*
             * 记录还在。先剔掉已经失效的条目（视图被宿主销毁摘下窗口、
             * 或可见性被宿主改回 VISIBLE），让下面能按新一页的视图重新收起。
             *
             * 这里**故意不因 dropped==0 就 return**：记录完好只说明「上次藏的那批还在」，
             * 不代表「当前没有新视图冒出来」—— 切集恰恰是宿主换掉整批实例的时刻，
             * 旧记录完全可能整体存活而新的一批同时可见。早退 = 漏藏（实测复现过）。
             * 代价是隐藏态下每轮多一次全树遍历（~13ms），换来的是不会漏。
             *
             * 也不重置 LAST_TOUCH：自动连播切集没有触摸事件，用户确实没碰过屏幕，
             * 不该因为切集重新计时（否则要再等 clearIdleSec 才藏，等于没修）。
             */
            sweepIdleRecord(a);
        }
        int[] size = screenSize(a, root);
        StringBuilder dbg = new StringBuilder();
        long nowProbe = SystemClock.uptimeMillis();
        Long probedAt = CS_PROBE_AT.get(a);
        boolean cs;
        if (probedAt != null && nowProbe - probedAt < 5000L) {
            cs = Boolean.TRUE.equals(CS_PROBE_LAST.get(a));
        } else {
            cs = clearScreenOn(root, a, size, dbg);
            CS_PROBE_AT.put(a, nowProbe);
            CS_PROBE_LAST.put(a, cs);
        }
        long bucket = SystemClock.uptimeMillis() / 60000L;
        if (bucket != LAST_IDLE_DBG) {
            LAST_IDLE_DBG = bucket;
            Long t0 = LAST_TOUCH.get(a);
            logFile("idle dbg: cs=" + cs + " sinceTouch="
                    + (t0 == null ? -1 : SystemClock.uptimeMillis() - t0) + dbg);
        }
        /*
         * 「清屏开着」用**记忆锁**而不是 cs 的瞬时值。
         *
         * 踩过的坑：切集瞬间宿主要重建整棵浮层，cs 会短暂地翻成 false
         * （实测日志 `stale record` 刚触发，紧接着 `cs=false` 直接 return，
         * 于是这一轮白清、组件在屏上挂了十几秒，直到 cs 自己恢复）。
         * 同一个 bug 因此表现时好时坏 —— 取决切集那一瞬宿主重建到哪一步了。
         *
         * cs 的语义其实是「用户开着清屏」这个**持久意图**，切集导致的瞬时 false
         * 只是重建过程的中间态，不该把它当成「用户关掉了清屏」。
         * 触摸会刷新 LAST_TOUCH 并重置锁 —— 用户真要恢复时一定会先碰屏幕，
         * 这正是 restoreIdleHidden 的触发条件，两者本来就该同步。
         */
        if (cs) {
            IDLE_CS_LOCK.put(a, Boolean.TRUE);
        } else if (!Boolean.TRUE.equals(IDLE_CS_LOCK.get(a))) {
            return;   // 从未见过清屏开启（用户没开），不隐藏
        }
        Long t = LAST_TOUCH.get(a);
        if (t == null) {
            LAST_TOUCH.put(a, SystemClock.uptimeMillis());   // 进页即起表
            return;
        }
        if (SystemClock.uptimeMillis() - t < idleHideMs(a)) {
            return;
        }

        int hidden = hideControlsNow(a, root);
        if (hidden > 0) {
            logFile("idle: clear-screen " + (idleHideMs(a) / 1000) + "s -> hide " + hidden);
        }
    }

    /**
     * 把当前屏上可见的槽位/清单控件收起（INVISIBLE，保留占位），记进 IDLE_HIDDEN。
     * 返回本次新藏的数量。清屏空闲计时与双指清屏共用同一套逻辑。
     */
    private static int hideControlsNow(Activity a, ViewGroup root) {
        int[] size = screenSize(a, root);
        // 同样汇成任务表，一次遍历收齐（合并前这里是 20~40 次全树遍历）
        List<Task> tasks = new ArrayList<>();
        TaskGroup g = new TaskGroup("", "");
        for (int i = 0; i < Config.SLOT_KEYS.length; i++) {
            for (String rule : Config.SLOT_RULES[i]) {
                addTask(tasks, g, rule, false, 100);
            }
        }
        for (String[] it : Config.overlayList(a)) {
            addTask(tasks, g, it[0], false, 100);
        }
        // 清屏后仍留在屏上的：顶栏（plbar 已含）、选集条（id:hh 已含）之外，还有细进度条
        addTask(tasks, g, "id:i47", false, 100);
        addTask(tasks, g, "id:i97", false, 100);   // 7.4.7.32 的进度条容器
        addTask(tasks, g, "id:short_series_seek_bar_view", false, 100);   // GP 7.4.3.32 进度条容器
        List<View> targets = new ArrayList<>();
        runMatch(root, tasks, size, null, targets, null);
        List<View> toHide = new ArrayList<>();
        for (View v : targets) {
            if (v.getVisibility() != View.VISIBLE || !v.isShown()) {
                continue;   // 宿主已收起 / 页外实例
            }
            if (Boolean.TRUE.equals(v.getTag(TAG_WEHID))) {
                continue;   // 槽位隐藏：模块自己的常规隐藏，不归空闲清屏管
            }
            /*
             * TAG_IDLE_WEHID **不能**在这里无条件跳过。
             *
             * 坑：切到下一集时宿主可能**复用同一批视图实例**，只把可见性改回 VISIBLE
             * —— tag 还留在上面（tag 挂在 View 上，实例复用就一直带着）。
             * 旧写法「有 tag 就跳过」于是把这些**当前可见**的视图放过，
             * 结果是：切集后组件明明在屏上，却因为身上的旧标记而被判定为
             * 「已经藏好了」，再也不被收起 —— 正是「切下一集组件就冒出来」。
             *
             * 正确语义：tag 只用于**恢复时辨认归属**，判断「是否已藏」要看实际可见性。
             * 而上面已经排除了所有非 VISIBLE 的视图，走到这里的一定是可见的，
             * 所以只需判断「有没有待恢复记录」，有就先补进记录再照常收起。
             */
            if (Boolean.TRUE.equals(v.getTag(TAG_IDLE_WEHID))) {
                List<View> rec = IDLE_HIDDEN.get(a);
                if (rec == null) {
                    rec = new ArrayList<>();
                    IDLE_HIDDEN.put(a, rec);
                }
                if (!rec.contains(v)) {
                    rec.add(v);   // 复用实例：把「需要恢复」的归属重新登记回去
                }
            }
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            boolean onScreen = loc[0] > -v.getWidth() && loc[0] < size[0]
                    && loc[1] > -v.getHeight() && loc[1] < size[1];
            if (onScreen) {
                toHide.add(v);
            }
        }
        if (toHide.isEmpty()) {
            return 0;
        }
        /*
         * 7.4.7.32 把浮层收进了两个容器（i3y 顶部/右侧、i5d 底部），槽位规则只命中
         * 里面的一部分节点 —— 双指清屏「藏了 9 个但还是有大片控件留着」就是这个原因。
         * 这里把浮层根容器一并藏掉，保证真的一屏干净；根容器不含视频 Surface
         * （collectOverlayRoot 已经过滤）。
         */
        List<View> roots = collectOverlayRoot(root, true);
        if (roots != null) {
            for (View r : roots) {
                if (r.getVisibility() != View.VISIBLE || !r.isShown()) {
                    continue;
                }
                if (Boolean.TRUE.equals(r.getTag(TAG_WEHID))) {
                    continue;
                }
                if (!toHide.contains(r)) {
                    toHide.add(r);
                }
            }
        }
        for (View v : toHide) {
            v.setTag(TAG_IDLE_WEHID, Boolean.TRUE);
            v.setVisibility(View.INVISIBLE);
        }
        /*
         * 合并而不是直接 put：清扫后**仍然有效**的旧实例（相邻页预加载的那些）
         * 已经被 sweepIdleRecord 放回 IDLE_HIDDEN，直接覆盖会让它们从记录里消失 ——
         * 而它们的可见性仍是 INVISIBLE，触摸恢复只遍历记录，于是永远回不来。
         */
        List<View> kept = IDLE_HIDDEN.get(a);
        if (kept == null || kept.isEmpty()) {
            IDLE_HIDDEN.put(a, toHide);
        } else {
            List<View> merged = new ArrayList<>(kept);
            for (View v : toHide) {
                if (!merged.contains(v)) {
                    merged.add(v);
                }
            }
            IDLE_HIDDEN.put(a, merged);
        }
        return toHide.size();
    }

    /* ------------------------------------------------------------------ */
    /* 底部导航栏（小白条）：静置自动隐藏、触摸/下滑到底部时唤出              */
    /* ------------------------------------------------------------------ */

    /**
     * 底部导航栏（小白条）自动隐藏 —— 走系统 insets 控制器。
     *
     * <p><b>为什么不能用 setVisibility：</b>实测（小米15 / 红果 7.3.9.32）导航栏是
     * SystemUI 的**独立窗口**（{@code Window{... NavigationBar0} pkg=com.android.systemui}
     * {@code ty=NAVIGATION_BAR}），跨进程，模块拿不到它的 View，改不了。
     * 红果 {@code ScreenUtils.getCurrentNaviBarHeight()} 里那个
     * {@code findViewById(0x1020030)} 找的是**它自己窗口内**的同名占位视图，不是真小白条。
     *
     * <p>因此只能走 {@link WindowInsetsController#hide(int)}。好处是系统原生支持
     * 「隐藏 + 滑动临时唤出」——正是需求要的语义，且用
     * {@code BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE} 时滑出的是临时浮层，不来就永远不来。
     *
     * <p>红果窗口带 {@code FIT_INSETS_CONTROLLED}（实测确认），说明它没有锁死 insets，
     * 我们的调用有生效空间。
     */
    private static WindowInsetsController insetsController(Activity a) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return null;
            }
            Window w = a.getWindow();
            return w != null ? w.getInsetsController() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 隐藏导航栏。 */
    private static void hideNavBar(Activity a) {
        try {
            WindowInsetsController ic = insetsController(a);
            if (ic != null) {
                ic.hide(WindowInsets.Type.navigationBars());
                NAV_HIDDEN_MARK.put(a, Boolean.TRUE);
                // 系统会在 ~50ms 后才更新 insets，延迟回读一次确认，便于排查
                final Activity act = a;
                UI.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(act))) {
                            logFile("nav: hide reverted by host (h=" + navBarHeight(act) + ")");
                        }
                    }
                }, 500L);
                return;
            }
            // Android 11 以下：退回系统 UI flag
            View decor = a.getWindow().getDecorView();
            if (decor != null) {
                decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
                NAV_HIDDEN_MARK.put(a, Boolean.TRUE);
                logFile("nav: hide via legacy flags");
            }
        } catch (Throwable t) {
            logFile("nav hide failed: " + t);
        }
    }

    /**
     * 唤出导航栏（仅用于「开关被关掉」这一场景）。
     *
     * <p>只在「确实是本模块藏的」时才恢复 —— 宿主自己藏的不碰，沿用既有归属哲学。
     * 退出软件的场景不走这里，走 {@link #restoreNavBar}，那是无条件恢复。
     */
    private static void showNavBar(Activity a) {
        try {
            if (!Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(a))) {
                return;   // 不是我们藏的，不去动
            }
            WindowInsetsController ic = insetsController(a);
            if (ic != null) {
                ic.show(WindowInsets.Type.navigationBars());
                NAV_HIDDEN_MARK.remove(a);
                return;
            }
            View decor = a.getWindow().getDecorView();
            if (decor != null) {
                decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                        & ~View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
                NAV_HIDDEN_MARK.remove(a);
            }
        } catch (Throwable t) {
            logFile("nav show failed: " + t);
        }
    }

    /**
     * 导航栏当前是否处于「隐藏」状态。
     *
     * <p><b>不能只看 {@code isVisible()}。</b>实测（小米15）导航栏被 hide 之后，
     * 系统的 navigationBars insets 会归零，此时 {@code isVisible(navigationBars())}
     * 反而报 true —— 只按它判断会让每轮循环都重复调用 hide（实测日志 1.2 秒刷一次）。
     *
     * <p>判定顺序：先看是不是我们自己藏的（最可靠）；否则用 insets 兜底 ——
     * 系统 insets 高度归零或 isVisible 为 false 都算隐藏，避免重复操作宿主已藏的导航栏。
     */
    private static boolean navBarHiddenNow(Activity a) {
        if (Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(a))) {
            return true;
        }
        try {
            View decor = a.getWindow().getDecorView();
            WindowInsets wi = decor.getRootWindowInsets();
            if (wi == null) {
                return false;
            }
            if (!wi.isVisible(WindowInsets.Type.navigationBars())) {
                return true;
            }
            // insets 归零：系统此刻没有导航栏占位（可能是被 hide 后的状态）
            return wi.getInsets(WindowInsets.Type.navigationBars()).bottom <= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 周期调用：把导航栏钉死在隐藏态。
     *
     * <p><b>需求语义：软件内全程不显示导航栏，只有退出软件才恢复。</b>
     * 因此这里不做任何「触摸唤出 / 静置隐藏」的时间判断 —— 只要开关开着且 App 在前台，
     * 每一轮都确认它是藏着的。
     *
     * <p>为什么必须每轮确认：Android 会在这些时机**强制恢复**导航栏，
     * 单次 {@code hide()} 根本守不住 ——
     * <ul>
     *   <li>下拉通知栏 / 上滑进最近任务 / 手势导航条被系统短暂拉起；</li>
     *   <li>输入法弹出、对话框获得焦点；</li>
     *   <li>Activity 切换时 insets 重新下发。</li>
     * </ul>
     * 周期性重新 hide 是唯一可靠的压制手段。复用既有的 1.2s 重应用循环，
     * 不额外开线程。
     */
    private static void applyNavAutoHide(final Activity a) {
        if (!Config.autoHideNav(a)) {
            // 开关关掉时，把之前藏过的还回去，别留下半截状态
            if (Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(a))) {
                showNavBar(a);
            }
            return;
        }
        // App 不在前台就别压着了 —— 退出软件要让系统导航栏正常显示
        if (sForegroundCount <= 0) {
            if (Boolean.TRUE.equals(NAV_HIDDEN_MARK.get(a))) {
                showNavBar(a);
            }
            return;
        }
        if (!NAV_HIDDEN_MARK.containsKey(a)) {
            // 首次：记一条日志便于排查是否真的生效
            int h = navBarHeight(a);
            if (h > 0) {
                logFile("nav: keep-hidden engaged (h=" + h + ")");
            }
        }
        /*
         * 去重：已经藏好且未到复查时间就跳过。
         *
         * 旧实现每 1.2 秒无条件 hide（跨进程 Binder），一分钟 50 次、永不停止。
         * {@link #navBarHiddenNow} 用「归属标记 + insets」判断真实状态，
         * 系统真把它放回来时状态会变，下一轮立刻重新藏；另有 5 秒兜底复查。
         */
        long now = SystemClock.uptimeMillis();
        Long at = NAV_ASSERT_AT.get(a);
        boolean due = (at == null) || (now - at >= BAR_ASSERT_MS);
        if (!due && navBarHiddenNow(a)) {
            return;
        }
        hideNavBar(a);
        NAV_ASSERT_AT.put(a, now);
    }

    private static final WeakHashMap<Activity, Long> NAV_ASSERT_AT = new WeakHashMap<>();

    /**
     * App 进入前台：重置压制状态。
     *
     * <p>从后台回来时系统已把导航栏恢复，靠 {@link #applyNavAutoHide} 的周期压制
     * 重新藏回去；这里只维护计数，不做多余动作。
     */
    public static void onAppForeground(Activity a) {
        if (sForegroundCount++ == 0) {
            logFile("nav: app -> foreground");
        }
    }

    /**
     * App 退到后台：恢复导航栏。
     *
     * <p><b>这是需求「退出软件才显示」的落点。</b>
     * 只有整个 App 真正离开前台（计数器归零）才恢复 —— App 内部切 Activity 时
     * 新旧页面会交错 pause，计数器保证不会误判。
     */
    public static void onAppBackground() {
        sForegroundCount--;
        if (sForegroundCount > 0) {
            return;   // 还有本 App 的页面在前台，属于内部切换
        }
        sForegroundCount = 0;
        // 把所有被我们藏过的页面都还回去
        for (Activity act : new ArrayList<>(NAV_HIDDEN_MARK.keySet())) {
            if (act != null) {
                restoreNavBar(act);
            }
        }
        logFile("nav: app background -> restore nav bar");
    }

    /**
     * 无条件恢复导航栏（退出软件时用）。
     *
     * <p>与 {@link #showNavBar} 的区别：后者只在「确实是本模块藏的」时才恢复，
     * 用于开关关闭；这里是退出场景，无论标记如何都要还回去，避免留下半截状态。
     */
    private static void restoreNavBar(Activity a) {
        try {
            WindowInsetsController ic = insetsController(a);
            if (ic != null) {
                ic.show(WindowInsets.Type.navigationBars());
            } else {
                View decor = a.getWindow().getDecorView();
                if (decor != null) {
                    decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                            & ~View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
                }
            }
        } catch (Throwable t) {
            logFile("nav restore failed: " + t);
        } finally {
            NAV_HIDDEN_MARK.remove(a);
        }
    }

    /**
     * 导航栏高度（px）。从根窗口 insets 读，跨进程唯一可靠的来源。
     *
     * <p>隐藏后 insets 会归零，所以额外记一份「本页面见过的最大值」作为基线 ——
     * 边缘感应带必须用真实高度，否则隐藏后带子会缩到只剩 24dp。
     */
    private static int navBarHeight(Activity a) {
        try {
            View decor = a.getWindow().getDecorView();
            WindowInsets wi = decor.getRootWindowInsets();
            if (wi == null) {
                return 0;
            }
            Insets ins = wi.getInsets(WindowInsets.Type.navigationBars());
            int now = ins != null ? ins.bottom : 0;
            if (now > 0) {
                NAV_BASE_H.put(a, now);
                return now;
            }
            Integer base = NAV_BASE_H.get(a);
            return base == null ? 0 : base;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 全量应用时的「差量写」：只写目标集合 + 还原上一轮受管但本轮不再受管的视图。
     * 不再遍历整棵树 —— 没被模块改过的视图本来就不需要碰。
     */
    /**
     * 嵌套的压暗目标只保留**最外层**。
     *
     * <p>7.4.7.32 的右侧互动栏同时命中 `id:hlg`（外层 FrameLayout）与 `id:g8h`
     * （内层 ConstraintLayout）——两者都会被写成 0.775，父子相乘得到 0.6，
     * 于是右侧栏、全屏观看、作者声明、进度条比顶栏/剧名/选集条暗一档：
     * 实测像素峰值 <b>151 vs 197</b>（全局 60% → 应为 0.7746 → 197）。
     *
     * <p>alpha 天生向下继承，内层再写一次就是重复。这里把内层从 desired 里摘掉，
     * 它会走进 {@link #applyDesiredDelta} 的「不再被管理 → 还原原值」分支，
     * 之后的透明度完全由外层那一层承担。整条链只压一次。
     *
     * <p>只处理「透明度」项；隐藏项（d[0]==1）不参与，否则会漏藏。
     */
    private static void dropNestedDimTargets(IdentityHashMap<View, int[]> desired) {
        if (desired.size() < 2) {
            return;
        }
        List<View> drop = null;
        for (IdentityHashMap.Entry<View, int[]> e : desired.entrySet()) {
            int[] d = e.getValue();
            if (d == null || d[0] != 0 || d[1] >= 100) {
                continue;
            }
            ViewParent p = e.getKey().getParent();
            for (int i = 0; i < 24 && p instanceof View; i++) {
                int[] pd = desired.get(p);
                if (pd != null && pd[0] == 0 && pd[1] < 100) {
                    if (drop == null) {
                        drop = new ArrayList<>();
                    }
                    drop.add(e.getKey());
                    break;
                }
                p = ((View) p).getParent();
            }
        }
        if (drop != null) {
            long now = SystemClock.uptimeMillis();
            if (now - sLastNestLog >= 10000L) {
                sLastNestLog = now;
                StringBuilder sb = new StringBuilder("nest-drop n=" + drop.size());
                for (int i = 0, n = Math.min(4, drop.size()); i < n; i++) {
                    View dv = drop.get(i);
                    sb.append(" | ").append(dv.getClass().getSimpleName())
                            .append(' ').append(dv.getWidth()).append('x').append(dv.getHeight())
                            .append(" a=").append(Math.round(dv.getAlpha() * 100));
                }
                logFile(sb.toString());
            }
            for (int i = 0, n = drop.size(); i < n; i++) {
                desired.remove(drop.get(i));
            }
        }
    }

    private static long sLastNestLog;

    private static void applyDesiredDelta(IdentityHashMap<View, int[]> desired) {
        for (View v : MANAGED.keySet()) {
            if (v != null && !desired.containsKey(v)) {
                perfNode();
                applyOne(v, null);
            }
        }
        for (java.util.Map.Entry<View, int[]> e : desired.entrySet()) {
            View v = e.getKey();
            if (v != null) {
                perfNode();
                applyOne(v, e.getValue());
            }
        }
    }

    /** 对单个视图写入目标状态；d == null 表示「不再被管理，还原原值」。 */
    private static void applyOne(View v, int[] d) {
        Object origTag = v.getTag(TAG_ORIG);
        if (d != null) {
            if (!(origTag instanceof float[])) {
                // 第一次改动前记下原始 (visibility, alpha)
                origTag = new float[]{v.getVisibility(), v.getAlpha()};
                v.setTag(TAG_ORIG, origTag);
            }
            float[] orig = (float[]) origTag;
            if (d[0] == 1) {
                // 自定义清单项（d[2]==1）用 GONE 不留占位；槽位/浮层维持 INVISIBLE
                // 保留占位，避免清屏这类宿主自管浮层的重排错位（见下方说明）。
                boolean listItem = d.length > 2 && d[2] == 1;
                boolean liveCard = d.length > 3 && d[3] == 1;
                boolean wasHidden = Boolean.TRUE.equals(v.getTag(TAG_WEHID));
                v.setVisibility(listItem ? View.GONE : View.INVISIBLE);
                v.setTag(TAG_WEHID, Boolean.TRUE);
                v.setTag(TAG_LIST, listItem ? Boolean.TRUE : null);
                if (liveCard) {
                    // 只藏视图宿主仍在放直播音频：把正在播的引擎暂停掉。
                    // 信息流里直播卡就是当前播放项，暂停所有在播引擎即可静音；
                    // 滑到下一张普通卡时宿主会重新 play。
                    // 直播播放器（VeLivePlayer）独立于 TTVideoEngine，单独兜底暂停。
                    if (!wasHidden) {
                        int n = PlayerTweaks.pauseAll();
                        int m = PlayerTweaks.pauseLivePlayers();
                        logFile("live: pause engines n=" + n + " live=" + m);
                    }
                    // 关键：不是「藏起来留一张黑页」，而是从数据源把这一项删掉。
                    scheduleLiveItemRemoval(v);
                    trackLivePage(v);
                }
            } else {
                /*
                 * 只调透明度时**不要碰 visibility**。
                 *
                 * 宿主自己也在改同一批视图的可见性 ——「清屏」就是典型：点清屏它把
                 * 浮层藏起来，再点一下恢复。如果我们这里按快照 setVisibility，
                 * 就是在和宿主打架：它藏、我们按旧快照显示回来；它恢复、我们又按
                 * 旧快照按回去 —— 界面永远回不到正确状态，叠字就是这么来的。
                 *
                 * 所以 visibility 只有一种情况归我们管：之前是**我们**隐藏的，
                 * 用户取消了隐藏，这时才恢复原值。
                 */
                if (Boolean.TRUE.equals(v.getTag(TAG_WEHID))) {
                    v.setVisibility((int) orig[0]);
                    v.setTag(TAG_WEHID, Boolean.FALSE);
                    v.setTag(TAG_LIST, null);
                }
                v.setAlpha(Math.max(0, Math.min(100, d[1])) / 100f);
            }
        } else if (origTag instanceof float[]) {
            // 不再被管理：只有我们改过的可见性才复原；alpha 总是我们设的，总要复原
            float[] o = (float[]) origTag;
            if (Boolean.TRUE.equals(v.getTag(TAG_WEHID))) {
                v.setVisibility((int) o[0]);
            }
            v.setAlpha(o[1]);
            v.setTag(TAG_ORIG, null);
            v.setTag(TAG_WEHID, null);
            v.setTag(TAG_LIST, null);
        }
    }

    /** 只对上次命中的受管视图重写状态（O(K)），不遍历整棵树。 */
    private static void applyManaged() {
        for (java.util.Map.Entry<View, int[]> e : MANAGED.entrySet()) {
            View v = e.getKey();
            if (v == null || !v.isAttachedToWindow()) {
                continue;
            }
            perfNode();
            applyOne(v, e.getValue());
        }
        sPerfCached++;
    }

    /* ---------------- 标题行：结构定位（7.4 起类名/id 都不可用） ---------------- */

    /** 类型标签行的类名后缀（未混淆，7.4.2.32 实测仍在用）。 */
    private static final String TAG_ROW_SUFFIX = "PriorityTagLayout";

    /**
     * 把「标题行」补进 desired。
     *
     * <p><b>为什么不能写规则</b>：宿主 7.4 把首页卡片的剧名换成了通用的
     * {@code ShortSeriesScaleTextView}（实测首页整棵树 128 个实例 —— 点赞数、
     * 按钮文字、热度值全是它），类名已经没有辨识度；资源 id 又是每版一换的
     * 短混淆名（7.3.9.32 是 g41，7.4.2.32 是 d4）。于是槽位里那三条规则全部落空，
     * 只剩 0 高度的 ShortSeriesInfoHeaderView 还命中 —— 表现就是
     * 「标题透明度怎么拉都不动」。
     *
     * <p><b>改用布局结构</b>：剧名永远紧贴在那排类型标签（PriorityTagLayout）
     * 的正上方。以标签行为锚点，向上找「纵向距离不超过一个标题行高、宽度够宽」
     * 的可见文本节点，就是剧名。
     *
     * <p>两个防闪的细节：标签行本身可能被「类型标签」槽位隐藏（INVISIBLE 保占位，
     * 位置仍在），标题也可能已被本模块隐藏 —— 所以可见性判断要允许
     * {@link #TAG_WEHID} 标记的节点，否则一旦藏起来就再也定位不到，
     * 下一轮会当成「用户取消隐藏」而恢复，界面开始闪。
     */
    private static void collectTitleRows(View root, Activity a, int[] size,
                                         IdentityHashMap<View, int[]> desired) {
        boolean hide = Config.overlayHide(a, "plheader");
        int alpha = Config.overlayAlpha(a, "plheader");
        /*
         * 「没做任何设置」才跳过 —— 全局透明度拉低也算设置。
         *
         * <p>旧判据只看单项 alpha / hide，不看全局：全局 15% 时这里直接 return，
         * 剧名于是完全依赖「逐节点压暗」兜住。而逐节点压暗现在遇到目标层就停
         * （保证每条分支只乘一次），剧名既不是目标、又不在目标的子树里，
         * 就再也没人管它 —— 实测标题定格在 100%（像素峰值 255）。
         * 把全局也算进判据后，剧名会作为正式目标进入 desired，行为可预期。
         */
        if (!hide && alpha >= 100 && Config.alphaPercent(a) >= 100) {
            return;   // 标题没做任何设置，不必多扫一遍
        }
        List<View> tags = new ArrayList<>();
        collectByClassSuffix(root, TAG_ROW_SUFFIX, tags);
        if (tags.isEmpty()) {
            return;
        }
        for (int i = 0; i < tags.size(); i++) {
            View title = titleAboveTag(tags.get(i), a, size);
            if (title != null && !desired.containsKey(title)) {
                desired.put(title, new int[]{hide ? 1 : 0, alpha, 0});
                hit("[slot]plheader·anchor", "structure:" + TAG_ROW_SUFFIX, title, a);
            }
        }
    }

    /** 收集整棵树里类名以 suffix 结尾的视图。（复用下面的通用实现） */

    /** 标签行正上方的标题文本节点；找不到返回 null。 */
    private static View titleAboveTag(View tag, Activity a, int[] size) {
        if (tag == null || tag.getWidth() <= 0 || tag.getHeight() <= 0) {
            return null;
        }
        int[] tl = new int[2];
        try {
            tag.getLocationOnScreen(tl);
        } catch (Throwable t) {
            return null;
        }
        // 容差 = 标题行高 + 行间距（约 110dp），再大就会够到上一张卡片
        int maxDy = dp(a, 110);
        // 剧名至少占屏宽 1/8，用来排掉「第1集」「展开」这类小字
        int minW = Math.max(dp(a, 60), size[0] / 8);
        View[] best = new View[1];
        int[] bestTop = new int[]{Integer.MIN_VALUE};
        View root = tag.getRootView();
        if (root != null) {
            scanTitleAbove(root, tl[1], maxDy, minW, best, bestTop);
        }
        return best[0];
    }

    /** 标签行上方那一堆文字里，哪些**不是**剧名。 */
    private static final String[] TITLE_NOISE = {
            "@", "热评", "展开", "全屏观看", "作者声明", "网微剧备字", "内容纯属虚构",
            "下拉刷新", "更新", "追更", "第1集 |",
    };

    /**
     * 排除「标签行上方但不是标题」的常见节点。
     *
     * <p>实测 7.4.2.32 首页信息流里，标签行正上方可能是**作者名**
     * （{@code @白天天}，漫剧类卡片没有独立剧名行）—— 不排除它，
     * 用户拉「标题透明度」时先变淡的是作者名，反而更像 bug。
     */
    private static boolean isNoiseTitle(String s) {
        for (int i = 0; i < TITLE_NOISE.length; i++) {
            if (s.startsWith(TITLE_NOISE[i]) || s.contains(TITLE_NOISE[i])) {
                return true;
            }
        }
        return false;
    }

    private static void scanTitleAbove(View v, int tagTop, int maxDy, int minW,
                                       View[] best, int[] bestTop) {
        if (v == null) {
            return;
        }
        perfNode();
        if (v instanceof TextView) {
            boolean ours = Boolean.TRUE.equals(v.getTag(TAG_WEHID));
            if ((v.getVisibility() == View.VISIBLE || ours)
                    && v.getWidth() >= minW && v.getHeight() > 0
                    && (ours || v.isShown())) {
                CharSequence t = ((TextView) v).getText();
                if (t != null && t.toString().trim().length() >= 2
                        && !isNoiseTitle(t.toString().trim())) {
                    int[] l = new int[2];
                    try {
                        v.getLocationOnScreen(l);
                    } catch (Throwable ignored) {
                        l = null;
                    }
                    if (l != null) {
                        int dy = tagTop - l[1];
                        // 只认标签行上方、且「最靠下」的那个 —— 标题紧贴标签行
                        if (dy > 0 && dy <= maxDy && l[1] > bestTop[0]) {
                            bestTop[0] = l[1];
                            best[0] = v;
                        }
                    }
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                scanTitleAbove(g.getChildAt(i), tagTop, maxDy, minW, best, bestTop);
            }
        }
    }

    /* ---------------- 界面透明度：视频以外的浮层整体降透明 ---------------- */


    /** 找当前可见的第一个视频画面视图。 */
    private static View findVideoSurface(View v) {
        if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return null;
        }
        String cn = v.getClass().getName();
        if (v instanceof android.view.SurfaceView
                || v instanceof android.view.TextureView
                || cn.endsWith("SurfaceView")
                || cn.endsWith("TextureView")) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findVideoSurface(g.getChildAt(i));
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    /* ---------------- 界面透明度：浮层根容器（7.4.7.32） ---------------- */

    /**
     * 7.4.7.32 把「视频以外的浮层」收进了独立容器：
     * 首页是 {@code RelativeLayout(id=i3x)}，播放页是 {@code ConstraintLayout(id=i3y)}。
     *
     * <p>为什么整体压而不是逐条压：7.4 起标题行 / 右侧互动栏 / 「全屏观看」/ 底部观看条 /
     * 备案号全部换成自绘的 {@code ShortSeriesScaleTextView}（不是 TextView，{@code text:}
     * 规则匹配不到），也没有稳定 id，逐条补规则补不完。整体压一次就全覆盖。
     *
     * <p>安全兜底：如果该容器子树里含视频画面（SurfaceView/TextureView），就跳过它，
     * 退回「按槽位各自乘系数」。
     */
    private static final String[] OVERLAY_ROOT_IDS = {
            // 国内 7.4.7.32：播放页两个平级容器 + 首页
            "i3y", "i3x", "i5d",
            // Google Play 7.4.3.32：同一套语义化资源名（播放页/首页各一层）
            "series_controller_content", "series_controller_content_new",
    };

    /**
     * 收集当前页面上所有「浮层根」容器。
     *
     * <p>播放页是**两个平级容器**：`i3y` 装顶部栏/右侧互动栏/弹幕层，`i5d`
     * 装底部剧名/热评/选集条。只压第一个的话，底部那一块就永远是亮的
     * （实测用户反馈：「底部的选集和名称，透明度未改」）。
     */
    private static List<View> collectOverlayRoot(View root, boolean enabled) {
        if (!enabled || root == null) {
            return null;
        }
        perfTraversal();
        List<View> out = new ArrayList<>();
        for (String name : OVERLAY_ROOT_IDS) {
            int id = resId(root, name);
            if (id == 0) {
                continue;
            }
            List<View> found = new ArrayList<>();
            findAllById(root, id, found);
            for (View v : found) {
                if (!v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
                    continue;
                }
                if (containsSurface(v)) {
                    continue;      // 万一这个容器包着视频画面，就不能整体压
                }
                if (underAnyView(v, out)) {
                    continue;      // 已经包含在别的大容器里，别重复
                }
                // 丢掉已经被后加入的容器包含的旧项
                for (Iterator<View> it = out.iterator(); it.hasNext(); ) {
                    if (underView(it.next(), v)) {
                        it.remove();
                    }
                }
                out.add(v);
                logOverlayRoot(name, v);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private static void findAllById(View v, int id, List<View> out) {
        if (v == null || out.size() >= 6) {
            return;
        }
        // 这条路径每轮要为 3 个浮层根各走一遍全树，过去完全没计数，
        // 导致 perf 里的 nodes 只有真实扫描量的一半左右。
        perfNode();
        if (v.getId() == id) {
            out.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                findAllById(g.getChildAt(i), id, out);
            }
        }
    }

    /** child 是否就是 parent 或它的后代。 */
    private static boolean underView(View child, View parent) {
        View cur = child;
        for (int i = 0; i < 16 && cur != null; i++) {
            if (cur == parent) {
                return true;
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return false;
    }

    private static boolean underAnyView(View child, List<View> parents) {
        for (View p : parents) {
            if (underView(child, p)) {
                return true;
            }
        }
        return false;
    }

    private static int resId(View root, String name) {
        try {
            return root.getResources().getIdentifier(name, "id",
                    root.getContext().getPackageName());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static View findFirstById(View v, int id) {
        if (v == null) {
            return null;
        }
        if (v.getId() == id && v.getWidth() > 0 && v.getHeight() > 0) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findFirstById(g.getChildAt(i), id);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private static boolean containsSurface(View v) {
        if (v == null) {
            return false;
        }
        if (v instanceof android.view.SurfaceView || v instanceof android.view.TextureView
                || v.getClass().getName().endsWith("SurfaceView")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsSurface(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void logOverlayRoot(String name, View v) {
        long now = android.os.SystemClock.uptimeMillis();
        // 逐个名字单独限流：多根时按「最后一个名字」判重会让三条日志每轮都刷一遍，
        // 1.2 秒写一次文件纯属自己给自己找卡顿。
        Long last = ROOT_LOGGED_AT.get(name);
        if (last != null && now - last < 60000L) {
            return;
        }
        ROOT_LOGGED_AT.put(name, now);
        logFile("alpha: root id=" + name + " " + v.getWidth() + "x" + v.getHeight()
                + " " + v.getClass().getSimpleName());
    }

    private static final java.util.HashMap<String, Long> ROOT_LOGGED_AT = new java.util.HashMap<>();

    /** 浮层区「逐节点压暗」的记录：{宿主原值, 上次写入值}。 */
    private static final WeakHashMap<View, float[]> TREE_ALPHA = new WeakHashMap<>();

    /**
     * 对浮层区子树里的「绘制节点」压暗，每层只压一次。
     *
     * <p>只处理叶子和带背景的容器：文字/图标这类控件的 alpha 宿主不会去动，
     * 写一次就稳；而控制栏外层容器被宿主持续重置成 1.0，压它等于没压。
     *
     * <p>压到某一层就**不再往下走**：alpha 会向下继承，父子各乘一次会变成 0.29²，
     * 底部剧名那一行实测只剩 8% 亮度，看起来跟消失了一样。
     *
     * <p>跳过规则：弹幕子树（有自己的透明度设置）、槽位已经管到的视图（避免平方）。
     */
    private static void applyTreeAlpha(View v, float factor,
                                       java.util.Map<View, int[]> desired, int depth,
                                       IdentityHashMap<View, Boolean> blocked) {
        if (v == null || depth > 24) {
            return;
        }
        if (v.getClass().getName().contains("Danmaku")) {
            return;
        }
        /*
         * 逐节点压暗的两条「不许压」规则，目的只有一个：**每条分支只乘一次**。
         *
         * 旧实现用的是 inDesired(v)（含祖先判定），它只在「当前节点或祖先命中」时
         * 跳过，挡不住另一条路径把同一棵子树再乘一次 —— 实测出现了两档透明度：
         *   顶栏/剧名/选集条 = 0.775（正确）
         *   右侧互动栏/全屏观看/作者声明/进度条 = 0.6 = 0.775²（被乘了两次）
         *
         * 规则 1：自己就是槽位/清单的压暗目标 → 这一层由 applyOne 负责，子树靠
         *        alpha 继承，到此为止。
         * 规则 2：自己不是目标，但**子树里有目标** → 这一层绝对不能压，否则容器与
         *        目标叠乘；继续往下走，让真正该压的叶子各自压一次。
         */
        int[] d = (desired == null) ? null : desired.get(v);
        if (d != null && d[0] == 0 && d[1] < 100) {
            /*
             * 这一层已经由 applyOne 写过目标值，**只清记录、不要还原**。
             *
             * 若这里调 releaseTreeAlpha（把 alpha 还原成宿主原值），会覆盖掉刚写好的
             * 槽位透明度 —— 旧记录里的目标值和当前值往往恰好相等（同一个 factor），
             * 判定会通过，于是把 0.775 还原成 1.0，反而不透明了。
             * 记录必须清掉，否则每帧校准会继续按旧 target 写，和单项透明度打架。
             */
            TREE_ALPHA.remove(v);
            return;
        }
        boolean skipSelf = (blocked != null) && blocked.containsKey(v);
        if (skipSelf) {
            releaseTreeAlpha(v);
        } else {
            boolean leaf = !(v instanceof ViewGroup) || ((ViewGroup) v).getChildCount() == 0;
            boolean painted = leaf || v.getBackground() != null;
            if (painted && v.isShown() && v.getWidth() > 0 && v.getHeight() > 0) {
                float cur = v.getAlpha();
                float[] rec = TREE_ALPHA.get(v);
                if (rec == null) {
                    rec = new float[]{cur, -1f};
                    TREE_ALPHA.put(v, rec);
                } else if (Math.abs(cur - rec[1]) > 0.002f) {
                    rec[0] = cur;      // 宿主自己动过 → 以它为准重新取基准
                }
                float target = Math.max(0f, Math.min(1f, rec[0] * factor));
                if (Math.abs(cur - target) > 0.002f) {
                    v.setAlpha(target);
                }
                rec[1] = target;
                // 压完这一层就到此为止：alpha 会向下继承，再逐个子节点乘一次
                // 就变成 0.29×0.29≈0.08，底部剧名/选集条会暗到几乎看不见。
                if (v instanceof ViewGroup) {
                    return;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                applyTreeAlpha(g.getChildAt(i), factor, desired, depth + 1, blocked);
            }
        }
    }

    /**
     * 把「曾经被逐节点压过、但现在不该由它承担」的视图还回宿主原值。
     *
     * <p>只在 alpha 仍然等于我们上次写的值时还原 —— 若宿主已经自己改成别的值
     * （淡入淡出动画），以宿主为准，不去抢。
     */
    private static void releaseTreeAlpha(View v) {
        float[] rec = TREE_ALPHA.remove(v);
        if (rec != null && Math.abs(v.getAlpha() - rec[1]) <= 0.02f) {
            v.setAlpha(rec[0]);
        }
    }

    /**
     * 收集「子树里含有压暗目标」的祖先集合。
     *
     * <p>逐节点压暗走到这些容器时必须跳过自身，否则容器与目标各乘一次 = 平方。
     * 代价 O(K × 层级)，K 是命中视图数（实测 46 左右），可忽略。
     */
    private static IdentityHashMap<View, Boolean> collectDimAncestors(
            java.util.Map<View, int[]> desired) {
        if (desired == null || desired.isEmpty()) {
            return null;
        }
        IdentityHashMap<View, Boolean> blocked = null;
        for (java.util.Map.Entry<View, int[]> e : desired.entrySet()) {
            int[] d = e.getValue();
            if (d == null || d[0] != 0 || d[1] >= 100) {
                continue;
            }
            ViewParent p = e.getKey().getParent();
            for (int i = 0; i < 24 && p instanceof View; i++) {
                if (blocked == null) {
                    blocked = new IdentityHashMap<>();
                }
                blocked.put((View) p, Boolean.TRUE);
                p = ((View) p).getParent();
            }
        }
        return blocked;
    }

    /**
     * 备案号自检：把树上所有含「备字」的文本节点报一次（几何 / 可见性 / 归属标记）。
     *
     * <p>为什么单独做：「隐藏备案号不生效」有两种完全不同的原因 ——
     * ①命中了但被宿主改回 VISIBLE（我们能修）；
     * ②画面上那行根本不是 TextView，是片源自带的画面内容（我们修不了）。
     * 这两种在截图上看起来一样，只能靠这条日志区分：如果有节点且 `vis` 仍是 0、
     * 或 `wehid=true` 但用户仍看得见，就是②，属于内容层，模块无能为力。
     *
     * <p>只在「备案号水印」开关打开时跑，10 秒最多一次。
     */
    private static long sLastWmAudit;

    private static void auditWatermark(View root, Activity a) {
        if (root == null || a == null || !Config.overlayHide(a, "feedrec")) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - sLastWmAudit < 10000L) {
            return;
        }
        sLastWmAudit = now;
        List<View> found = new ArrayList<>();
        collectWatermark(root, found, 0);
        if (found.isEmpty()) {
            logFile("wm@" + a.getClass().getSimpleName() + ": none (树里没有含「备字」的文本节点)");
            return;
        }
        StringBuilder sb = new StringBuilder("wm@" + a.getClass().getSimpleName()
                + ": n=" + found.size());
        for (int i = 0, n = Math.min(3, found.size()); i < n; i++) {
            View w = found.get(i);
            int[] loc = new int[2];
            try {
                w.getLocationOnScreen(loc);
            } catch (Throwable ignored) {
            }
            CharSequence t = ((TextView) w).getText();
            String txt = t == null ? "" : t.toString();
            if (txt.length() > 18) {
                txt = txt.substring(0, 18) + "…";
            }
            sb.append(" | ").append(w.getClass().getSimpleName())
                    .append(' ').append(w.getWidth()).append('x').append(w.getHeight())
                    .append(" @").append(loc[0]).append(',').append(loc[1])
                    .append(" vis=").append(w.getVisibility())
                    .append(" a=").append(Math.round(w.getAlpha() * 100))
                    .append(" wehid=").append(Boolean.TRUE.equals(w.getTag(TAG_WEHID)))
                    .append(" \"").append(txt).append('"');
        }
        logFile(sb.toString());
    }

    private static void collectWatermark(View v, List<View> out, int depth) {
        if (v == null || depth > 40 || out.size() >= 6) {
            return;
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.toString().contains("备字")) {
                out.add(v);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectWatermark(g.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 上次透明度自检时刻。 */
    private static volatile long sLastAlphaAudit;

    /**
     * 透明度自检：核对「槽位目标的实际合成透明度」是否等于它自己的目标值。
     *
     * <p>为什么需要它：这一整类问题（「这几个组件透明度不一样」）在任何一轮日志里
     * 都看不出来 —— 模块写进去的每个值都"成功"了，错的是**叠加**：目标自己的 alpha
     * 乘上某个祖先容器残留的 alpha，就变成 0.775²≈0.6。截图比对既不可靠也不可自动
     * 验收，所以直接把合成值算出来落盘：`own × 所有祖先` 必须等于 `d[1]/100`。
     *
     * <p>每 10 秒最多一行；正常时 `bad=0`，异常时给出第一个越界目标的这三段拆分，
     * 一眼看出是"自己写错"还是"被祖先乘了"。
     */
    private static void auditDimTargets(java.util.Map<View, int[]> desired, int global) {
        if (desired == null || desired.isEmpty()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - sLastAlphaAudit < 10000L) {
            return;
        }
        sLastAlphaAudit = now;
        int checked = 0;
        int bad = 0;
        String firstBad = null;
        for (java.util.Map.Entry<View, int[]> e : desired.entrySet()) {
            int[] d = e.getValue();
            if (d == null || d[0] != 0 || d[1] >= 100) {
                continue;
            }
            View v = e.getKey();
            checked++;
            float want = d[1] / 100f;
            float own = v.getAlpha();
            float anc = 1f;
            ViewParent p = v.getParent();
            for (int i = 0; i < 32 && p instanceof View; i++) {
                anc *= ((View) p).getAlpha();
                p = ((View) p).getParent();
            }
            if (Math.abs(own * anc - want) > 0.03f) {
                bad++;
                if (firstBad == null) {
                    firstBad = viewTag(v)
                            + " want=" + Math.round(want * 100) + "%"
                            + " real=" + Math.round(own * anc * 100) + "%"
                            + " own=" + Math.round(own * 100) + "%"
                            + " anc=" + Math.round(anc * 100) + "%";
                }
            }
        }
        logFile("alpha audit: global=" + global + " targets=" + checked + " bad=" + bad
                + (firstBad == null ? "" : " | " + firstBad));
    }

    /**
     * 轻量循环里的兜底重压。
     *
     * <p>宿主会在播放页里新显示 / 淡入一批控件（控制栏、右侧互动栏、选集条…），
     * 它们挂载时往往是 GONE，全量那一轮扫不到；只靠 30 秒一次的全量兜底，
     * 表现就是「刚进播放页时控件是亮的，过一会儿才变淡」。这里每 1.2 秒补压一次。
     */
    private static void refreshTreeAlpha(View decor) {
        float factor = sManagedFactor;
        if (decor == null || factor >= 1f) {
            return;
        }
        List<View> roots = cachedOverlayRoots(decor);
        if (roots == null || roots.isEmpty()) {
            return;
        }
        IdentityHashMap<View, Boolean> blocked = collectDimAncestors(MANAGED);
        for (View root : roots) {
            applyTreeAlpha(root, factor, MANAGED, 0, blocked);
        }
    }

    /**
     * 浮层根缓存。
     *
     * <p><b>为什么必须缓存</b>：{@link #collectOverlayRoot} 要为 3 个根 id 各做一次
     * 全树 {@code findAllById}（约 3,555 个节点）加 3 次 {@code getIdentifier}。
     * 它原本每轮都被 {@link #refreshTreeAlpha} 调用一次 —— 也就是说所谓「O(K) 轻量路径」
     * 其实每 1.2 秒还藏着 3 次全树扫描，实测 perf 里 nodes 的大头就是它。
     * 浮层根在一次页面生命周期内是稳定的，缓存后在实例全部失效前直接复用。
     */
    private static java.lang.ref.WeakReference<View> sRootsDecor;
    private static List<View> sRootsCache;
    private static long sLastPruneAt;

    /**
     * 清理按 DecorView 缓存的视图表。
     *
     * <p>这些表是 {@code WeakHashMap<ViewGroup, List<View>>}：value 里的子 View
     * 通过 {@code mParent} 强引用着 DecorView 这个 key，导致 WeakHashMap 的 key
     * 永远不弱、条目不会自动过期（每次进出二级页都会把旧页面的整棵视图树留住）。
     * 这里按「窗口是否仍附着」主动摘除，配合静态的 {@link #sRootsCache} 一起清理；
     * 下一次访问时 {@code allAttached()} 为假会自然重新解析，不影响功能。
     */
    private static void pruneDetachedCaches() {
        try {
            pruneDetached(TAB_CACHE);
            pruneDetached(CS_REFS);
            pruneDetached(CS_RIGHT);
            pruneDetached(CS_RIGHT_SEQ);
            pruneDetached(CS_RIGHT_AT);
            View decor = sRootsDecor == null ? null : sRootsDecor.get();
            if (decor == null || !decor.isAttachedToWindow()) {
                sRootsDecor = null;
                sRootsCache = null;
            }
            java.util.Iterator<java.util.Map.Entry<Activity, List<View>>> it =
                    IDLE_HIDDEN.entrySet().iterator();
            while (it.hasNext()) {
                Activity act = it.next().getKey();
                if (act == null || act.isDestroyed()) {
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void pruneDetached(WeakHashMap<ViewGroup, ?> map) {
        try {
            java.util.Iterator<? extends java.util.Map.Entry<ViewGroup, ?>> it =
                    map.entrySet().iterator();
            while (it.hasNext()) {
                ViewGroup k = it.next().getKey();
                if (k == null || !k.isAttachedToWindow()) {
                    it.remove();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<View> cachedOverlayRoots(View decor) {
        View cachedDecor = sRootsDecor == null ? null : sRootsDecor.get();
        if (cachedDecor == decor && allAttached(sRootsCache)) {
            return sRootsCache;
        }
        List<View> roots = collectOverlayRoot(decor, true);
        sRootsDecor = new java.lang.ref.WeakReference<>(decor);
        sRootsCache = roots;
        return roots;
    }

    private static void restoreTreeAlpha() {
        // 先摘掉绘制前校准，否则它会把刚还原的值又压回去
        for (java.util.Map.Entry<View, android.view.ViewTreeObserver> e : PREDRAW.entrySet()) {
            android.view.ViewTreeObserver vt = e.getValue();
            if (vt != null) {
                try {
                    vt.removeOnPreDrawListener(PREDRAW_LISTENER);
                } catch (Throwable ignored) {
                }
            }
        }
        PREDRAW.clear();
        if (TREE_ALPHA.isEmpty()) {
            return;
        }
        for (java.util.Map.Entry<View, float[]> e : TREE_ALPHA.entrySet()) {
            View v = e.getKey();
            if (v != null) {
                v.setAlpha(e.getValue()[0]);
            }
        }
        TREE_ALPHA.clear();
    }

    /**
     * 绘制前校准：让「压过的浮层」保持固定，不再靠 1.2s 循环去追。
     *
     * <p>宿主在页面返回 / 切集 / 控制栏淡入时会重写自己的 alpha（spring 动画逐帧写 0→1），
     * 我们上一轮压好的值就被顶掉，等到下一轮循环才补回来 —— 用户看到的就是
     * 「每次返回都要闪一下透明度」。把校准挂在 {@code OnPreDraw} 上，宿主改完、
     * 这一帧真正画出来之前就被拉回目标值，肉眼看不到闪。
     *
     * <p>代价：每帧遍历一遍受管视图（实测一两百个），只读 alpha 并与上次写入值比较，
     * 稳态下不产生任何 setAlpha。
     */
    private static void ensurePreDrawAlpha(View decor, boolean on) {
        if (decor == null) {
            return;
        }
        android.view.ViewTreeObserver vt;
        try {
            vt = decor.getViewTreeObserver();
        } catch (Throwable t) {
            return;
        }
        if (!vt.isAlive()) {
            return;
        }
        if (on) {
            if (PREDRAW.get(decor) == vt) {
                return;      // 同一个观察者已经挂过，别重复挂
            }
            PREDRAW.put(decor, vt);
            vt.addOnPreDrawListener(PREDRAW_LISTENER);
        } else {
            android.view.ViewTreeObserver old = PREDRAW.remove(decor);
            if (old != null) {
                try {
                    old.removeOnPreDrawListener(PREDRAW_LISTENER);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 已挂 OnPreDrawListener 的 DecorView → 当初挂上去的那个观察者实例。 */
    private static final WeakHashMap<View, android.view.ViewTreeObserver> PREDRAW = new WeakHashMap<>();

    private static final android.view.ViewTreeObserver.OnPreDrawListener PREDRAW_LISTENER =
            new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    enforceTreeAlpha();
                    return true;
                }
            };

    /** 把受管视图的 alpha 拉回目标值；宿主自己动过的以它为准重新取基准。 */
    private static void enforceTreeAlpha() {
        float factor = sManagedFactor;
        try {
            if (factor < 1f) {
                for (java.util.Map.Entry<View, float[]> e : TREE_ALPHA.entrySet()) {
                    View v = e.getKey();
                    if (v == null || !v.isAttachedToWindow()) {
                        continue;
                    }
                    float[] rec = e.getValue();
                    float cur = v.getAlpha();
                    if (Math.abs(cur - rec[1]) > 0.002f) {
                        rec[0] = cur;      // 宿主自己改过（淡入/淡出）→ 以它为准
                    }
                    float target = rec[0] * factor;
                    if (target > 1f) {
                        target = 1f;
                    }
                    if (Math.abs(cur - target) > 0.002f) {
                        v.setAlpha(target);
                    }
                    rec[1] = target;
                }
            }
            /*
             * 槽位 / 清单视图的目标值是绝对值（已经乘过全局系数）。
             * 只在「比目标更亮」时拉回：宿主把它淡出（alpha 更低）时不去抢，
             * 否则会和清屏、控制栏自动隐藏打架。
             *
             * 顶部信息栏就是典型 —— 从评论面板返回时宿主重新把它淡入成 1.0，
             * 只靠 1.2s 循环去追，肉眼能看到约 0.7 秒的亮闪。
             */
            for (java.util.Map.Entry<View, int[]> e : MANAGED.entrySet()) {
                View v = e.getKey();
                int[] d = e.getValue();
                if (v == null || d == null || d[0] != 0 || !v.isAttachedToWindow()) {
                    continue;
                }
                float target = Math.max(0, Math.min(100, d[1])) / 100f;
                if (v.getAlpha() > target + 0.002f) {
                    v.setAlpha(target);
                }
            }
            /*
             * 隐藏项同样要每帧校准。
             *
             * <p>透明度有 {@link #enforceTreeAlpha} 兜着，可见性此前**没有**：
             * `applyOne` 只在每轮应用时写一次 INVISIBLE，宿主随后在自己的布局/动画里
             * 把它改回 VISIBLE，就要等到下一轮（最长 1.2 秒）才补回来 —— 表现就是
             * 「备案号明明勾了隐藏，却一直看得见」（宿主淡入这类水印是常态）。
             *
             * <p>只对**我们确实改过**的视图生效（{@code TAG_WEHID}），宿主自己
             * 显隐的控件一律不碰；暂停还原分支会清空 MANAGED，所以不会和
             * 「暂停时显示控制栏」打架。
             */
            for (java.util.Map.Entry<View, int[]> e : MANAGED.entrySet()) {
                View v = e.getKey();
                int[] d = e.getValue();
                if (v == null || d == null || d[0] != 1 || !v.isAttachedToWindow()) {
                    continue;
                }
                if (!Boolean.TRUE.equals(v.getTag(TAG_WEHID))) {
                    continue;   // 不是我们藏的，不动
                }
                if (v.getVisibility() == View.VISIBLE) {
                    boolean gone = d.length > 2 && d[2] == 1;
                    v.setVisibility(gone ? View.GONE : View.INVISIBLE);
                    sPerfVisEnforced++;
                }
            }
        } catch (Throwable ignored) {
        }
    }



    /** 还原「浮层区逐节点压暗」写过的 alpha。 */
    private static void restoreLayerAlpha() {
        restoreTreeAlpha();
    }

    /* ---------------- 暂停时还原组件显示 ---------------- */

    /** 是否处于「暂停还原」状态（仅用于日志去重；还原本身每轮都执行）。 */
    private static volatile boolean sPauseRestored;

    /**
     * 本轮是否应当「暂停还原组件显示」。
     *
     * <p>条件：开关开启 + 当前页有视频浮层（首页信息流 / 二级播放页）+ 播放器确实暂停。
     * 暂停状态来自 {@link PlayerTweaks#isPaused()}（宿主 play/pause 事件 + 状态码判据）。
     */
    private static boolean pauseRestoreFor(Activity a) {
        return Config.pauseRestore(a) && hasVideoOverlay(a) && PlayerTweaks.isPaused();
    }

    /** 有视频浮层的页面：首页信息流 + 二级播放页。 */
    private static boolean hasVideoOverlay(Activity a) {
        String cn = a.getClass().getName();
        return isPlayPage(a)
                || cn.endsWith("MainFragmentActivity")
                || cn.endsWith("ShortSeriesLandActivity");
    }

    /**
     * 当前画面上是否真有视频在显示。
     *
     * <p>只按 Activity 类名判断不够：搜索页 / 我的页 / 空态关注页同样会走
     * 双击计数，之前的表现就是「没有视频也能双击开评论区」。这里再验一次
     * 真实画面（7.4.7 起不再依赖 id=i62，直接找 SurfaceView/TextureView）。
     */
    private static boolean hasVideoOnScreen(Activity a) {
        try {
            View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
            return decor != null && findVideoSurface(decor) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 双击/三击开评论区是否适用于当前页面：有视频、且在屏上。 */
    private static boolean commentGestureEnabled(Activity a) {
        return Config.doubleTapComment(a) && hasVideoOverlay(a) && hasVideoOnScreen(a);
    }

    /**
     * 把我们改过的 alpha 全部还原成宿主原值（记录在 {@code TAG_ORIG} 里）。
     *
     * <p>只还原**透明度**：不动 visibility（隐藏的还原交给 {@link #showHiddenForPause}），
     * 也不清除 tag —— 恢复播放后还要靠这些 tag 继续管理。
     * 暂停期间**每轮**调用：宿主在暂停中仍会自己淡入淡出控制栏，单次还原守不住。
     * 返回还原的视图数量，仅用于日志。
     */
    private static int restoreAlphaOnly(View v) {
        if (v == null) {
            return 0;
        }
        perfNode();
        int n = 0;
        Object tag = v.getTag(TAG_ORIG);
        if (tag instanceof float[]) {
            v.setAlpha(((float[]) tag)[1]);
            n++;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                n += restoreAlphaOnly(g.getChildAt(i));
            }
        }
        return n;
    }

    /**
     * 暂停分支专用的「只藏不还原」通道：把自定义清单应用到当前树。
     *
     * <p>不能走 {@link #applyDesired}：它会把不在 desired 里的旧视图按快照还原，
     * 而暂停分支刚刚才把槽位还原过，一跑就等于把「暂停显示控制栏」抵消掉。
     * 所以这里只处理 {@code d[0]==1} 的条目。
     */
    private static void applyListHideOnly(ViewGroup root, Activity a, int[] size) {
        List<Task> tasks = new ArrayList<>();
        for (String[] it : Config.overlayList(a)) {
            if (it == null || it.length < 2 || !"1".equals(it[1])) {
                continue;
            }
            TaskGroup g = new TaskGroup("[list]" + it[0], "[list]" + it[0]);
            addTask(tasks, g, it[0], true, 100, true);
        }
        if (tasks.isEmpty()) {
            return;
        }
        IdentityHashMap<View, int[]> desired = new IdentityHashMap<>();
        runMatch(root, tasks, size, desired, null, a);
        for (java.util.Map.Entry<View, int[]> e : desired.entrySet()) {
            int[] d = e.getValue();
            if (d[0] != 1) {
                continue;
            }
            View v = e.getKey();
            if (!(v.getTag(TAG_ORIG) instanceof float[])) {
                v.setTag(TAG_ORIG, new float[]{v.getVisibility(), v.getAlpha()});
            }
            v.setVisibility(View.GONE);
            v.setTag(TAG_WEHID, Boolean.TRUE);
            v.setTag(TAG_LIST, Boolean.TRUE);
        }
        // 暂停期间删掉的规则也要放出来，否则用户会以为「清空没生效」
        restoreListNotIn(root, desired);
    }

    private static void restoreListNotIn(View v, IdentityHashMap<View, int[]> desired) {
        if (v == null) {
            return;
        }
        perfNode();
        if (Boolean.TRUE.equals(v.getTag(TAG_LIST)) && !desired.containsKey(v)) {
            Object o = v.getTag(TAG_ORIG);
            if (o instanceof float[]) {
                v.setVisibility((int) ((float[]) o)[0]);
            }
            v.setTag(TAG_WEHID, Boolean.FALSE);
            v.setTag(TAG_LIST, null);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                restoreListNotIn(g.getChildAt(i), desired);
            }
        }
    }

    /**
     * 暂停期间把「被模块隐藏」的组件临时显示出来（显隐槽位 / 自定义清单里勾了隐藏的，
     * 视图上带 {@code TAG_WEHID}=TRUE 归属标记）。宿主自己藏的视图不碰 ——
     * 避免与清屏 / 宿主控制栏自动隐藏打架；恢复播放后由正常应用分支重新按规则隐藏。
     * 清屏（清屏省心）模式下调用方会跳过本方法。
     */
    private static void showHiddenForPause(View v) {
        if (v == null) {
            return;
        }
        perfNode();
        // 自定义清单是用户明确要藏的：暂停也不显示（槽位仍然照旧还原）
        if (Boolean.TRUE.equals(v.getTag(TAG_LIST))) {
            return;
        }
        if (Boolean.TRUE.equals(v.getTag(TAG_WEHID)) && v.getVisibility() != View.VISIBLE) {
            v.setVisibility(View.VISIBLE);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                showHiddenForPause(g.getChildAt(i));
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* 匹配规则引擎                                                         */
    /* ------------------------------------------------------------------ */

    private static int[] screenSize(Activity a, View decor) {
        int w = decor.getWidth();
        int h = decor.getHeight();
        if (w <= 0 || h <= 0) {
            w = a.getResources().getDisplayMetrics().widthPixels;
            h = a.getResources().getDisplayMetrics().heightPixels;
        }
        return new int[]{w, h};
    }

    private static String join(String[] arr) {
        StringBuilder sb = new StringBuilder();
        for (String s : arr) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    /**
     * 规则：cls:类名后缀 / pcls:类名后缀的父级 / text:文案 / bar:文案 / id:名字 / @文案 / 裸串
     *
     * 注意：一个规则会命中「所有」符合条件的实例。短剧页会预 inflation 多页
     * （可见页 + 若干净页），只改第一个命中的很可能改到不可见的那一份。
     */
    /* ---------------- 规则匹配：先解析成任务表，再一次遍历全部命中 ---------------- */

    private static final int M_CLS = 0;      // 类名后缀
    private static final int M_PCLS = 1;     // 类名后缀节点的父级
    private static final int M_TEXT = 2;     // TextView 文案包含
    private static final int M_BAR = 3;      // 文案 → 满宽可点击祖先
    private static final int M_ID = 4;       // 资源 id 名
    private static final int M_PKG = 5;      // 类名包含（包名片段，抗末段混淆改名）
    private static final int M_LIVE = 6;     // 文案 → 上溯到 RecyclerView 的直接子节点（整张卡片）

    /** 一个槽位（或一条自定义清单项）的统计，用于 MISS 日志。 */
    private static final class TaskGroup {
        final String hitLabel;
        final String missLabel;
        int hits;

        TaskGroup(String hitLabel, String missLabel) {
            this.hitLabel = hitLabel;
            this.missLabel = missLabel;
        }
    }

    /** 一条已解析的匹配规则 + 命中后要写入的目标状态。 */
    private static final class Task {
        final int kind;
        final String[] keys;
        final TaskGroup group;
        final boolean hide;
        final int eff;
        /** 自定义清单项隐藏用 GONE（不占位）；槽位/浮层用 INVISIBLE 保留占位。 */
        final boolean gone;
        /** 原始规则串，仅用于 HIT 日志标明「是哪条锚点生效」——换版本排障时最关键的信息。 */
        String rule;
        /**
         * id 规则的整数化结果（与 keys 一一对应）。
         *
         * <p>非 null 表示全部 key 都解析成功，匹配时只需 {@code v.getId()} 整型比较，
         * 不必再对每个节点调 {@code Resources.getResourceName()} —— 那是一次资源表查询
         * 加一次字符串分配，是单次扫描 7.5ms 的主要来源。
         */
        int[] idInts;

        Task(int kind, String[] keys, TaskGroup group, boolean hide, int eff, boolean gone) {
            this.kind = kind;
            this.keys = keys;
            this.group = group;
            this.hide = hide;
            this.eff = eff;
            this.gone = gone;
        }
    }

    /** 把规则字符串解析成任务；解析失败（非法后缀等）返回 null。 */
    private static Task parseTask(String rule, TaskGroup g, boolean hide, int eff) {
        return parseTask(rule, g, hide, eff, false);
    }

    private static Task parseTask(String rule, TaskGroup g, boolean hide, int eff, boolean gone) {
        if (rule == null) {
            return null;
        }
        rule = rule.trim();
        if (rule.isEmpty()) {
            return null;
        }
        if (rule.startsWith("@")) {
            return new Task(M_TEXT, splitKeys(rule.substring(1)), g, hide, eff, gone);
        }
        if (rule.startsWith("cls:")) {
            String s = rule.substring(4).trim();
            if (!safeSuffix(s)) {
                logFile("bad cls rule: " + s);
                return null;
            }
            return new Task(M_CLS, new String[]{s}, g, hide, eff, gone);
        }
        if (rule.startsWith("pcls:")) {
            String s = rule.substring(5).trim();
            if (!safeSuffix(s)) {
                logFile("bad pcls rule: " + s);
                return null;
            }
            return new Task(M_PCLS, new String[]{s}, g, hide, eff, gone);
        }
        if (rule.startsWith("pkg:")) {
            String s = rule.substring(4).trim();
            if (s.length() < 4) {
                logFile("bad pkg rule: " + s);
                return null;
            }
            return new Task(M_PKG, new String[]{s}, g, hide, eff, gone);
        }
        if (rule.startsWith("text:")) {
            return new Task(M_TEXT, splitKeys(rule.substring(5)), g, hide, eff, gone);
        }
        if (rule.startsWith("bar:")) {
            return new Task(M_BAR, splitKeys(rule.substring(4)), g, hide, eff, gone);
        }
        if (rule.startsWith("liveroot:")) {
            return new Task(M_LIVE, splitKeys(rule.substring(9)), g, hide, eff, gone);
        }
        if (rule.startsWith("id:")) {
            String s = rule.substring(3).trim();
            return s.isEmpty() ? null : new Task(M_ID, new String[]{s}, g, hide, eff, gone);
        }
        if (rule.indexOf('.') >= 0) {
            return new Task(M_CLS, new String[]{rule}, g, hide, eff, gone);
        }
        return new Task(M_TEXT, splitKeys(rule), g, hide, eff, gone);
    }

    private static void addTask(List<Task> tasks, TaskGroup g, String rule, boolean hide, int eff) {
        addTask(tasks, g, rule, hide, eff, false);
    }

    private static void addTask(List<Task> tasks, TaskGroup g, String rule,
                                boolean hide, int eff, boolean gone) {
        Task t = parseTask(rule, g, hide, eff, gone);
        if (t != null) {
            t.rule = rule;
            tasks.add(t);
        }
    }

    private static String[] splitKeys(String expr) {
        if (expr == null) {
            return new String[0];
        }
        List<String> ks = new ArrayList<>();
        for (String k : expr.split("\\|")) {
            k = stripInvisible(k.trim());
            if (k != null && !k.isEmpty()) {
                ks.add(k);
            }
        }
        return ks.toArray(new String[0]);
    }

    /**
     * 一次遍历完成全部任务。
     *
     * <p><b>为什么要合并</b>：合并前每条规则各遍历一遍全树（11 个槽位 × 2~3 条规则
     * ≈ 20~40 遍），单次应用 13~19ms 基本都耗在这里。而所有规则都是「按单个视图判定」
     * 的谓词（类名后缀 / 文案包含 / id 名），命中后要做的事情（取祖先、取外框、写状态）
     * 也只依赖该视图自身，所以完全可以合并成一次遍历。
     *
     * <p>语义保持：同一视图被多个任务命中时，**任务表里靠后的仍然后写生效** ——
     * 与合并前「逐槽位 put」的结果一致（对同一视图而言，任务顺序没有变）。
     *
     * <p>懒查询：只有当任务表里确实存在某类规则时，才去取类名 / 文案 / 资源名，
     * 避免给没有相关规则的场景增加开销。
     */
    private static void runMatch(View root, List<Task> tasks, int[] size,
                                 IdentityHashMap<View, int[]> desired, List<View> out, Activity a) {
        if (root == null || tasks.isEmpty()) {
            return;
        }
        boolean needClass = false, needText = false, needId = false;
        for (Task t : tasks) {
            if (t.kind == M_CLS || t.kind == M_PCLS || t.kind == M_PKG) {
                needClass = true;
            } else if (t.kind == M_ID) {
                // 能整数化的就不必再取资源名；只有解析失败的 key 才退回字符串比对
                if (!resolveIdTask(t)) {
                    needId = true;
                }
            } else {
                needText = true;   // M_TEXT / M_BAR 都靠文案判定
            }
        }
        IdentityHashMap<View, Boolean> seen =
                (out == null) ? null : new IdentityHashMap<View, Boolean>();
        perfTraversal();
        walkMatch(root, tasks, size, desired, out, seen, a, needClass, needText, needId);
    }

    /** id 规则名 → 资源 id 的进程级缓存；每页只解析一次。 */
    private static final java.util.HashMap<String, Integer> ID_CACHE = new java.util.HashMap<>();

    /**
     * 一次性对拍开关：每个页面类型**第一次**全量匹配时，同时走一遍旧的字符串匹配，
     * 与整数化结果对比并记录不一致。之后自动关闭，稳态零额外开销。
     *
     * <p>为什么要有：整数化把「按资源名后缀比对」换成了「按 id 整型相等」，
     * 语义上等价，但等价性必须有证据 —— 换宿主版本后 id 若被复用（7.4.7.32 的
     * {@code i62} 就被复用成了设置行标题），对拍日志会第一时间指出来。
     */
    private static volatile boolean sIdCrosscheck;
    private static final java.util.HashSet<String> ID_CHECKED = new java.util.HashSet<>();

    /**
     * 把一条 id 规则解析成整型 id，成功返回 true。
     *
     * <p>只做一次 {@code getIdentifier}（按名字查资源表，公认的慢调用），之后每条规则
     * 在每次扫描里都退化成 {@code int == int}。任何一个 key 解析不出来，整条规则退回
     * 字符串匹配 —— 宁可慢一点，也不能把没解析出来的规则当成"不匹配"而漏藏。
     */
    private static boolean resolveIdTask(Task t) {
        if (t.idInts != null) {
            return true;
        }
        Context c = sAppCtx;
        if (c == null) {
            return false;
        }
        int[] ints = new int[t.keys.length];
        for (int i = 0; i < t.keys.length; i++) {
            String k = t.keys[i];
            Integer cached = ID_CACHE.get(k);
            int id;
            if (cached != null) {
                id = cached;
            } else {
                try {
                    id = c.getResources().getIdentifier(k, "id", c.getPackageName());
                } catch (Throwable th) {
                    id = 0;
                }
                ID_CACHE.put(k, id);
            }
            if (id == 0) {
                return false;
            }
            ints[i] = id;
        }
        t.idInts = ints;
        return true;
    }

    /** 单规则版本：只收集命中视图（供 openComment / 空闲隐藏等零散调用）。 */
    private static void resolveInto(View root, String rule, int[] size, List<View> out) {
        Task t = parseTask(rule, new TaskGroup("", ""), false, 100);
        if (t == null) {
            return;
        }
        List<Task> one = new ArrayList<>(1);
        one.add(t);
        runMatch(root, one, size, null, out, null);
    }

    private static void walkMatch(View v, List<Task> tasks, int[] size,
                                  IdentityHashMap<View, int[]> desired, List<View> out,
                                  IdentityHashMap<View, Boolean> seen, Activity a,
                                  boolean needClass, boolean needText, boolean needId) {
        if (v == null) {
            return;
        }
        perfNode();
        String cn = needClass ? v.getClass().getName() : null;
        CharSequence text = null;
        if (needText && v instanceof TextView) {
            text = ((TextView) v).getText();
        }
        // getId() 只是字段读取；只有确实还有「没解析出来」的 id 规则时才去查资源名
        int vid = v.getId();
        String idName = null;
        if (needId && vid != View.NO_ID) {
            try {
                idName = v.getResources().getResourceName(vid);
            } catch (Throwable ignored) {
            }
        }

        for (int i = 0, n = tasks.size(); i < n; i++) {
            Task t = tasks.get(i);
            View target = null;
            if (sIdCrosscheck && t.kind == M_ID && t.idInts != null && vid != View.NO_ID) {
                // 一次性对拍：整数路径与字符串路径必须给出同一个结论
                String nm = null;
                try {
                    nm = v.getResources().getResourceName(vid);
                } catch (Throwable ignored) {
                }
                if (nm != null) {
                    boolean byStr = idMatches(nm, t.keys);
                    boolean byInt = false;
                    for (int k = 0; k < t.idInts.length; k++) {
                        if (t.idInts[k] == vid) {
                            byInt = true;
                            break;
                        }
                    }
                    if (byStr != byInt) {
                        logFile("id xcheck MISMATCH rule=" + t.rule + " str=" + byStr
                                + " int=" + byInt + " name=" + nm);
                    }
                }
            }
            if (t.kind == M_CLS) {
                if (cn != null && endsWithAny(cn, t.keys)) {
                    target = v;
                }
            } else if (t.kind == M_PCLS) {
                if (cn != null && endsWithAny(cn, t.keys)) {
                    ViewParent p = v.getParent();
                    target = (p instanceof View) ? (View) p : v;
                }
            } else if (t.kind == M_PKG) {
                if (cn != null && containsAny(cn, t.keys)) {
                    target = v;
                }
            } else if (t.kind == M_TEXT) {
                if (text != null && containsAny(text, t.keys)) {
                    target = boxOf(v, size[0], t.keys);
                }
            } else if (t.kind == M_BAR) {
                if (text != null && containsAny(text, t.keys)) {
                    target = barOf(v, size[0]);
                }
            } else if (t.kind == M_LIVE) {
                if (text != null && containsAny(text, t.keys)) {
                    target = liveCardRoot(v, size[0]);
                }
            } else {   // M_ID
                if (t.idInts != null) {
                    // 整数化路径：O(1) 比较，零分配、零资源表查询
                    if (vid != View.NO_ID) {
                        int[] ints = t.idInts;
                        for (int k = 0, kn = ints.length; k < kn; k++) {
                            if (ints[k] == vid) {
                                target = v;
                                break;
                            }
                        }
                    }
                } else if (idName != null && idMatches(idName, t.keys)) {
                    target = v;
                }
            }
            if (target == null) {
                continue;
            }
            if (desired != null) {
                t.group.hits++;
                hit(t.group.hitLabel, t.rule, target, a);
                int live = "[slot]live".equals(t.group.hitLabel) ? 1 : 0;
                desired.put(target, new int[]{t.hide ? 1 : 0, t.eff, t.gone ? 1 : 0, live});
            } else if (out != null) {
                addOne(target, out, seen);
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walkMatch(g.getChildAt(i), tasks, size, desired, out, seen, a,
                        needClass, needText, needId);
            }
        }
    }

    private static boolean endsWithAny(String s, String[] keys) {
        for (String k : keys) {
            if (s.endsWith(k)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(CharSequence s, String[] keys) {
        if (keys.length == 0) {
            return false;
        }
        // String 直接复用，避免给每个文本节点都做一次 toString() 分配（热路径）。
        String str = (s instanceof String) ? (String) s : s.toString();
        for (int i = 0; i < keys.length; i++) {
            if (str.contains(keys[i])) {
                return true;
            }
        }
        /*
         * 宿主常把图标占位符 U+FFFC 拼进文案里 —— 实测备案号那行就是
         * 「￼（番茄）微短剧备字（2026）第N号」，第 0 个字符是不可见占位符。
         * 规则里带不带它、视图里带不带它，都可能让 contains 落空（面板点选出来的
         * 规则就带上了它，于是在别的页面上永远匹配不到）。
         * 只有首轮没命中时才付这次清洗成本，稳态零开销。
         */
        if (str.indexOf('\uFFFC') < 0) {
            return false;
        }
        String clean = stripInvisible(str);
        for (int i = 0; i < keys.length; i++) {
            if (clean.contains(keys[i])) {
                return true;
            }
        }
        return false;
    }

    /** 去掉图标占位符与零宽字符，让「面板点选出来的规则」在任何页面都能复用。 */
    private static String stripInvisible(String s) {
        if (s == null) {
            return null;
        }
        if (s.indexOf('\uFFFC') < 0 && s.indexOf('\uFEFF') < 0 && s.indexOf('\u200B') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '\uFFFC' || c == '\uFEFF' || c == '\u200B') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean idMatches(String rn, String[] keys) {
        for (String k : keys) {
            if (rn.endsWith("/" + k) || rn.equals(k)) {
                return true;
            }
        }
        return false;
    }

    /** 文案 → 向上找到「可点击且几乎满宽」的那一层（底部选集条用）。 */
    private static View barOf(View tv, int screenW) {
        View v = tv;
        while (v != null) {
            if (v.isClickable() && screenW > 0 && v.getWidth() >= screenW * 0.9f) {
                return v;
            }
            ViewParent p = v.getParent();
            v = (p instanceof View) ? (View) p : null;
        }
        return tv;
    }

    /**
     * 直播卡片：从「直播中 / 点击进入直播间」文案上溯到 RecyclerView 的直接子节点。
     *
     * <p>直播卡整张就是 feed 的一个 item，内部没有稳定类名；只藏文案节点会留下
     * 一张空卡片和仍在播放的直播画面。这里返回到 item 根，交给 applyOne 用 GONE
     * 整张收起（GONE 会让 RecyclerView 把这一项按 0 高度重排）。
     * 找不到 RecyclerView 边界时退回 {@link #barOf}（满宽可点击祖先）。
     */
    private static View liveCardRoot(View tv, int screenW) {        View v = tv;
        for (int i = 0; i < 16 && v != null; i++) {
            ViewParent p = v.getParent();
            if (p instanceof ViewGroup) {
                String cn = p.getClass().getName();
                if (cn.endsWith("RecyclerView") || cn.endsWith("ViewPager")) {
                    return v;
                }
            }
            if (v.isClickable() && screenW > 0 && v.getWidth() >= screenW * 0.9f) {
                return v;
            }
            v = (p instanceof View) ? (View) p : null;
        }
        return barOf(tv, screenW);
    }

    /**
     * 直播卡「从数据源删除」的节流记录。
     *
     * <p>宿主信息流适配器是 {@code com.dragon.read.recyler.RecyclerClient}
     * （7.4 实测），它自带 {@code remove(int)}，内部就是
     * {@code dataList.remove(pos) + notifyItemRemoved(pos)}。
     * 只把卡片视图 GONE 会在自动翻页/滑动时留下一张零高度的空页（用户看到的
     * 就是「黑屏」），把数据项删掉才是真正跳过这一页。
     */
    private static final WeakHashMap<View, Long> LIVE_REMOVE_AT = new WeakHashMap<>();

    private static void scheduleLiveItemRemoval(View card) {
        ViewParent p = card.getParent();
        if (!(p instanceof ViewGroup)) {
            return;
        }
        ViewGroup rv = (ViewGroup) p;
        if (!rv.getClass().getName().endsWith("RecyclerView")) {
            return;   // 不在信息流列表里：保持原有隐藏逻辑
        }
        long now = SystemClock.uptimeMillis();
        Long last = LIVE_REMOVE_AT.get(card);
        if (last != null && now - last < 1000L) {
            return;
        }
        LIVE_REMOVE_AT.put(card, now);
        UI.post(() -> doRemoveLiveItem(rv, card, 0));
    }

    /**
     * 直播页「整页跳过」。
     *
     * <p>首页竖滑信息流是 ViewPager2，每个视频是一整页 Fragment —— 把卡片视图
     * 藏了以后这一页仍然存在，翻到它时就是一张空白页（用户说的「黑屏」）。
     * 这里记住直播页的页根和所属 pager：一旦它成为当前页，就按用户翻页方向
     * 跳到相邻的正常页（向前翻就跳下一条，向后翻就跳上一条），
     * 页面本身永远不会停住。
     */
    private static final WeakHashMap<View, Object> LIVE_PAGES = new WeakHashMap<>();
    /** 每个 pager 最近停留的正常页：用来判断用户是向前还是向后翻。 */
    private static final WeakHashMap<Object, Integer> LAST_STABLE_PAGE = new WeakHashMap<>();
    private static boolean sLiveSkipLoop;
    private static long sLastSkipLogAt;

    /** 从直播卡片向上找到 ViewPager2 的「整页根」，登记后启动跳过轮询。 */
    private static void trackLivePage(View card) {
        View v = card;
        View pageRoot = null;
        for (int i = 0; i < 40 && v != null; i++) {
            ViewParent p = v.getParent();
            if (!(p instanceof View)) {
                return;
            }
            View pv = (View) p;
            String cn = pv.getClass().getName();
            if ("androidx.viewpager2.widget.ViewPager2".equals(cn)) {
                if (pageRoot != null) {
                    LIVE_PAGES.put(pageRoot, pv);
                    startLiveSkipLoop();
                }
                return;
            }
            if (cn.startsWith("androidx.viewpager2.widget.ViewPager2$")) {
                pageRoot = v;   // v 是 pager 内部 RecyclerView 的直接子节点（整页）
            }
            v = pv;
        }
    }

    private static void startLiveSkipLoop() {
        if (sLiveSkipLoop) {
            return;
        }
        sLiveSkipLoop = true;
        UI.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean more;
                try {
                    more = skipLivePagesOnce();
                } catch (Throwable t) {
                    more = false;
                }
                if (more) {
                    UI.postDelayed(this, 260L);
                } else {
                    sLiveSkipLoop = false;
                }
            }
        }, 260L);
    }

    private static boolean skipLivePagesOnce() {
        boolean alive = false;
        java.util.Iterator<java.util.Map.Entry<View, Object>> it = LIVE_PAGES.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<View, Object> e = it.next();
            View page = e.getKey();
            Object pager = e.getValue();
            if (page == null || pager == null || !page.isAttachedToWindow()) {
                it.remove();
                continue;
            }
            alive = true;
            try {
                ViewParent rvp = page.getParent();
                if (!(rvp instanceof View)) {
                    continue;
                }
                View rv = (View) rvp;
                Object posObj = rv.getClass()
                        .getMethod("getChildAdapterPosition", View.class).invoke(rv, page);
                int pos = posObj instanceof Integer ? (Integer) posObj : -1;
                Object curObj = pager.getClass().getMethod("getCurrentItem").invoke(pager);
                int cur = curObj instanceof Integer ? (Integer) curObj : -1;
                if (pos < 0 || cur < 0) {
                    continue;
                }
                if (pos != cur) {
                    LAST_STABLE_PAGE.put(pager, cur);   // 当前停的是正常页，记下方向
                    continue;
                }
                /*
                 * 当前停的就是直播页：按来向跳开。
                 * last > cur 说明用户是从后面往前翻，继续往前跳；
                 * 否则（含首次进入）往后跳。
                 */
                Integer last = LAST_STABLE_PAGE.get(pager);
                int target = (last != null && last.intValue() > cur) ? cur - 1 : cur + 1;
                Object ad = call0(pager, "getAdapter");
                Object cnt = ad == null ? null : call0(ad, "getItemCount");
                int count = cnt instanceof Integer ? (Integer) cnt : -1;
                if (count > 0 && (target < 0 || target >= count)) {
                    target = (target == cur + 1) ? cur - 1 : cur + 1;
                }
                if (target < 0 || (count > 0 && target >= count)) {
                    continue;
                }
                long now = SystemClock.uptimeMillis();
                if (now - sLastSkipLogAt > 1000L) {
                    sLastSkipLogAt = now;
                    logFile("live: skip page " + cur + " -> " + target);
                }
                pager.getClass().getMethod("setCurrentItem", int.class, boolean.class)
                        .invoke(pager, target, true);
            } catch (Throwable ignored) {
            }
        }
        return alive;
    }

    /**
     * 真正把直播卡从适配器数据里删掉。
     *
     * <p>三道保险，防止误删普通视频：
     * <ol>
     *   <li>视图仍挂在窗口上；</li>
     *   <li>卡片里仍能找到「直播中 / 点击进入直播间」文案（防视图被复用）；</li>
     *   <li>RecyclerView 不在布局/滚动中（否则 notifyItemRemoved 会抛异常）。</li>
     * </ol>
     */
    private static void doRemoveLiveItem(ViewGroup rv, View card, int tries) {
        try {
            if (!card.isAttachedToWindow()) {
                return;
            }
            Object ad = call0(rv, "getAdapter");
            if (ad == null) {
                return;
            }
            if (!isRecyclerClient(ad)) {
                logFile("live: adapter " + ad.getClass().getName() + " has no remove()");
                return;
            }
            if (Boolean.TRUE.equals(call0(rv, "isComputingLayout")) && tries < 8) {
                UI.postDelayed(() -> doRemoveLiveItem(rv, card, tries + 1), 150L);
                return;
            }
            if (!liveTextStillThere(card)) {
                return;
            }
            int pos = -1;
            Object p = rv.getClass().getMethod("getChildAdapterPosition", View.class)
                    .invoke(rv, card);
            if (p instanceof Integer) {
                pos = (Integer) p;
            }
            if (pos < 0) {
                return;
            }
            ad.getClass().getMethod("remove", int.class).invoke(ad, pos);
            card.setTag(TAG_WEHID, null);
            card.setTag(TAG_LIST, null);
            card.setTag(TAG_ORIG, null);
            MANAGED.remove(card);
            logFile("live: removed feed item pos=" + pos);
        } catch (Throwable t) {
            if (tries < 3) {
                UI.postDelayed(() -> doRemoveLiveItem(rv, card, tries + 1), 250L);
            } else {
                logFile("live: remove failed " + t);
            }
        }
    }

    /** 卡片里是否仍有直播文案：防止视图被复用后误删正常视频。 */
    private static boolean liveTextStillThere(View v) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null) {
                String s = t.toString();
                if (s.contains("直播中") || s.contains("点击进入直播间")) {
                    return true;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                if (liveTextStillThere(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 适配器是否（直接或间接）继承自宿主的 RecyclerClient。 */
    private static boolean isRecyclerClient(Object ad) {
        Class<?> c = ad.getClass();
        while (c != null && c != Object.class) {
            if ("com.dragon.read.recyler.RecyclerClient".equals(c.getName())) {
                return true;
            }
            c = c.getSuperclass();
        }
        return false;
    }

    private static Object call0(Object o, String name) {
        try {
            return o.getClass().getMethod(name).invoke(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void addOne(View v, List<View> out, IdentityHashMap<View, Boolean> seen) {
        if (v != null && seen.put(v, Boolean.TRUE) == null) {
            out.add(v);
        }
    }

    /**
     * 类名后缀太短（如 `s`、`e`、`a` 这类混淆名）会误伤一大片，
     * 所以不带包名的后缀至少要有 4 个字符才允许按类名匹配。
     */
    private static boolean safeSuffix(String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return false;
        }
        return suffix.indexOf('.') >= 0 || suffix.length() >= 4;
    }

    /**
     * 从命中的文案向上取「那一行」：只要祖先还在这段文字的高度量级内、
     * 且内部没有<b>其他</b>文案，就继续上溯。
     *
     * <p>v2.66 修复：旧实现只看高度/宽度（宽度条件形同虚设，满宽工具栏照样通过），
     * 顶栏 tab 文案会一路爬到整个顶栏容器、把整条 tab 栏卷进来藏掉；
     * 现在「祖先子树里出现别的文案」立即视为工具栏/列表而非本文案的盒子，停止上溯。
     */
    private static View boxOf(View tv, int sw, String[] keys) {
        View best = tv;
        int limit = tv.getHeight() * 4 + dp(tv.getContext(), 24);
        View v = tv;
        for (int i = 0; i < 10; i++) {
            ViewParent p = v.getParent();
            if (!(p instanceof View)) {
                break;
            }
            View pv = (View) p;
            if (pv.getClass().getName().startsWith("com.android.internal.policy")) {
                break;
            }
            if (pv.getHeight() > limit) {
                break;
            }
            if (sw > 0 && pv.getWidth() > sw * 1.02f) {
                break;
            }
            if (hasOtherText(pv, tv, keys, 0)) {
                break;
            }
            best = pv;
            v = pv;
        }
        return best;
    }

    /** pv 子树里是否存在「别的文案」：非空、且不包含本规则关键词的 TextView 文案。 */
    private static boolean hasOtherText(View v, View exclude, String[] keys, int depth) {
        if (v != exclude && v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0 && !containsAny(t, keys)) {
                return true;
            }
        }
        if (depth >= 12 || !(v instanceof ViewGroup)) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            if (hasOtherText(g.getChildAt(i), exclude, keys, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private static List<View> collectByClassSuffix(View root, String suffix) {
        List<View> out = new ArrayList<>();
        perfTraversal();
        collectByClassSuffix(root, suffix, out);
        return out;
    }

    private static void collectByClassSuffix(View root, String suffix, List<View> out) {
        if (root == null) {
            return;
        }
        perfNode();
        if (root.getClass().getName().endsWith(suffix)) {
            out.add(root);
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectByClassSuffix(g.getChildAt(i), suffix, out);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* 页面组件扫描：给面板列出「可以单独隐藏的块」                            */
    /* ------------------------------------------------------------------ */

    /** 返回若干组 {label, rule}：label 给人看，rule 可直接进清单。 */
    public static List<String[]> scanBlocks(Activity a) {
        List<String[]> out = new ArrayList<>();
        if (!isHost(a)) {
            return out;
        }
        View decor = a.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return out;
        }
        int[] size = screenSize(a, decor);
        List<View> blocks = new ArrayList<>();
        collectBlocks((ViewGroup) decor, size, blocks, 0);

        // 类名出现次数：同名多份时更倾向于用 id / 文案定位
        List<String> classNames = new ArrayList<>();
        for (View v : blocks) {
            classNames.add(v.getClass().getName());
        }
        // id 出现次数：同 id 多份（如顶栏三个标签共用 id:cx）时 id 规则会一藏藏一排，
        // 降级用 @文案 定位单个（v2.67）。
        List<String> ids = new ArrayList<>();
        for (View v : blocks) {
            String idn = idNameOf(v);
            ids.add(idn == null ? "" : idn);
        }
        java.util.HashSet<String> seenRules = new java.util.HashSet<>();
        for (View v : blocks) {
            String rule = ruleOf(a, v, classNames, ids);
            if (rule == null) {
                continue;
            }
            // 不同包装层常解析出同一条规则（外层 el7.d 与内层 TextView 都是 @真人剧），
            // 只列第一条，清单里不重复。
            if (!seenRules.add(rule)) {
                continue;
            }
            out.add(new String[]{labelOf(a, v, size), rule});
        }
        return out;
    }

    /**
     * 逐层下钻找「块」：
     *   - 整屏容器 / 纯结构性容器（无文案、不可点、无背景、无 id）继续往里钻；
     *   - 对用户有意义的（有文案 / 可点 / 有 id / 有稳定类名）才记一条。
     *     但记录后**继续往里钻**（放宽面积门槛）：右侧互动栏、顶部导航这类
     *     容器自己带包装层（外层 FrameLayout 会借子节点文案过审），如果就此
     *     停止下钻，里面的单个按钮（关注/收藏/评论/点赞/分享、漫剧/真人剧
     *     标签）就永远扫不出来 —— 这正是清单想要的可单独控制粒度。
     */
    private static void collectBlocks(ViewGroup g, int[] size, List<View> out, int depth) {
        collectBlocks(g, size, out, depth, 0.004f);
    }

    /** minArea：记录一个块的最小面积占比。顶层 0.004 挡噪点；
     *  钻进已记录块的内部后放宽到 0.002，单个互动按钮（约 0.009）、
     *  顶部标签（约 0.004）都在 0.002 之上。 */
    private static void collectBlocks(ViewGroup g, int[] size, List<View> out, int depth, float minArea) {
        if (depth > 40 || out.size() > 120) {
            return;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c == null || c.getWidth() <= 0 || c.getHeight() <= 0 || !c.isShown()) {
                continue;
            }
            if (c.getTag(TAG_ORIG) != null) {
                // 已被模块接管（全局沉浸度会给顶栏/右侧栏这类容器整体调 alpha）的
                // 视图不再作为候选，但**必须继续往里钻**：如果连子树一起跳过，
                // 里面的标签（漫剧/真人剧/推荐）和按钮（点赞/收藏/分享）就永远
                // 扫不出来 —— v2.66 用户实测「扫出一堆杂项、想要的根本找不到」
                // 的根因（v2.67 修复）。
                if (c instanceof ViewGroup) {
                    collectBlocks((ViewGroup) c, size, out, depth + 1, minArea);
                }
                continue;
            }
            String cn = c.getClass().getName();
            if (cn.startsWith("android.view.ViewStub")) {
                continue;
            }
            double area = (double) c.getWidth() * c.getHeight() / ((double) size[0] * size[1]);
            if (area >= 0.85) {
                if (c instanceof ViewGroup) {
                    collectBlocks((ViewGroup) c, size, out, depth + 1, minArea);
                }
                continue;
            }
            String text = firstText(c, 12);
            String idName = idNameOf(c);
            boolean clickable = c.isClickable();
            boolean hasBg = false;
            try {
                hasBg = c.getBackground() != null;
            } catch (Throwable ignored) {
            }
            boolean meaningful = clickable || text != null
                    || (area >= 0.02 && !isFrameworkClass(cn));
            boolean structural = (c instanceof ViewGroup) && !clickable && text == null
                    && idName == null && !hasBg;

            if (structural) {
                collectBlocks((ViewGroup) c, size, out, depth + 1, minArea);
                continue;
            }
            if (area >= minArea && meaningful) {
                out.add(c);
                // 块已记录，但继续下钻（放宽门槛）列出里面的可单独控制项；
                // out.size() 上限在上面兜底，防止复杂页面把清单撑爆。
                if (c instanceof ViewGroup) {
                    collectBlocks((ViewGroup) c, size, out, depth + 1, 0.002f);
                }
                continue;
            }
            if (c instanceof ViewGroup) {
                collectBlocks((ViewGroup) c, size, out, depth + 1, minArea);
            }
        }
    }

    /**
     * 悬浮球点选专用：为「用户点中的那一个 View」生成规则。
     *
     * <p>必须全树计数，不能用扫描器的 blocks 列表 —— 点中的往往是叶子
     * （比如顶栏「关注」那个 TextView），它根本不在 blocks 里，
     * 计数为 0 就会误判「id 唯一」，于是 {@code id:cx} 一次藏掉四个标签。
     */
    public static String ruleForPicked(Activity a, View picked) {
        if (a == null || picked == null || a.getWindow() == null) {
            return null;
        }
        View decor = a.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return null;
        }
        List<String> classNames = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        countTree((ViewGroup) decor, classNames, ids);
        return ruleOf(a, picked, classNames, ids);
    }

    private static void countTree(ViewGroup g, List<String> classNames, List<String> ids) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c == null) {
                continue;
            }
            classNames.add(c.getClass().getName());
            String idn = idNameOf(c);
            if (idn != null && !idn.isEmpty()) {
                ids.add(idn);
            }
            if (c instanceof ViewGroup) {
                countTree((ViewGroup) c, classNames, ids);
            }
        }
    }

    private static boolean isFrameworkClass(String cn) {
        return cn.startsWith("android.") || cn.startsWith("androidx.")
                || cn.startsWith("com.facebook.") || cn.startsWith("com.airbnb.");
    }

    private static String idNameOf(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) {
                return null;
            }
            String rn = v.getResources().getResourceName(id);
            if (rn == null) {
                return null;
            }
            int slash = rn.indexOf('/');
            return slash >= 0 ? rn.substring(slash + 1) : rn;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String labelOf(Activity a, View v, int[] size) {
        StringBuilder sb = new StringBuilder(displayClass(v.getClass().getName()));
        String idName = idNameOf(v);
        if (idName != null) {
            sb.append(" #").append(idName);
        }
        String txt = firstText(v, 10);
        if (txt != null && !txt.isEmpty()) {
            sb.append(" · ").append(txt);
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int cy = loc[1] + v.getHeight() / 2;
        String band = cy < size[1] / 3 ? "上" : (cy < size[1] * 2 / 3 ? "中" : "下");
        sb.append(" · ").append(v.getWidth()).append('x').append(v.getHeight())
                .append(" · ").append(band);
        return sb.toString();
    }

    /**
     * 生成一条可复现的规则。优先用有辨识度的类名，其次资源 id，再其次文案；
     * 都拿不到可靠标识（例如纯混淆的 1~2 字类名且无 id）就不列出来，
     * 免得生成 `cls:s` 这种会误伤一大片的规则。
     */
    private static String ruleOf(Activity a, View v, List<String> classNames, List<String> ids) {
        String cn = v.getClass().getName();
        String simple = simpleName(cn);
        int same = 0;
        for (String x : classNames) {
            if (x.equals(cn)) {
                same++;
            }
        }
        boolean framework = isFrameworkClass(cn);
        boolean obfuscated = simple.length() <= 2 || cn.indexOf('.') < 0;
        /*
         * 宿主自己的混淆短类名（rightview.b / like.ui.c 这种）也要能出 cls 规则。
         *
         * 以前一律按「混淆」拒掉，于是右侧互动栏只能退化成「@文案」——
         * 而那一栏的文案是**计数**（10.8万），换一条视频数字就变，规则当场失效：
         * 用户看到的就是「藏了，退出去再回来又冒出来」。
         * 规则里写的是完整 FQN，匹配是 endsWith，只要全树唯一就够精确。
         */
        boolean hostClass = cn.startsWith("com.dragon.read.");
        if (!framework && same <= 1 && (!obfuscated || hostClass)) {
            return "cls:" + cn;
        }
        String idName = idNameOf(v);
        if (idName != null && !idName.isEmpty()) {
            int sameId = 0;
            for (String x : ids) {
                if (x.equals(idName)) {
                    sameId++;
                }
            }
            // id 只出现一次才用它；同 id 多份时降级 @文案，免得一藏藏一排
            if (sameId <= 1) {
                return "id:" + idName;
            }
        }
        String txt = firstText(v, 12);
        if (txt != null && !txt.isEmpty() && !looksLikeCount(txt)) {
            return "@" + txt;
        }
        if (!framework) {
            return "cls:" + cn;
        }
        return null;
    }

    /**
     * 「10.8万 / 1512 / 1.2亿 / 3w」这类是**计数**，随内容变化，不能当定位规则。
     *
     * <p>踩过的坑：右侧互动栏按钮没有 id、类名又是 1 字混淆，规则只能落到文案上，
     * 于是生成了 {@code @10.8万} —— 换一条视频数字一变，规则就再也匹配不到，
     * 表现得就像「隐藏失效了」。
     */
    private static boolean looksLikeCount(String s) {
        if (s == null || s.isEmpty()) {
            return true;
        }
        int digits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) {
                digits++;
            } else if ("万 亿 . , + w W k K".indexOf(c) < 0) {
                return false;
            }
        }
        return digits > 0;
    }

    private static String firstText(View v, int max) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) {
                String s = t.toString().trim();
                if (!s.isEmpty()) {
                    return s.length() > max ? s.substring(0, max) : s;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String s = firstText(g.getChildAt(i), max);
                if (s != null) {
                    return s;
                }
            }
        }
        return null;
    }

    private static String simpleName(String full) {
        int dot = full.lastIndexOf('.');
        return dot >= 0 ? full.substring(dot + 1) : full;
    }

    /**
     * 标签用的类名。普通类用简名即可；混淆短名（simple ≤ 2 字符，如
     * ssbiz.collect.ui.b / impl.rightview.b）取最后 3 段，
     * 让 Names 能靠包名里的 collect / like / rightview.b 认出是哪个按钮。
     */
    private static String displayClass(String cn) {
        String s = simpleName(cn);
        if (s.length() > 2 || cn.indexOf('.') < 0) {
            return s;
        }
        String[] seg = cn.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, seg.length - 3); i < seg.length; i++) {
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(seg[i]);
        }
        return sb.toString();
    }

    /* ------------------------------------------------------------------ */
    /* 长按入口 + 双击打开评论区                                            */
    /* ------------------------------------------------------------------ */

    public static boolean onTouch(Activity a, MotionEvent ev) {
        if (!isHost(a)) {
            return false;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            SheetEntry.noteUserInteraction();   // 只有触摸后才可能新开设置弹层
        }
        // 清屏空闲检测：任何按下/移动都刷新计时，按下时立刻恢复空闲隐藏的控件。
        // 双指手势进行中不恢复，否则刚放大清屏就被同一串 MOVE 撤销。
        int idleAct = ev.getActionMasked();
        if (!PINCHES.containsKey(a)
                && (idleAct == MotionEvent.ACTION_DOWN || idleAct == MotionEvent.ACTION_MOVE)) {
            LAST_TOUCH.put(a, SystemClock.uptimeMillis());
            /*
             * 双指清屏是「持久意图」：点屏幕、切集滑动、打开评论区、暂停都不会退出，
             * 只有再次双指捏合才恢复（见 handlePinch）。
             */
            if (!Boolean.TRUE.equals(FORCED_CS.get(a))) {
                restoreIdleHidden(a);
                // 同步解锁：用户碰了屏幕就说明他要控制权，清屏锁不能跨过这次触摸，
                // 否则下一轮 cs 仍为 false 时会把已恢复的组件又藏回去。
                IDLE_CS_LOCK.remove(a);
            }
        }
        // 悬浮球点选中：手势全归遮罩，这里既不吞事件也不参与连击/长按判定
        // （穿透模式下遮罩不吃触摸，模块手势照常，用 isCapturing 而不是 isOpen）
        if (PickerOverlay.isCapturing()) {
            return false;
        }
        // 播放页双指放大=清屏、缩小=恢复。识别到双指后整段手势由模块消费，
        // 避免同一次捏合又被宿主当成双击/单击处理。
        // 注意：手势一旦开始（PINCHES 有状态），后续 MOVE 不再重新判断页面 ——
        // 否则宿主收到 CANCEL 后如果临时收起视频/控件，页面判据会翻假，捏合就断了。
        boolean pinching = PINCHES.containsKey(a);
        if (Config.pinchClear(a) && (pinching || isPinchPage(a)) && handlePinch(a, ev)) {
            LAST_TOUCH.put(a, SystemClock.uptimeMillis());
            return true;
        }
        if (Boolean.TRUE.equals(CONSUME.get(a))) {
            if (Boolean.TRUE.equals(SWALLOW.get(a))) {
                // 这是我们主动吞掉的那次点击：仍要参与连击判定
                countTaps(a, ev);
            }
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                CONSUME.put(a, Boolean.FALSE);
                SWALLOW.put(a, Boolean.FALSE);
            }
            return true;
        }
        if (!Config.entryEnabled(a)) {
            return false;
        }
        int tapAct = ev.getActionMasked();
        if (tapAct == MotionEvent.ACTION_DOWN || tapAct == MotionEvent.ACTION_UP
                || tapAct == MotionEvent.ACTION_CANCEL) {
            countTaps(a, ev);
        }
        detector(a).onTouchEvent(ev);
        return Boolean.TRUE.equals(CONSUME.get(a));
    }

    /**
     * 播放页双指手势：常规状态捏合/张开都进入清屏；进入清屏后只有再次「捏合」才恢复，
     * 张开、点屏幕、暂停、打开评论区都不会退出清屏。
     *
     * <p>阈值同时看比例和绝对位移：两指一开始离得很远时，20% 比例变化在屏幕内
     * 根本达不到（实测 startDist=2101，1.2 倍要 2521px 超出屏幕），所以补一条
     * 绝对位移判据，保证捏合一定能触发。
     *
     * <p>返回 true 表示这段手势由模块消费；未识别到双指时返回 false，
     * 不影响原有的双击/长按。
     */
    private static boolean handlePinch(Activity a, MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // 新的一次触摸：清掉上一次可能没收到 UP 的残留状态，否则会一直消费触摸
            PINCHES.remove(a);
            return false;
        }
        Pinch p = PINCHES.get(a);
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (ev.getPointerCount() == 2) {
                p = new Pinch();
                p.startDist = pinchDist(ev);
                PINCHES.put(a, p);
                TAPS.remove(a);   // 捏合的第一根手指不再参与双击计数
                cancelHostGesture(a, ev);   // 让宿主取消已开始的长按/单击序列
                logFile("pinch start dist=" + (int) p.startDist);
                return true;
            }
            return p != null;
        }
        if (p == null) {
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (ev.getPointerCount() >= 2 && !p.triggered && p.startDist >= dp(a, 24)) {
                float dist = pinchDist(ev);
                float delta = dist - p.startDist;
                float ratio = dist / p.startDist;
                float minDelta = dp(a, 64);
                boolean spread = ratio >= 1.12f || delta >= minDelta;
                boolean pinchIn = ratio <= 0.90f || -delta >= minDelta;
                if (spread || pinchIn) {
                    p.triggered = true;
                    boolean forced = Boolean.TRUE.equals(FORCED_CS.get(a));
                    if (!forced) {
                        enterForcedClear(a);
                    } else if (pinchIn) {
                        exitForcedClear(a);
                    } else {
                        logFile("pinch: spread ignored (already clear)");
                    }
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            p.ended = true;
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            PINCHES.remove(a);
            return true;
        }
        return true;
    }

    private static float pinchDist(MotionEvent ev) {
        if (ev.getPointerCount() < 2) {
            return 0f;
        }
        float dx = ev.getX(0) - ev.getX(1);
        float dy = ev.getY(0) - ev.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    /**
     * 双指捏合开始时，给宿主补一个 ACTION_CANCEL。
     *
     * <p>第一根手指的 ACTION_DOWN 已经先送到了宿主；如果不取消，宿主的长按
     * （临时倍速 / 播放设置弹层）仍会在 500ms 后触发 —— 实测捏合会弹出倍速设置。
     * 这里直接对 DecorView 派发取消事件，绕过模块自己的 Activity.dispatchTouchEvent
     * hook，避免递归。
     */
    private static void cancelHostGesture(Activity a, MotionEvent src) {
        try {
            View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
            if (decor == null) {
                return;
            }
            decor.cancelLongPress();
            long now = SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL,
                    src.getX(0), src.getY(0), 0);
            cancel.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            // DecorView.dispatchTouchEvent 会转给 Window.Callback（Activity），
            // 不加这个开关会重新进入 onTouch，把刚建立的 PINCHES 状态当成 CANCEL 清掉。
            sSynthCancel = true;
            try {
                decor.dispatchTouchEvent(cancel);
            } finally {
                sSynthCancel = false;
            }
            cancel.recycle();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 双指清屏适用的页面：二级播放页、横屏播放页，以及任何「屏上确实有视频」的页面。
     * 最后一条覆盖首页信息流里的视频卡片 —— 用户实际就是在这些全屏播放的画面上捏合。
     */
    private static boolean isPinchPage(Activity a) {
        if (a == null) {
            return false;
        }
        String cn = a.getClass().getName();
        if (isPlayPage(a) || cn.endsWith("ShortSeriesLandActivity")) {
            return true;
        }
        return hasVideoOverlay(a) && hasVideoOnScreen(a);
    }

    private static void enterForcedClear(Activity a) {
        FORCED_CS.put(a, Boolean.TRUE);
        FORCED_HIDE_SEQ.remove(a);
        FORCED_HIDE_AT.remove(a);
        LAST_TOUCH.put(a, SystemClock.uptimeMillis());
        View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
        int hidden = 0;
        if (decor instanceof ViewGroup) {
            hidden = hideControlsNow(a, (ViewGroup) decor);
            FORCED_HIDE_SEQ.put(a, sAttachSeq);
            FORCED_HIDE_AT.put(a, SystemClock.uptimeMillis());
        }
        logFile("pinch: clear screen -> hide " + hidden);
    }

    private static void exitForcedClear(Activity a) {
        FORCED_CS.remove(a);
        FORCED_HIDE_SEQ.remove(a);
        FORCED_HIDE_AT.remove(a);
        Runnable task = PAUSE_SHOW_TASKS.remove(a);
        if (task != null) {
            UI.removeCallbacks(task);
        }
        restoreIdleHidden(a);
        LAST_TOUCH.put(a, SystemClock.uptimeMillis());
        logFile("pinch: restore");
    }

    /**
     * 双指清屏状态下视频暂停：临时把模块收起的控件放出来（用户明确要求「暂停会恢复」）。
     * 注意只恢复可见性，**不清除 FORCED_CS** —— 继续播放后会自动重新收起，
     * 清屏状态本身仍只有再次双指捏合才会退出。
     */
    private static void restoreForcedClearForPause(Activity a) {
        List<View> hid = IDLE_HIDDEN.remove(a);
        int n = 0;
        if (hid != null) {
            for (View v : hid) {
                if (v != null && Boolean.TRUE.equals(v.getTag(TAG_IDLE_WEHID))) {
                    v.setTag(TAG_IDLE_WEHID, null);
                    if (v.getVisibility() == View.INVISIBLE) {
                        v.setVisibility(View.VISIBLE);
                    }
                    n++;
                }
            }
        }
        FORCED_HIDE_SEQ.remove(a);
        FORCED_HIDE_AT.remove(a);
        logFile("pinch: pause -> show controls " + n);
    }

    /**
     * 播放/暂停状态变化（PlayerTweaks 调用）。
     *
     * <p>双指清屏下：暂停 → 延迟一小会儿恢复控件（避开双击开评论区时短暂的暂停→播放）；
     * 继续播放 → 立刻重新收起，回到清屏。清屏状态本身不变。
     */
    static void onPlayStateChanged(final boolean paused) {
        final Activity a = topActivity();
        if (a == null) {
            return;
        }
        if (!Boolean.TRUE.equals(FORCED_CS.get(a))) {
            return;
        }
        Runnable old = PAUSE_SHOW_TASKS.remove(a);
        if (old != null) {
            UI.removeCallbacks(old);
        }
        if (paused) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    PAUSE_SHOW_TASKS.remove(a);
                    if (Boolean.TRUE.equals(FORCED_CS.get(a)) && PlayerTweaks.isPaused()) {
                        restoreForcedClearForPause(a);
                    }
                }
            };
            PAUSE_SHOW_TASKS.put(a, r);
            UI.postDelayed(r, 300L);
        } else {
            FORCED_HIDE_SEQ.remove(a);
            FORCED_HIDE_AT.remove(a);
            UI.post(new Runnable() {
                @Override
                public void run() {
                    if (topActivity() == a && Boolean.TRUE.equals(FORCED_CS.get(a))
                            && !PlayerTweaks.isPaused()) {
                        try {
                            applyOverlays(a);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        }
    }

    /**
     * 页面是否处于横屏。**只认 Configuration.orientation。**
     *
     * <p>曾经额外加过「decor 宽高比」兜底，结果适得其反：红果横屏页
     * （ShortSeriesLandActivity）在部分设备/时机下 Configuration 仍报竖屏，
     * 兜底把它判成横屏无妨；但反向地把「Configuration 报竖屏」当竖屏时，
     * 横屏手势会被按**竖屏规则**处理（认双击、不吞点击），
     * 用户三击就变成前两下被消费、第三下重新计数 —— 表现为
     * **三击打不开评论区**。判据只有一处来源才不会自相矛盾。
     */
    private static boolean isLandscape(Activity a) {
        try {
            return a.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 横屏手势（打开评论区）本次是否启用。
     * 关闭时横屏**完全不干预**：不吞点击、不计数、也不屏蔽宿主的 onDoubleTap，
     * 双击暂停/恢复等原生手势按宿主原样工作。
     */
    private static boolean landscapeGesture(Activity a) {
        /*
         * 横屏三击打开评论区：**已下线（永远返回 false）**。
         *
         * 原因：这条路径要求在 900ms 内连吞三次点击（前两击必须整段吞掉，否则宿主的
         * 双击/暂停会打断序列），而横屏下宿主的播放器手势本来就密（单击暂停、
         * 双击、横向拖动进度），实测三击根本接不上，功能形同不存在；
         * 更糟的是为了接第三击而吞掉前两击，会把宿主的单击暂停一起吃掉。
         *
         * 下线后横屏完全不计数、不吞点击，手势全部交还宿主 —— 这是正确默认。
         * 设置面板里对应的开关也一并去掉了，避免留一个点了没反应的开关。
         */
        return false;
    }

    /**
     * 是否需要吞掉触发前的点击：只吞 **横屏** —— 横屏的连击是三击，
     * 前两击放行会触发宿主的「双击暂停」，所以整段吞掉。
     *
     * 竖屏两个页面都**不吞**（7.3.9.32 实测）：
     *   首页：吞第二次点击会让宿主把第一击当「单击确认」→ 直接跳转播放页，评论区就没了；
     *         双击点赞由 onDoubleTap hook（fullscreen.i$d + social.ui.t）直接屏蔽。
     *   二级页：单击视频 = 暂停/恢复切换。吞第二次会让 tap1 的「暂停」留在屏幕上
     *         （打开评论区但视频停住）；放行 tap2 则 tap1 暂停 → tap2 恢复，净效果=播放中。
     */
    private static boolean needSwallow(Activity a) {
        // 横屏三击已下线（见 landscapeGesture）：横屏不再接管、也不再吞点击。
        // 这里不再读 Config.landscapeGesture —— 否则老用户存过 dt_land=true，
        // 开关虽然从面板移除了，仍会继续吞掉横屏的单击暂停。
        return false;
    }

    /**
     * 模块是否接管本页面的双击/三击手势。
     * 竖屏接管；**横屏一律不接管**（三击已下线，手势全部交还宿主）。
     *
     * <p>这里必须与 {@link #needSwallow} 用同一判据：只要有一处认为
     * 「横屏不接管」，onDoubleTap hook 就不能屏蔽宿主 —— 否则宿主收不到
     * 完整连击、模块又不处理，双击暂停就会两头落空。
     * 另加「本页确实有在屏视频」：搜索页/我的页没有视频时，双击与三击
     * 全部还给宿主，不再出现「没视频也能开评论区」。
     */
    public static boolean gestureTakeover(Activity a) {
        if (isLandscape(a)) {
            return false;
        }
        return commentGestureEnabled(a);
    }

    /**
     * 连击计数：竖屏双击、横屏三击触发「打开评论区」。
     * 触发前的那几次点击会把整个手势吞掉，宿主收不到完整的连击，
     * 它的「双击点赞」「双击暂停」就都不会发生。
     */
    private static void countTaps(Activity a, MotionEvent ev) {
        Tap t = TAPS.get(a);
        if (t == null) {
            t = new Tap();
            TAPS.put(a, t);
        }
        if (!commentGestureEnabled(a)) {
            t.count = 0;
            t.swallow = false;
            return;
        }
        int action = ev.getActionMasked();
        boolean land = isLandscape(a);
        if (land && !landscapeGesture(a)) {
            // 横屏手势已关：横屏交还宿主，不计数、不吞点击
            t.count = 0;
            t.swallow = false;
            return;
        }
        long gapLimit = land ? 900L : 360L;
        int need = land ? 3 : 2;

        if (action == MotionEvent.ACTION_DOWN) {
            long now = ev.getEventTime();
            // 横屏三击必须**整段吞掉**（前两击放行会触发宿主双击/暂停的中间态，
            // 第三击就接不上序列 → 三击失效）。所以横屏不看 dt_swallow 开关，
            // 只要横屏接管启用就吞；竖屏才尊重用户的「吞掉第二次点击」偏好。
            // 横屏三击必须**整段吞掉**（前两击放行会触发宿主双击的中间态，
            // 第三击就接不上序列 → 三击失效）。竖屏从不吞——竖屏的双击点赞由
            // onDoubleTap hook 直接屏蔽，吞点击反而会打乱宿主的单击判定。
            if (needSwallow(a)
                    && t.count >= 1 && now - t.lastUp <= gapLimit) {
                t.swallow = true;
                CONSUME.put(a, Boolean.TRUE);
                SWALLOW.put(a, Boolean.TRUE);
                logFile("swallow tap#" + (t.count + 1) + " on "
                        + a.getClass().getSimpleName() + " landscape=" + land);
            } else {
                t.swallow = false;
            }
            t.downX = ev.getX();
            t.downY = ev.getY();
            t.downTime = ev.getDownTime();
            return;
        }
        if (action != MotionEvent.ACTION_UP) {
            if (action == MotionEvent.ACTION_CANCEL) {
                t.count = 0;
                t.swallow = false;
            }
            return;
        }
        boolean swallowed = t.swallow;
        t.swallow = false;
        // 只认「轻点」：按住时间短、位移小
        long duration = ev.getEventTime() - t.downTime;
        float dx = Math.abs(ev.getX() - t.downX);
        float dy = Math.abs(ev.getY() - t.downY);
        if (duration > 260L || dx > 40f || dy > 40f) {
            t.count = 0;
            return;
        }

        long now = ev.getEventTime();
        long gap = t.count > 0 ? (now - t.lastUp) : -1L;
        if (t.count > 0 && gap <= gapLimit) {
            t.count++;
        } else {
            t.count = 1;
        }
        t.lastUp = now;
        // 诊断：横屏三击对手速敏感，逐击落盘便于定位「第几下断了」。
        // 竖屏双击频率高，不记，免得刷日志。
        if (land) {
            logFile("tap#" + t.count + "/" + need + " gap=" + gap
                    + " swallowed=" + swallowed);
        }
        if (t.count >= need) {
            t.count = 0;
            logFile("tap x" + need + " landscape=" + land
                    + " swallowed=" + swallowed
                    + " act=" + a.getClass().getSimpleName());
            openComment(a);
            /*
             * 这里曾经对首页做一次「补击恢复播放」：双击后 400ms 再注入一次轻点。
             *
             * 那是为了抵消「吞掉第二击」时代的副作用 —— 当时竖屏会吞掉 tap2，
             * 宿主只看到 tap1，于是按「单击确认」把视频暂停了，需要补一击恢复。
             *
             * 现在竖屏**不再吞点击**（两击都送达宿主），宿主识别为双击、不会走单击确认，
             * 视频本来就没有被暂停，这一击反而把它**点停**了 ——
             * 表现正是「双击打开评论区后，评论区都出来了才延迟暂停」。
             * 前提已不存在，补偿随之移除。
             */
        }
    }

    /**
     * 入口手势：长按底部导航栏的「首页」那一格。
     * 落在该格内才唤出面板，其它位置的长按完全交还宿主。
     */
    private static GestureDetector detector(final Activity a) {
        GestureDetector gd = DETECTORS.get(a);
        if (gd != null) {
            return gd;
        }
        gd = new GestureDetector(a, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public void onLongPress(MotionEvent e) {
                if (PickerOverlay.isCapturing()) {
                    return;
                }
                if (!isHomeTab(a, e.getRawX(), e.getRawY())
                        && !isTopCenter(a, e.getRawX(), e.getRawY())) {
                    return;
                }
                CONSUME.put(a, Boolean.TRUE);
                showPanel(a);
            }
        });
        DETECTORS.put(a, gd);
        return gd;
    }

    /**
     * 顶部中央区域（左右各留 30%，高度 8%）长按也能唤出面板。
     * 二级界面没有底部 tab 栏，只能靠这个入口。
     */
    private static boolean isTopCenter(Activity a, float x, float y) {
        try {
            View decor = a.getWindow().getDecorView();
            int w = decor.getWidth();
            int h = decor.getHeight();
            if (w <= 0 || h <= 0) {
                w = a.getResources().getDisplayMetrics().widthPixels;
                h = a.getResources().getDisplayMetrics().heightPixels;
            }
            return x >= w * 0.30f && x <= w * 0.70f && y >= 0 && y <= h * 0.08f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 判断坐标是否落在底部 tab 栏「首页」那一格内。 */
    private static boolean isHomeTab(Activity a, float x, float y) {
        try {
            View bar = a.getWindow().getDecorView();
            if (!(bar instanceof ViewGroup)) {
                return false;
            }
            /*
             * 三级定位，越往后越宽松：
             *
             *   1. 按宿主容器类名（BottomTabBarLayout 的第一个格子）—— 最快也最准，
             *      但类名是宿主内部实现，换机型/换版本就可能对不上（实测某些机型
             *      底部栏被换成了别的容器，或者格子被 ViewStub 包了一层）。
             *   2. 按文案「首页」找那一格，再向上取可点击祖先 —— 文案不随版本变。
             *   3. 底部左侧 1/5 区域 + 确认这确实是首页的 tab 栏（同屏还有「剧场」
             *      「我的」）。这是「宁可多放开」的最后一道 —— 面板是唯一配置入口，
             *      入口失效比偶尔误触严重得多。
             */
            View item = findHomeTabItem((ViewGroup) bar);
            if (item == null || item.getWidth() <= 0) {
                item = findTabByLabel(bar, "首页");
            }
            if (item == null || item.getWidth() <= 0) {
                return isBottomLeftCorner(a, bar, x, y);
            }
            int[] loc = new int[2];
            item.getLocationOnScreen(loc);
            // 手指有接触面积，纵向给一点容差
            float pad = item.getHeight() * 0.35f;
            return x >= loc[0] - pad && x <= loc[0] + item.getWidth() + pad
                    && y >= loc[1] - pad && y <= loc[1] + item.getHeight() + pad;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 按文案找底部 tab 的那一格：文案自身不可点，向上取第一个可点击且有尺寸的祖先。 */
    private static View findTabByLabel(View root, String label) {
        List<View> hits = new ArrayList<>();
        collectTextEquals(root, label, hits);
        for (int i = 0; i < hits.size(); i++) {
            View cur = hits.get(i);
            for (int up = 0; up < 6 && cur != null; up++) {
                if (cur.isClickable() && cur.getWidth() > 0) {
                    return cur;
                }
                ViewParent p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
            }
        }
        return null;
    }

    /**
     * 最后的坐标兜底：底部左侧 1/5。
     *
     * <p>必须先确认这一屏真的有首页底部栏（同一棵树里还有「剧场 / 我的」这类
     * 兄弟 tab 文案），否则二级播放页底部左侧也是这块区域 —— 在那儿长按
     * 是拖进度条，弹面板属于明显误触。
     */
    private static boolean isBottomLeftCorner(Activity a, View bar, float x, float y) {
        try {
            int h = a.getResources().getDisplayMetrics().heightPixels;
            int w = a.getResources().getDisplayMetrics().widthPixels;
            if (h <= 0 || w <= 0 || y < h * 0.90f || x > w * 0.22f) {
                return false;
            }
            List<View> probe = new ArrayList<>();
            collectTextEquals(bar, "剧场", probe);
            if (probe.isEmpty()) {
                collectTextEquals(bar, "我的", probe);
            }
            return !probe.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 收集文案严格等于 text 的 TextView。 */
    private static void collectTextEquals(View v, String text, List<View> out) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && text.contentEquals(t.toString().trim())) {
                out.add(v);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTextEquals(g.getChildAt(i), text, out);
            }
        }
    }

    /** 在视图树里找到底部 tab 栏（BottomTabBarLayout）并返回它的第一个格子。 */
    private static View findHomeTabItem(ViewGroup root) {
        ViewGroup barLayout = null;
        ViewGroup frame = null;
        List<ViewGroup> queue = new ArrayList<>();
        queue.add(root);
        while (!queue.isEmpty() && barLayout == null) {
            ViewGroup g = queue.remove(0);
            String cn = g.getClass().getName();
            if (cn.endsWith("BottomTabBarLayout")) {
                barLayout = g;
                break;
            }
            if (cn.endsWith("BottomTabFrameLayout")) {
                frame = g;
            }
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ViewGroup) {
                    queue.add((ViewGroup) c);
                }
            }
        }
        ViewGroup target = barLayout != null ? barLayout : frame;
        if (target == null || target.getChildCount() == 0) {
            return null;
        }
        View first = target.getChildAt(0);
        return first != null && first.getWidth() > 0 ? first : null;
    }

    private static void showPanel(final Activity a) {
        if (SettingsPanel.isShowing()) {
            return;
        }
        try {
            SettingsPanel.show(a);
        } catch (Throwable t) {
            Log.e(TAG, "show panel failed", t);
        }
    }

    /* ------------------------------------------------------------------ */
    /* 双击打开评论区                                                       */
    /* ------------------------------------------------------------------ */

    /**
     * 评论区入口的候选类名后缀。
     * 首页与播放页的右侧互动栏都是同一个 ShortSeriesRightView，
     * 其中「评论」这一格是混淆类 impl.rightview.b（它的可点击子节点才是真正响应点击的）。
     *
     * <p>7.4.7.32 起这一格连类名都换了（`qg5.n`），后缀规则全部落空 —— 但 id 还是 `cke`，
     * 所以优先按 id 找（见 {@link #COMMENT_IDS}）。
     */
    private static final String[] COMMENT_CLASSES = {
            "impl.rightview.b",
            "comment.view.CommentEntranceView",
            "impl.comment.view.CommentEntranceView",
            // 横屏全屏底部动作行里的「评论」格（同排是 点赞 DiggLayout / 收藏 CollectLayout /
            // 弹幕 / 倍速 1.0x / 清晰度 720P / 选集）。竖屏没有这一行，
            // 所以放在最后，不会改变竖屏既有行为。
            //
            // 不写裸 "CommentLayout"：7.4 的详情页里有个
            // SeriesDetailPlayletCommentLayout（剧评区），会被裸后缀命中，
            // 双击就跳到「剧评」页 —— 用户反馈的「双击打开成详情页」正是这个。
            "toplayer.CommentLayout",
    };

    /**
     * 「评论」那一格的稳定 id。
     *
     * <p>7.4.7.32 右栏四格的类名全被混淆（收藏 `ssbiz.collect.ui.b` / 评论 `qg5.n` /
     * 点赞 `ssbiz.like.ui.b` / 分享 `pi5.i`），只有 id 还是可读的 `cke`。
     */
    private static final String[] COMMENT_IDS = {
            // 国内 7.4.7.32：右栏评论格 id=cke
            "cke",
            // Google Play 7.4.3.32：右栏评论格 id=comment_btn
            "comment_btn",
    };

    public static void openComment(Activity a) {
        if (!isHost(a)) {
            return;
        }
        try {
            View decor = a.getWindow().getDecorView();
            if (decor == null) {
                return;
            }
            boolean land = isLandscape(a);
            View clickable = null;

            // 1) 有 contentDescription 就直接用（最稳）
            View target = findByDescription(decor, "评论");
            if (target != null) {
                clickable = nearestClickable(target);
                // v2.72 诊断：二级播放页双击开评论区失效（实测点到通用 FrameLayout），
                // 旧日志看不出规则 1 到底命中了谁 —— 现在把命中与上溯结果都落盘。
                logFile("comment r1 desc=\"" + target.getContentDescription() + "\" hit="
                        + viewTag(target) + " -> " + viewTag(clickable));
            }
            // 2) 按类名找评论区入口那一格
            if (clickable == null) {
                clickable = findCommentByClass(a, decor, false);
                if (clickable != null) {
                    logFile("comment r2 class -> " + viewTag(clickable));
                }
            }
            // 2b) 控制栏自动隐藏 / 清屏都会把右侧互动栏整层收起（isShown=false），
            //     但视图仍在树上、performClick 照常派发 —— 放宽可见性再找一次。
            //     v2.63：原来只在横屏放宽。竖屏清屏模式下同样需要，
            //     否则会落到 guessRightColumn 兜底，点到评论格里的剧评分入口
            //     （实测 7.3.9.32：清屏模式双击打开了 CSSPlayletCommentListActivity）。
            if (clickable == null) {
                clickable = findCommentByClass(a, decor, true);
                if (clickable != null) {
                    logFile("comment r2b class+hidden -> " + viewTag(clickable));
                }
            }
            // 3) 兜底：右侧那一列可点击控件的第 2 个（收藏 / 评论 / 点赞 / 分享）
            //
            //    这条兜底只在**竖屏**成立。横屏是全屏铺开的横向布局，右侧那一列
            //    并不存在，按屏幕坐标筛出来的全是选集/音量/倍速/清晰度这类无关控件 ——
            //    实测会点到 720P 那一格，点开的是分辨率面板。
            //    尤其注意：这类控件**自身** vis=VISIBLE，只是祖先层被隐藏，
            //    所以任何「按可见性筛」的宽泛兜底在横屏都不可信。横屏宁可不点。
            if (clickable == null && !land) {
                clickable = guessRightColumn(decor, 1);
                if (clickable != null) {
                    logFile("comment r3 guess -> " + viewTag(clickable));
                }
            }
            if (clickable == null) {
                logFile("comment target not found landscape=" + land);
                // 落一份当时的视图树：入口规则靠这个补，别靠猜。
                // 同一页面只落一次，免得反复重写同一个文件。
                if (MISS_DUMPED.add(a.getClass().getName() + (land ? "#L" : "#P"))) {
                    logTree(a);
                }
                return;
            }
            clickable.performClick();
            logFile("comment clicked -> " + clickable.getClass().getName());
        } catch (Throwable t) {
            logFile("openComment failed: " + t);
        }
    }

    /** 评论入口诊断用：类名 + 资源 id + 是否可点击，一行能看清点的是谁。 */
    private static String viewTag(View v) {
        if (v == null) {
            return "null";
        }
        String cls = v.getClass().getName();
        int dot = cls.lastIndexOf('.');
        String id = v.getId() == View.NO_ID ? "noid" : ("0x" + Integer.toHexString(v.getId()));
        return cls.substring(dot + 1) + "/" + id + (v.isClickable() ? "" : "!c");
    }

    /**
     * 视图是否真的落在当前这一屏里。
     *
     * <p>**横向也必须判**：7.4 的详情页是 Compose 横向分页，剧评区在 x=1200（屏外）
     * 挂着且 {@code isShown()=true}，只判纵向会把它当成可见 ——
     * 双击就会点到离屏页的「剧评」入口。预加载的页外实例同理。
     */
    private static boolean onScreen(View v, Activity a) {
        return onScreen(v, a, false);
    }

    /**
     * @param allowHidden 放宽「自身/祖先可见」：横屏控制栏会整层隐藏，
     *                    但 performClick 照常派发；此时仍要求**位置在屏内**。
     */
    private static boolean onScreen(View v, Activity a, boolean allowHidden) {
        if (v == null) {
            return false;
        }
        if (!allowHidden && !v.isShown()) {
            return false;
        }
        if (v.getWidth() <= 0 || v.getHeight() <= 0) {
            // 整格被 GONE 时宽高一并清零，位置没有意义，只能靠放宽模式放行
            return allowHidden;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int w = a.getResources().getDisplayMetrics().widthPixels;
        int h = a.getResources().getDisplayMetrics().heightPixels;
        return loc[0] < w && loc[0] + v.getWidth() > 0
                && loc[1] < h && loc[1] + v.getHeight() > 0;
    }

    /**
     * 按类名找「评论」那一格。
     *
     * @param allowHidden 放宽可见性：只要该视图自身是 VISIBLE 且尺寸正常就算命中，
     *                    不管祖先是不是被隐藏。横屏控制栏会整层隐藏 —— 快速连击时
     *                    宿主的 onSingleTapConfirmed 根本不会触发，控制栏就不会显示，
     *                    但这类视图的 {@code performClick()} 依然有效（它不检查可见性）。
     */
    private static View findCommentByClass(Activity a, View decor, boolean allowHidden) {
        // id 优先：7.4.7.32 右栏四格类名全混淆，只有评论格还留着 id=cke
        for (String name : COMMENT_IDS) {
            int id = resId(decor, name);
            if (id == 0) {
                continue;
            }
            List<View> found = new ArrayList<>();
            findAllById(decor, id, found);
            for (View v : found) {
                if (!onScreen(v, a, allowHidden)) {
                    continue;
                }
                View c = firstClickable(v, allowHidden);
                if (c != null) {
                    logFile("comment id=" + name + " -> " + viewTag(c));
                    return c;
                }
            }
        }
        for (String suffix : COMMENT_CLASSES) {
            for (View v : collectByClassSuffix(decor, suffix)) {
                if (allowHidden) {
                    // v2.73：不再要求「自身 VISIBLE」。新版宿主（实测报告者设备）会把
                    // 评论格整格 GONE（vis=8、宽高清零），兄弟格（收藏/点赞/分享）仍
                    // 可见 —— 原判据正好把它排除，导致一路落到 guessRightColumn 兜底
                    // 点了收藏。performClick 不检查可见性，GONE 照常派发；类名后缀本身
                    // 已足够特异。v2.63 的原判据针对的是「宿主只藏祖先层」的清屏场景。
                    // 点了没反应也比点错收藏强（宁可不点不点错由 guessRightColumn
                    // 的黑名单保证）。
                } else if (!onScreen(v, a)) {
                    continue;
                }
                View c = firstClickable(v, allowHidden);
                if (c != null) {
                    return c;
                }
            }
        }
        return null;
    }

    /**
     * 自己可点击就返回自己，否则返回子树里第一个可点击的子节点。
     *
     * @param ignoreSize 忽略子节点宽高（{@code allowHidden} 场景：评论格被整格 GONE
     *                   时子节点宽高一并清零，但 performClick 照常派发，不依赖尺寸）
     */
    private static View firstClickable(View v, boolean ignoreSize) {
        if (v.isClickable()) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (ignoreSize || (c.getWidth() > 0 && c.getHeight() > 0)) {
                    View r = firstClickable(c, ignoreSize);
                    if (r != null) {
                        return r;
                    }
                }
            }
        }
        return null;
    }

    private static View nearestClickable(View v) {
        View cur = v;
        while (cur != null && !cur.isClickable()) {
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return cur != null ? cur : v;
    }

    /**
     * 按 contentDescription 找控件，但**排除输入框**。
     *
     * <p>7.4.7.32 的评论输入框 contentDescription 是「有趣评论千千万，不如你也来一条？」，
     * 里面带「评论」两个字，旧规则会把它当成评论区入口 —— 双击直接弹出输入法，
     * 而不是打开评论列表（用户实测反馈的 bug）。
     */
    private static View findByDescription(View root, String key) {
        if (root == null) {
            return null;
        }
        String cn = root.getClass().getName();
        if (root instanceof android.widget.EditText || cn.contains("EditText")
                || cn.contains("Input")) {
            return null;
        }
        CharSequence cd = root.getContentDescription();
        if (cd != null && cd.toString().contains(key)) {
            if (!isCommentInputHint(cd.toString())) {
                return root;
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findByDescription(g.getChildAt(i), key);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    /** 输入框的引导文案特征：出现任意一条就说明这是「写评论」，不是「看评论」。 */
    private static boolean isCommentInputHint(String desc) {
        return desc.contains("来一条") || desc.contains("说点什么")
                || desc.contains("写评论") || desc.contains("发评论")
                || desc.contains("善语结善缘") || desc.contains("友善");
    }

    /** 兜底：取屏幕右侧那一列可点击控件里的第 index 个（0=收藏 1=评论 2=点赞 3=分享）。 */
    private static View guessRightColumn(View root, int index) {
        final List<View> cands = new ArrayList<>();
        collectRightClickable(root, cands);
        // v2.73 黑名单：兜底只许点「可能是评论」的格子。新版宿主右列是
        // ssbiz.collect.ui.b（收藏）/ ssbiz.like.ui.b（点赞），类名混淆后与评论格
        // 同为单字母，位置排序又会随版本漂移 —— 实测报告者设备上兜底点中了收藏格，
        // 表现即「双击成了收藏」。收藏/点赞/分享动作有副作用，宁可放弃也不误点。
        for (Iterator<View> it = cands.iterator(); it.hasNext(); ) {
            String cn = it.next().getClass().getName().toLowerCase();
            if (cn.contains("collect") || cn.contains("digg")
                    || cn.contains(".like.") || cn.endsWith(".like")) {
                it.remove();
            }
        }
        Collections.sort(cands, new Comparator<View>() {
            @Override
            public int compare(View o1, View o2) {
                int[] a1 = new int[2];
                int[] a2 = new int[2];
                o1.getLocationOnScreen(a1);
                o2.getLocationOnScreen(a2);
                return Integer.compare(a1[1], a2[1]);
            }
        });
        if (cands.size() > index) {
            return cands.get(index);
        }
        return null;
    }

    private static void collectRightClickable(View root, List<View> out) {
        if (!(root instanceof ViewGroup)) {
            return;
        }
        ViewGroup g = (ViewGroup) root;
        int w = g.getWidth();
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            // isShown 必须：这条兜底只信「真的显示中」的控件。清屏/控制栏隐藏会
            // 把右侧互动栏整层收起，但子视图自身 visibility 仍是 VISIBLE ——
            // 只看 getVisibility 会把被藏的评论格、剧评分入口一起收进候选，
            // 按 y 排序后点中的就是剧评分（v2.62 实测翻车原因）。
            if (c.getVisibility() != View.VISIBLE || c.getWidth() <= 0 || !c.isShown()) {
                continue;
            }
            // 左右位置要用屏幕坐标：嵌套子视图的 getLeft 是相对父级的
            int[] loc = new int[2];
            c.getLocationOnScreen(loc);
            int sw = root.getResources().getDisplayMetrics().widthPixels;
            boolean rightSide = loc[0] > sw * 0.70 && c.getWidth() < sw * 0.35;
            if (c.isClickable() && rightSide && containsTextView(c)) {
                out.add(c);
            }
            collectRightClickable(c, out);
        }
    }

    private static boolean containsTextView(View v) {
        if (v instanceof TextView) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsTextView(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /* ------------------------------------------------------------------ */
    /* 调试：把视图树写进文件（真机 logcat 被屏蔽，所以同时落盘）              */
    /* ------------------------------------------------------------------ */

    /**
     * 把当前视图树写到**模块自己的**外部文件目录（自动落盘用，不进公共目录）。
     *
     * @return 写成功时返回文件的绝对路径；失败返回 null（调用方据此给提示）
     */
    public static String logTree(Activity a) {
        String text = buildTree(a);
        if (text == null) {
            return null;
        }
        try {
            File dir = a.getExternalFilesDir(null);
            if (dir != null) {
                File f = new File(dir, "rgtools_tree.txt");
                FileOutputStream fos = new FileOutputStream(f, false);
                fos.write(text.getBytes("UTF-8"));
                fos.close();
                logFile("tree written: " + f.getAbsolutePath() + " views="
                        + text.split("\n").length);
                return f.getAbsolutePath();
            }
            logFile("tree write failed: external files dir is null");
        } catch (Throwable t) {
            Log.e(TAG, "write tree failed", t);
            logFile("tree write failed: " + t);
        }
        return null;
    }

    /** 只负责把当前界面摊成文本（不含落盘）。 */
    private static String buildTree(Activity a) {
        View decor = a.getWindow().getDecorView();
        if (decor == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        appendTree(decor, 0, sb);
        for (String line : sb.toString().split("\n")) {
            Log.i(TAG, "TREE " + line);
        }
        return sb.toString();
    }

    /**
     * 「导出日志」：把视图树 + 运行日志写到公共 `Documents/`，供用户直接用文件管理器查看。
     *
     * <p>为什么不直接 File 写 `/storage/emulated/0/Documents`：红果 targetSdk 35，
     * 分区存储下直接写公共目录会被拒（需要 MANAGE_EXTERNAL_STORAGE，模块不可能去要）。
     * 走 {@code MediaStore.Files} + {@code RELATIVE_PATH=Documents/} 才能免权限落盘。
     *
     * <p>同名文件会先查后覆盖（只查得到本模块自己写过的那份），不会产生
     * `rgtools_tree (1).txt` 这种堆叠。MediaStore 不可用时回退到模块私有目录。
     *
     * @return 实际使用的目录（带结尾 `/`），全部失败返回 null
     */
    public static String exportLogs(Activity a) {
        if (a == null) {
            return null;
        }
        String tree = buildTree(a);
        String treePath = tree == null ? null
                : writeToDocuments(a, "rgtools_tree.txt", "text/plain", tree);

        String logText = "";
        File logFile = null;
        try {
            File dir = a.getExternalFilesDir(null);
            if (dir != null) {
                logFile = new File(dir, "rgtools_log.txt");
                if (logFile.exists()) {
                    logText = readTail(logFile, 256 * 1024);
                }
            }
        } catch (Throwable ignored) {
        }
        String logPath = writeToDocuments(a, "rgtools_log.txt", "text/plain", logText);

        if (treePath != null || logPath != null) {
            String p = treePath != null ? treePath : logPath;
            int cut = p.lastIndexOf('/');
            return cut > 0 ? p.substring(0, cut + 1) : p;
        }
        // 公共目录拿不到时，退回模块自己的外部目录，至少文件还在
        try {
            File dir = a.getExternalFilesDir(null);
            if (dir != null) {
                logFile = new File(dir, "rgtools_log.txt");
                return dir.getAbsolutePath() + "/";
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 往公共 Documents/ 写一个文本文件（MediaStore，免存储权限），返回展示用绝对路径。 */
    private static String writeToDocuments(Activity a, String name, String mime, String content) {
        try {
            ContentResolver cr = a.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            String rel = Environment.DIRECTORY_DOCUMENTS + "/";
            Uri target = null;
            Cursor c = null;
            try {
                c = cr.query(collection, new String[]{MediaStore.Files.FileColumns._ID},
                        MediaStore.Files.FileColumns.DISPLAY_NAME + "=? AND "
                                + MediaStore.Files.FileColumns.RELATIVE_PATH + "=?",
                        new String[]{name, rel}, null);
                if (c != null && c.moveToFirst()) {
                    target = ContentUris.withAppendedId(collection, c.getLong(0));
                }
            } finally {
                if (c != null) {
                    c.close();
                }
            }
            if (target == null) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Files.FileColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.Files.FileColumns.MIME_TYPE, mime);
                cv.put(MediaStore.Files.FileColumns.RELATIVE_PATH, rel);
                target = cr.insert(collection, cv);
            }
            if (target == null) {
                logFile("export: insert failed " + name);
                return null;
            }
            java.io.OutputStream os = cr.openOutputStream(target, "wt");
            if (os == null) {
                logFile("export: openOutputStream failed " + name);
                return null;
            }
            os.write(content.getBytes("UTF-8"));
            os.close();
            return Environment.getExternalStorageDirectory().getAbsolutePath()
                    + "/" + Environment.DIRECTORY_DOCUMENTS + "/" + name;
        } catch (Throwable t) {
            logFile("export failed " + name + ": " + t);
            return null;
        }
    }

    /** 读文件末尾一段（日志可能很大，只带最后 maxBytes，避免一次塞爆 MediaStore）。 */
    private static String readTail(File f, int maxBytes) {
        try {
            long len = f.length();
            long skip = Math.max(0, len - maxBytes);
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            if (skip > 0) {
                in.skip(skip);
            }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            in.close();
            String s = bo.toString("UTF-8");
            return skip > 0 ? ("…（仅保留最后 " + (maxBytes / 1024) + "KB）\n" + s) : s;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void appendTree(View v, int depth, StringBuilder sb) {
        for (int i = 0; i < depth; i++) {
            sb.append("  ");
        }
        sb.append(v.getClass().getName());
        try {
            sb.append(" [").append(v.getLeft()).append(',').append(v.getTop())
                    .append(' ').append(v.getWidth()).append('x').append(v.getHeight()).append(']');
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            sb.append(" @(").append(loc[0]).append(',').append(loc[1]).append(')');
        } catch (Throwable ignored) {
        }
        if (!v.isShown()) {
            sb.append(" !shown");
        }
        if (v.getVisibility() != View.VISIBLE) {
            sb.append(" vis=").append(v.getVisibility());
        }
        if (v.getAlpha() < 1f) {
            sb.append(" alpha=").append(v.getAlpha());
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) {
                sb.append(" text=").append(t);
            }
        }
        try {
            int id = v.getId();
            if (id != View.NO_ID) {
                String rn = v.getResources().getResourceName(id);
                if (rn != null) {
                    sb.append(" id=").append(rn);
                }
            }
        } catch (Throwable ignored) {
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0) {
            sb.append(" cd=").append(cd);
        }
        if (v.isClickable()) {
            sb.append(" clickable");
        }
        sb.append('\n');
        if (depth < 30 && v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                appendTree(g.getChildAt(i), depth + 1, sb);
            }
        }
    }
}

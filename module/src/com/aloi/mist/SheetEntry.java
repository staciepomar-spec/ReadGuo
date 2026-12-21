package com.aloi.mist;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 把「ReadGuo 设置」入口塞进宿主的播放设置弹层（清晰度 / 不感兴趣 /
 * 清屏播放 / 弹幕设置…那一整块）。
 *
 * <p>这个弹层在一级（feed）与二级（播放页）界面都会出现，且实现方式
 * 不明朗 —— 可能是 Dialog / PopupWindow，也可能直接挂在 Activity 的
 * DecorView 上。所以这里不猜类名，改成<b>按特征行文案识别</b>：
 * 弹层里稳定出现「不感兴趣 / 清屏播放 / 弹幕设置 / 下载到本地 / 字体大小 /
 * 定时关闭 / 识图找同款」等整行文案，命中足够多条即认定是它，然后把
 * 一行入口追加到承载这些行的容器末尾。
 *
 * <p>两条硬约束：
 * <ul>
 *   <li>横竖屏都要有入口：竖屏是底部 Compose 弹层（浮两枚胶囊），横屏是右侧
 *       「更多」面板（经典 View 的 Dialog，列表是 RecyclerView 不能插行，同样浮胶囊）；</li>
 *   <li>绝不往 RecyclerView / ListView 里 addView（子视图由适配器管理，
 *       乱加会崩），所以注入容器只挑「竖排 LinearLayout」，或直接作为窗口根的子 View。</li>
 * </ul>
 */
final class SheetEntry {

    /** 识别弹层用的特征行文案（与整行文字相等才算）。 */
    private static final String[] MARKERS = {
            "倍速", "不感兴趣", "清屏播放", "弹幕设置", "下载到本地",
            "字体大小", "投屏", "定时关闭", "识图找同款",
    };

    /**
     * 入口要插到这一行<b>之前</b>（倍速是弹层的第一行，插它上面 = 列表顶端）。
     *
     * <p>找不到就退化成追加到末尾 —— 入口丢失比位置不对更糟。
     */
    private static final String ANCHOR_ROW = "倍速";

    /** 命中多少条不同的特征文案才认定是设置弹层。 */
    private static final int MIN_MARKERS = 3;

    /** 特征文案集合：一次遍历同时比对全部 marker，避免 9 次全树扫描。 */
    private static final Set<String> MARKER_SET = new HashSet<>();
    static {
        for (String m : MARKERS) {
            MARKER_SET.add(m);
        }
    }

    /** 周期循环里的兜底探测节流：弹层若是 DecorView 直挂，最多 5 秒扫一次。 */
    private static long sLastProbeAt;
    /** 最近一次用户触摸。没有触摸时不可能新开弹层，周期探测直接跳过。 */
    private static long sLastTouchAt;

    static void noteUserInteraction() {
        sLastTouchAt = SystemClock.uptimeMillis();
    }

    /**
     * 注入行的标记：同一个窗口里只放一行。
     * 必须与 UiController 的 TAG_* 区分开（0x5A5A0003 是它的 TAG_LIST）——
     * 否则活动页里被自定义清单藏过的视图会被误判成「已注入」，弹层入口再也插不进去。
     */
    private static final int TAG_INJECTED = 0x5A5A0010;

    /** Compose 弹层里那个悬浮入口的标记（与上面的一行入口互不干扰）。 */
    private static final int TAG_COMPOSE_ENTRY = 0x5A5A0011;

    /** 模块自己创建的 Dialog（定时拨盘、设置面板）：Dialog.show 钩子里不把它们当宿主弹层。 */
    private static final java.util.WeakHashMap<Object, Boolean> OWN_WINDOWS =
            new java.util.WeakHashMap<>();

    static void markOwnWindow(Object w) {
        if (w == null) {
            return;
        }
        synchronized (OWN_WINDOWS) {
            OWN_WINDOWS.put(w, Boolean.TRUE);
        }
    }

    static boolean isOwnWindow(Object w) {
        if (w == null) {
            return false;
        }
        synchronized (OWN_WINDOWS) {
            return OWN_WINDOWS.containsKey(w);
        }
    }

    private SheetEntry() {
    }

    /** 弹层刚 show 时往往还没布局完，隔一会儿多试几次。 */
    static void tryInjectLater(final Activity a, final View root) {
        if (a == null || root == null) {
            return;
        }
        for (int i = 1; i <= 3; i++) {
            root.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        tryInject(a, root);
                    } catch (Throwable ignored) {
                    }
                }
            }, 150L * i);
        }
    }

    /**
     * 周期循环用的节流入口：设置弹层绝大多数是 Dialog / PopupWindow，show 时已经
     * 被 {@link #tryInjectLater} 直接处理；这里只兜「直接挂在 DecorView 上」的少数情况，
     * 没必要每 1.2 秒把整棵树扫 10 遍。
     */
    static void tryInjectThrottled(Activity a, View root) {
        if (a == null || root == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - sLastTouchAt > 8000L) {
            return;   // 没有近期触摸，不可能刚打开弹层
        }
        if (now - sLastProbeAt < 5000L) {
            return;
        }
        sLastProbeAt = now;
        tryInject(a, root);
    }

    /** 立即尝试注入。可重复调用：去重、方向、开关检查都在最前面。 */
    static void tryInject(Activity a, View root) {
        if (a == null || root == null || a.isFinishing()) {
            return;
        }
        if (!Config.sheetEntry(a)) {
            return;
        }
        try {
            if (a.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE) {
                /*
                 * 横屏走单独一条路：宿主的播放设置不是底部 Compose 弹层，而是右侧
                 * 「更多」面板 —— 一个全屏透明、END 重力的经典 View Dialog，列表本体
                 * 是 RecyclerView。这里不能复用竖屏的「按行注入」（行在适配器里，插进去会崩），
                 * 也不适合按 Compose 判据识别，改成认窗口特征后直接浮胶囊。
                 */
                injectLandscapePanel(a, root);
                return;
            }
        } catch (Throwable ignored) {
        }

        // 1) 一次遍历同时做两件事：查「是否已注入」+ 收齐所有特征行。
        //    原来 hasInjected 一遍、9 个 marker 各一遍，弹层没开时每轮白扫 10 遍。
        List<TextView> found = new ArrayList<>();
        if (collectMarkerRows(root, found)) {
            return;   // 已经注入过
        }
        Set<String> distinct = new HashSet<>();
        List<View> rows = new ArrayList<>();
        for (TextView tv : found) {
            CharSequence cs = tv.getText();
            if (cs == null) {
                continue;
            }
            distinct.add(cs.toString().trim());
            View row = nearestClickable(tv);
            if (row != null && !rows.contains(row)) {
                rows.add(row);
            }
        }
        if (distinct.size() < MIN_MARKERS || rows.size() < MIN_MARKERS) {
            /*
             * 7.4 起的播放设置弹层是 Compose 的 KMP MorePanel，没有可插入的 View 行；
             * v3.66 起不再往它窗口上浮胶囊，改由 {@link MorePanelInject} 通过宿主
             * 外部条目机制原生注入「ReadGuo 设置 / 定时关闭」两行。这里什么都不做。
             */
            return;
        }

        // 2) 行的公共祖先 → 向上找一个安全的竖排 LinearLayout
        ViewGroup parent = injectionParent(commonAncestor(rows));
        if (parent == null) {
            UiController.logFile("sheet entry: container not found");
            return;
        }

        // 3) 注入：优先插到「倍速」行之前，找不到锚点才追加到末尾。
        // 只注入「隐雾设置」：定时关闭用宿主官方那一行（官方弹窗就是
        // 不开启 / 播完本剧 / 30分钟 / 自定义 的小托盘），避免出现两行重复入口。
        View entry = buildRow(a);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int idx = indexOfRowContaining(parent, ANCHOR_ROW);
        if (idx >= 0) {
            parent.addView(entry, idx, elp);
            UiController.logFile("sheet entry inserted before 「" + ANCHOR_ROW + "」 @"
                    + idx + " in " + parent.getClass().getName());
        } else {
            parent.addView(entry, elp);
            UiController.logFile("sheet entry appended (anchor missing) into "
                    + parent.getClass().getName());
        }
    }

    /* ------------------------------------------------------------------ */
    /* 横屏「更多」面板：右上角定时胶囊（经典 View 弹层）                    */
    /* ------------------------------------------------------------------ */

    /** 播放设置面板原生「定时关闭」行点击后打开拨盘。 */
    static void showTimerDialog(Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        showTimerPicker(a, null);
    }

    /** 宿主官方定时托盘类名候选（国内 7.4.7.32 = d75.h，GP 7.4.3.32 = tx4.h）。 */
    private static final String[] TIMER_DIALOG_CLASSES = {"d75.h", "tx4.h"};

    /**
     * show() 之前的拦截：宿主官方定时托盘的类字段里有
     * {@code Observable<Pair<ScheduledStopPlayOptionType, Long>>}（泛型签名里带
     * ScheduledStopPlayOptionType），以此识别，不依赖混淆类名。
     * 命中后不调用原 show()（官方托盘完全不显示，不会闪一下），直接弹模块托盘。
     */
    static boolean hijackTimerDialogBeforeShow(final android.app.Dialog d) {
        if (d == null || isOwnWindow(d)) {
            return false;
        }
        if (!isOfficialTimerDialogClass(d.getClass())) {
            return false;
        }
        final Activity a = UiController.topActivity();
        if (a == null || a.isFinishing()) {
            return false;
        }
        UiController.logFile("timer dialog: skip official show -> module tray");
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    showTimerPicker(a, null);
                } catch (Throwable t) {
                    UiController.logFile("timer dialog: open module tray failed " + t);
                }
            }
        }, 60L);
        return true;
    }

    /** 官方定时托盘类：类名命中候选，或字段泛型签名含 ScheduledStopPlayOptionType。 */
    private static boolean isOfficialTimerDialogClass(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        String name = cls.getName();
        for (String c : TIMER_DIALOG_CLASSES) {
            if (c.equals(name)) {
                return true;
            }
        }
        try {
            for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                try {
                    if (f.getGenericType().toString().contains("ScheduledStopPlayOptionType")) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 接管宿主官方「定时关闭」小托盘（ScheduledStopPlaySelectedDialog）。
     *
     * <p>v3.94 起竖屏也用模块自己的托盘（官方布局 + 自定义步进 + 两排预设），
     * 但入口仍是宿主 MorePanel 里那行官方「定时关闭」；所以当宿主官方托盘
     * 即将显示时把它关掉，换成模块托盘。横屏若点到宿主官方行也走同一条路
     * （showTimerPicker 内部按方向切深色托盘）。
     *
     * @return true 表示已接管（调用方不要再对这个窗口做别的注入）
     */
    static boolean tryHijackTimerDialog(final android.app.Dialog d) {
        if (d == null || isOwnWindow(d)) {
            return false;
        }
        try {
            android.view.Window w = d.getWindow();
            View decor = w != null ? w.getDecorView() : null;
            if (decor == null) {
                return false;
            }
            // 官方定时托盘特征：标题「定时关闭」+ 选项「不开启」「播完本剧」；
            // MorePanel 等其它弹窗没有「不开启 / 播完本剧」这两行。
            if (!hasExactText(decor, "不开启") || !hasExactText(decor, "播完本剧")
                    || !hasExactText(decor, "定时关闭")) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        final Activity a = UiController.topActivity();
        if (a == null || a.isFinishing()) {
            return false;
        }
        UiController.logFile("timer dialog: hijack official -> module tray");
        /*
         * 宿主官方托盘继承 AnimationBottomDialog：show() 里 super.show() 之后才启动
         * 200ms 入场动画（mIsAnimating=true），动画期间 dismiss() 会被直接 return；
         * 所以不能在这里同步 dismiss，等入场动画结束再关，然后再弹模块托盘。
         * 优先反射 dismissNoAnim()（直接 super.dismiss()，跳过退场动画）。
         */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                dismissQuietly(d);
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        dismissQuietly(d);
                        try {
                            showTimerPicker(a, null);
                        } catch (Throwable t) {
                            UiController.logFile("timer dialog: open module tray failed " + t);
                        }
                    }
                }, 80L);
            }
        }, 320L);
        return true;
    }

    /** 关掉宿主官方托盘：优先 dismissNoAnim()，退回普通 dismiss()。 */
    private static void dismissQuietly(android.app.Dialog d) {
        if (d == null) {
            return;
        }
        try {
            if (!d.isShowing()) {
                return;
            }
            try {
                java.lang.reflect.Method m = d.getClass().getMethod("dismissNoAnim");
                m.setAccessible(true);
                m.invoke(d);
            } catch (Throwable ignored) {
                d.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 横屏「更多」面板里的定时入口：点一下开→拨盘（预设 + 自定义）。 */
    private static View buildTimerPill(final Activity a) {
        final TextView t = new TextView(a);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextColor(0xFFFFFFFF);
        int px = Theme.dp(a, 8);
        t.setPadding(px * 2, px, px * 2, px);
        // 横屏播放设置是黑色系：胶囊也用深色底，避免浅色胶囊在深色面板上突兀
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xCC2A2A2C);
        bg.setCornerRadius(Theme.dp(a, 999));
        bg.setStroke(Math.max(1, Theme.dp(a, 1)), 0x33FFFFFF);
        t.setBackground(bg);
        refreshTimerText(a, t);
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTimerPicker(a, t);
            }
        });
        /*
         * 每秒刷新一次「剩余」。胶囊只存在于弹层窗口里，窗口一关 View 就脱离，
         * 定时器随之停下，所以不会常驻后台耗电。
         *
         * 横屏的「更多」面板是同一个 Dialog 窗口反复 show，胶囊不会重建；如果只在
         * 创建时定时刷新，面板关掉再打开会一直停在旧值。所以把刷新挂在 attach 上：
         * 每次跟着面板一起出现时先校准一次，再开始下一轮。
         */
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!t.isAttachedToWindow()) {
                    return;
                }
                refreshTimerText(a, t);
                t.postDelayed(this, 1000L);
            }
        };
        t.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                refreshTimerText(a, t);
                t.removeCallbacks(tick);
                t.postDelayed(tick, 1000L);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                t.removeCallbacks(tick);
            }
        });
        return t;
    }

    /**
     * 胶囊文案：实时显示**剩余**时间。
     *
     * <p>用户要求：没设置时显示「定时 关」；设置之后这一枚就只报剩余 ——
     * 「剩余 X 分」（≥1 分钟）/「剩余 X 秒」（<1 分钟），不再回到「定时 xx」；
     * 到点显示「定时 到点」。
     */
    private static void refreshTimerText(Activity a, TextView t) {
        if (t == null) {
            return;
        }
        if (OfficialTimer.isSeriesMode()) {
            t.setText("播完本剧");
            return;
        }
        if (OfficialTimer.isCountdownMode()) {
            long left = OfficialTimer.remainingMs();
            if (left <= 0L) {
                t.setText("定时 到点");
                return;
            }
            long sec = Math.max(1L, (left + 999L) / 1000L);
            if (sec >= 60L) {
                t.setText("剩余 " + (sec / 60L) + " 分");
            } else {
                t.setText("剩余 " + sec + " 秒");
            }
            return;
        }
        // 只认「本进程真的在计时」：进程重启后配置值还在，但定时并不存在，
        // 那种情况要显示「关」，否则会一直停在「到点」误导人。
        if (!SleepTimer.armed()) {
            t.setText("定时 关");
            return;
        }
        long left = SleepTimer.remainingMs();
        if (left <= 0L) {
            t.setText("定时 到点");
            return;
        }
        // 秒向上取整：刚设好 1 分钟时剩余是 59990ms 左右，取整后正好 60 秒 → 显示「1 分」
        long sec = Math.max(1L, (left + 999L) / 1000L);
        if (sec >= 60L) {
            t.setText("剩余 " + (sec / 60L) + " 分");
        } else {
            t.setText("剩余 " + sec + " 秒");
        }
    }

    /* ------------------------------------------------------------------ */
    /* 横屏「更多」面板：经典 View 的 Dialog，同样浮胶囊                      */
    /* ------------------------------------------------------------------ */

    /** 横屏面板的标题文案；只认这一块，别的 Dialog 一律不碰。 */
    private static final String LAND_PANEL_TITLE = "更多";

    /**
     * 横屏播放设置 = 右侧「更多」面板。
     *
     * <p>和竖屏的 Compose 底部弹层不同，这块面板是经典 View 实现的 Dialog：
     * 全屏透明窗口 + END 重力，真正那张卡片画在右侧；列表本体是 NestedScrollView
     * 里套 RecyclerView，行视图由适配器管理，插行必崩。所以沿用竖屏 Compose 面板
     * 的做法：往弹层窗口右上角浮胶囊。
     *
     * <p><b>横屏只放「定时」一枚</b>：用户明确要求横屏不加模块设置入口，避免在
     * 沉浸观看时挡画面；设置入口仍走长按入口。
     *
     * <p>识别不猜类名，三条窗口特征同时满足：
     * <ul>
     *   <li>窗口根是 Dialog 的 DecorView（PopupWindow 的根是 PopupDecorView，天然排除）；</li>
     *   <li>整窗铺满 + 无 FLAG_DIM_BEHIND + END 重力（右侧面板的形状）；</li>
     *   <li>树里存在整行文案「更多」（面板标题）。</li>
     * </ul>
     */
    private static void injectLandscapePanel(Activity a, View root) {
        if (!(root instanceof ViewGroup)) {
            return;
        }
        if (!"com.android.internal.policy.DecorView".equals(root.getClass().getName())) {
            return;
        }
        try {
            android.view.Window win = a.getWindow();
            if (win != null && root == win.getDecorView()) {
                return;   // 活动页自己的窗口不算面板
            }
        } catch (Throwable ignored) {
        }
        ViewGroup g = (ViewGroup) root;
        for (int i = 0; i < g.getChildCount(); i++) {
            if (g.getChildAt(i).getTag(TAG_COMPOSE_ENTRY) != null) {
                return;   // 已经注入过
            }
        }
        boolean exactTitle = hasExactText(g, LAND_PANEL_TITLE);
        ViewGroup.LayoutParams vlp = g.getLayoutParams();
        if (!(vlp instanceof android.view.WindowManager.LayoutParams)) {
            return;
        }
        android.view.WindowManager.LayoutParams wl =
                (android.view.WindowManager.LayoutParams) vlp;
        // 国内版面板窗口铺满整屏；GP 7.4.3.32 的右侧面板窗口只有面板本身那么宽（约 45% 屏宽），
        // 这里放宽为「尺寸有效且不小于屏宽 1/4」，其余特征（DecorView / 无 dim / END 重力）
        // 继续把评论、分享之类排除掉。
        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        boolean fullW = wl.width == ViewGroup.LayoutParams.MATCH_PARENT;
        boolean fullH = wl.height == ViewGroup.LayoutParams.MATCH_PARENT;
        if ((!fullW && (wl.width <= 0 || wl.width < screenW / 4))
                || (!fullH && wl.height <= 0)) {
            return;
        }
        if ((wl.flags & android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
            return;   // 会把背后压暗的是评论 / 分享之类，不是播放设置
        }
        if ((wl.gravity & Gravity.END) != Gravity.END) {
            return;
        }
        if (!exactTitle) {
            // GP 7.4.3.32 的横屏「更多」面板是 Compose 实现（文本不是 TextView，hasExactText 抓不到）：
            // 用「横屏全屏页 + APPLICATION 透明浮窗 + ComposeView + END 重力 + 无 dim」识别。
            boolean appWindow = wl.type == WindowManager.LayoutParams.TYPE_APPLICATION
                    || wl.type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
            boolean landAct = a != null && a.getClass().getName().contains("ShortSeriesLand");
            if (!appWindow || !landAct || !hasComposeView(g)) {
                return;
            }
        }
        View pill = buildTimerPill(a);
        if (pill == null) {
            return;
        }
        try {
            android.widget.FrameLayout.LayoutParams lp =
                    new android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP | Gravity.END);
            /*
             * 面板顶部是标题行（「更多」居中、关闭按钮在左），右上角是空的。
             * 横屏只有定时这一枚胶囊，宽度不会碰到居中标题；窗口贴屏幕右边缘，
             * END 对齐即面板右边缘。topMargin 让开状态栏 / 电池图标。
             */
            lp.topMargin = Theme.dp(a, 48);
            lp.rightMargin = Theme.dp(a, 14);
            pill.setTag(TAG_COMPOSE_ENTRY, Boolean.TRUE);
            g.addView(pill, lp);
            UiController.logFile("timer pill (landscape) -> "
                    + root.getClass().getSimpleName());
        } catch (Throwable t) {
            UiController.logFile("timer pill (landscape) failed: " + t);
        }
    }

    /** 子树里是否有 ComposeView / AndroidComposeView（GP 横屏 Compose 面板识别用）。 */
    private static boolean hasComposeView(View v) {
        if (v == null) {
            return false;
        }
        String cn = v.getClass().getName();
        if (cn.contains("ComposeView") || cn.contains("AndroidComposeView")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasComposeView(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 子树里是否存在与给定文案完全相等的文本节点（面板标题用）。 */
    private static boolean hasExactText(View v, String exact) {
        if (v == null) {
            return false;
        }
        UiController.perfNode();
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null && exact.contentEquals(cs.toString().trim())) {
                return true;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hasExactText(g.getChildAt(i), exact)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 定时关闭托盘（竖屏底部小托盘 / 横屏右侧深色卡片）。
     *
     * <p>选项与宿主官方 ScheduledStopPlaySelectedDialog 对齐：
     * 不开启 / 播完本剧 / 30分钟 / 自定义。
     * 竖屏跟随宿主深浅；横屏视频设置本身是黑色系，强制深色。
     */
    private static final int TRAY_ACCENT = 0xFFFF5A2D;

    private static Theme.Palette trayPalette(Activity a, boolean land) {
        if (!land) {
            return Theme.of(a);
        }
        Theme.Palette p = new Theme.Palette();
        p.bg = 0xFF121214;
        p.card = 0xFF1C1C1E;
        p.stroke = 0xFF38383A;
        p.primary = TRAY_ACCENT;
        p.primaryInk = 0xFFFF7A52;
        p.title = 0xFFFFFFFF;
        p.body = 0xFFEBEBF5;
        p.sub = 0xFF9A9A9E;
        p.ghostInk = 0xFFFF7A52;
        p.danger = 0xFFFF453A;
        p.trackOff = 0xFF3A3A3C;
        p.thumbOff = 0xFFFFFFFF;
        p.seekTrack = 0xFF38383A;
        p.press = 0x24FFFFFF;
        p.divider = 0xFF2E2E30;
        p.switchOn = 0xFF30D158;
        p.segSlot = 0xFF2C2C2E;
        p.segSel = 0xFF4A4A4E;
        p.iconBg = 0xFF2C2C2E;
        p.switchThumbOn = 0xFFFFFFFF;
        return p;
    }

    private static boolean trayLight(Theme.Palette p) {
        return (p.card & 0x00FFFFFF) == 0x00FFFFFF;
    }

    private static StateListDrawable stateRound(Context c, int normal, int pressed, int radiusDp) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable pd = new GradientDrawable();
        pd.setColor(pressed);
        pd.setCornerRadius(Theme.dp(c, radiusDp));
        GradientDrawable nd = new GradientDrawable();
        nd.setColor(normal);
        nd.setCornerRadius(Theme.dp(c, radiusDp));
        s.addState(new int[]{android.R.attr.state_pressed}, pd);
        s.addState(new int[]{}, nd);
        return s;
    }

    /** 托盘外壳：竖屏贴底（上圆角），横屏贴右（深色圆角卡片）。 */
    private static Object[] buildTray(final Activity a, boolean land, final Theme.Palette p) {
        final android.app.Dialog dlg = new android.app.Dialog(a);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout outer = new LinearLayout(a);
        outer.setOrientation(LinearLayout.VERTICAL);
        if (land) {
            int gap = Theme.dp(a, 12);
            outer.setPadding(gap, gap, gap, gap);
        }

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(p.card);
        int r = Theme.dp(a, 22);
        if (land) {
            bg.setCornerRadius(r);
        } else {
            bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        }
        card.setBackground(bg);
        try {
            card.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
        outer.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(outer);

        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(land ? 0.35f : 0.45f);
            // 自定义输入框要能弹键盘：窗口随软键盘上推，避免托盘被键盘挡住
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (land) {
                w.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                w.setLayout(Theme.dp(a, 340), ViewGroup.LayoutParams.WRAP_CONTENT);
            } else {
                w.setGravity(Gravity.BOTTOM);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }
        markOwnWindow(dlg);
        return new Object[]{dlg, card};
    }

    private static void addTrayHeader(final Activity a, LinearLayout card, Theme.Palette p,
                                      boolean land, final android.app.Dialog dlg,
                                      String title, String sub) {
        // 官方小托盘样式：左上角向下箭头收起，标题居中加粗；不画分割线
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinimumHeight(Theme.dp(a, 54));

        LinearLayout left = new LinearLayout(a);
        left.setGravity(Gravity.CENTER);
        left.setPadding(Theme.dp(a, 10), 0, 0, 0);
        View arrow = MistIcons.view(a, MistIcons.CHEVRON_DOWN, p.title, 24);
        arrow.setPadding(Theme.dp(a, 6), 0, Theme.dp(a, 6), 0);
        arrow.setClickable(true);
        arrow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        left.addView(arrow, new LinearLayout.LayoutParams(
                Theme.dp(a, 36), Theme.dp(a, 36)));
        head.addView(left, new LinearLayout.LayoutParams(Theme.dp(a, 52),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tv = new TextView(a);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tv.setTextColor(p.title);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        head.addView(tv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View right = new View(a);
        head.addView(right, new LinearLayout.LayoutParams(Theme.dp(a, 52),
                Theme.dp(a, 1)));
        card.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (sub != null && !sub.isEmpty()) {
            TextView sv = new TextView(a);
            sv.setText(sub);
            sv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            sv.setTextColor(p.sub);
            sv.setGravity(Gravity.CENTER);
            sv.setPadding(Theme.dp(a, 16), 0, Theme.dp(a, 16), Theme.dp(a, 8));
            card.addView(sv);
        }
    }

    private static void addTrayDivider(Activity a, LinearLayout card, Theme.Palette p) {
        View v = new View(a);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dp(a, 0.5f)));
        lp.leftMargin = Theme.dp(a, 22);
        lp.rightMargin = Theme.dp(a, 22);
        card.addView(v, lp);
    }

    private static View trayOptionRow(Activity a, Theme.Palette p, String title,
                                      boolean selected, final Runnable action) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Theme.dp(a, 56));
        row.setPadding(Theme.dp(a, 18), 0, Theme.dp(a, 18), 0);
        row.setBackground(Theme.pressable(a, p));

        TextView tv = new TextView(a);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setTextColor(selected ? TRAY_ACCENT : p.title);
        tv.setTypeface(Typeface.create("sans-serif",
                selected ? Typeface.BOLD : Typeface.NORMAL));
        row.addView(tv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (selected) {
            row.addView(MistIcons.view(a, MistIcons.CHECK, TRAY_ACCENT, 22));
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return row;
    }

    private static void toast(Activity a, String msg) {
        try {
            android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 预设时长（分钟）：两排各 7 个，10~60 每 5 分钟一档，再加 75 / 90 / 120。 */
    private static final int[] PRESET_MINUTES = {
            10, 15, 20, 25, 30, 35, 40,
            45, 50, 55, 60, 75, 90, 120,
    };
    /** 预设芯片每排个数（两排 7 个，大字号更好点）。 */
    private static final int PRESET_COLS = 7;

    /** 剩余时间格式化成官方同款 mm:ss（如 04:53）。 */
    private static String formatRemaining(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(java.util.Locale.ROOT, "%02d:%02d", sec / 60L, sec % 60L);
    }

    private static void showTimerPicker(final Activity a, final TextView t) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final boolean land = a.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (!land) {
            showPortraitTimerTray(a, t);
            return;
        }
        final Theme.Palette p = trayPalette(a, land);
        Object[] tray = buildTray(a, land, p);
        final android.app.Dialog dlg = (android.app.Dialog) tray[0];
        LinearLayout card = (LinearLayout) tray[1];
        addTrayHeader(a, card, p, land, dlg, "定时关闭", null);

        final String mode = OfficialTimer.currentMode();
        boolean seriesSel = "PLAY_CURRENT_SERIES".equals(mode);
        boolean fixedSel = "FIXED_TIME".equals(mode) && OfficialTimer.remainingSeconds() > 0;
        boolean diySel = "DIY_TIME".equals(mode) && OfficialTimer.remainingSeconds() > 0;
        boolean offSel = !seriesSel && !fixedSel && !diySel;

        card.addView(trayOptionRow(a, p, "不开启", offSel, new Runnable() {
            @Override
            public void run() {
                SleepTimer.cancelAll(a);
                refreshTimerText(a, t);
                toast(a, "已关闭定时");
                dlg.dismiss();
            }
        }));
        if (OfficialTimer.available()) {
            card.addView(trayOptionRow(a, p, "播完本剧", seriesSel, new Runnable() {
                @Override
                public void run() {
                    SleepTimer.startSeries(a);
                    refreshTimerText(a, t);
                    toast(a, "播完本剧后停止");
                    dlg.dismiss();
                }
            }));
        }
        card.addView(trayOptionRow(a, p, "30分钟", fixedSel, new Runnable() {
            @Override
            public void run() {
                SleepTimer.startFixed(a, 30);
                refreshTimerText(a, t);
                toast(a, "30分钟后停止");
                dlg.dismiss();
            }
        }));
        final int initCustom = diySel
                ? Math.max(1, (int) ((OfficialTimer.remainingSeconds() + 59L) / 60L))
                : (Config.sleepTimerMin(a) > 0 ? Config.sleepTimerMin(a) : 30);
        card.addView(trayOptionRow(a, p, "自定义", diySel, new Runnable() {
            @Override
            public void run() {
                dlg.dismiss();
                showCustomTray(a, t, initCustom);
            }
        }));
        View bottom = new View(a);
        card.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, land ? 8 : 14)));
        dlg.show();
    }

    /**
     * 竖屏官方样式小托盘（v3.94 / v3.95 调整）：
     * 按宿主官方「定时关闭」托盘的布局来 —— 前三个官方选项（不开启 / 播完本剧），
     * 第三行是「自定义」：可键盘输入的数字框（带圆角底色，像搜索框）+ 加减 5 分钟 + 开始，
     * 下面两排预设时长（每排 7 个，点一下立即生效）。
     * 官方「30分钟」行已去掉（和预设里的 30 重复）。
     */
    private static void showPortraitTimerTray(final Activity a, final TextView t) {
        final Theme.Palette p = trayPalette(a, false);
        Object[] tray = buildTray(a, false, p);
        final android.app.Dialog dlg = (android.app.Dialog) tray[0];
        LinearLayout card = (LinearLayout) tray[1];

        final String mode = OfficialTimer.currentMode();
        boolean seriesSel = "PLAY_CURRENT_SERIES".equals(mode);
        boolean fixedSel = "FIXED_TIME".equals(mode) && OfficialTimer.remainingSeconds() > 0;
        boolean diySel = "DIY_TIME".equals(mode) && OfficialTimer.remainingSeconds() > 0;
        boolean offSel = !seriesSel && !fixedSel && !diySel;

        String sub = null;
        if (seriesSel) {
            sub = "播完本剧后停止并熄屏";
        } else if (fixedSel || diySel) {
            sub = "剩余 " + formatRemaining(OfficialTimer.remainingMs());
        }
        addTrayHeader(a, card, p, false, dlg, "定时关闭", sub);

        card.addView(trayOptionRow(a, p, "不开启", offSel, new Runnable() {
            @Override
            public void run() {
                SleepTimer.cancelAll(a);
                refreshTimerText(a, t);
                toast(a, "已关闭定时");
                dlg.dismiss();
            }
        }));
        if (OfficialTimer.available()) {
            card.addView(trayOptionRow(a, p, "播完本剧", seriesSel, new Runnable() {
                @Override
                public void run() {
                    SleepTimer.startSeries(a);
                    refreshTimerText(a, t);
                    toast(a, "播完本剧后停止");
                    dlg.dismiss();
                }
            }));
        }

        /* ---------- 第三行：自定义（默认 30 分钟，可输入 / ±5 分钟） ---------- */
        final int initCustom;
        if (diySel || fixedSel) {
            initCustom = Math.max(1, (int) ((OfficialTimer.remainingSeconds() + 59L) / 60L));
        } else {
            initCustom = Config.sleepTimerMin(a) > 0 ? Config.sleepTimerMin(a) : 30;
        }
        final int[] value = {Math.max(1, Math.min(600, initCustom))};
        boolean light = trayLight(p);
        int btnBg = light ? 0xFFF2F2F7 : 0xFF2C2C2E;
        int btnPress = light ? 0xFFE5E5EA : 0xFF3A3A3C;

        LinearLayout customRow = new LinearLayout(a);
        customRow.setOrientation(LinearLayout.HORIZONTAL);
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        customRow.setMinimumHeight(Theme.dp(a, 56));
        customRow.setPadding(Theme.dp(a, 18), 0, Theme.dp(a, 18), 0);

        TextView label = new TextView(a);
        label.setText("自定义");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setTextColor(diySel ? TRAY_ACCENT : p.title);
        label.setTypeface(Typeface.create("sans-serif",
                diySel ? Typeface.BOLD : Typeface.NORMAL));
        customRow.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 自定义时长：可点开键盘直接输入；留空时以灰色 hint（默认 30）为索引，± 按钮基于它增减
        final int fallback = Math.max(1, Math.min(600, initCustom));
        final android.widget.EditText et = new android.widget.EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        et.setTextColor(diySel ? TRAY_ACCENT : p.title);
        et.setHintTextColor(p.sub);
        et.setHint(String.valueOf(fallback));
        if (diySel || fixedSel) {
            et.setText(String.valueOf(fallback));
            et.setSelection(et.getText().length());
        }
        et.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        et.setGravity(Gravity.CENTER);
        // 圆角底色（像搜索框），让人一眼知道这里可以点开键盘输入
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(btnBg);
        inputBg.setCornerRadius(Theme.dp(a, 10));
        et.setBackground(inputBg);
        et.setSingleLine(true);
        et.setPadding(Theme.dp(a, 4), 0, Theme.dp(a, 4), 0);
        et.setSelectAllOnFocus(true);

        TextView unit = new TextView(a);
        unit.setText("分钟");
        unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        unit.setTextColor(p.sub);
        unit.setPadding(Theme.dp(a, 6), 0, Theme.dp(a, 4), 0);

        final LinearLayout minus = roundBtn(a, MistIcons.MINUS, p.title, btnBg, btnPress, 32, 16);
        final LinearLayout plus = roundBtn(a, MistIcons.PLUS, p.title, btnBg, btnPress, 32, 16);

        final List<TextView> chips = new ArrayList<>();
        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = parseIntSafe(et.getText().toString(), -1);
                if (cur <= 0) {
                    cur = fallback;
                }
                value[0] = cur <= 5 ? Math.max(1, cur - 1) : cur - 5;
                et.setText(String.valueOf(value[0]));
                et.setSelection(et.getText().length());
                stylePresetChips(a, p, chips, PRESET_MINUTES, value[0]);
            }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = parseIntSafe(et.getText().toString(), -1);
                if (cur <= 0) {
                    cur = fallback;
                }
                value[0] = Math.min(600, cur + 5);
                et.setText(String.valueOf(value[0]));
                et.setSelection(et.getText().length());
                stylePresetChips(a, p, chips, PRESET_MINUTES, value[0]);
            }
        });

        customRow.addView(minus);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                Theme.dp(a, 56), Theme.dp(a, 34));
        vlp.leftMargin = Theme.dp(a, 6);
        customRow.addView(et, vlp);
        customRow.addView(unit);
        customRow.addView(plus);

        TextView start = new TextView(a);
        start.setText("开始");
        start.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        start.setTextColor(TRAY_ACCENT);
        start.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        start.setPadding(Theme.dp(a, 10), Theme.dp(a, 6), Theme.dp(a, 2), Theme.dp(a, 6));
        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int typed = parseIntSafe(et.getText().toString(), -1);
                int mins = Math.max(1, Math.min(600, typed > 0 ? typed : fallback));
                SleepTimer.startCustom(a, mins);
                refreshTimerText(a, t);
                toast(a, mins + "分钟后停止");
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Theme.dp(a, 6);
        customRow.addView(start, slp);
        card.addView(customRow);

        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                int v = parseIntSafe(s == null ? "" : s.toString(), -1);
                value[0] = v > 0 ? Math.min(600, v) : fallback;
                stylePresetChips(a, p, chips, PRESET_MINUTES, value[0]);
            }
        });

        /* ---------- 第五行起：预设时长（两排，每排 7 个） ---------- */
        int rows = (PRESET_MINUTES.length + PRESET_COLS - 1) / PRESET_COLS;
        for (int rowIdx = 0; rowIdx < rows; rowIdx++) {
            LinearLayout chipRow = new LinearLayout(a);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(Theme.dp(a, 14),
                    Theme.dp(a, rowIdx == 0 ? 8 : 6), Theme.dp(a, 14), 0);
            for (int col = 0; col < PRESET_COLS; col++) {
                int idx = rowIdx * PRESET_COLS + col;
                if (idx >= PRESET_MINUTES.length) {
                    break;
                }
                final int pv = PRESET_MINUTES[idx];
                final TextView c = new TextView(a);
                c.setText(String.valueOf(pv));
                c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                c.setGravity(Gravity.CENTER);
                c.setSingleLine(true);
                c.setMinHeight(Theme.dp(a, 34));
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        value[0] = pv;
                        et.setText(String.valueOf(pv));
                        et.setSelection(et.getText().length());
                        stylePresetChips(a, p, chips, PRESET_MINUTES, pv);
                        SleepTimer.startCustom(a, pv);
                        refreshTimerText(a, t);
                        toast(a, pv + "分钟后停止");
                        dlg.dismiss();
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, Theme.dp(a, 34), 1f);
                lp.leftMargin = Theme.dp(a, 2.5f);
                lp.rightMargin = Theme.dp(a, 2.5f);
                chipRow.addView(c, lp);
                chips.add(c);
            }
            card.addView(chipRow);
        }
        stylePresetChips(a, p, chips, PRESET_MINUTES, value[0]);

        View bottom = new View(a);
        card.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, 14)));
        dlg.show();
    }

    /** 自定义时长托盘：- / + 步进 + 两排预设芯片（每排 7 个）+ 开始定时。 */
    private static void showCustomTray(final Activity a, final TextView t, int initMin) {
        final boolean land = a.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        final Theme.Palette p = trayPalette(a, land);
        Object[] tray = buildTray(a, land, p);
        final android.app.Dialog dlg = (android.app.Dialog) tray[0];
        LinearLayout card = (LinearLayout) tray[1];
        addTrayHeader(a, card, p, land, dlg, "自定义定时", "多少分钟后停止播放并熄屏");

        final int[] value = {Math.max(1, Math.min(600, initMin))};
        boolean light = trayLight(p);
        int btnBg = light ? 0xFFF2F2F7 : 0xFF2C2C2E;
        int btnPress = light ? 0xFFE5E5EA : 0xFF3A3A3C;

        LinearLayout stepper = new LinearLayout(a);
        stepper.setOrientation(LinearLayout.HORIZONTAL);
        stepper.setGravity(Gravity.CENTER_VERTICAL);
        stepper.setPadding(Theme.dp(a, 22), Theme.dp(a, 4), Theme.dp(a, 22), Theme.dp(a, 8));

        final android.widget.EditText et = new android.widget.EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(value[0]));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        et.setTextColor(p.title);
        et.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        et.setGravity(Gravity.CENTER);
        et.setBackground(null);
        et.setSingleLine(true);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        et.setPadding(0, 0, 0, 0);
        et.setMinWidth(Theme.dp(a, 84));
        et.setSelectAllOnFocus(true);

        TextView unit = new TextView(a);
        unit.setText("分钟");
        unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        unit.setTextColor(p.sub);
        unit.setPadding(Theme.dp(a, 4), Theme.dp(a, 8), 0, 0);

        LinearLayout center = new LinearLayout(a);
        center.setOrientation(LinearLayout.HORIZONTAL);
        center.setGravity(Gravity.CENTER);
        center.addView(et);
        center.addView(unit);

        final LinearLayout minus = roundBtn(a, MistIcons.MINUS, p.title, btnBg, btnPress);
        final LinearLayout plus = roundBtn(a, MistIcons.PLUS, p.title, btnBg, btnPress);
        stepper.addView(minus);
        stepper.addView(center, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stepper.addView(plus);
        card.addView(stepper);

        final List<TextView> chipList = new ArrayList<>();
        int chipRows = (PRESET_MINUTES.length + PRESET_COLS - 1) / PRESET_COLS;
        for (int rowIdx = 0; rowIdx < chipRows; rowIdx++) {
            LinearLayout chipRow = new LinearLayout(a);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(Theme.dp(a, 14),
                    Theme.dp(a, rowIdx == 0 ? 8 : 6), Theme.dp(a, 14), 0);
            for (int col = 0; col < PRESET_COLS; col++) {
                int idx = rowIdx * PRESET_COLS + col;
                if (idx >= PRESET_MINUTES.length) {
                    break;
                }
                final int pv = PRESET_MINUTES[idx];
                final TextView c = new TextView(a);
                c.setText(String.valueOf(pv));
                c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                c.setGravity(Gravity.CENTER);
                c.setSingleLine(true);
                c.setMinHeight(Theme.dp(a, 32));
                c.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        value[0] = pv;
                        et.setText(String.valueOf(pv));
                        et.setSelection(et.getText().length());
                        stylePresetChips(a, p, chipList, PRESET_MINUTES, pv);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, Theme.dp(a, 32), 1f);
                lp.leftMargin = Theme.dp(a, 2f);
                lp.rightMargin = Theme.dp(a, 2f);
                chipRow.addView(c, lp);
                chipList.add(c);
            }
            card.addView(chipRow);
        }
        stylePresetChips(a, p, chipList, PRESET_MINUTES, value[0]);

        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                int v = parseIntSafe(s == null ? "" : s.toString(), -1);
                if (v > 0) {
                    value[0] = Math.min(600, v);
                    stylePresetChips(a, p, chipList, PRESET_MINUTES, value[0]);
                }
            }
        });

        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = parseIntSafe(et.getText().toString(), value[0]);
                int next = cur <= 5 ? Math.max(1, cur - 1) : cur - 5;
                value[0] = Math.max(1, next);
                et.setText(String.valueOf(value[0]));
                et.setSelection(et.getText().length());
                stylePresetChips(a, p, chipList, PRESET_MINUTES, value[0]);
            }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = parseIntSafe(et.getText().toString(), value[0]);
                value[0] = Math.min(600, cur + 5);
                et.setText(String.valueOf(value[0]));
                et.setSelection(et.getText().length());
                stylePresetChips(a, p, chipList, PRESET_MINUTES, value[0]);
            }
        });

        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(Theme.dp(a, 22), Theme.dp(a, 20), Theme.dp(a, 22), Theme.dp(a, 8));

        TextView cancel = new TextView(a);
        cancel.setText("取消");
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        cancel.setTextColor(p.sub);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinHeight(Theme.dp(a, 48));
        cancel.setBackground(stateRound(a, 0x00000000, btnBg, 14));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        btns.addView(cancel, new LinearLayout.LayoutParams(
                0, Theme.dp(a, 48), 1f));

        TextView ok = new TextView(a);
        ok.setText("开始定时");
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        ok.setTextColor(0xFFFFFFFF);
        ok.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        ok.setGravity(Gravity.CENTER);
        ok.setMinHeight(Theme.dp(a, 48));
        ok.setBackground(stateRound(a, TRAY_ACCENT, 0xFFE04A20, 14));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int m = parseIntSafe(et.getText().toString(), -1);
                if (m <= 0) {
                    toast(a, "请输入 1~600 分钟");
                    return;
                }
                if (m > 600) {
                    m = 600;
                }
                SleepTimer.startCustom(a, m);
                refreshTimerText(a, t);
                toast(a, m + "分钟后停止");
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                0, Theme.dp(a, 48), 1.4f);
        okLp.leftMargin = Theme.dp(a, 10);
        btns.addView(ok, okLp);
        card.addView(btns);

        View bottom = new View(a);
        card.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, land ? 8 : 14)));
        dlg.show();
    }

    private static LinearLayout roundBtn(Activity a, int iconType, int iconColor,
                                         int bgColor, int pressColor) {
        return roundBtn(a, iconType, iconColor, bgColor, pressColor, 44, 20);
    }

    private static LinearLayout roundBtn(Activity a, int iconType, int iconColor,
                                         int bgColor, int pressColor, int sizeDp, int iconDp) {
        LinearLayout btn = new LinearLayout(a);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setBackground(stateRound(a, bgColor, pressColor, 999));
        btn.addView(MistIcons.view(a, iconType, iconColor, iconDp));
        btn.setLayoutParams(new LinearLayout.LayoutParams(
                Theme.dp(a, sizeDp), Theme.dp(a, sizeDp)));
        return btn;
    }

    private static void stylePresetChips(Activity a, Theme.Palette p,
                                         List<TextView> chips, int[] presets, int value) {
        boolean light = trayLight(p);
        int normalBg = light ? 0xFFF2F2F7 : 0xFF2C2C2E;
        int pressBg = light ? 0xFFE5E5EA : 0xFF3A3A3C;
        for (int i = 0; i < chips.size() && i < presets.length; i++) {
            TextView c = chips.get(i);
            boolean sel = presets[i] == value;
            c.setTextColor(sel ? 0xFFFFFFFF : p.title);
            c.setTypeface(Typeface.create("sans-serif",
                    sel ? Typeface.BOLD : Typeface.NORMAL));
            c.setBackground(stateRound(a, sel ? TRAY_ACCENT : normalBg,
                    sel ? 0xFFE04A20 : pressBg, 18));
        }
    }

    /* ------------------------------------------------------------------ */

    /** 容器里第几个直接子节点包含该整行文案；找不到返回 -1。 */
    private static int indexOfRowContaining(ViewGroup parent, String exact) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            List<TextView> tvs = new ArrayList<>();
            collectTextEquals(parent.getChildAt(i), exact, tvs);
            if (!tvs.isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 一次遍历：命中已注入标记则返回 true（调用方直接跳过），
     * 否则把特征文案节点收进 out。
     */
    private static boolean collectMarkerRows(View v, List<TextView> out) {
        if (v == null) {
            return false;
        }
        UiController.perfNode();
        if (v.getTag(TAG_INJECTED) != null) {
            return true;
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && MARKER_SET.contains(t.toString().trim())) {
                out.add((TextView) v);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (collectMarkerRows(g.getChildAt(i), out)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void collectTextEquals(View v, String exact, List<TextView> out) {
        if (v == null) {
            return;
        }
        UiController.perfNode();
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && exact.contentEquals(t.toString().trim())) {
                out.add((TextView) v);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTextEquals(g.getChildAt(i), exact, out);
            }
        }
    }

    /** 文案向上取「那一行」：优先可点击且有尺寸的祖先，爬不到就用文案自己。 */
    private static View nearestClickable(View v) {
        View cur = v;
        for (int i = 0; i < 8 && cur != null; i++) {
            if (cur.isClickable() && cur.getWidth() > 0) {
                return cur;
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return v;
    }

    /** 所有视图共同的（最深的）祖先。 */
    private static View commonAncestor(List<View> views) {
        View cur = views.get(0);
        while (cur != null) {
            boolean all = true;
            for (int i = 1; i < views.size(); i++) {
                if (!isSelfOrDescendant(views.get(i), cur)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return cur;
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return null;
    }

    private static boolean isSelfOrDescendant(View v, View ancestor) {
        View cur = v;
        while (cur != null) {
            if (cur == ancestor) {
                return true;
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return false;
    }

    /**
     * 从公共祖先向上找注入容器：跳过列表/滚动容器（AdapterView 与
     * isScrollContainer 的容器），只要一个竖排 LinearLayout。
     */
    private static ViewGroup injectionParent(View start) {
        View cur = start;
        while (cur != null) {
            if (cur instanceof LinearLayout && !(cur instanceof AdapterView)
                    && !cur.isScrollContainer()) {
                LinearLayout ll = (LinearLayout) cur;
                if (ll.getOrientation() == LinearLayout.VERTICAL) {
                    return ll;
                }
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return null;
    }

    /**
     * 入口行：⚙ ReadGuo 设置 ›。
     *
     * <p>配色用 iOS 的「可点击行」处理：淡蓝底 + 蓝色图标 / 文字 / 箭头。
     * 这一行是插在宿主弹层里的，跟周围「倍速 / 清晰度」那些纯黑白行不同色，
     * 一眼能认出是别的 App 塞进来的 —— 否则白底行贴在白底弹层上等于隐形。
     */
    private static View buildRow(final Activity a) {
        final Theme.Palette p = Theme.of(a);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Theme.dp(a, 54));
        int padX = Theme.dp(a, 16);
        row.setPadding(padX, Theme.dp(a, 10), padX, Theme.dp(a, 10));
        row.setBackground(entryBg(a, p));

        View icon = MistIcons.view(a, MistIcons.GEAR, p.primary, 20);
        row.addView(icon, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(a);
        title.setText("隐雾设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTextColor(p.primary);
        title.setPadding(Theme.dp(a, 12), 0, 0, 0);
        row.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View chevron = MistIcons.view(a, MistIcons.CHEVRON_RIGHT, p.primary, 18);
        row.addView(chevron, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setTag(TAG_INJECTED, Boolean.TRUE);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsPanel.show(a);
            }
        });
        return row;
    }

    /** 淡蓝底：按下加深一档。用主色透明底而不是灰色，深浅两套都跟得上。 */
    private static android.graphics.drawable.Drawable entryBg(
            final Activity a, final Theme.Palette p) {
        boolean light = (p.card & 0x00FFFFFF) == 0x00FFFFFF;
        int normal = light ? 0x14007AFF : 0x220A84FF;
        int pressed = light ? 0x2E007AFF : 0x3D0A84FF;
        android.graphics.drawable.StateListDrawable s =
                new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, solidRound(pressed, a));
        s.addState(new int[]{}, solidRound(normal, a));
        return s;
    }

    private static android.graphics.drawable.GradientDrawable solidRound(int color, Context c) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(Theme.dp(c, 12));
        return g;
    }
}
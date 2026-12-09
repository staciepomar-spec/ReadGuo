package com.wodi.redguotools;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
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

    /** 最近 show 出来的宿主窗口（PopupWindow / Dialog），点入口时用它关掉弹层。 */
    private static java.lang.ref.WeakReference<Object> sWindow =
            new java.lang.ref.WeakReference<>(null);

    static void noteWindow(Object w) {
        if (w != null) {
            sWindow = new java.lang.ref.WeakReference<>(w);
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
             * 7.4 起播放设置弹层是 **Compose** 实现的：整块自绘，一个 TextView 都没有，
             * 「按整行文案识别」天然落空 —— 这就是「ReadGuo 设置」行在这块弹层里
             * 一直不出现的原因。
             *
             * 塞不进 Compose 的语义树，但可以塞进**同一个窗口**：弹层是独立的
             * PopupWindow / Dialog 窗口，把入口当成它的一个子 View 浮上去，
             * 视觉上就在弹层里面。
             */
            injectComposeEntry(a, root);
            return;
        }

        // 2) 行的公共祖先 → 向上找一个安全的竖排 LinearLayout
        ViewGroup parent = injectionParent(commonAncestor(rows));
        if (parent == null) {
            UiController.logFile("sheet entry: container not found");
            return;
        }

        // 3) 注入：优先插到「倍速」行之前，找不到锚点才追加到末尾
        View entry = buildRow(a);
        View timer = buildTimerRow(a);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int idx = indexOfRowContaining(parent, ANCHOR_ROW);
        if (idx >= 0) {
            parent.addView(entry, idx, elp);
            parent.addView(timer, idx + 1, elp);
            UiController.logFile("sheet entry inserted before 「" + ANCHOR_ROW + "」 @"
                    + idx + " in " + parent.getClass().getName());
        } else {
            parent.addView(entry, elp);
            parent.addView(timer, elp);
            UiController.logFile("sheet entry appended (anchor missing) into "
                    + parent.getClass().getName());
        }
    }

    /** 定时档位（分钟，0 = 关）。经典行式弹层里点一行就循环到下一档，省掉弹窗。 */
    private static final int[] SLEEP_STEPS = {0, 1, 5, 10, 15, 30, 60};

    /**
     * 第二行：⏱ 定时关闭 · 当前档位（只在经典行式弹层里用到）。
     *
     * <p>放在「⚙ ReadGuo 设置」正下方 —— 用户要的就是「打开这个弹窗就能看到」。
     *
     * <p>用「点一下换下一档」而不是弹选择框：弹窗空间小、宿主自己也在这个
     * 层级里做手势，少一层 Dialog 就少一类冲突。
     */
    private static View buildTimerRow(final Activity a) {
        final Theme.Palette p = Theme.of(a);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Theme.dp(a, 48));
        int padX = Theme.dp(a, 16);
        row.setPadding(padX, Theme.dp(a, 8), padX, Theme.dp(a, 8));
        row.setBackground(entryBg(a, p));

        TextView icon = new TextView(a);
        icon.setText("⏱");
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        icon.setTextColor(p.primary);
        row.addView(icon, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(a);
        title.setText("定时关闭");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTextColor(p.primary);
        title.setPadding(Theme.dp(a, 12), 0, 0, 0);
        row.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView val = new TextView(a);
        val.setText(timerText(a, 0));
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        val.setTextColor(p.primary);
        row.addView(val, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setTag(TAG_INJECTED, Boolean.TRUE);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = Config.sleepTimerMin(a);
                int next = SLEEP_STEPS[0];
                for (int i = 0; i < SLEEP_STEPS.length; i++) {
                    if (SLEEP_STEPS[i] == cur) {
                        next = SLEEP_STEPS[(i + 1) % SLEEP_STEPS.length];
                        break;
                    }
                }
                SleepTimer.startModuleTimer(a, next);
                val.setText(timerText(a, next));
            }
        });
        return row;
    }

    private static String timerText(Activity a, int min) {
        int m = min > 0 ? min : Config.sleepTimerMin(a);
        return m <= 0 ? "关 ›" : (m + " 分钟 ›");
    }

    /* ------------------------------------------------------------------ */
    /* Compose 弹层：在它自己的窗口里浮一个入口                              */
    /* ------------------------------------------------------------------ */

    /**
     * 往 Compose 弹层窗口里加一个可点的悬浮入口。
     *
     * <p>为什么只能「浮」：Compose 的界面是 {@code AndroidComposeView} 在一块
     * Canvas 上自绘的，没有可插入的子 View，也没有稳定的行容器；任何「插到第几行」
     * 的做法都做不到。能确定的是：这块弹层自己是一个窗口（Dialog / PopupWindow），
     * 窗口根 View 是 FrameLayout —— 往它上面加一个子 View，就在弹层里面，
     * 且不受 Compose 重组影响。
     *
     * @param root 弹层窗口的根 View（由 PopupWindow / Dialog 的 show 钩子传入）
     */
    /** 预设档位（分钟，0 = 关）。 */
    private static final int[] TIMER_PRESETS = {0, 10, 15, 20, 25, 30, 45, 60, 90};

    /** 第二枚胶囊：定时关闭。点一下开→拨盘（预设 + 自定义）。 */
    private static View buildTimerPill(final Activity a) {
        final Theme.Palette p = Theme.of(a);
        final TextView t = new TextView(a);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTextColor(p.primary);
        int px = Theme.dp(a, 8);
        t.setPadding(px * 2, px, px * 2, px);
        t.setBackground(entryBg(a, p));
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
        if (!hasExactText(g, LAND_PANEL_TITLE)) {
            return;
        }
        ViewGroup.LayoutParams vlp = g.getLayoutParams();
        if (!(vlp instanceof android.view.WindowManager.LayoutParams)) {
            return;
        }
        android.view.WindowManager.LayoutParams wl =
                (android.view.WindowManager.LayoutParams) vlp;
        if (wl.width != ViewGroup.LayoutParams.MATCH_PARENT
                || wl.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            return;   // 右侧面板是整窗透明的，卡片画在窗口里面
        }
        if ((wl.flags & android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
            return;   // 会把背后压暗的是评论 / 分享之类，不是播放设置
        }
        if ((wl.gravity & Gravity.END) != Gravity.END) {
            return;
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
             * END 对齐即面板右边缘。
             */
            lp.topMargin = Theme.dp(a, 10);
            lp.rightMargin = Theme.dp(a, 14);
            pill.setTag(TAG_COMPOSE_ENTRY, Boolean.TRUE);
            g.addView(pill, lp);
            UiController.logFile("timer pill (landscape) -> "
                    + root.getClass().getSimpleName());
        } catch (Throwable t) {
            UiController.logFile("timer pill (landscape) failed: " + t);
        }
    }

    /** 两枚并排胶囊：⚙ ReadGuo ｜ ⏱ 定时。容器带 TAG_COMPOSE_ENTRY 供去重。 */
    private static LinearLayout buildEntryPills(Activity a) {
        View pill = buildPill(a);
        if (pill == null) {
            return null;
        }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        /*
         * 标记必须打在**容器**上：重复检测遍历的是窗口根的直接子 View，
         * 只给胶囊打标记会让周期探测反复加容器，多份胶囊叠在一起。
         */
        box.setTag(TAG_COMPOSE_ENTRY, Boolean.TRUE);
        box.addView(pill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View timer = buildTimerPill(a);
        if (timer != null) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.leftMargin = Theme.dp(a, 8);
            box.addView(timer, tlp);
        }
        return box;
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
     * 定时拨盘：只要两排空间的紧凑面板。
     *
     * <p>第一排「自定义」：数字输入 + 启动 / 关闭；第二排：一排数字芯片。
     * 不用系统的单选列表 —— 9 个条目撑成一大块面板，又方又占地方。
     *
     * <p>配色跟随 {@link Theme.Palette}：系统 / 宿主浅色时是浅灰面板，
     * 深色时才是深色面板 —— 之前写死黑底，横屏浅色模式下输入框黑字黑底看不清。
     */
    private static void showTimerPicker(final Activity a, final TextView t) {
        final android.app.Dialog dlg = new android.app.Dialog(a);
        final Theme.Palette p = Theme.of(a);
        int pad = Theme.dp(a, 16);
        int gap = Theme.dp(a, 8);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(p.bg);                       // 跟着系统 / 宿主的深浅，浅色不再是黑板
        bg.setCornerRadius(Theme.dp(a, 24));
        box.setBackground(bg);

        // ── 第一排：自定义输入 + 启动 + 关闭 ──
        LinearLayout row1 = new LinearLayout(a);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        final android.widget.EditText et = new android.widget.EditText(a);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        et.setHint("自定义分钟");
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
        et.setSingleLine(true);
        // 输入框必须自带文字色：宿主主题给的是浅色主题黑字，压在深色面板上等于隐形
        et.setTextColor(p.body);
        et.setHintTextColor(p.sub);
        android.graphics.drawable.GradientDrawable field =
                new android.graphics.drawable.GradientDrawable();
        field.setColor(p.card);
        field.setCornerRadius(Theme.dp(a, 8));
        field.setStroke(Math.max(1, Theme.dp(a, 1)), p.stroke);
        et.setBackground(field);
        int fpx = Theme.dp(a, 10);
        int fpy = Theme.dp(a, 6);
        et.setPadding(fpx, fpy, fpx, fpy);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row1.addView(et, elp);

        TextView go = chip(a, p, "启动", p.primaryInk);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    int m = Integer.parseInt(et.getText().toString().trim());
                    if (m > 0) {
                        SleepTimer.startModuleTimer(a, Math.min(m, 600));
                        refreshTimerText(a, t);
                    }
                } catch (Throwable ignored) {
                }
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        c1.leftMargin = gap;
        row1.addView(go, c1);

        TextView off = chip(a, p, "关闭", p.sub);
        off.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SleepTimer.startModuleTimer(a, 0);
                refreshTimerText(a, t);
                dlg.dismiss();
            }
        });
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        c2.leftMargin = gap;
        row1.addView(off, c2);
        box.addView(row1);

        // ── 第二排：数字芯片 ──
        LinearLayout row2 = new LinearLayout(a);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        final int[] pre = {10, 15, 20, 25, 30};   // 5 个正好铺满一排，再宽就切边
        for (int i = 0; i < pre.length; i++) {
            final int min = pre[i];
            TextView c = chip(a, p, String.valueOf(min), p.primaryInk);
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    SleepTimer.startModuleTimer(a, min);
                    refreshTimerText(a, t);
                    dlg.dismiss();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.leftMargin = gap;
            }
            row2.addView(c, lp);
        }
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2.topMargin = gap + Theme.dp(a, 2);
        box.addView(row2, r2);

        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
            boolean land = a.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
            if (land) {
                // 横屏时贴右边，不挡中间的视频画面
                dlg.getWindow().setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                dlg.getWindow().setLayout(Theme.dp(a, 300),
                        ViewGroup.LayoutParams.WRAP_CONTENT);
            } else {
                dlg.getWindow().setLayout(
                        (int) (a.getResources().getDisplayMetrics().widthPixels * 0.78f),
                        ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }
        dlg.show();
    }

    /** 小圆角芯片：圆角半径取高度的一半，看起来是胶囊而不是方块。底色跟面板深浅走。 */
    private static TextView chip(Activity a, Theme.Palette p, String text, int color) {
        TextView v = new TextView(a);
        v.setText(text);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);              // 不许换行：权重测量时宽度可能还是 0
        v.setMinWidth(Theme.dp(a, 46));
        int py = Theme.dp(a, 7);
        int px = Theme.dp(a, 12);
        v.setPadding(px, py, px, py);
        android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setColor(p.card);                      // 浅色白芯片 / 深色深芯片
        d.setCornerRadius(Theme.dp(a, 18));      // 足够圆
        v.setBackground(d);
        return v;
    }

    private static void injectComposeEntry(Activity a, View root) {
        if (a == null || !(root instanceof ViewGroup)) {
            return;
        }
        // 活动页的 DecorView 也会走到这里（周期探测），别把入口加到整页上
        try {
            if (root == a.getWindow().getDecorView()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        ViewGroup g = (ViewGroup) root;
        for (int i = 0; i < g.getChildCount(); i++) {
            if (g.getChildAt(i).getTag(TAG_COMPOSE_ENTRY) != null) {
                return;      // 已经加过（findViewWithTag 比的是 tag 值，不是 key，不能用）
            }
        }
        if (!containsCompose(g)) {
            return;
        }
        /*
         * 只认「播放设置」那一块，别的 Compose 弹层一律不碰 —— 评论区也是
         * Compose 弹层，之前每打开一次评论就多浮一个入口，很碍眼。
         *
         * 区分依据（7.4.7.32 实测窗口参数）：
         *   播放设置  flags=0x81800300  无 FLAG_DIM_BEHIND、lp.width=MATCH_PARENT
         *   评论区    flags=0x05800002  带 FLAG_DIM_BEHIND、lp.width=1200（定宽）
         * 评论 / 分享这类都会把背后压暗，播放设置是干净的下拉面板，所以用
         * 「没有 dim」当判据；顺带要求宽度是 MATCH_PARENT，两条都满足才注入。
         */
        ViewGroup.LayoutParams wlp = g.getLayoutParams();
        if (!(wlp instanceof android.view.WindowManager.LayoutParams)) {
            return;
        }
        android.view.WindowManager.LayoutParams wl =
                (android.view.WindowManager.LayoutParams) wlp;
        if ((wl.flags & android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
            return;
        }
        // 竖屏的播放设置是整宽的下拉面板；横屏不走这里（见 injectLandscapePanel）
        if (wl.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            return;
        }
        // 太矮的窗口是气泡菜单（分享小浮窗之类），不是设置弹层
        int screenH = a.getResources().getDisplayMetrics().heightPixels;
        if (g.getHeight() > 0 && g.getHeight() < screenH / 4) {
            return;
        }
        boolean ok = false;
        try {
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            /*
             * 弹层窗口是全屏的（DecorView 1200x2670），真正那张卡片只占下方约 70%。
             * 位置只能按比例落：0.30 屏高 ≈ 卡片顶边往下一点，正好在「分享」那一行的
             * 右侧空白处，不挡图标也不挡标题。卡片高度是设计上的最大值（内容可滚动），
             * 所以这个比例是稳定的。
             */
            lp.topMargin = (int) (screenH * 0.33f);
            lp.rightMargin = Theme.dp(a, 16);
            /*
             * 两枚胶囊并排：「⚙ ReadGuo」｜「⏱ 定时关闭」，一起锚在「分享」那一行上方。
             * 用横排容器统一锚定，各加各的会互相压住宿主图标（上一版定时胶囊就压住了 QQ）。
             */
            LinearLayout box = buildEntryPills(a);
            if (box == null) {
                return;
            }
            g.addView(box, lp);
            ok = true;
        } catch (Throwable ignored) {
        }
        if (!ok) {
            try {
                g.addView(buildPill(a));
                ok = true;
            } catch (Throwable ignored) {
            }
        }
        if (ok) {
            UiController.logFile("sheet entry (compose) -> " + g.getClass().getSimpleName()
                    + " " + g.getWidth() + "x" + g.getHeight());
        }
    }

    /** 子树里是否有 Compose 的画布视图。 */
    private static boolean containsCompose(View v) {
        if (v == null) {
            return false;
        }
        if (v.getClass().getName().contains("AndroidComposeView")) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsCompose(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 悬浮入口：⚙ ReadGuo，点了先关掉宿主弹层再打开模块面板。 */
    private static View buildPill(final Activity a) {
        final Theme.Palette p = Theme.of(a);
        TextView t = new TextView(a);
        t.setText("⚙ ReadGuo");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTextColor(p.primary);
        t.setGravity(Gravity.CENTER);
        int px = Theme.dp(a, 12);
        int py = Theme.dp(a, 7);
        t.setPadding(px, py, px, py);
        t.setBackground(entryBg(a, p));
        t.setTag(TAG_COMPOSE_ENTRY, Boolean.TRUE);
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissHostWindow();
                SettingsPanel.show(a);
            }
        });
        return t;
    }

    /** 关掉刚才那个宿主弹层：模块面板是另一个窗口，盖在弹层上面容易打架。 */
    private static void dismissHostWindow() {
        Object w = sWindow.get();
        if (w == null) {
            return;
        }
        try {
            if (w instanceof android.widget.PopupWindow) {
                ((android.widget.PopupWindow) w).dismiss();
            } else if (w instanceof android.app.Dialog) {
                ((android.app.Dialog) w).dismiss();
            }
        } catch (Throwable ignored) {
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

        TextView icon = new TextView(a);
        icon.setText("⚙");
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        icon.setTextColor(p.primary);
        row.addView(icon, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(a);
        title.setText("ReadGuo 设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTextColor(p.primary);
        title.setPadding(Theme.dp(a, 12), 0, 0, 0);
        row.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = new TextView(a);
        chevron.setText("›");
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        chevron.setTextColor(p.primary);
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
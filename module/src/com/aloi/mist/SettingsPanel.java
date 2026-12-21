package com.aloi.mist;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * 模块设置界面（**居中卡片**：92% 宽 × 82% 高，圆角，外部压暗）。
 *
 * <p>信息架构（v3.70 重做）：一级按 iOS 分组列表分成「界面 / 播放 / 净化 /
 * 交互与系统」四个分组，只保留 10 个高频入口 + 1 个直显值行，摘要放次要文字；
 * 二级页各管一件事（界面显示 / 组件显隐 / 播放控制 / 播放速度 / 广告拦截 /
 * 我的页金刚位 / 我的页右侧边栏 / 更多面板 / 面板与清屏 / 更新与维护），
 * 诊断日志与重置收进「更新与维护」，一级不再放操作按钮与红色危险操作。
 * 通用样式：卡片圆角、行间细线、右侧当前值 / 箭头；开关统一 iOS 绿，
 * 强调色仅用于返回 / 关闭与滑杆，避免颜色噪声。
 *
 * <p>进入面板时会**先暂停视频**（画面静止更利于比对透明度/隐藏效果）；
 * 返回键在二级页回一级，在一级页关闭面板。
 */
public final class SettingsPanel {

    private static final String TAG = RGModule.TAG;
    private static android.app.Dialog sDialog;

    /* 面板导航状态：null = 一级（分组列表），否则是当前分组 key。 */
    private static String sGroup;
    private static String sTitle;
    private static LinearLayout sContent;
    private static LinearLayout sActions;
    private static TextView sHeaderTitle;
    private static TextView sHeaderSub;
    private static TextView sBack;
    private static Activity sActivity;
    private static ScrollView sScroll;

    private SettingsPanel() {
    }

    public static boolean isShowing() {
        return sDialog != null && sDialog.isShowing();
    }

    /** 悬浮球点选前先收面板 —— 点选要能点到宿主页面本身。 */
    static void dismissForPicker() {
        if (sDialog != null) {
            sDialog.dismiss();
        }
    }

    /** 悬浮球「列表模式」复用面板的扫描清单。 */
    static void openScan(Activity a) {
        if (a != null) {
            scanDialog(a);
        }
    }

    /**
     * 宿主换页（首页 ↔ 二级播放页）时，把面板迁移到新的前台 Activity 上。
     *
     * <p>对话框是挂在某个 Activity 上的，宿主一旦切页面，旧面板就跟着旧页面
     * 一起不可见了 —— 用户体验上就是「点进剧集，设置自己退了」。这里把面板
     * 重新建到新页面上，并保留用户当前所在的分组。
     */
    public static void ensureOn(Activity fg) {
        if (sDialog == null || !sDialog.isShowing() || fg == null || sActivity == fg) {
            return;
        }
        if (dead(fg)) {
            return;
        }
        final String keep = sGroup;
        try {
            sDialog.dismiss();
        } catch (Throwable ignored) {
        }
        try {
            show(fg);
            if (keep != null && sDialog != null) {
                renderGroup(fg, Theme.of(fg), keep, groupTitleOf(keep));
            }
        } catch (Throwable t) {
            Log.e(TAG, "ensureOn failed", t);
            UiController.crashDump("ensureOn", t);
        }
    }

    private static String groupTitleOf(String key) {
        if ("display".equals(key)) {
            return "界面显示";
        }
        if ("slots".equals(key)) {
            return "组件显隐";
        }
        if ("play".equals(key)) {
            return "播放控制";
        }
        if ("speed".equals(key)) {
            return "播放速度";
        }
        if ("ads".equals(key)) {
            return "广告拦截";
        }
        if ("mine_jg".equals(key)) {
            return "「我的」页金刚位";
        }
        if ("mine_sidebar".equals(key)) {
            return "「我的」页右侧边栏";
        }
        if ("more_panel".equals(key)) {
            return "「更多」面板";
        }
        if ("interact".equals(key)) {
            return "面板与清屏";
        }
        if ("maintain".equals(key)) {
            return "更新与维护";
        }
        return "设置";
    }

    public static void show(final Activity a) {
        if (isShowing() || dead(a)) {
            return;
        }
        final Theme.Palette p;
        try {
            p = Theme.of(a);
        } catch (Throwable t) {
            UiController.crashDump("show:palette", t);
            return;
        }

        // 面板一开就暂停：静止画面便于比对透明度/隐藏效果，也省得边调边有声音。
        // 只暂停不自动恢复：用户关掉面板后自己点一下继续更符合预期。
        PlayerTweaks.pauseCurrent();

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        // 卡片化：圆角 + 细描边，内容按圆角裁剪（面板不再铺满全屏）
        android.graphics.drawable.GradientDrawable cardBg =
                new android.graphics.drawable.GradientDrawable();
        cardBg.setColor(p.bg);
        cardBg.setCornerRadius(Theme.dp(a, 18));
        cardBg.setStroke(Math.max(1, Theme.dp(a, 0.5f)), p.stroke);
        root.setBackground(cardBg);
        root.setClipToOutline(true);

        /* ---------- 顶部栏：← 返回 / 居中标题 / 关闭 ---------- */
        FrameLayout bar = new FrameLayout(a);
        int barH = Theme.dp(a, 52);
        bar.setPadding(Theme.dp(a, 8), Theme.dp(a, 4), Theme.dp(a, 12), Theme.dp(a, 4));

        sBack = new TextView(a);
        sBack.setText("\u2190");
        sBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        sBack.setTextColor(p.title);
        sBack.setGravity(Gravity.CENTER);
        sBack.setClickable(true);
        sBack.setContentDescription("mist.back");
        sBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderHome(a, p);
            }
        });
        sBack.setVisibility(View.INVISIBLE);   // 一级页也占位，标题不会左右跳
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                Theme.dp(a, 44), Theme.dp(a, 44));
        blp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        bar.addView(sBack, blp);

        sHeaderTitle = new TextView(a);
        sHeaderTitle.setText("隐雾");
        sHeaderTitle.setTextColor(p.title);
        sHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        sHeaderTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sHeaderTitle.setGravity(Gravity.CENTER);
        sHeaderTitle.setSingleLine(true);

        sHeaderSub = new TextView(a);
        sHeaderSub.setText("宿主精简 · 模糊块 · 多平台适配");
        sHeaderSub.setTextColor(p.sub);
        sHeaderSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        sHeaderSub.setGravity(Gravity.CENTER);
        sHeaderSub.setSingleLine(true);
        sHeaderSub.setIncludeFontPadding(false);
        sHeaderSub.setPadding(0, Theme.dp(a, 2), 0, 0);

        LinearLayout headerBox = new LinearLayout(a);
        headerBox.setOrientation(LinearLayout.VERTICAL);
        headerBox.setGravity(Gravity.CENTER);
        headerBox.addView(sHeaderTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        headerBox.addView(sHeaderSub, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.CENTER;
        bar.addView(headerBox, tlp);

        TextView close = new TextView(a);
        close.setText("关闭");
        close.setTextColor(p.primary);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        close.setGravity(Gravity.CENTER);
        close.setPadding(Theme.dp(a, 10), Theme.dp(a, 8), Theme.dp(a, 10), Theme.dp(a, 8));
        close.setClickable(true);
        close.setContentDescription("mist.close");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sDialog != null) {
                    sDialog.dismiss();
                }
            }
        });
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        bar.addView(close, clp);

        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, barH));

        /* ---------- 固定操作行：扫描 / 手动添加（在 ScrollView 之前，不随列表滚动） ---------- */
        LinearLayout actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        int ap = Theme.dp(a, 16);
        actions.setPadding(ap, 0, ap, Theme.dp(a, 8));
        actions.addView(Theme.filledButton(a, p, "点选隐藏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PickerOverlay.start(a);
            }
        }), weight(1f, 0));
        actions.addView(Theme.outlineButton(a, p, "扫描当前页面", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanDialog(a);
            }
        }), weight(1.5f, 6));
        actions.addView(Theme.outlineButton(a, p, "手动添加", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addDialog(a);
            }
        }), weight(1.1f, 6));
        actions.getChildAt(0).setContentDescription("mist.btn.pick");
        actions.getChildAt(1).setContentDescription("mist.btn.scan");
        actions.getChildAt(2).setContentDescription("mist.btn.add");
        root.addView(actions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sActions = actions;

        /* ---------- 内容区（一级 / 二级共用） ---------- */
        ScrollView sv = new ScrollView(a);
        sScroll = sv;
        sv.setClipToPadding(false);
        sContent = new LinearLayout(a);
        sContent.setOrientation(LinearLayout.VERTICAL);
        int cp = Theme.dp(a, 16);
        sContent.setPadding(cp, Theme.dp(a, 8), cp, Theme.dp(a, 32));
        sv.addView(sContent, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        android.app.Dialog d = new android.app.Dialog(a) {
            /**
             * 返回键的两级语义：二级页先回一级，一级页才关面板。
             *
             * <p>不能挂 {@code setOnKeyListener}：Dialog 自己在 dispatchKeyEvent 里
             * 就把 BACK 处理掉了（onBackPressed → cancel），监听器收不到完整的
             * DOWN/UP 对，实测按一次完全没反应、再按一次直接关掉。
             */
            @Override
            public void onBackPressed() {
                // sContent == null 说明面板状态被清过（迁移/关闭的竞态），
                // 这时没有二级页可回，直接按关闭处理，避免「按了没反应」。
                if (sGroup != null && sContent != null) {
                    renderHome(a, p);
                } else {
                    super.onBackPressed();
                }
            }
        };
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        d.setContentView(root);
        android.view.Window w = d.getWindow();
        if (w != null) {
            /*
             * 卡片式：留出背景，调开关时还能看到页面变化。
             * 窗口本身不贴屏幕边，系统栏压不到内容，所以不再需要
             * decorFitsSystemWindows / 隐藏状态栏 / insets 补边这一套。
             */
            android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
            w.setBackgroundDrawable(new ColorDrawable(0));           // 透明，圆角由内容根负责
            w.setLayout(Math.round(dm.widthPixels * 0.92f), Math.round(dm.heightPixels * 0.82f));
            w.setGravity(Gravity.CENTER);
            w.setDimAmount(0.45f);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }

        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface di) {
                // 迁移到新页面时旧对话框的 dismiss 可能晚于新对话框的 show，
                // 不加这个判断会把新面板的静态状态清空（表现为「打开后点什么都没反应」）。
                if (sDialog != di) {
                    return;
                }
                sDialog = null;
                sGroup = null;
                sContent = null;
                sActions = null;
                sHeaderTitle = null;
                sHeaderSub = null;
                sBack = null;
                sActivity = null;
                sScroll = null;
                UiController.logFile("panel: dismissed");
            }
        });
        sDialog = d;
        sActivity = a;
        SheetEntry.markOwnWindow(d);
        try {
            d.show();
            renderHome(a, p);
            UiController.logFile("panel: shown");
        } catch (Throwable t) {
            Log.e(TAG, "panel show failed", t);
            sDialog = null;
        }
    }

    /* ==================== 一级：分组列表 ==================== */


    private static void renderHome(final Activity a, final Theme.Palette p) {
        if (sContent == null) {
            return;
        }
        sGroup = null;
        sTitle = null;
        // 一级首页保持干净：点选/扫描/手动添加只属于「组件显隐」页
        if (sActions != null) {
            sActions.setVisibility(View.GONE);
        }
        if (sBack != null) {
            sBack.setVisibility(View.INVISIBLE);
        }
        if (sHeaderTitle != null) {
            sHeaderTitle.setText("隐雾");
        }
        if (sHeaderSub != null) {
            sHeaderSub.setVisibility(View.VISIBLE);
        }
        sContent.removeAllViews();
        if (sScroll != null) {
            sScroll.scrollTo(0, 0);
        }

        // 顶栏已经写了「隐雾」与副标题，这里不再重复同名大标题
        View topGap = new View(a);
        sContent.addView(topGap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(a, 4)));

        /* ---------- 界面：显示 / 显隐 ---------- */
        LinearLayout uiSec = groupCard(a, p, sContent, "界面", true);
        entryRow(a, p, uiSec, "界面显示",
                "状态栏 · 导航栏 · 标签栏 · 透明度 " + Config.alphaPercent(a) + "%",
                "display", true);
        entryRow(a, p, uiSec, "组件显隐",
                "槽位 " + slotsSummary(a) + " · 自定义 " + customSummary(a),
                "slots", false);

        /* ---------- 播放：控制 / 速度 ---------- */
        LinearLayout playSec = groupCard(a, p, sContent, "播放", false);
        entryRow(a, p, playSec, "播放控制",
                "最高画质 · 弹幕 · 双击评论 · 定时熄屏", "play", true);
        entryRow(a, p, playSec, "播放速度", speedSummary(a), "speed", false);

        /* ---------- 净化：广告 / 我的页 / 更多面板 ---------- */
        LinearLayout cleanSec = groupCard(a, p, sContent, "净化", false);
        entryRow(a, p, cleanSec, "广告拦截", adsSummary(a), "ads", true);
        entryRow(a, p, cleanSec, "「我的」页金刚位", mineJgSummary(a), "mine_jg", true);
        entryRow(a, p, cleanSec, "「我的」页右侧边栏", mineSidebarSummary(a),
                "mine_sidebar", true);
        entryRow(a, p, cleanSec, "「更多」面板", morePanelSummary(a),
                "more_panel", false);

        /* ---------- 交互与系统：启动页 / 面板清屏 / 更新维护 ---------- */
        LinearLayout sysSec = groupCard(a, p, sContent, "交互与系统", false);
        quickRow(a, p, sysSec, MistIcons.HOME, "默认启动页", "冷启动直接进入的页面",
                landingLabel(a), true,
                new ValuePicker() {
                    @Override
                    public void pick(Activity act, TextView valueView) {
                        showLanding(act, valueView);
                    }
                });
        entryRow(a, p, sysSec, "面板与清屏",
                "模块入口 · 清屏手势 · 自动收起 " + Config.clearIdleSec(a) + " 秒",
                "interact", true);
        entryRow(a, p, sysSec, "更新与维护",
                "升级弹窗 · 热更新 · 日志 · 配置迁移 · 重置", "maintain", false);

        // 应用信息小字统一放最底下，别和顶栏标题抢位置
        TextView footer = Theme.hint(a, p, "隐雾 Mist · 街面隐去，内容留下 · 改动即时生效");
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, Theme.dp(a, 28), 0, 0);
        sContent.addView(footer);
    }

    /** 一级分组入口对应的图标（Miuix 线性图标）。 */
    private static int groupIcon(String key) {
        if ("display".equals(key)) {
            return MistIcons.EYE;
        }
        if ("slots".equals(key)) {
            return MistIcons.LAYERS;
        }
        if ("play".equals(key)) {
            return MistIcons.PLAY;
        }
        if ("speed".equals(key)) {
            return MistIcons.SPEED;
        }
        if ("ads".equals(key)) {
            return MistIcons.SHIELD;
        }
        if ("mine_jg".equals(key)) {
            return MistIcons.GRID;
        }
        if ("mine_sidebar".equals(key)) {
            return MistIcons.SIDEBAR;
        }
        if ("more_panel".equals(key)) {
            return MistIcons.MORE;
        }
        if ("interact".equals(key)) {
            return MistIcons.HAND;
        }
        if ("maintain".equals(key)) {
            return MistIcons.REFRESH;
        }
        return MistIcons.GEAR;
    }

    /** 一级列表里的一行：图标 + 标题 + 摘要 + 右箭头，整行可点（按下只有淡色叠加，不画卡片）。 */
    private static void entryRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                 final String title, String summary, final String key,
                                 boolean dividerAfter) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Theme.pressable(a, p));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription("mist.row." + key);
        row.setPadding(0, Theme.dp(a, 13), 0, Theme.dp(a, 13));
        row.addView(Theme.iconBadge(a, p, groupIcon(key)));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderGroup(a, p, key, title);
            }
        });

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Theme.rowTitle(a, p, title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        col.addView(t);
        TextView s = Theme.rowSummary(a, p, summary);
        s.setPadding(0, Theme.dp(a, 4), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View arrow = Theme.chevron(a, p);
        arrow.setPadding(Theme.dp(a, 8), 0, 0, 0);
        row.addView(arrow);

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (dividerAfter) {
            divider(a, p, parent);
        }
    }

    /** 操作行：样式与 entryRow 一致，点击执行动作而不是进入二级分组。 */
    private static void actionRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                  int iconType, final String title, String summary,
                                  final Runnable action, boolean dividerAfter) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Theme.pressable(a, p));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription("mist.act." + title);
        row.setPadding(0, Theme.dp(a, 13), 0, Theme.dp(a, 13));
        row.addView(Theme.iconBadge(a, p, iconType));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Theme.rowTitle(a, p, title));
        TextView s = Theme.rowSummary(a, p, summary);
        s.setPadding(0, Theme.dp(a, 4), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View arrow = Theme.chevron(a, p);
        arrow.setPadding(Theme.dp(a, 8), 0, 0, 0);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    action.run();
                } catch (Throwable t) {
                    Log.e(TAG, "action failed: " + title, t);
                    UiController.logFile("panel: action '" + title + "' failed " + t);
                }
            }
        });
        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (dividerAfter) {
            divider(a, p, parent);
        }
    }

    /** 破坏性操作行（iOS 风格：居中红字，无箭头）。 */
    private static void dangerRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                  String title, final Runnable action) {
        TextView tv = new TextView(a);
        tv.setText(title);
        tv.setTextColor(p.danger);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setPadding(0, Theme.dp(a, 15), 0, Theme.dp(a, 15));
        tv.setBackground(Theme.pressable(a, p));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    action.run();
                } catch (Throwable t) {
                    Log.e(TAG, "danger action failed", t);
                    UiController.logFile("panel: danger action failed " + t);
                }
            }
        });
        parent.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /* ==================== 二级：具体分组 ==================== */

    /** 一级「直显值」行的选择回调：valueView 用于选完后就地刷新右侧文字。 */
    private interface ValuePicker {
        void pick(Activity a, TextView valueView);
    }

    /**
     * 一级列表里的「直显值」行：样式与 {@link #entryRow} 一致，但右侧显示当前值、
     * 点击弹选择框而不是进二级分组（启动页 / 默认倍速这类高频单项走这里）。
     */
    private static TextView quickRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                     int iconType, String title, String summary, String value,
                                     boolean dividerAfter, final ValuePicker picker) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Theme.pressable(a, p));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription("mist.quick." + title);
        row.setPadding(0, Theme.dp(a, 13), 0, Theme.dp(a, 13));
        row.addView(Theme.iconBadge(a, p, iconType));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Theme.rowTitle(a, p, title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        col.addView(t);
        TextView s = Theme.rowSummary(a, p, summary);
        s.setPadding(0, Theme.dp(a, 4), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView val = Theme.value(a, p, value);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        val.setTextColor(p.sub);
        val.setPadding(Theme.dp(a, 8), 0, 0, 0);
        row.addView(val);

        View arrow = Theme.chevron(a, p);
        arrow.setPadding(Theme.dp(a, 4), 0, 0, 0);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                picker.pick(a, val);
            }
        });

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (dividerAfter) {
            divider(a, p, parent);
        }
        return val;
    }

    /* ---------------- 默认倍速（一级直显） ---------------- */

    /** 常规倍速档位 ×100：0.5~3.0，0.25 一档（与红果官方档位一致）。 */
    private static final int[] SPEED_X100 = {50, 75, 100, 125, 150, 175, 200, 225, 250, 275, 300};
    private static final String[] SPEED_X100_NAMES = {
            "0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "1.75x",
            "2.0x", "2.25x", "2.5x", "2.75x", "3.0x"};

    /** 长按倍速档位 ×100：1.25~3.0，0.25 一档。
     *  下限取 1.25x —— 低于它长按就没有加速意义（本来就是为了比常规倍速更快）。 */
    private static final int[] PRESS_X100 = {125, 150, 175, 200, 225, 250, 275, 300};
    private static final String[] PRESS_NAMES = {
            "1.25x", "1.5x", "1.75x", "2.0x", "2.25x", "2.5x", "2.75x", "3.0x"};

    /** 把任意 ×100 值吸附到指定档位数组里最近的下标。 */
    private static int stepOf(int[] arr, int x100) {
        int best = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < arr.length; i++) {
            int diff = Math.abs(arr[i] - x100);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    private static String normalSpeedLabel(Activity a) {
        return Config.speedCustomOn(a)
                ? (Config.speedCustom(a) / 100f) + "x"
                : "跟随宿主";
    }

    private static void showNormalSpeed(final Activity a, final TextView val) {
        final boolean on = Config.speedCustomOn(a);
        int checked = on ? stepOf(SPEED_X100, Config.speedCustom(a)) + 1 : 0;
        String[] items = new String[SPEED_X100_NAMES.length + 1];
        items[0] = "跟随宿主（不自定义）";
        System.arraycopy(SPEED_X100_NAMES, 0, items, 1, SPEED_X100_NAMES.length);
        new AlertDialog.Builder(a)
                .setTitle("默认倍数")
                .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            Config.setSpeedCustomOn(a, false);
                        } else {
                            Config.setSpeedCustomOn(a, true);
                            Config.setSpeedCustom(a, SPEED_X100[which - 1]);
                        }
                        val.setText(normalSpeedLabel(a));
                        d.dismiss();
                        android.widget.Toast.makeText(a, "下一集起效",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String pressSpeedLabel(Activity a) {
        return (Config.pressSpeedCustom(a) / 100f) + "x";
    }

    private static void showPressSpeed(final Activity a, final TextView val) {
        int checked = stepOf(PRESS_X100, Config.pressSpeedCustom(a));
        new AlertDialog.Builder(a)
                .setTitle("默认长按倍速")
                .setSingleChoiceItems(PRESS_NAMES, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Config.setPressSpeedCustom(a, PRESS_X100[which]);
                        val.setText(pressSpeedLabel(a));
                        d.dismiss();
                        android.widget.Toast.makeText(a, "长按画面边缘时按该倍速加速",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void renderGroup(Activity a, Theme.Palette p, String key, String title) {
        if (sContent == null) {
            return;
        }
        sGroup = key;
        sTitle = title;
        // 扫描/手动添加只在「组件显隐」页相关：其它页收起来，免得占地方
        if (sActions != null) {
            sActions.setVisibility("slots".equals(key) ? View.VISIBLE : View.GONE);
        }
        if (sBack != null) {
            sBack.setVisibility(View.VISIBLE);
        }
        if (sHeaderTitle != null) {
            sHeaderTitle.setText(title);
        }
        if (sHeaderSub != null) {
            sHeaderSub.setVisibility(View.GONE);
        }
        sContent.removeAllViews();
        if (sScroll != null) {
            sScroll.scrollTo(0, 0);
        }

        if ("display".equals(key)) {
            buildDisplayGroup(a, p, sContent);
        } else if ("slots".equals(key)) {
            // 组件显隐 + 独立挂件 + 自定义隐藏清单：都是「控制页面元素显隐」
            buildSlotsGroup(a, p, sContent);
            buildOtherComponentsGroup(a, p, sContent);
            buildAdvancedGroup(a, p, sContent);
            buildClearRow(a, p, sContent);
        } else if ("play".equals(key)) {
            buildPlaybackGroup(a, p, sContent);
        } else if ("speed".equals(key)) {
            buildSpeedGroup(a, p, sContent);
        } else if ("ads".equals(key)) {
            buildAdsGroup(a, p, sContent);
        } else if ("mine_jg".equals(key)) {
            buildMineJgGroup(a, p, sContent);
        } else if ("mine_sidebar".equals(key)) {
            buildMineSidebarGroup(a, p, sContent);
        } else if ("more_panel".equals(key)) {
            buildMorePanelGroup(a, p, sContent);
        } else if ("interact".equals(key)) {
            buildInteractGroup(a, p, sContent);
        } else if ("maintain".equals(key)) {
            buildMaintainGroup(a, p, sContent);
        } else {
            renderHome(a, p);
        }
    }

    /** 重置整个模块：确认后清空配置并让宿主重建界面。 */
    private static void confirmReset(final Activity a, final Theme.Palette p) {
        new AlertDialog.Builder(a)
                .setTitle("重置所有设置")
                .setMessage("将清空本模块的全部配置（状态栏、界面透明度、组件显隐、"
                        + "底部标签栏、倍速、手势、自定义清单等），并让红果重建当前界面。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        Config.resetAll(a);
                        if (sDialog != null) {
                            sDialog.dismiss();
                        }
                        UiController.resetRuntime(a);
                    }
                })
                .show();
    }

    /* ==================== 分组骨架 ==================== */

    /** 分组标题（弱化小字）+ 该组的圆角卡片，返回卡片内容容器。 */
    private static LinearLayout groupCard(Activity a, Theme.Palette p,
                                          LinearLayout root, String label, boolean first) {
        // 分组小标题：与当前页面标题同名时省略，避免同一行字出现两次
        if (label != null && !label.equals(sTitle)) {
            TextView tv = Theme.groupTitle(a, p, label);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = Theme.dp(a, 4);               // 与 iOS 一样比卡片多缩进一点点
            lp.topMargin = Theme.dp(a, first ? 4 : 24);
            lp.bottomMargin = Theme.dp(a, 7);
            root.addView(tv, lp);
        }

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.card(a, p));
        card.setElevation(0);                   // 无边框无阴影
        int ip = Theme.dp(a, 16);
        card.setPadding(ip, 0, ip, 0);
        root.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    /**
     * 行间分割线：#E5E5EA、厚 1px、**左缩进 16、右侧贴到卡片边缘**。
     *
     * <p>缩进量与行的文字起点一致（面板行没有图标列，所以不是 48）。
     * 这条线只负责分隔触摸目标，绝不贯穿到卡片外。
     */
    private static void divider(Activity a, Theme.Palette p, LinearLayout parent) {
        View v = new View(a);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dp(a, 0.5f)));
        // 卡片左右各有 16 内边距；右端用 -16 的负 margin 顶到卡片边缘，
        // 左端正好落在文字起点。ViewGroup 会按自身边界裁剪，不会溢出卡片。
        lp.rightMargin = -Theme.dp(a, 16);
        parent.addView(v, lp);
    }

    /** 一行「图标 + 标题 + 右侧开关」。纯开关项的主体形态。 */
    private static Switch switchRow(Activity a, Theme.Palette p, LinearLayout parent,
                                    int iconType, String text, boolean checked,
                                    CompoundButton.OnCheckedChangeListener l) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Theme.dp(a, 52));
        row.setPadding(0, Theme.dp(a, 11), 0, Theme.dp(a, 11));
        row.addView(Theme.iconBadge(a, p, iconType));
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(p.body);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.addView(tv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = Theme.makeSwitch(a, p, "", checked);
        sw.setPadding(0, 0, 0, 0);
        sw.setMinHeight(0);
        sw.setContentDescription("mist.sw." + text);
        sw.setOnCheckedChangeListener(guard(text, l));
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    /**
     * 给开关回调包一层护栏。
     *
     * <p><b>为什么必须包</b>：这些回调跑在**宿主进程的主线程**上，且直接
     * {@code Config.set()} → {@code refresh()} → 可能 {@code recreate()}。
     * 里面任何一处抛异常，都是整个红果闪退，而用户那边只会得到一句
     * 「点了开关就崩」，连是哪一行都不知道 —— 已经收到过这种反馈。
     * <p>
     * 包住之后：异常变成一条日志 + 一次提示，界面还在，其它开关照样能用。
     * 这不是掩盖问题，是把「一次闪退」降级成「一个功能不生效」，
     * 同时把现场（堆栈）留下来。
     */
    private static CompoundButton.OnCheckedChangeListener guard(
            final String what, final CompoundButton.OnCheckedChangeListener l) {
        if (l == null) {
            return null;
        }
        return new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                try {
                    l.onCheckedChanged(b, v);
                } catch (Throwable t) {
                    Log.e(TAG, "switch failed: " + what, t);
                    UiController.logFile("panel: switch '" + what + "' failed " + t);
                    UiController.crashDump("switch:" + what, t);
                }
            }
        };
    }

    /** 折叠行：标题 + 状态摘要 + 箭头，点击展开/收起 body；状态按 key 持久化。 */
    private static final class Expander {
        final LinearLayout body;
        final TextView summary;
        boolean folded;

        Expander(LinearLayout body, TextView summary) {
            this.body = body;
            this.summary = summary;
        }
    }

    /**
     * 两级折叠共用的折叠行：标题行「标题 + 状态摘要 + ▶/▼」，**整行可点**，
     * 展开/收起直接 GONE/VISIBLE（不做动画）。两张大折叠卡与所有小折叠行
     * 全走这里，样式天然一致（标题 17sp / 摘要 13sp / 箭头 12sp）。
     *
     * @param key 非 null 时按 key 记忆展开状态（expander 老用法）；
     *            null 时每次打开默认收起，不写配置（槽位/条目行、两张大折叠卡）
     */
    private static Expander foldRow(final Activity a, final Theme.Palette p,
                                    LinearLayout parent, final String key, int iconType,
                                    String title, String summary, boolean defaultFolded) {
        final LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 2));

        final TextView sum = Theme.rowSummary(a, p, summary);
        sum.setGravity(Gravity.RIGHT);
        final TextView arrow = new TextView(a);
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        arrow.setTextColor(p.sub);
        arrow.setPadding(Theme.dp(a, 6), 0, 0, 0);

        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, Theme.dp(a, 8), 0, Theme.dp(a, 8));
        header.setBackground(Theme.pressable(a, p));
        header.setContentDescription("mist.fold." + title);
        header.addView(Theme.iconBadge(a, p, iconType));
        header.addView(Theme.rowTitle(a, p, title),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(sum, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(arrow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        parent.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Expander ex = new Expander(body, sum);
        ex.folded = key != null ? Config.folded(a, key, defaultFolded) : defaultFolded;
        applyFold(ex, arrow);
        // 点击热区覆盖整条标题行
        header.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ex.folded = !ex.folded;
                if (key != null) {
                    Config.setFolded(a, key, ex.folded);
                }
                applyFold(ex, arrow);
            }
        });
        return ex;
    }

    /** 按 key 记忆展开状态的折叠行（倍速细节卡），样式与两级折叠共用 foldRow。 */
    private static Expander expander(final Activity a, final Theme.Palette p,
                                     LinearLayout parent, final String key, int iconType,
                                     String title, String summary, boolean defaultFolded) {
        return foldRow(a, p, parent, key, iconType, title, summary, defaultFolded);
    }

    private static void applyFold(Expander ex, TextView arrow) {
        ex.body.setVisibility(ex.folded ? View.GONE : View.VISIBLE);
        arrow.setText(ex.folded ? "\u25B6" : "\u25BC");
    }

    /* ==================== 摘要文案 ==================== */

    private static String slotsSummary(Activity a) {
        int hidden = 0;
        for (String k : Config.SLOT_KEYS) {
            if (Config.overlayHide(a, k)) {
                hidden++;
            }
        }
        return hidden > 0
                ? Config.SLOT_KEYS.length + " 项 · 已隐藏 " + hidden
                : Config.SLOT_KEYS.length + " 项 · 全部显示";
    }

    private static String btabSummary(Activity a) {
        String cur = Config.hiddenBottomTabs(a);
        return cur.isEmpty() ? "全部显示" : "已隐藏 " + cur.replace("|", "、");
    }

    private static String customSummary(Activity a) {
        List<String[]> list = Config.overlayList(a);
        if (list.isEmpty()) {
            return "空";
        }
        int on = 0;
        for (String[] it : list) {
            if ("1".equals(it[1])) {
                on++;
            }
        }
        return list.size() + " 项 · 隐藏 " + on;
    }

    /** 槽位小折叠头摘要：「显示·100%」/「已隐藏·80%」，开关/滑杆改动后回读实时值。 */
    private static String slotItemSummary(Activity a, String key) {
        return (Config.overlayHide(a, key) ? "已隐藏" : "显示")
                + "·" + Config.overlayAlpha(a, key) + "%";
    }

    /**
     * 自定义条目小折叠头摘要：「隐藏·80%」/「显示·100%」。条目是清单项不是槽位，
     * 必须按条目自身 {rule, hide, alpha} 算；patch() 写的是配置新副本、手里的
     * item 会过期，所以一律回读配置里的实时值。
     */
    private static String customItemSummary(Activity a, String[] item) {
        String hide = item[1];
        String alpha = item[2];
        for (String[] it : Config.overlayList(a)) {
            if (it[0].equals(item[0])) {
                hide = it[1];
                alpha = it[2];
                break;
            }
        }
        return ("1".equals(hide) ? "隐藏" : "显示") + "·" + alpha + "%";
    }

    private static String speedSummary(Activity a) {
        return "默认 " + normalSpeedLabel(a) + " · 长按 " + pressSpeedLabel(a);
    }

    private static String adsSummary(Activity a) {
        int on = 0;
        if (Config.adGate(a)) {
            on++;
        }
        if (Config.blockSplashAd(a)) {
            on++;
        }
        if (Config.blockFeedAd(a)) {
            on++;
        }
        return "已开启 " + on + " / 3";
    }

    private static String mineJgSummary(Activity a) {
        int n = 0;
        for (int id : Config.MINE_JG_IDS) {
            if (Config.mineJgHidden(a, id)) {
                n++;
            }
        }
        return "已隐藏 " + n + " / " + Config.MINE_JG_IDS.length;
    }

    private static String morePanelSummary(Activity a) {
        int items = 0;
        for (int i = 0; i < Config.MORE_PANEL_ITEM_KEYS.length; i++) {
            if (Config.morePanelItemHidden(a, i)) {
                items++;
            }
        }
        return "分享 " + moreShareHiddenCount(a) + "/" + Config.MORE_PANEL_SHARE_IDS.length
                + " · 功能 " + items + "/" + Config.MORE_PANEL_ITEM_KEYS.length;
    }

    private static String mineSidebarSummary(Activity a) {
        int n = 0;
        for (int i = 0; i < Config.MINE_SIDEBAR_IDS.length; i++) {
            if (Config.mineSidebarHiddenAt(a, i)) {
                n++;
            }
        }
        return "已隐藏 " + n + " / " + Config.MINE_SIDEBAR_IDS.length;
    }

    private static int moreShareHiddenCount(Activity a) {
        int n = 0;
        for (String id : Config.MORE_PANEL_SHARE_IDS) {
            if (Config.morePanelShareHidden(a, id)) {
                n++;
            }
        }
        return n;
    }

    /* ==================== 界面：界面显示 ==================== */

    private static void buildDisplayGroup(final Activity a, final Theme.Palette p,
                                          LinearLayout root) {
        /* ---------- 1. 状态栏 ---------- */
        LinearLayout card = groupCard(a, p, root, "状态栏", true);

        switchRow(a, p, card, MistIcons.STATUS_BAR, "隐藏系统状态栏", Config.hideStatusBar(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "sb_hide", v);
                        UiController.refresh(a);
                    }
                });

        /* ---------- 2. 导航栏 ---------- */
        LinearLayout navCard = groupCard(a, p, root, "导航栏", false);
        switchRow(a, p, navCard, MistIcons.NAV_BAR, "隐藏底部导航栏（小白条）", Config.autoHideNav(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setAutoHideNav(a, v);
                        UiController.refresh(a);
                        rebuild(a);
                    }
                });
        TextView navState = Theme.hint(a, p, UiController.navBarEnableState());
        navState.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 4));
        navCard.addView(navState);

        /* ---------- 3. 底部标签栏 ---------- */
        LinearLayout btabCard = groupCard(a, p, root, "底部标签栏", false);
        TextView btabHint = Theme.hint(a, p, "勾选要隐藏的标签，剩余标签自动摊满整行");
        btabHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 2));
        btabCard.addView(btabHint);
        inlineBottomTabs(a, p, btabCard);

        /* ---------- 4. 界面透明度 ---------- */
        LinearLayout alphaCard = groupCard(a, p, root, "界面透明度", false);
        alphaBlock(a, p, alphaCard, "视频以外的浮层", Config.alphaPercent(a), 100,
                new SimpleSeek() {
                    @Override
                    public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                        if (fromUser) {
                            Config.setInt(a, "alpha", value);
                            UiController.refresh(a);
                        }
                    }
                });
        TextView alphaHint = Theme.hint(a, p,
                "首页 / 二级页上视频以外的所有浮层统一乘这个系数；单项滑杆再叠加。"
                        + "数值做开方映射，低数值段抬亮（29% 约等于 54% 不透明度），"
                        + "拉到 0 才是完全隐藏，拉回 100% 恢复原样。");
        alphaHint.setPadding(0, 0, 0, Theme.dp(a, 6));
        alphaCard.addView(alphaHint);

        divider(a, p, alphaCard);
        switchRow(a, p, alphaCard, MistIcons.EYE, "横屏也调节浮层透明度", Config.alphaLandscape(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setAlphaLandscape(a, v);
                        UiController.refresh(a);
                    }
                });
        TextView alphaLandHint = Theme.hint(a, p,
                "默认关闭：横屏是沉浸式观看，控件本来就少，整体压暗会让画面像蒙了层灰。"
                        + "打开后与竖屏保持一致。");
        alphaLandHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        alphaCard.addView(alphaLandHint);

        switchRow(a, p, alphaCard, MistIcons.EYE, "暂停时还原组件显示", Config.pauseRestore(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "pause_restore", v);
                        UiController.refresh(a);
                    }
                });

        /* ---------- 5. 暗色模式 ---------- */
        LinearLayout darkCard = groupCard(a, p, root, "暗色模式", false);
        TextView darkHint = Theme.hint(a, p,
                "调用宿主自带的深色皮肤（换的是整套夜间资源，不是给界面蒙一层灰）。"
                        + "宿主若开着「跟随系统」，模块会在每次进入页面时纠正回所选模式。");
        darkHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        darkCard.addView(darkHint);

        LinearLayout dseg = Theme.segmented(a, p,
                new String[]{"跟随系统", "浅色", "深色"}, Config.darkMode(a),
                new Theme.OnSegment() {
                    @Override
                    public void onSelect(int i) {
                        Config.setDarkMode(a, i);
                        DarkMode.apply(a);
                        rebuild(a);
                    }
                });
        LinearLayout.LayoutParams dsegLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dsegLp.topMargin = Theme.dp(a, 10);
        dsegLp.bottomMargin = Theme.dp(a, 6);
        darkCard.addView(dseg, dsegLp);

        /* ---------- 6. 屏幕密度 ---------- */
        LinearLayout dpiCard = groupCard(a, p, root, "屏幕密度（DPI）", false);
        final int dpiCur = Config.dpi(a);
        final TextView dpiVal = Theme.value(a, p, dpiCur <= 0 ? "跟随系统" : (dpiCur + " dpi"));
        dpiVal.setPadding(0, Theme.dp(a, 4), 0, Theme.dp(a, 2));
        dpiCard.addView(dpiVal);
        SeekBar dpiBar = new SeekBar(a);
        dpiBar.setMax(48);   // 0 = 跟随系统，1..48 → 250..720 dpi（步进 10）
        dpiBar.setProgress(dpiCur <= 0 ? 0 : Math.max(1, Math.min(48, (dpiCur - 240) / 10)));
        Theme.styleSeekBar(p, dpiBar);
        dpiBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar b, int v, boolean fromUser) {
                if (v == 0) {
                    dpiVal.setText("跟随系统");
                    if (fromUser) {
                        Config.setDpi(a, 0);
                    }
                    return;
                }
                int d = 240 + v * 10;
                dpiVal.setText(d + " dpi");
                if (fromUser) {
                    Config.setDpi(a, d);
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                // 密度是布局测量时就定死的，不重建就看不到任何变化。
                // 先同步落盘 → 收起面板（面板挂在要重建的 Activity 上）→ 重建界面。
                Config.setDpi(a, Config.dpi(a));
                if (sDialog != null) {
                    sDialog.dismiss();
                }
                UiController.recreateActivity(a);
            }
        });
        dpiCard.addView(dpiBar);
        TextView dpiHint = Theme.hint(a, p,
                "只改界面尺寸，视频画面不受影响。松手后界面会按新密度立即重建一次，"
                        + "所以面板会自己收起。");
        dpiHint.setPadding(0, 0, 0, Theme.dp(a, 6));
        dpiCard.addView(dpiHint);
    }

    /* ==================== 净化：广告拦截 ==================== */

    private static void buildAdsGroup(final Activity a, final Theme.Palette p,
                                      LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, null, true);
        switchRow(a, p, card, MistIcons.SHIELD, "拦截全部广告位", Config.adGate(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setAdGate(a, v);
                    }
                });
        divider(a, p, card);
        switchRow(a, p, card, MistIcons.SHIELD, "拦截开屏广告", Config.blockSplashAd(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setBlockSplashAd(a, v);
                    }
                });
        divider(a, p, card);
        switchRow(a, p, card, MistIcons.SHIELD, "隐藏信息流广告", Config.blockFeedAd(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setBlockFeedAd(a, v);
                        UiController.refresh(a);
                    }
                });
        divider(a, p, card);
        TextView hint = Theme.hint(a, p,
                "「拦截全部广告位」关闭宿主广告总闸，开屏 / 信息流 / 短剧 Banner / 暂停插播等一并失效；"
                        + "「看视频得金币」等需播广告的入口会受影响。\n"
                        + "「拦截开屏广告」同时拦截冷启动开屏与热启动开屏（切后台 / 离开首页较久再回来闪开屏）。\n"
                        + "所有改动需重启红果生效。");
        hint.setPadding(0, Theme.dp(a, 8), 0, Theme.dp(a, 8));
        card.addView(hint);
    }

    /* ==================== 净化：「我的」页金刚位 ==================== */

    private static void buildMineJgGroup(final Activity a, final Theme.Palette p,
                                         LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, null, true);
        TextView hint = Theme.hint(a, p,
                "勾选 = 隐藏「我的」页对应的金刚位入口；默认全部隐藏，取消勾选即可恢复显示。"
                        + "改动后重新进入「我的」页生效。");
        hint.setPadding(0, Theme.dp(a, 12), 0, Theme.dp(a, 8));
        card.addView(hint);
        for (int i = 0; i < Config.MINE_JG_IDS.length; i++) {
            final int jgId = Config.MINE_JG_IDS[i];
            divider(a, p, card);
            switchRow(a, p, card, MistIcons.GRID, "隐藏「" + Config.MINE_JG_NAMES[i] + "」",
                    Config.mineJgHidden(a, jgId),
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean v) {
                            Config.setMineJgHidden(a, jgId, v);
                        }
                    });
        }
    }

    /* ==================== 净化：「我的」页右侧边栏 ==================== */

    private static void buildMineSidebarGroup(final Activity a, final Theme.Palette p,
                                              LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, null, true);
        TextView hint = Theme.hint(a, p,
                "勾选 = 隐藏「我的」页右上角 ☰ 侧边栏里的对应入口；默认全部显示，"
                        + "切换后即时生效。");
        hint.setPadding(0, Theme.dp(a, 12), 0, Theme.dp(a, 8));
        card.addView(hint);
        for (int i = 0; i < Config.MINE_SIDEBAR_IDS.length; i++) {
            final int idx = i;
            if (i > 0) {
                divider(a, p, card);
            }
            switchRow(a, p, card, MistIcons.SIDEBAR, "隐藏「" + Config.MINE_SIDEBAR_NAMES[i] + "」",
                    Config.mineSidebarHiddenAt(a, idx),
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean v) {
                            Config.setMineSidebarHiddenAt(a, idx, v);
                            MineSidebarFilter.refresh();
                        }
                    });
        }
    }

    /* ==================== 净化：「更多」面板 ==================== */

    private static void buildMorePanelGroup(final Activity a, final Theme.Palette p,
                                            LinearLayout root) {
        LinearLayout shareCard = groupCard(a, p, root, "分享渠道", true);
        TextView shareHint = Theme.hint(a, p,
                "「更多」面板顶部那排分享渠道；勾选 = 隐藏，默认全部显示。");
        shareHint.setPadding(0, Theme.dp(a, 12), 0, Theme.dp(a, 8));
        shareCard.addView(shareHint);
        for (int i = 0; i < Config.MORE_PANEL_SHARE_IDS.length; i++) {
            final String sid = Config.MORE_PANEL_SHARE_IDS[i];
            if (i > 0) {
                divider(a, p, shareCard);
            }
            switchRow(a, p, shareCard, MistIcons.LINK, "隐藏「" + Config.MORE_PANEL_SHARE_NAMES[i] + "」",
                    Config.morePanelShareHidden(a, sid),
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean v) {
                            Config.setMorePanelShareHidden(a, sid, v);
                        }
                    });
        }

        LinearLayout itemCard = groupCard(a, p, root, "功能项", false);
        TextView itemHint = Theme.hint(a, p,
                "面板下方功能行（当前倍速 / 不感兴趣 / 弹幕设置 / 下载到本地等）；"
                        + "勾选 = 隐藏，默认全部显示。重新打开面板生效。");
        itemHint.setPadding(0, Theme.dp(a, 12), 0, Theme.dp(a, 8));
        itemCard.addView(itemHint);
        for (int i = 0; i < Config.MORE_PANEL_ITEM_KEYS.length; i++) {
            final int idx = i;
            if (i > 0) {
                divider(a, p, itemCard);
            }
            switchRow(a, p, itemCard, MistIcons.MORE, "隐藏「" + Config.MORE_PANEL_ITEM_NAMES[i] + "」",
                    Config.morePanelItemHidden(a, idx),
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean v) {
                            Config.setMorePanelItemHidden(a, idx, v);
                        }
                    });
        }
    }

    /* ==================== 界面：组件显隐（独立一页） ==================== */

    private static void buildSlotsGroup(final Activity a, final Theme.Palette p,
                                        LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, "组件显隐", true);
        // 整卡大折叠：标题行 = 「组件显隐」+ 状态摘要 + 箭头，
        // 14 个槽位行全收进折叠体（默认收起）。白卡沿用原画法，不套卡。
        final Expander ex = foldRow(a, p, card, null, MistIcons.LAYERS, "组件显隐", slotsSummary(a), true);
        TextView hint = Theme.hint(a, p,
                "开 = 隐藏该组件；滑杆 = 单项透明度（再乘「界面透明度」）。"
                        + "首页信息流与二级播放页共用同一套规则。");
        hint.setPadding(0, Theme.dp(a, 6), 0, Theme.dp(a, 2));
        ex.body.addView(hint);
        for (int i = 0; i < Config.SLOT_KEYS.length; i++) {
            if (i > 0) {
                divider(a, p, ex.body);
            }
            addSlotRow(a, p, ex.body, Config.SLOT_KEYS[i], Config.SLOT_NAMES[i], ex);
        }
    }

    /** 独立组件：不在 15 个槽位里的播放页挂件（福袋）。 */
    private static void buildOtherComponentsGroup(final Activity a, final Theme.Palette p,
                                                  LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, "其他组件", false);
        switchRow(a, p, card, MistIcons.GIFT, "隐藏播放页福袋", Config.hideLuckyBag(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setHideLuckyBag(a, v);
                        UiController.refresh(a);
                    }
                });
        TextView hint = Theme.hint(a, p, "隐藏播放页右侧竖排的「领取」福袋挂件。");
        hint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        card.addView(hint);
    }

    /** 底部标签栏：把原来「选择要隐藏的标签」对话框改成页内开关，少一层点击。 */
    private static void inlineBottomTabs(final Activity a, final Theme.Palette p,
                                         LinearLayout card) {
        List<String> labels = UiController.bottomTabLabels(a);
        if (labels.isEmpty()) {
            // 播放页（二级页）本来就没有底部标签栏，这不是功能缺失 ——
            // 把「去哪能看」说清楚，免得以为开关被删了。
            TextView none = Theme.hint(a, p,
                    "当前页面没有底部标签栏（短剧播放页本来就没有）。"
                            + "回到首页或剧场页再打开本面板，就会列出「首页 / 剧场 / 我的」等标签。");
            none.setPadding(0, Theme.dp(a, 4), 0, Theme.dp(a, 4));
            none.setLineSpacing(Theme.dp(a, 3), 1f);
            card.addView(none);
            return;
        }
        HashSet<String> hidden = new HashSet<>();
        for (String s : Config.hiddenBottomTabs(a).split("\\|")) {
            s = s.trim();
            if (!s.isEmpty()) {
                hidden.add(s);
            }
        }
        for (String label : labels) {
            final String lb = label;
            switchRow(a, p, card, MistIcons.TAB, "隐藏「" + label + "」", hidden.contains(label),
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton b, boolean v) {
                            List<String> cur = new ArrayList<>();
                            for (String s : Config.hiddenBottomTabs(a).split("\\|")) {
                                s = s.trim();
                                if (!s.isEmpty() && !s.equals(lb)) {
                                    cur.add(s);
                                }
                            }
                            if (v) {
                                cur.add(lb);
                            }
                            Config.setHiddenBottomTabs(a, cur);
                            UiController.refresh(a);
                        }
                    });
        }
    }

    /* ==================== 播放：播放控制 ==================== */

    private static void buildPlaybackGroup(final Activity a, final Theme.Palette p,
                                           LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, "播放选项", true);
        switchRow(a, p, card, MistIcons.VIDEO, "默认最高画质", Config.maxQuality(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setMaxQuality(a, v);
                    }
                });
        divider(a, p, card);
        switchRow(a, p, card, MistIcons.DANMAKU, "强制显示弹幕", Config.danmakuForce(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setDanmakuForce(a, v);
                        Danmaku.apply(a);
                    }
                });
        TextView dmHint = Theme.hint(a, p,
                "部分设备默认关闭弹幕：打开后写入宿主弹幕开关，下次进入播放页生效；关闭时按原值还原。");
        dmHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        card.addView(dmHint);
        divider(a, p, card);
        switchRow(a, p, card, MistIcons.COMMENT, "双击打开评论区", Config.doubleTapComment(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "dt_comment", v);
                    }
                });

        LinearLayout sleepCard = groupCard(a, p, root, "定时关闭", false);
        switchRow(a, p, sleepCard, MistIcons.CLOCK, "定时关闭到点熄屏", Config.sleepScreenOff(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "sleep_off", v);
                    }
                });
        TextView sleepHint = Theme.hint(a, p,
                "配合红果自带「定时关闭」使用：到点时直接熄屏（需授予隐雾 root）；"
                        + "关闭则只停播、屏幕保持亮起。播放设置的定时托盘提供 不开启 / 播完本剧 / 30分钟 / 自定义。");
        sleepHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        sleepCard.addView(sleepHint);
    }

    /* ==================== 播放：播放速度 ==================== */

    private static void buildSpeedGroup(final Activity a, final Theme.Palette p,
                                        LinearLayout root) {
        LinearLayout card = groupCard(a, p, root, null, true);
        quickRow(a, p, card, MistIcons.SPEED, "默认倍数", "起播自动应用（下一集起效）",
                normalSpeedLabel(a), true,
                new ValuePicker() {
                    @Override
                    public void pick(Activity act, TextView valueView) {
                        showNormalSpeed(act, valueView);
                    }
                });
        quickRow(a, p, card, MistIcons.SPEED, "默认长按倍速", "长按画面边缘加速 · 1.25x ~ 3.0x",
                pressSpeedLabel(a), false,
                new ValuePicker() {
                    @Override
                    public void pick(Activity act, TextView valueView) {
                        showPressSpeed(act, valueView);
                    }
                });
    }

    /* ==================== 交互：面板与清屏 ==================== */

    private static void buildInteractGroup(final Activity a, final Theme.Palette p,
                                           LinearLayout root) {
        LinearLayout entryCard = groupCard(a, p, root, "模块入口", true);
        switchRow(a, p, entryCard, MistIcons.HAND, "长按底部「首页」唤出面板", Config.entryEnabled(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "entry", v);
                    }
                });
        divider(a, p, entryCard);
        switchRow(a, p, entryCard, MistIcons.GEAR, "播放设置面板显示模块入口（竖屏）", Config.sheetEntry(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "sheet_entry", v);
                    }
                });
        TextView entryHint = Theme.hint(a, p,
                "长按底部「首页」随时唤出本面板；竖屏播放设置面板末尾显示「隐雾设置」入口，"
                        + "「定时关闭」直接使用宿主官方入口。");
        entryHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        entryCard.addView(entryHint);

        LinearLayout clearCard = groupCard(a, p, root, "清屏与手势", false);
        switchRow(a, p, clearCard, MistIcons.EYE_OFF, "清屏后自动收起控件", Config.idleHideOn(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setIdleHideOn(a, v);
                    }
                });
        divider(a, p, clearCard);
        switchRow(a, p, clearCard, MistIcons.HAND, "双指捏合清屏 / 再次捏合恢复（播放页）", Config.pinchClear(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setPinchClear(a, v);
                    }
                });
        divider(a, p, clearCard);
        TextView idleLabel = blockLabelRow(a, p, clearCard, MistIcons.CLOCK,
                "自动收起延时（仅二级播放页）", Config.clearIdleSec(a) + " 秒");
        SeekBar sbIdle = new SeekBar(a);
        sbIdle.setMax(57);   // 3~60 秒
        sbIdle.setProgress(Config.clearIdleSec(a) - 3);
        Theme.styleSeekBar(p, sbIdle);
        sbIdle.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                int sec = value + 3;
                idleLabel.setText(sec + " 秒");
                Config.setClearIdleSec(a, sec);
            }
        });
        clearCard.addView(sbIdle);
        TextView clearHint = Theme.hint(a, p, "清屏后无操作超过该时长自动收起控件。");
        clearHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        clearCard.addView(clearHint);
    }

    /* ==================== 维护：更新与重置 ==================== */

    private static void buildMaintainGroup(final Activity a, final Theme.Palette p,
                                           LinearLayout root) {
        LinearLayout updateCard = groupCard(a, p, root, "应用更新", true);
        switchRow(a, p, updateCard, MistIcons.REFRESH, "屏蔽「发现新版本」升级弹窗", Config.blockUpdate(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.set(a, "no_update", v);
                    }
                });
        divider(a, p, updateCard);
        switchRow(a, p, updateCard, MistIcons.REFRESH, "禁用热更新", Config.blockHotfix(a),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setBlockHotfix(a, v);
                    }
                });
        TextView updateHint = Theme.hint(a, p,
                "禁用热更新在 Play 版无效（该渠道不含热更新框架）；改动在红果下次启动时生效。");
        updateHint.setPadding(0, Theme.dp(a, 2), 0, Theme.dp(a, 6));
        updateCard.addView(updateHint);

        LinearLayout maintCard = groupCard(a, p, root, "诊断与重置", false);
        actionRow(a, p, maintCard, MistIcons.LOG, "输出日志", "导出当前视图树与运行日志（调试用）",
                new Runnable() {
                    @Override
                    public void run() {
                        String dir = UiController.exportLogs(a);
                        if (dir == null) {
                            android.widget.Toast.makeText(a,
                                    "导出失败：没有可写的目录",
                                    android.widget.Toast.LENGTH_LONG).show();
                            return;
                        }
                        android.widget.Toast.makeText(a,
                                "已导出到\n" + dir + "\nrgtools_tree.txt · rgtools_log.txt",
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                }, true);
        dangerRow(a, p, maintCard, "重置所有设置", new Runnable() {
            @Override
            public void run() {
                confirmReset(a, p);
            }
        });
        TextView resetHint = Theme.hint(a, p,
                "重置会清空本模块的全部配置（透明度、显隐、倍速、手势、清单等），并让红果重建当前界面。");
        resetHint.setPadding(0, Theme.dp(a, 8), 0, Theme.dp(a, 8));
        maintCard.addView(resetHint);

        LinearLayout transferCard = groupCard(a, p, root, "配置迁移", false);
        actionRow(a, p, transferCard, MistIcons.EXPORT, "导出配置",
                "保存为 XML 文件（国内版 / Play 版通用，可备份或搬到另一版本）",
                new Runnable() {
                    @Override
                    public void run() {
                        ConfigBackup.exportConfig(a);
                    }
                }, true);
        actionRow(a, p, transferCard, MistIcons.IMPORT, "导入配置",
                "从导出的 XML 文件恢复（覆盖当前全部模块配置，重启应用后生效）",
                new Runnable() {
                    @Override
                    public void run() {
                        ConfigBackup.importConfig(a);
                    }
                }, false);
    }

    /* ---------------- 默认落地页 ---------------- */

    private static String landingLabel(Activity a) {
        int v = Config.landingTab(a);
        for (int i = 0; i < LandingTab.VALUES.length; i++) {
            if (LandingTab.VALUES[i] == v) {
                return LandingTab.NAMES[i];
            }
        }
        return LandingTab.NAMES[0];
    }

    private static void showLanding(final Activity a, final TextView val) {
        int cur = Config.landingTab(a);
        int checked = 0;
        for (int i = 0; i < LandingTab.VALUES.length; i++) {
            if (LandingTab.VALUES[i] == cur) {
                checked = i;
            }
        }
        new AlertDialog.Builder(a)
                .setTitle("默认落地页")
                .setSingleChoiceItems(LandingTab.NAMES, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Config.setLandingTab(a, LandingTab.VALUES[which]);
                        val.setText(LandingTab.NAMES[which]);
                        d.dismiss();
                        android.widget.Toast.makeText(a, "下次冷启动生效",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ==================== 界面：自定义隐藏清单（并入「组件显隐」页） ==================== */

    private static void buildAdvancedGroup(final Activity a, final Theme.Palette p,
                                           LinearLayout root) {
        // 大折叠头自带「自定义隐藏清单」标题，groupCard 灰标题传 null 去掉重复标题
        LinearLayout card = groupCard(a, p, root, null, false);
        // 灰标题去掉后，它原来的 24dp 上边距改由卡片自己带，两卡间隔不变
        ((LinearLayout.LayoutParams) card.getLayoutParams()).topMargin = Theme.dp(a, 24);

        // 整卡大折叠：样式与「组件显隐」卡完全一致，条目收进折叠体（默认收起）
        final Expander ex = foldRow(a, p, card, null, MistIcons.LIST, "自定义隐藏清单", customSummary(a), true);

        // 小白条诊断：只在本卡露出，主视图不给它留行
        TextView navDiag = Theme.hint(a, p, "小白条诊断：" + UiController.navBarStatus(a));
        navDiag.setPadding(0, 0, 0, Theme.dp(a, 6));
        ex.body.addView(navDiag);

        TextView rule = Theme.hint(a, p, Config.resolveHint());
        rule.setPadding(0, 0, 0, Theme.dp(a, 8));
        ex.body.addView(rule);

        List<String[]> list = Config.overlayList(a);
        if (list.isEmpty()) {
            TextView empty = Theme.hint(a, p, "（清单为空，当前全部显示）");
            empty.setPadding(0, 0, 0, Theme.dp(a, 6));
            ex.body.addView(empty);
        }
        for (int i = 0; i < list.size(); i++) {
            addCustomRow(a, p, ex.body, list, i, ex);
        }
    }

    /**
     * 「清空」单独放页尾：与扫描/手动添加分开，避免同排误触。
     * 只清这份清单，其它设置不动（与原行为一致）。
     */
    private static void buildClearRow(final Activity a, final Theme.Palette p, LinearLayout root) {
        TextView hint = Theme.hint(a, p, "清空隐藏与自定义清单（仅清空这份清单，其它设置不变）");
        hint.setPadding(0, Theme.dp(a, 20), 0, Theme.dp(a, 6));
        root.addView(hint);
        root.addView(Theme.dangerButton(a, p, "清空", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Config.setOverlayList(a, new ArrayList<String[]>());
                UiController.refresh(a);
                rebuild(a);
            }
        }), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /* ==================== 滑杆块 ==================== */

    /**
     * 滑杆块：上行「标签 + 右侧数值」，下行 SeekBar。
     * 返回数值 TextView 供回调里更新文本。
     */
    private static TextView blockLabelRow(Activity a, Theme.Palette p, LinearLayout parent,
                                          int iconType, String label, String value) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Theme.dp(a, 8), 0, 0);
        row.addView(Theme.iconBadge(a, p, iconType));
        row.addView(Theme.plain(a, p, label), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView val = Theme.blockValue(a, p, value);
        row.addView(val, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
        return val;
    }

    /** 全局透明度滑杆块（数值文本由内部维护，配置写入走 extra 回调）。 */
    private static void alphaBlock(final Activity a, final Theme.Palette p, LinearLayout parent,
                                   String label, int value, int max,
                                   final SeekBar.OnSeekBarChangeListener extra) {
        final TextView val = blockLabelRow(a, p, parent, MistIcons.EYE, label, value + "%");
        SeekBar bar = new SeekBar(a);
        bar.setMax(max);
        bar.setProgress(value);
        Theme.styleSeekBar(p, bar);
        bar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar b, int v, boolean fromUser) {
                val.setText(v + "%");
                extra.onProgressChanged(b, v, fromUser);
            }
        });
        parent.addView(bar);
    }

    /* ---------------- 清单增删后重开面板 ---------------- */

    /** 清单/开关结构变了直接重建比增量刷新简单可靠。 */
    private static void rebuild(final Activity a) {
        if (dead(a)) {
            return;
        }
        // 重建前记住当前分组：两级结构下，重建后回到一级会让用户
        // 刚操作的二级页「跳走」，体验很差。
        final String keep = sGroup;
        try {
            if (sDialog != null) {
                sDialog.dismiss();
            }
        } catch (Throwable t) {
            UiController.crashDump("rebuild:dismiss", t);
        }
        try {
            a.getWindow().getDecorView().post(new Runnable() {
                @Override
                public void run() {
                    // post 回来时页面可能已经被宿主换掉（DPI 重建、暗色换肤、切剧），
                    // 对着死掉的 Activity new Dialog + show 会抛 BadTokenException，
                    // 而这正好是「点了某个开关就闪退」的典型现场。
                    if (dead(a)) {
                        return;
                    }
                    try {
                        show(a);
                        if (keep != null && sDialog != null) {
                            renderGroup(a, Theme.of(a), keep, groupTitleOf(keep));
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "rebuild failed", t);
                        UiController.crashDump("rebuild:show", t);
                    }
                }
            });
        } catch (Throwable t) {
            UiController.crashDump("rebuild:post", t);
        }
    }

    /** Activity 是否已经不可用（正在结束 / 已销毁 / 窗口没了）。 */
    private static boolean dead(Activity a) {
        if (a == null) {
            return true;
        }
        try {
            if (a.isFinishing() || a.isDestroyed()) {
                return true;
            }
            return a.getWindow() == null || a.getWindow().getDecorView() == null;
        } catch (Throwable t) {
            return true;
        }
    }

    /* ---------------- 行构建 ---------------- */

    private static void addSlotRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                   final String key, String name, final Expander cardEx) {
        // 单项小折叠：标题行 = 槽位名 + 状态摘要（显示/已隐藏·透明度）+ 箭头，
        // 展开才出开关+滑杆。摘要在每次改动后回读实时值。
        final Expander fold = foldRow(a, p, parent, null, MistIcons.LAYERS, name, slotItemSummary(a, key), true);

        // 槽位名已在折叠头，开关文案只留动作词「隐藏」，与自定义条目行一致（去重）
        switchRow(a, p, fold.body, MistIcons.EYE_OFF, "隐藏", Config.overlayHide(a, key),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        Config.setOverlayHide(a, key, v);
                        UiController.refresh(a);
                        fold.summary.setText(slotItemSummary(a, key));
                        cardEx.summary.setText(slotsSummary(a));   // 大折叠摘要跟着变
                    }
                });

        // 所属组件已由折叠头点明，这里只留数值
        final TextView label = Theme.value(a, p, "透明度：" + Config.overlayAlpha(a, key) + "%");
        fold.body.addView(label);

        SeekBar bar = new SeekBar(a);
        bar.setMax(100);
        bar.setProgress(Config.overlayAlpha(a, key));
        Theme.styleSeekBar(p, bar);
        bar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                label.setText("透明度：" + value + "%");
                if (fromUser) {
                    Config.setInt(a, key + "_alpha", value);
                    UiController.refresh(a);
                    fold.summary.setText(slotItemSummary(a, key));
                }
            }
        });
        fold.body.addView(bar);
    }

    private static void addCustomRow(final Activity a, final Theme.Palette p, LinearLayout parent,
                                     final List<String[]> list, final int index,
                                     final Expander cardEx) {
        final String[] item = list.get(index);
        String[] n = Names.describe(item[0]);

        // 单项小折叠：标题与原行同款（Names.describe），摘要按条目自身 {hide, alpha} 算
        final Expander fold = foldRow(a, p, parent, null, MistIcons.LIST, n[0] + " " + n[1],
                customItemSummary(a, item), true);

        LinearLayout line = new LinearLayout(a);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, Theme.dp(a, 8), 0, 0);

        // 图标 + 中文功能名，原始规则作为小字副标题（排查用）
        LinearLayout nameCol = new LinearLayout(a);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = Theme.plain(a, p, n[0] + " " + n[1]);
        name.setTextColor(p.title);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setVisibility(View.GONE);   // 标题已在折叠头，折叠体内 GONE 去重
        nameCol.addView(name);
        TextView rule = Theme.hint(a, p, item[0]);
        rule.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        nameCol.addView(rule);
        line.addView(nameCol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button del = Theme.dangerButton(a, p, "删除", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<String[]> now = Config.overlayList(a);
                // 按内容重新定位，避免索引错位
                for (int i = 0; i < now.size(); i++) {
                    if (now.get(i)[0].equals(item[0])) {
                        now.remove(i);
                        break;
                    }
                }
                Config.setOverlayList(a, now);
                UiController.refresh(a);
                rebuild(a);
            }
        });
        del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        del.setPadding(Theme.dp(a, 12), Theme.dp(a, 4), Theme.dp(a, 12), Theme.dp(a, 4));
        line.addView(del, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fold.body.addView(line);

        switchRow(a, p, fold.body, MistIcons.EYE_OFF, "隐藏", "1".equals(item[1]),
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean v) {
                        patch(a, item[0], "hide", v ? "1" : "0");
                        fold.summary.setText(customItemSummary(a, item));
                        cardEx.summary.setText(customSummary(a));   // 大折叠摘要跟着变
                    }
                });

        final TextView label = Theme.value(a, p, "透明度：" + item[2] + "%");
        fold.body.addView(label);

        SeekBar bar = new SeekBar(a);
        bar.setMax(100);
        try {
            bar.setProgress(Integer.parseInt(item[2]));
        } catch (Throwable ignored) {
        }
        Theme.styleSeekBar(p, bar);
        bar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override
            public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                label.setText("透明度：" + value + "%");
                if (fromUser) {
                    patch(a, item[0], "alpha", String.valueOf(value));
                    fold.summary.setText(customItemSummary(a, item));
                }
            }
        });
        fold.body.addView(bar);
    }

    private static void patch(Activity a, String match, String field, String value) {
        List<String[]> now = Config.overlayList(a);
        boolean found = false;
        for (String[] it : now) {
            if (it[0].equals(match)) {
                if ("hide".equals(field)) {
                    it[1] = value;
                } else {
                    it[2] = value;
                }
                found = true;
                break;
            }
        }
        if (!found) {
            String[] it = {match, "1", "100"};
            if ("hide".equals(field)) {
                it[1] = value;
            } else {
                it[2] = value;
            }
            now.add(it);
        }
        Config.setOverlayList(a, now);
        UiController.refresh(a);
    }

    /* ---------------- 扫描 / 手动添加 ---------------- */

    /* 注：下面两个弹窗走 AlertDialog.Builder，用的是**宿主主题**，
       模块无法指定其明暗；只有内容视图（EditText）能自带配色。 */

    private static void scanDialog(final Activity a) {
        final List<String[]> blocks = UiController.scanBlocks(a);
        if (blocks.isEmpty()) {
            new AlertDialog.Builder(a).setTitle("扫描当前页面")
                    .setMessage("没有扫描到可单独控制的组件。")
                    .setPositiveButton("好", null).show();
            return;
        }
        final Theme.Palette p = Theme.of(a);
        final boolean[] checked = new boolean[blocks.size()];
        final List<String[]> existing = Config.overlayList(a);

        // 每行：图标 + 中文功能名（原始类名·id·尺寸 作为小字副标题）+ 勾选框
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Theme.dp(a, 8), 0, Theme.dp(a, 8), 0);
        for (int i = 0; i < blocks.size(); i++) {
            final int idx = i;
            String[] b = blocks.get(i);
            // 规则（cls:/id:）与扫描标签（类名 #id · 文案）一起拿去翻译：
            // 规则常是 id:hg6 这种无意义短 id，特征往往在标签的类名/文案里
            String[] n = Names.describe(b[1] + " " + b[0]);
            final boolean on = containsRule(existing, b[1]);
            checked[i] = on;

            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Theme.dp(a, 8), 0, Theme.dp(a, 8));
            row.setBackground(Theme.pressable(a, p));

            TextView icon = Theme.plain(a, p, n[0]);
            icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            icon.setGravity(Gravity.CENTER);
            icon.setMinWidth(Theme.dp(a, 30));
            row.addView(icon, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = Theme.plain(a, p, n[1]);
            title.setTextColor(p.title);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            texts.addView(title);
            TextView sub = Theme.hint(a, p, b[0]);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            texts.addView(sub);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final CheckBox cb = new CheckBox(a);
            cb.setChecked(on);
            cb.setButtonTintList(ColorStateList.valueOf(p.primary));
            cb.setClickable(false);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    checked[idx] = !checked[idx];
                    cb.setChecked(checked[idx]);
                }
            });
            row.addView(cb, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(row);
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(box);

        new AlertDialog.Builder(a)
                .setTitle("扫描到 " + blocks.size() + " 个组件（勾选即加入清单并隐藏）")
                .setView(sv)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        List<String[]> now = Config.overlayList(a);
                        for (int i = 0; i < blocks.size(); i++) {
                            String rule = blocks.get(i)[1];
                            boolean has = false;
                            for (String[] e : now) {
                                if (e[0].equals(rule)) {
                                    has = true;
                                    break;
                                }
                            }
                            if (checked[i] && !has) {
                                now.add(new String[]{rule, "1", "100"});
                            } else if (!checked[i] && has) {
                                for (int k = 0; k < now.size(); k++) {
                                    if (now.get(k)[0].equals(rule)) {
                                        now.remove(k);
                                        break;
                                    }
                                }
                            }
                        }
                        Config.setOverlayList(a, now);
                        UiController.refresh(a);
                        rebuild(a);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static boolean containsRule(List<String[]> list, String rule) {
        for (String[] e : list) {
            if (e[0].equals(rule)) {
                return true;
            }
        }
        return false;
    }

    private static void addDialog(final Activity a) {
        final Theme.Palette p = Theme.of(a);
        final EditText input = new EditText(a);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("类名 / @文案 / text:文案 / id:名字");
        input.setTextColor(p.title);
        input.setHintTextColor(p.sub);
        input.setBackground(Theme.inputBg(a, p));
        int pad = Theme.dp(a, 14);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(a)
                .setTitle("手动添加（多个用 | 分隔）")
                .setView(input)
                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String text = input.getText().toString().trim();
                        if (text.isEmpty()) {
                            return;
                        }
                        for (String part : text.split("\\|")) {
                            part = part.trim();
                            if (!part.isEmpty()) {
                                Config.addOverlay(a, part);
                            }
                        }
                        UiController.refresh(a);
                        rebuild(a);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* ---------------- 基础控件 ---------------- */

    private abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar bar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar bar) {
        }
    }

    private static LinearLayout.LayoutParams weight(float w, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = leftMarginDp;
        return lp;
    }
}

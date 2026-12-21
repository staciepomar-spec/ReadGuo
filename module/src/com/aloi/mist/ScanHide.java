package com.aloi.mist;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 番茄小说 / 番茄畅听 的「扫描组件」：列清单 + 按规则隐藏、恢复。
 *
 * <h3>为什么不复用红果那套</h3>
 * 红果的 {@code UiController} 隐藏引擎跟宿主深度耦合（槽位 id、TAG_WEHID、清屏、
 * 界面透明度分层、暂停还原）。番茄与畅听连 Activity 级 hook 都没装，
 * 硬套只会互相干扰。但**扫描**本身是结构无关的（{@code UiController.scanBlocks}
 * 只做自顶向下的递归），所以扫描直接共用，隐藏这边只实现最小的一套：
 *
 * <pre>
 *   每 900ms 走一遍 decor → 命中规则的置 GONE（记进 sHidden）
 *   → 上一轮藏过但这轮不再命中的，恢复 VISIBLE
 * </pre>
 *
 * <p>为什么要循环：番茄/畅听都是列表流，页面上屏、翻页、下拉都会重建 View，
 * 一次性隐藏会在下一次 bind 后失效。900ms 是实测下「看不出延迟、又不至于太费」的折中。
 *
 * <p>用 {@link WeakHashMap} 记已隐藏的 View 而不是打 tag：宿主自己的适配器可能
 * 也会用 tag（含 {@code setTag(key, obj)}），抢了它的槽会出莫名其妙的复用错乱。
 */
final class ScanHide {

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final long GAP_MS = 900L;

    /** 被我们藏起来的 View → 隐藏前的 visibility（恢复时原样写回，不假设宿主原本是 VISIBLE）。 */
    private static final Map<View, Integer> sHidden = new WeakHashMap<>();

    /** 当前生效规则缓存：供 addView / setVisibility 这类高频钩子快速判断，避免反复读 SP。 */
    private static volatile List<String[]> sRules = Collections.emptyList();

    /** 模块自己的 View 根（面板 / 扫描弹窗等）：钩子不能去匹配它们。 */
    private static final Set<View> sOwnRoots =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());

    /** 模块正在构造自己的弹窗时临时停用钩子（AlertDialog 的 decor 来不及提前标记）。 */
    private static volatile boolean sSuspend;
    private static int sSuspendDepth;

    /** 额外节点监听（畅听「精简我的页」按 id 同步隐藏用）。 */
    interface NodeListener {
        void onNode(View v);
    }

    private static volatile NodeListener sNodeListener;

    private static volatile boolean sInit;
    private static WeakReference<Activity> sRef;
    private static boolean sLoop;

    private static final Runnable LOOP = new Runnable() {
        @Override
        public void run() {
            Activity a = sRef == null ? null : sRef.get();
            if (a == null || a.isFinishing()) {
                sLoop = false;
                return;
            }
            try {
                apply(a);
            } catch (Throwable t) {
                UiController.logFile("scanhide: apply failed " + t);
            }
            if (sLoop) {
                UI.postDelayed(this, GAP_MS);
            }
        }
    };

    private ScanHide() {
    }

    /** 供 Fanqie / Ct 分支安装：只关心这两个包名的 Activity 生命周期。 */
    static void hook(XposedModule mod) {
        if (sInit) {
            return;
        }
        sInit = true;
        try {
            Method resume = Activity.class.getDeclaredMethod("onResume");
            mod.hook(resume)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof Activity && target((Activity) self)) {
                            start((Activity) self);
                        }
                        return r;
                    });
        } catch (Throwable t) {
            UiController.logFile("scanhide: resume hook failed " + t);
        }
        try {
            Method pause = Activity.class.getDeclaredMethod("onPause");
            mod.hook(pause)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof Activity) {
                            stop((Activity) self);
                        }
                        return r;
                    });
        } catch (Throwable t) {
            UiController.logFile("scanhide: pause hook failed " + t);
        }
        hookAddView(mod);
        hookSetVisibility(mod);
        hookAttach(mod);
    }

    /**
     * 某个 View 被 addView 挂进父容器时立刻跑一遍规则。
     *
     * <p>番茄/畅听切页时 Fragment/RecyclerView 会重建视图；等 900ms 轮询会让用户先看到
     * 原样元素再「闪一下」消失。这里在 addView 返回的同一调用栈里同步隐藏，视图还没
     * 进入第一次 draw，所以完全不会露出来。
     */
    private static void hookAddView(XposedModule mod) {
        try {
            Method m = ViewGroup.class.getDeclaredMethod(
                    "addView", View.class, int.class, ViewGroup.LayoutParams.class);
            m.setAccessible(true);
            mod.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Object child = chain.getArg(0);
                            if (child instanceof View) {
                                onAdded((View) child);
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
            UiController.logFile("scanhide: addView hooked");
        } catch (Throwable t) {
            UiController.logFile("scanhide: addView hook failed " + t);
        }
    }

    /** 宿主把视图重新置为 VISIBLE（例如 Fragment show / 数据回填）时同步再藏一次。 */
    private static void hookSetVisibility(XposedModule mod) {
        try {
            Method m = View.class.getDeclaredMethod("setVisibility", int.class);
            m.setAccessible(true);
            mod.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Object arg = chain.getArg(0);
                            if (arg instanceof Integer && (Integer) arg == View.VISIBLE) {
                                Object self = chain.getThisObject();
                                if (self instanceof View) {
                                    onVisible((View) self);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
            UiController.logFile("scanhide: setVisibility hooked");
        } catch (Throwable t) {
            UiController.logFile("scanhide: setVisibility hook failed " + t);
        }
    }

    /** 视图挂到窗口上（可能没走 addView，如 attachViewToParent）时补一次自节点匹配。 */
    private static void hookAttach(XposedModule mod) {
        try {
            Method m = View.class.getDeclaredMethod("onAttachedToWindow");
            m.setAccessible(true);
            mod.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Object self = chain.getThisObject();
                            if (self instanceof View) {
                                onAttached((View) self);
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
        } catch (Throwable t) {
            UiController.logFile("scanhide: attach hook failed " + t);
        }
    }

    /** 标记模块自己创建的 View 根（面板、弹窗内容）：钩子会跳过整棵子树。 */
    static void markOwn(View root) {
        if (root == null) {
            return;
        }
        synchronized (sOwnRoots) {
            sOwnRoots.add(root);
        }
    }

    /** 构造模块自己的弹窗/面板时临时屏蔽钩子（可嵌套）。 */
    static void suspendUi(boolean on) {
        synchronized (ScanHide.class) {
            sSuspendDepth += on ? 1 : -1;
            if (sSuspendDepth < 0) {
                sSuspendDepth = 0;
            }
            sSuspend = sSuspendDepth > 0;
        }
    }

    static void setNodeListener(NodeListener l) {
        sNodeListener = l;
    }

    private static void onAdded(View child) {
        if (sSuspend || child == null) {
            return;
        }
        try {
            if (isOwn(child)) {
                return;
            }
            List<String[]> rules = sRules;
            if (rules != null && !rules.isEmpty()) {
                Set<View> hits = Collections.newSetFromMap(
                        new IdentityHashMap<View, Boolean>());
                walkNode(child, rules, hits, 0);
                hideHits(hits);
            }
            NodeListener l = sNodeListener;
            if (l != null) {
                l.onNode(child);
            }
        } catch (Throwable t) {
            UiController.logFile("scanhide: onAdded failed " + t);
        }
    }

    private static void onVisible(View v) {
        if (sSuspend || v == null || v.getVisibility() != View.VISIBLE) {
            return;
        }
        try {
            if (isOwn(v)) {
                return;
            }
            List<String[]> rules = sRules;
            if (rules != null && !rules.isEmpty()) {
                boolean hidden = sHidden.containsKey(v);
                if (hidden || matchesAny(v, rules)) {
                    if (matchesAny(v, rules)) {
                        if (!hidden) {
                            sHidden.put(v, View.VISIBLE);
                        }
                        v.setVisibility(View.GONE);
                    } else if (hidden) {
                        // 规则已删/取消勾选：不再由我们接管
                        sHidden.remove(v);
                    }
                }
            }
            NodeListener l = sNodeListener;
            if (l != null) {
                l.onNode(v);
            }
        } catch (Throwable t) {
            UiController.logFile("scanhide: onVisible failed " + t);
        }
    }

    private static void onAttached(View v) {
        if (sSuspend || v == null) {
            return;
        }
        try {
            if (isOwn(v)) {
                return;
            }
            List<String[]> rules = sRules;
            if (rules != null && !rules.isEmpty() && matchesAny(v, rules)) {
                if (v.getVisibility() != View.GONE) {
                    if (!sHidden.containsKey(v)) {
                        sHidden.put(v, v.getVisibility());
                    }
                    v.setVisibility(View.GONE);
                }
            }
            NodeListener l = sNodeListener;
            if (l != null) {
                l.onNode(v);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean matchesAny(View v, List<String[]> rules) {
        for (String[] r : rules) {
            if (r != null && r.length > 0 && matches(v, r[0])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isOwnSelf(View cur) {
        if (cur == null) {
            return true;
        }
        if (cur.getClass().getName().startsWith("com.aloi.mist.")) {
            return true;
        }
        if (PickerOverlay.isOwnView(cur)) {
            return true;
        }
        synchronized (sOwnRoots) {
            return sOwnRoots.contains(cur);
        }
    }

    private static boolean isOwn(View v) {
        int guard = 0;
        for (View cur = v; cur != null && guard++ < 24; ) {
            if (isOwnSelf(cur)) {
                return true;
            }
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }

    private static void hideHits(Set<View> hits) {
        for (View v : hits) {
            if (v == null || v.getVisibility() == View.GONE) {
                continue;
            }
            if (!sHidden.containsKey(v)) {
                sHidden.put(v, v.getVisibility());
            }
            v.setVisibility(View.GONE);
        }
    }

    private static boolean target(Activity a) {
        String p = a.getPackageName();
        return Hosts.isFanqie(p) || Hosts.isCt(p);
    }

    /* ------------------------------------------------------------------ */
    /* 隐藏 / 恢复                                                          */
    /* ------------------------------------------------------------------ */

    static void start(Activity a) {
        sRef = new WeakReference<>(a);
        // 冷启动/回前台第一帧前先同步跑一遍，不等 900ms 轮询，避免首屏闪一下。
        try {
            apply(a);
        } catch (Throwable t) {
            UiController.logFile("scanhide: start apply failed " + t);
        }
        if (!sLoop) {
            sLoop = true;
            UI.postDelayed(LOOP, GAP_MS);
        }
    }

    static void stop(Activity a) {
        if (sRef != null && sRef.get() == a) {
            sLoop = false;
            UI.removeCallbacks(LOOP);
        }
    }

    /** 规则改动后立刻生效一次（面板里勾完就点应用，不必等下一轮）。 */
    static void applyNow(Activity a) {
        try {
            apply(a);
        } catch (Throwable t) {
            UiController.logFile("scanhide: applyNow failed " + t);
        }
    }

    /** 返回当前页面上被隐藏的组件数。 */
    static int apply(Activity a) {
        if (a == null || a.getWindow() == null) {
            return 0;
        }
        View decor = a.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return 0;
        }
        List<String[]> rules = Config.overlayList(a);
        sRules = rules;
        Set<View> hits = Collections.newSetFromMap(new IdentityHashMap<View, Boolean>());
        if (!rules.isEmpty()) {
            walkChildren((ViewGroup) decor, rules, hits, 0);
        }
        // 上一轮藏过、这轮不再命中的：恢复。规则被删/取消勾选就走这条路。
        List<View> stale = new ArrayList<>(sHidden.keySet());
        for (View v : stale) {
            if (v != null && !hits.contains(v)) {
                Integer was = sHidden.remove(v);
                v.setVisibility(was == null ? View.VISIBLE : was);
            }
        }
        hideHits(hits);
        return hits.size();
    }

    private static void walkChildren(ViewGroup g, List<String[]> rules, Set<View> hits, int depth) {
        if (depth > 40) {
            return;
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            walkNode(g.getChildAt(i), rules, hits, depth + 1);
        }
    }

    /**
     * 同步匹配单个节点及其子树。
     *
     * <p>不再用「宽高 > 0」做门槛：addView 当刻视图还没 measure，宽高是 0，必须照样命中，
     * 否则新加的节点会漏过第一帧、露出原貌。已经藏起来的节点（宽高归零）也靠这条继续
     * 命中，避免每轮一放一藏地闪。
     */
    private static void walkNode(View c, List<String[]> rules, Set<View> hits, int depth) {
        if (c == null || depth > 40) {
            return;
        }
        if (isOwnSelf(c)) {
            return;                 // 自家注入的 View 整棵跳过
        }
        if (matchesAny(c, rules)) {
            hits.add(c);
        }
        if (c instanceof ViewGroup) {
            walkChildren((ViewGroup) c, rules, hits, depth);
        }
    }

    /** 番茄这边只认这三种：类名 / 资源 id / 文案（红果专有的 pcls:/bar:/pkg: 不匹配）。 */
    private static boolean matches(View v, String raw) {
        if (raw == null) {
            return false;
        }
        String rule = raw.trim();
        if (rule.isEmpty()) {
            return false;
        }
        if (rule.startsWith("cls:")) {
            String s = rule.substring(4).trim();
            return s.length() >= 4 && v.getClass().getName().endsWith(s);
        }
        if (rule.startsWith("id:")) {
            String s = rule.substring(3).trim();
            return !s.isEmpty() && s.equals(idName(v));
        }
        String expr = rule.startsWith("text:") ? rule.substring(5)
                : (rule.startsWith("@") ? rule.substring(1) : rule);
        if (!(v instanceof TextView)) {
            return false;
        }
        CharSequence cs = ((TextView) v).getText();
        if (cs == null) {
            return false;
        }
        String txt = cs.toString();
        if (txt.isEmpty()) {
            return false;
        }
        for (String k : expr.split("\\|")) {
            k = k.trim();
            if (!k.isEmpty() && txt.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private static String idName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return "";
        }
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "";
        }
    }

    /* ------------------------------------------------------------------ */
    /* 面板：扫描清单                                                       */
    /* ------------------------------------------------------------------ */

    /**
     * 扫当前页面 → 弹勾选清单 → 应用。
     *
     * <p>扫描本身复用 {@code UiController.scanBlocks}（纯结构遍历，与红果无关）；
     * 勾选状态以「清单里已有这条规则」为准，所以再次扫描能继续在旧清单上增删。
     *
     * @param onApplied 应用后的回调（面板用来刷新「已隐藏 N 项」）
     */
    static void scanDialog(final Activity a, final Runnable onApplied) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final List<String[]> blocks;
        try {
            blocks = UiController.scanBlocks(a);
        } catch (Throwable t) {
            UiController.logFile("scanhide: scan failed " + t);
            Toast.makeText(a, "扫描失败：" + t, Toast.LENGTH_SHORT).show();
            return;
        }
        if (blocks.isEmpty()) {
            suspendUi(true);
            try {
                AlertDialog d = new AlertDialog.Builder(a)
                        .setTitle("扫描当前页面")
                        .setMessage("没有扫描到可单独隐藏的组件。\n（Compose 绘制的区域在这一层拿不到节点。）")
                        .setPositiveButton("好", null)
                        .show();
                if (d.getWindow() != null) {
                    markOwn(d.getWindow().getDecorView());
                }
            } finally {
                suspendUi(false);
            }
            return;
        }

        final List<String[]> existing = Config.overlayList(a);
        final String[] labels = new String[blocks.size()];
        final boolean[] checked = new boolean[blocks.size()];
        for (int i = 0; i < blocks.size(); i++) {
            String[] b = blocks.get(i);
            String[] n = Names.describe(b[1] + " " + b[0]);
            labels[i] = n[0] + " " + n[1] + "\n" + b[0];
            checked[i] = contains(existing, b[1]);
        }

        suspendUi(true);
        try {
            AlertDialog d = new AlertDialog.Builder(a)
                    .setTitle("扫描到 " + blocks.size() + " 个组件（勾选即隐藏）")
                    .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which, boolean isChecked) {
                            checked[which] = isChecked;
                        }
                    })
                    .setNegativeButton("取消", null)
                    .setPositiveButton("应用", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            save(a, blocks, checked, existing);
                            applyNow(a);
                            if (onApplied != null) {
                                onApplied.run();
                            }
                        }
                    })
                    .show();
            if (d.getWindow() != null) {
                markOwn(d.getWindow().getDecorView());
            }
        } finally {
            suspendUi(false);
        }
    }

    private static void save(Activity a, List<String[]> blocks, boolean[] checked,
                             List<String[]> existing) {
        List<String[]> out = new ArrayList<>();
        // 旧清单里这次没扫到的规则原样保留（比如别的页面藏的），别一应用就清空
        Set<String> scanned = new java.util.HashSet<>();
        for (String[] b : blocks) {
            scanned.add(b[1]);
        }
        for (String[] it : existing) {
            if (it != null && it.length >= 3 && !scanned.contains(it[0])) {
                out.add(it);
            }
        }
        for (int i = 0; i < blocks.size(); i++) {
            if (checked[i]) {
                String rule = blocks.get(i)[1];
                if (contains(out, rule)) {
                    continue;
                }
                out.add(new String[]{rule, "1", "100"});
            }
        }
        Config.setOverlayList(a, out);
        UiController.logFile("scanhide: applied " + out.size() + " rules");
    }

    private static boolean contains(List<String[]> list, String rule) {
        for (String[] it : list) {
            if (it != null && it.length > 0 && TextUtils.equals(it[0], rule)) {
                return true;
            }
        }
        return false;
    }

    /** 面板显示「已隐藏 N 项」用。 */
    static int count(Activity a) {
        try {
            return Config.overlayList(a).size();
        } catch (Throwable t) {
            return 0;
        }
    }

    static void clear(Activity a) {
        Config.setOverlayList(a, new ArrayList<String[]>());
        applyNow(a);
        UiController.logFile("scanhide: cleared");
    }
}

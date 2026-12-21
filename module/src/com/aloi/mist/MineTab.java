package com.aloi.mist;

import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 「我的」页净化。
 *
 * <h3>为什么这里不做 View 隐藏</h3>
 * 红果 7.3.9.32 的「我的」页面整块是 <b>Compose</b> 渲染的，实测视图树只有：
 * <pre>
 *   pw3.j > pw3.m > FrameLayout > androidx.compose.ui.platform.ComposeView(id=ck0, 959x2670)
 *                                  └─ AndroidComposeView / r0   （下面是空的，没有任何子 View）
 * </pre>
 * 右侧抽屉（☰ 菜单）同样如此：{@code NavigationView(id=gc5) > NavigationMenuView > ComposeView(ck0)}。
 * Compose 不管内部画了多少东西，在 View 层永远是「一个」节点 ——
 * 所以「按文案找节点 → GONE」这套机制（{@link UiController} 的槽位/自定义清单）
 * 对这两处<b>完全不适用</b>。
 *
 * <h3>游戏中心（AB 配置，兼容旧版 View 我的页）</h3>
 * <pre>
 *   settings key : eggplant_my_tab_game_center
 *   模型         : EggplantMyTabGame { @SerializedName("enable") boolean enable }
 *   读取入口     : IEggplantMyTabGame$$Impl.getConfig()
 *   注册         : SsConfigMgr.prepareAB("eggplant_my_tab_game_center", 模型, 接口)
 * </pre>
 * hook {@code getConfig()} 返回 {@code new EggplantMyTabGame(false)} 即可。
 *
 * <h3>7.4 KMP 我的页金刚位（订单 / 消息 / 游戏 / 福利 / 追更 …）</h3>
 * KMP 页面由 {@code com.dragon.read.kmp.mine.page.data.m.a(...)} 生成
 * {@code List<g96.i>}：每张金刚位卡是 {@code g96.i$b}（内部 {@code a} 是
 * {@code g96.h}，其 {@code a} 字段就是 {@code JgZoneItemId} 枚举），
 * 「更多功能」卡是 {@code g96.i$c}，Banner 是 {@code g96.i$a}。
 * 这里在返回列表处按 {@link Config#mineJgMask} 过滤掉命中的金刚位；
 * {@code m.a} 的调用方 {@code m.b} 也会走到同一方法，所以一处过滤即可。
 * 过滤只删列表项，不碰 Banner / 其它非金刚位节点。
 *
 * <p>注意：拿不到 Context（配置未初始化）时按「不拦」处理 —— 这条路是纯 UI 净化，
 * 宁可漏拦也不要因为包内其它逻辑拿到 null 而出错。
 */
final class MineTab {

    private static final String CLS_GAME_IFACE_IMPL =
            "com.dragon.read.component.biz.impl.IEggplantMyTabGame$$Impl";
    private static final String CLS_GAME_MODEL =
            "com.dragon.read.component.biz.impl.EggplantMyTabGame";
    /**
     * 7.4 KMP 我的页数据构造类：
     * <ul>
     *   <li>国内 7.4.7.32：{@code com.dragon.read.kmp.mine.page.data.m}，
     *       {@code a(List, List, t, k, boolean, boolean, Map)} 7 参</li>
     *   <li>Google Play 7.4.3.32：{@code com.dragon.read.kmp.mine.page.data.h}，
     *       {@code a(List, List, n, f, boolean, boolean)} 6 参</li>
     * </ul>
     * 两者返回的都是「我的页函数列表」，条目结构一致（Function 项内含 JgZoneItemId）。
     */
    private static final String[] MINE_PAGE_DATA_CLASSES = {
            "com.dragon.read.kmp.mine.page.data.m",
            "com.dragon.read.kmp.mine.page.data.h",
    };

    /** 非金刚位条目（Banner 等）的哨兵值。 */
    private static final int NOT_JG = Integer.MIN_VALUE;

    private static volatile boolean sInit;
    private static volatile String sStatus;
    private static volatile String sLastLog;

    private MineTab() {
    }

    static String status() {
        return sStatus;
    }

    static void hook(XposedModule mod, ClassLoader cl) {
        if (sInit) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("game=").append(hookGameCenter(mod, cl));
        sb.append(" jg=").append(hookMineList(mod, cl));
        sb.append(" legacy=").append(hookLegacyMineList(mod, cl));
        sStatus = sb.toString();
        sInit = true;
        UiController.logFile("mine: hook " + sStatus);
    }

    private static String hookGameCenter(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> impl = RGModule.tryLoad(cl, CLS_GAME_IFACE_IMPL);
            Class<?> model = RGModule.tryLoad(cl, CLS_GAME_MODEL);
            if (impl == null || model == null) {
                return "absent";
            }
            final Constructor<?> ctor = model.getConstructor(boolean.class);
            Method getConfig = impl.getDeclaredMethod("getConfig");
            getConfig.setAccessible(true);
            mod.hook(getConfig)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!hideGameCenter()) {
                            return chain.proceed();
                        }
                        try {
                            // 每次都新建：模型是不可变对象（final 字段），且调用方可能会
                            // 把返回值缓存下来，返回同一个实例没有额外收益。
                            return ctor.newInstance(false);
                        } catch (Throwable t) {
                            UiController.logFile("mine: game ctor failed " + t);
                            return chain.proceed();
                        }
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("mine: game hook failed " + t);
            return "fail";
        }
    }

    /**
     * hook 7.4 KMP 我的页函数列表构造器，按掩码删掉要隐藏的金刚位条目。
     *
     * <p>方法签名 {@code List a(List, List, t, k, boolean, boolean, Map)}：
     * 按「名字 a + 7 参数 + 返回 List」定位，不写死参数类型（t/k 都是混淆短名）。
     */
    private static String hookMineList(XposedModule mod, ClassLoader cl) {
        try {
            Method target = null;
            for (String cn : MINE_PAGE_DATA_CLASSES) {
                Class<?> data = RGModule.tryLoad(cl, cn);
                if (data == null) {
                    continue;
                }
                for (Method mm : data.getDeclaredMethods()) {
                    if (!"a".equals(mm.getName())) {
                        continue;
                    }
                    Class<?>[] ps = mm.getParameterTypes();
                    if (ps.length >= 5 && ps.length <= 8
                            && List.class.isAssignableFrom(mm.getReturnType())) {
                        // 优先 7 参（国内 7.4.7.32），其次 6 参（GP 7.4.3.32）
                        if (target == null || ps.length == 7) {
                            target = mm;
                        }
                    }
                }
                if (target != null) {
                    break;
                }
            }
            if (target == null) {
                return "no-method";
            }
            UiController.logFile("mine: jg target=" + target.getDeclaringClass().getName()
                    + "." + target.getName() + "/" + target.getParameterCount());
            mod.hook(target)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            if (!sHitLogged) {
                                sHitLogged = true;
                                UiController.logFile("mine: jg hit n="
                                        + (res instanceof List ? ((List<?>) res).size() : -1));
                            }
                            return filterJg(res);
                        } catch (Throwable t) {
                            UiController.logFile("mine: jg filter failed " + t);
                            return res;
                        }
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("mine: jg hook failed " + t);
            return "fail";
        }
    }

    private static Object filterJg(Object res) {
        if (!(res instanceof List)) {
            return res;
        }
        List<?> src = (List<?>) res;
        if (src.isEmpty()) {
            return res;
        }
        Context c = UiController.appCtx();
        if (c == null) {
            logNoCtxOnce();
            return res;
        }
        int mask = Config.mineJgMask(c);
        logItemsIfChanged(src, mask);
        if (mask == 0) {
            return res;
        }
        ArrayList<Object> kept = null;
        for (int i = 0; i < src.size(); i++) {
            Object item = src.get(i);
            int id = jgIdOf(item);
            boolean hide = id != NOT_JG && id >= 0 && id < 31 && (mask & (1 << id)) != 0;
            if (hide) {
                if (kept == null) {
                    kept = new ArrayList<>(src.size());
                    for (int k = 0; k < i; k++) {
                        kept.add(src.get(k));
                    }
                }
            } else if (kept != null) {
                kept.add(item);
            }
        }
        return kept == null ? res : kept;
    }

    /**
     * 取列表项的「金刚位 id」：函数项返回 {@code JgZoneItemId.value}，
     * 「更多功能」卡返回借用的 bit1（1），Banner / 其它项返回 {@link #NOT_JG}。
     *
     * <p>宿主类被混淆，这里按结构读：item 的 {@code a()} 文本为
     * {@code "function:<枚举名>"} 或 {@code "mine-function-more"}；
     * 函数项再从 {@code g96.h.a} 枚举的 {@code value} 字段拿真实 id。
     */
    private static int jgIdOf(Object item) {
        if (item == null) {
            return NOT_JG;
        }
        String tag;
        try {
            Method tagM = item.getClass().getMethod("a");
            if (tagM.getParameterCount() != 0) {
                return NOT_JG;
            }
            Object t = tagM.invoke(item);
            if (!(t instanceof String)) {
                return NOT_JG;
            }
            tag = (String) t;
        } catch (Throwable t) {
            return NOT_JG;
        }
        if ("mine-function-more".equals(tag)) {
            return Config.JG_MORE;
        }
        if (!tag.startsWith("function:")) {
            return NOT_JG;   // Banner 等非金刚位项原样保留
        }
        try {
            for (Field f : item.getClass().getFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object inner = f.get(item);
                if (inner == null || inner instanceof String || inner instanceof List) {
                    continue;
                }
                for (Field hf : inner.getClass().getFields()) {
                    if (Modifier.isStatic(hf.getModifiers())) {
                        continue;
                    }
                    Object idEnum = hf.get(inner);
                    if (idEnum == null || !idEnum.getClass().isEnum()) {
                        continue;
                    }
                    try {
                        Field vf = idEnum.getClass().getField("value");
                        if (vf.getType() == int.class) {
                            return vf.getInt(idEnum);
                        }
                    } catch (Throwable ignored) {
                    }
                    return jgIdByName(String.valueOf(idEnum));
                }
            }
        } catch (Throwable ignored) {
        }
        return jgIdByName(tag.substring("function:".length()));
    }

    /** JgZoneItemId 枚举名 → value（兜底；与 7.4.7.32 一致）。 */
    private static int jgIdByName(String name) {
        if ("Gold".equals(name)) {
            return 0;
        }
        if ("Order".equals(name)) {
            return 2;
        }
        if ("Message".equals(name)) {
            return 3;
        }
        if ("Withdraw".equals(name)) {
            return 4;
        }
        if ("Appointment".equals(name)) {
            return 6;
        }
        if ("GameCenter".equals(name)) {
            return 16;
        }
        if ("FollowUpdate".equals(name)) {
            return 17;
        }
        if ("Coupon".equals(name)) {
            return 18;
        }
        return NOT_JG;   // Unknown / 宿主新增项：不认识就不动
    }

    /**
     * Google Play 7.4.3.32 的「我的」页仍走旧版 View 体系
     * {@code HongguoMineFragmentV2}，金刚位由 {@code eh(boolean)} / {@code fh()} /
     * {@code gh(boolean)} 生成 {@code List<f74.m>}，条目是 {@code g74.*} 视图模型。
     * 这里在返回列表处按类型过滤，与 KMP 版共用同一份 {@link Config#mineJgMask}。
     */
    private static final String CLS_LEGACY_MINE =
            "com.dragon.read.component.biz.impl.mine.HongguoMineFragmentV2";

    private static boolean sNoCtxLogged;
    private static volatile boolean sHitLogged;
    private static volatile boolean sLegacyHitLogged;
    private static volatile String sLastLegacyLog;

    private static String hookLegacyMineList(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl, CLS_LEGACY_MINE);
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            for (Method mm : cls.getDeclaredMethods()) {
                String name = mm.getName();
                boolean want = (("eh".equals(name) || "gh".equals(name)) && mm.getParameterCount() == 1)
                        || ("fh".equals(name) && mm.getParameterCount() == 0);
                if (!want || !List.class.isAssignableFrom(mm.getReturnType())) {
                    continue;
                }
                final Method target = mm;
                target.setAccessible(true);
                mod.hook(target)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object res = chain.proceed();
                            try {
                                if (!sLegacyHitLogged) {
                                    sLegacyHitLogged = true;
                                    UiController.logFile("mine: jg legacy hit " + target.getName()
                                            + " n=" + (res instanceof List ? ((List<?>) res).size() : -1));
                                }
                                return filterLegacyJg(res);
                            } catch (Throwable t) {
                                UiController.logFile("mine: jg legacy filter failed " + t);
                                return res;
                            }
                        });
                n++;
            }
            return n > 0 ? "ok" + n : "no-method";
        } catch (Throwable t) {
            UiController.logFile("mine: jg legacy hook failed " + t);
            return "fail";
        }
    }

    private static Object filterLegacyJg(Object res) {
        if (!(res instanceof List)) {
            return res;
        }
        List<?> src = (List<?>) res;
        if (src.isEmpty()) {
            return res;
        }
        Context c = UiController.appCtx();
        if (c == null) {
            logNoCtxOnce();
            return res;
        }
        int mask = Config.mineJgMask(c);
        logLegacyIfChanged(src, mask);
        if (mask == 0) {
            return res;
        }
        ArrayList<Object> kept = null;
        for (int i = 0; i < src.size(); i++) {
            Object item = src.get(i);
            int id = legacyJgIdOf(item);
            boolean hide = id != NOT_JG && id >= 0 && id < 31 && (mask & (1 << id)) != 0;
            if (hide) {
                if (kept == null) {
                    kept = new ArrayList<>(src.size());
                    for (int k = 0; k < i; k++) {
                        kept.add(src.get(k));
                    }
                }
            } else if (kept != null) {
                kept.add(item);
            }
        }
        return kept == null ? res : kept;
    }

    /** 旧版 View 金刚位条目类型 → JgZoneItemId.value（含子类 model.j extends g74.g0）。 */
    private static int legacyJgIdOf(Object item) {
        if (item == null) {
            return NOT_JG;
        }
        for (Class<?> k = item.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            String n = k.getName();
            if ("g74.n".equals(n)) {
                return Config.JG_GOLD;
            }
            if ("g74.k".equals(n) || "g74.q0".equals(n)) {
                return Config.JG_ORDER;
            }
            if ("g74.n0".equals(n)) {
                return Config.JG_MESSAGE;
            }
            if ("g74.f".equals(n)) {
                return Config.JG_WITHDRAW;
            }
            if ("g74.w".equals(n)) {
                return Config.JG_APPOINTMENT;
            }
            if ("g74.g0".equals(n)) {
                return Config.JG_GAME_CENTER;
            }
            if ("g74.u".equals(n)) {
                return Config.JG_FOLLOW_UPDATE;
            }
            if ("g74.u0".equals(n)) {
                return Config.JG_MORE;
            }
        }
        return NOT_JG;
    }

    private static void logLegacyIfChanged(List<?> list, int mask) {
        StringBuilder sb = new StringBuilder();
        for (Object o : list) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(o == null ? "null" : o.getClass().getSimpleName());
            int id = legacyJgIdOf(o);
            if (id != NOT_JG) {
                sb.append("(id=").append(id).append(')');
            }
        }
        String sig = sb + " mask=" + Integer.toHexString(mask);
        if (sig.equals(sLastLegacyLog)) {
            return;
        }
        sLastLegacyLog = sig;
        UiController.logFile("mine: jg legacy " + sig);
    }

    private static void logNoCtxOnce() {
        if (!sNoCtxLogged) {
            sNoCtxLogged = true;
            UiController.logFile("mine: jg no appCtx");
        }
    }

    /** 列表内容或掩码变化时留一条日志，便于真机核对 id 与开关是否生效。 */
    private static void logItemsIfChanged(List<?> list, int mask) {
        StringBuilder sb = new StringBuilder();
        for (Object o : list) {
            String tag;
            try {
                tag = String.valueOf(o.getClass().getMethod("a").invoke(o));
            } catch (Throwable t) {
                tag = "?";
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(tag);
            int id = jgIdOf(o);
            if (id != NOT_JG) {
                sb.append("(id=").append(id).append(')');
            }
        }
        String sig = sb + " mask=" + Integer.toHexString(mask);
        if (sig.equals(sLastLog)) {
            return;
        }
        sLastLog = sig;
        UiController.logFile("mine: jg " + sig);
    }

    private static boolean hideGameCenter() {
        Context c = UiController.appCtx();
        return c != null && Config.hideGameCenter(c);
    }
}

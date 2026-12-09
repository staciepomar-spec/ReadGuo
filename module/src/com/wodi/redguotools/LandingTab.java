package com.wodi.redguotools;

import android.app.Activity;
import android.content.Intent;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 默认落地页：冷启动时直接落到用户指定的底部 tab。
 *
 * <p>宿主在 {@code MainFragmentActivity} 里用
 * {@code getIntent().getIntExtra("key_default_tab", 默认值)} 决定初始 tab，
 * 只有外部跳转（通知、金币入口、书架直达等）才会带 {@code tabName} /
 * {@code key_default_tab}。所以这里只替换「两者都没有」的那条路径：
 * 有参数时保持宿主原本的跳转目标，不吃掉别处的深层链接。
 *
 * <p>hook 点是「无参 + 返回 BottomTabBarItemType」的方法（7.3.9.32 里叫 {@code W1()}）。
 * 按签名找而不是按名字，混淆名换了也不影响。
 */
public final class LandingTab {

    private static final String CLS_MAIN = "com.dragon.read.pages.main.MainFragmentActivity";
    private static final String CLS_ENUM = "com.dragon.read.rpc.model.BottomTabBarItemType";

    /**
     * 面板可选值 → 名称。值与 7.3.9.32 的 {@code BottomTabBarItemType} 一一对应：
     * 红果底部只有三个主 tab，实测 7=首页（VideoSeriesFeedTab 推荐流）、
     * 0=剧场（BookStore 被改造成剧场）、4=我的（MyProfile）。
     * 1/2/3/9/10 是宿主内部 tab，不在底栏露出，不提供。
     */
    public static final int[] VALUES = {-1, 7, 0, 4};
    public static final String[] NAMES = {"跟随宿主", "首页", "剧场", "我的"};

    private LandingTab() {
    }

    /** 早期（onPackageReady）文件日志可能还不能写，同时打 logcat 便于诊断。 */
    private static void log(String msg) {
        android.util.Log.i("RGToolsLanding", msg);
        UiController.logFile("landing: " + msg);
    }

    public static void hook(XposedModule mod, ClassLoader cl) {
        final Class<?> main;
        final Class<?> en;
        try {
            main = Class.forName(CLS_MAIN, false, cl);
            en = Class.forName(CLS_ENUM, false, cl);
        } catch (Throwable t) {
            log("宿主类不存在，跳过 (" + t + ")");
            return;
        }

        Method target = null;
        try {
            for (Method m : main.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0 && m.getReturnType() == en) {
                    target = m;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (target == null) {
            log("未找到返回 BottomTabBarItemType 的无参方法");
            return;
        }
        target.setAccessible(true);

        mod.hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (!(self instanceof Activity)) {
                            return r;
                        }
                        Activity a = (Activity) self;
                        Intent it = a.getIntent();
                        if (it != null && (it.hasExtra("tabName") || it.hasExtra("key_default_tab"))) {
                            return r;      // 外部指定了目标页，不接管
                        }
                        int tab = Config.landingTab(a);
                        if (tab < 0) {
                            return r;
                        }
                        Object e = enumOf(en, tab);
                        if (e != null && e != r) {
                            log("tab -> " + tab);
                            return e;
                        }
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
        log("hooked " + target.getName() + " @ " + cl);
    }

    /**
     * 主界面出现后按配置切一次 tab。
     *
     * <p>W1() 只管埋点与 onNewIntent，冷启动的初始 tab 不走它（7.3.9.32 实测），
     * 所以在 {@code UiController.onActivityCreated} 里做「后置切换」：
     * 调宿主自己的 {@code u2(BottomTabBarItemType, boolean)}。
     */
    static void maybeApply(final Activity a) {
        if (a == null || sApplied) {
            return;
        }
        if (!"com.dragon.read.pages.main.MainFragmentActivity".equals(a.getClass().getName())) {
            return;
        }
        Intent it = a.getIntent();
        // 宿主 Splash 冷启动时会把默认落点写成 tabName=seriesmall（推荐流），
        // 这不是「外部跳转」，不能因此放弃接管；只有别的 tabName 才算用户/外链指定。
        String tabName = it == null ? null : it.getStringExtra("tabName");
        boolean external = tabName != null && tabName.length() > 0
                && !"seriesmall".equalsIgnoreCase(tabName);
        if (!external && it != null && it.hasExtra("key_default_tab")) {
            external = true;
        }
        if (external) {
            log("skip: external tabName=" + tabName);
            return;
        }
        final int tab = Config.landingTab(a);
        if (tab < 0) {
            return;
        }
        sApplied = true;
        try {
            ClassLoader cl = a.getClassLoader();
            Class<?> en = Class.forName("com.dragon.read.rpc.model.BottomTabBarItemType", false, cl);
            final Object e = enumOf(en, tab);
            final Method sw = methodSwitch(a.getClass(), en);
            if (e == null || sw == null) {
                log("skip apply e=" + e + " switch=" + sw);
                return;
            }
            a.getWindow().getDecorView().postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        invokeSwitch(a, sw, e);
                        log("applied tab " + tab + " via " + sw.getName()
                                + "/" + sw.getParameterCount());
                    } catch (Throwable t) {
                        log("apply fail " + t);
                    }
                }
            }, 800L);
        } catch (Throwable t) {
            log("maybeApply fail " + t);
        }
    }

    /** 进程内只主动切一次，避免每次回主界面都跳。 */
    private static volatile boolean sApplied;

    /**
     * 宿主切 tab 的入口。签名随版本变化，按「形参类型」找而不是按名字找：
     * <ul>
     *   <li>7.3.x：{@code u2(BottomTabBarItemType, boolean)}</li>
     *   <li>7.4.7.32：2 参版本改名为 {@code p2}，其内部转调
     *       {@code q2(类型, boolean, boolean, String, boolean, boolean)}</li>
     * </ul>
     * 因此优先按签名找 2 参方法（名字优先 p2 / u2），找不到再退 4 参 / 6 参。
     */
    private static Method methodSwitch(Class<?> main, Class<?> en) {
        // 1) 已知名字优先（跨版本可预测，副作用完整）
        String[][] known = {
                {"u2", "2"}, {"p2", "2"}, {"v2", "4"}, {"q2", "6"},
        };
        for (String[] k : known) {
            try {
                Method m;
                if ("2".equals(k[1])) {
                    m = main.getDeclaredMethod(k[0], en, boolean.class);
                } else if ("4".equals(k[1])) {
                    m = main.getDeclaredMethod(k[0], en, boolean.class, boolean.class, String.class);
                } else {
                    m = main.getDeclaredMethod(k[0], en, boolean.class, boolean.class,
                            String.class, boolean.class, boolean.class);
                }
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        // 2) 兜底：按形参类型找（2 参优先，其次 4 参、6 参）
        Method bySig2 = null;
        Method bySig4 = null;
        Method bySig6 = null;
        try {
            for (Method m : main.getDeclaredMethods()) {
                if (m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 2 && ps[0] == en && ps[1] == boolean.class && bySig2 == null) {
                    bySig2 = m;
                } else if (ps.length == 4 && ps[0] == en && ps[1] == boolean.class
                        && ps[2] == boolean.class && ps[3] == String.class && bySig4 == null) {
                    bySig4 = m;
                } else if (ps.length == 6 && ps[0] == en && ps[1] == boolean.class
                        && ps[2] == boolean.class && ps[3] == String.class
                        && ps[4] == boolean.class && ps[5] == boolean.class && bySig6 == null) {
                    bySig6 = m;
                }
            }
        } catch (Throwable ignored) {
        }
        Method pick = bySig2 != null ? bySig2 : (bySig4 != null ? bySig4 : bySig6);
        if (pick != null) {
            pick.setAccessible(true);
        }
        return pick;
    }

    /** 按找到的方法形参个数传参。 */
    private static void invokeSwitch(Object a, Method m, Object e) throws Exception {
        int n = m.getParameterCount();
        if (n == 2) {
            m.invoke(a, e, false);
        } else if (n == 4) {
            m.invoke(a, e, false, false, "");
        } else {
            m.invoke(a, e, false, false, "", false, false);
        }
    }

    /** 反射调用宿主枚举的 {@code b(int)}（value → 枚举常量）。 */
    private static Object enumOf(Class<?> en, int value) {
        try {
            Method b = en.getDeclaredMethod("b", int.class);
            b.setAccessible(true);
            return b.invoke(null, value);
        } catch (Throwable t) {
            return null;
        }
    }
}

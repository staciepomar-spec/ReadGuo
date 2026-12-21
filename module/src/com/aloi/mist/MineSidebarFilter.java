package com.aloi.mist;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 「我的」页右侧边栏（右上角 ☰ 菜单）自定义隐藏。
 *
 * <p>7.4.7.32 的侧边栏条目由
 * {@code com.dragon.read.kmp.mine.sidebar.MineSidebarController.e()} 计算并写入
 * StateFlow；列表项模型 {@code com.dragon.read.kmp.mine.model.n} 的字段：
 * <ul>
 *   <li>{@code a}: Integer cellType（对应 {@code MyTabCellType.value}）</li>
 *   <li>{@code b}: String cellName（侧边栏显示标题）</li>
 * </ul>
 * 这里 hook {@code e()} 的返回值，按配置过滤后交给宿主写入 StateFlow，
 * 不修改 Controller 内部的原始列表（恢复显示时重新计算即可还原）。
 * 同时记住 Controller 实例，设置里切换开关时调用 {@code g()} 重新发一次状态，
 * 让已打开的侧边栏立即重组生效，无需重启红果。
 *
 * <p>类/方法/字段名按 7.4.7.32 混淆短名反射读取，找不到时静默放行。
 */
final class MineSidebarFilter {

    private static final String CLS_CONTROLLER =
            "com.dragon.read.kmp.mine.sidebar.MineSidebarController";

    private static volatile boolean sInit;
    private static volatile String sStatus = "init";
    private static volatile String sLastLog;
    private static volatile Object sController;
    private static volatile Method sRefreshMethod;

    private MineSidebarFilter() {
    }

    static String status() {
        return sStatus;
    }

    static void hook(XposedModule mod, ClassLoader cl) {
        if (sInit) {
            return;
        }
        sInit = true;
        try {
            Class<?> ctrl = RGModule.tryLoad(cl, CLS_CONTROLLER);
            if (ctrl == null) {
                sStatus = "absent";
                UiController.logFile("mine-sidebar: hook " + sStatus);
                return;
            }
            Method target = null;
            for (Method m : ctrl.getDeclaredMethods()) {
                if ("e".equals(m.getName()) && m.getParameterCount() == 0
                        && List.class.isAssignableFrom(m.getReturnType())) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                sStatus = "no e()";
                UiController.logFile("mine-sidebar: hook " + sStatus);
                return;
            }
            try {
                Method g = ctrl.getDeclaredMethod("g");
                g.setAccessible(true);
                sRefreshMethod = g;
            } catch (Throwable ignored) {
            }
            target.setAccessible(true);
            mod.hook(target)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            sController = chain.getThisObject();
                            if (!(res instanceof List)) {
                                return res;
                            }
                            List<?> raw = (List<?>) res;
                            Context c = UiController.appCtx();
                            int mask = c != null ? Config.mineSidebarHideMask(c) : 0;
                            logIfChanged(raw, mask);
                            if (mask == 0) {
                                return res;
                            }
                            List<Object> filtered = filter(raw, c);
                            return filtered != null ? filtered : res;
                        } catch (Throwable t) {
                            UiController.logFile("mine-sidebar: filter failed " + t);
                            return res;
                        }
                    });
            sStatus = "ok";
            UiController.logFile("mine-sidebar: hook " + sStatus);
        } catch (Throwable t) {
            UiController.logFile("mine-sidebar: hook failed " + t);
            sStatus = "fail";
        }
    }

    /** 设置开关变化后让 Controller 重新计算并推送一次状态（无实例时忽略）。 */
    static void refresh() {
        Object ctrl = sController;
        if (ctrl == null) {
            return;
        }
        try {
            Method g = sRefreshMethod;
            if (g == null) {
                g = ctrl.getClass().getDeclaredMethod("g");
                g.setAccessible(true);
                sRefreshMethod = g;
            }
            g.invoke(ctrl);
        } catch (Throwable t) {
            UiController.logFile("mine-sidebar: refresh failed " + t);
        }
    }

    /** 返回过滤后的新列表；没有任何条目被隐藏时返回 null（沿用原列表）。 */
    private static List<Object> filter(List<?> src, Context c) {
        ArrayList<Object> out = null;
        for (int i = 0; i < src.size(); i++) {
            Object item = src.get(i);
            int cellType = cellTypeOf(item);
            boolean hide = cellType != Integer.MIN_VALUE
                    && Config.mineSidebarHiddenCell(c, cellType);
            if (hide) {
                if (out == null) {
                    out = new ArrayList<>(src.size());
                    for (int k = 0; k < i; k++) {
                        out.add(src.get(k));
                    }
                }
            } else if (out != null) {
                out.add(item);
            }
        }
        return out;
    }

    private static int cellTypeOf(Object item) {
        if (item == null) {
            return Integer.MIN_VALUE;
        }
        try {
            Field f = item.getClass().getField("a");
            Object v = f.get(item);
            return v instanceof Integer ? (Integer) v : Integer.MIN_VALUE;
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    private static String titleOf(Object item) {
        if (item == null) {
            return "";
        }
        try {
            Field f = item.getClass().getField("b");
            Object v = f.get(item);
            return v instanceof String ? (String) v : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static void logIfChanged(List<?> list, int mask) {
        StringBuilder sb = new StringBuilder();
        sb.append("items=[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Object item = list.get(i);
            int id = cellTypeOf(item);
            sb.append(id == Integer.MIN_VALUE ? "?" : String.valueOf(id))
                    .append(':').append(titleOf(item));
        }
        sb.append("] mask=").append(Integer.toHexString(mask));
        String sig = sb.toString();
        if (sig.equals(sLastLog)) {
            return;
        }
        sLastLog = sig;
        UiController.logFile("mine-sidebar: " + sig);
    }
}

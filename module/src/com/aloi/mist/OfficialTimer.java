package com.aloi.mist;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 宿主官方「定时关闭」控制器（ScheduledStopPlayController）的反射封装。
 *
 * <p>红果 7.4.x 的官方定时控制器是同一套静态结构：
 * <ul>
 *   <li>GP 7.4.3.32：{@code xn4.i}</li>
 *   <li>国内 7.4.7.32：{@code ix4.i}</li>
 *   <li>旧版（7.3.x）：{@code yr4.i} / {@code vm4.i}</li>
 * </ul>
 * 字段含义（两版一致）：
 * <pre>
 *   e = 当前模式 ScheduledStopPlayOptionType（CLOSED / PLAY_CURRENT_SERIES / FIXED_TIME / DIY_TIME）
 *   d = 剩余秒数（long，倒计时模式有效）
 *   f = BehaviorSubject 状态流（UI 订阅它刷新选中项）
 *   g = PublishSubject 选择下发（官方弹窗点选项时往这里 onNext(Pair(枚举, 秒数))）
 *   h = PublishSubject 归零事件（倒计时到 0 时 onNext(new l())）
 * </pre>
 *
 * <p>模块的定时入口直接复用这套控制器：固定时长 / 自定义交给宿主倒计时，到点由
 * {@link SleepTimer} 的归零标记钩子负责熄屏；「播完本剧」交给宿主在最后一集播完时停播，
 * {@link SleepTimer} 在 f5() 钩子里补熄屏。这样行为与官方一致，也不再自己维护一套计时器。
 */
final class OfficialTimer {

    private static final String[] CONTROLLER_CLASSES = {
            // 国内 7.4.7.32
            "ix4.i",
            // Play 7.4.3.32
            "xn4.i",
            // 旧版（7.3.x）
            "yr4.i",
            "vm4.i",
    };

    private static boolean sInit;
    private static Class<?> sCtrl;
    private static Object sClosed;
    private static Object sSeries;
    private static Object sFixed;
    private static Object sDiy;
    private static Object sSubjectG;
    private static Field sFieldD;
    private static Field sFieldE;
    private static Constructor<?> sPairCtor;
    private static Method sOnNext;

    private OfficialTimer() {
    }

    static synchronized void init(ClassLoader cl) {
        if (sInit) {
            return;
        }
        sInit = true;
        if (cl == null) {
            return;
        }
        for (String cn : CONTROLLER_CLASSES) {
            try {
                Class<?> c = RGModule.tryLoad(cl, cn);
                if (c == null) {
                    continue;
                }
                Field fe = c.getDeclaredField("e");
                if (!Modifier.isStatic(fe.getModifiers())) {
                    continue;
                }
                Class<?> en = fe.getType();
                if (!en.isEnum() || !en.getName().endsWith("ScheduledStopPlayOptionType")) {
                    continue;   // 同名混淆类（例如 GP 的 ix4.i 是别的业务）直接跳过
                }
                Field fg = c.getDeclaredField("g");
                Field fd = c.getDeclaredField("d");
                if (!Modifier.isStatic(fg.getModifiers()) || !Modifier.isStatic(fd.getModifiers())) {
                    continue;
                }
                fe.setAccessible(true);
                fg.setAccessible(true);
                fd.setAccessible(true);
                Object g = fg.get(null);
                if (g == null) {
                    continue;
                }
                Method onNext = null;
                for (Method m : g.getClass().getMethods()) {
                    if ("onNext".equals(m.getName()) && m.getParameterCount() == 1) {
                        onNext = m;
                        break;
                    }
                }
                if (onNext == null) {
                    continue;
                }
                Class<?> pairCls = Class.forName("kotlin.Pair", false, cl);
                Constructor<?> pairCtor = pairCls.getConstructor(Object.class, Object.class);
                sCtrl = c;
                sFieldE = fe;
                sFieldD = fd;
                sSubjectG = g;
                sOnNext = onNext;
                sPairCtor = pairCtor;
                sClosed = en.getField("CLOSED").get(null);
                sSeries = en.getField("PLAY_CURRENT_SERIES").get(null);
                sFixed = en.getField("FIXED_TIME").get(null);
                sDiy = en.getField("DIY_TIME").get(null);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    static boolean available() {
        return sCtrl != null;
    }

    static String controllerName() {
        return sCtrl == null ? null : sCtrl.getName();
    }

    static Class<?> controllerClass() {
        return sCtrl;
    }

    /** 控制器同包的归零标记类名（xn4.i → xn4.l / ix4.i → ix4.l），供 SleepTimer 挂熄屏钩子。 */
    static String markerClassName() {
        if (sCtrl == null) {
            return null;
        }
        String n = sCtrl.getName();
        int dot = n.lastIndexOf('.');
        return (dot >= 0 ? n.substring(0, dot + 1) : "") + "l";
    }

    /** 当前模式枚举名；控制器不可用时返回 null。 */
    static String currentMode() {
        if (sCtrl == null) {
            return null;
        }
        try {
            Object v = sFieldE.get(null);
            return v == null ? null : ((Enum<?>) v).name();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 倒计时剩余秒数（仅 FIXED_TIME / DIY_TIME 有效）。 */
    static long remainingSeconds() {
        if (sCtrl == null) {
            return 0L;
        }
        try {
            long d = sFieldD.getLong(null);
            return Math.max(0L, d);
        } catch (Throwable t) {
            return 0L;
        }
    }

    static boolean isSeriesMode() {
        return "PLAY_CURRENT_SERIES".equals(currentMode());
    }

    static boolean isCountdownMode() {
        String m = currentMode();
        return "FIXED_TIME".equals(m) || "DIY_TIME".equals(m);
    }

    /** 是否有定时在生效（播完本剧 / 倒计时未归零）。 */
    static boolean isActive() {
        if (sCtrl == null) {
            return false;
        }
        String m = currentMode();
        if ("PLAY_CURRENT_SERIES".equals(m)) {
            return true;
        }
        if ("FIXED_TIME".equals(m) || "DIY_TIME".equals(m)) {
            return remainingSeconds() > 0;
        }
        return false;
    }

    static long remainingMs() {
        return remainingSeconds() * 1000L;
    }

    /**
     * 下发官方定时模式。
     *
     * @param mode off / series / fixed / diy
     * @param seconds 固定 / 自定义的秒数（series / off 传 0）
     */
    static boolean select(String mode, long seconds) {
        if (sCtrl == null) {
            return false;
        }
        Object val;
        if ("off".equals(mode)) {
            val = sClosed;
        } else if ("series".equals(mode)) {
            val = sSeries;
        } else if ("fixed".equals(mode)) {
            val = sFixed;
        } else if ("diy".equals(mode)) {
            val = sDiy;
        } else {
            return false;
        }
        try {
            Object pair = sPairCtor.newInstance(val, Long.valueOf(Math.max(0L, seconds)));
            sOnNext.invoke(sSubjectG, pair);
            UiController.logFile("sleep-timer: official " + mode
                    + (seconds > 0 ? " " + seconds + "s" : ""));
            return true;
        } catch (Throwable t) {
            UiController.logFile("sleep-timer: official select failed " + t);
            return false;
        }
    }
}

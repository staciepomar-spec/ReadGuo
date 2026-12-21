package com.aloi.mist;

import android.app.Activity;
import android.content.Context;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 红果「平板强制全屏」。
 *
 * <p>宿主在识别到平板（宽屏比例 / 平板适配实验）时，会把「全屏观看」按钮隐藏、
 * 并把横屏全屏入口按非手机分支处理，导致平板上无法进入全屏模式。
 * 这里只把「全屏相关」的几个判定拨回手机分支，不全局关闭平板适配：
 * <ul>
 *   <li>宽屏比例判定（16:9 以下视为平板/折叠屏形态）：
 *       国内 7.4.7.32 = {@code oc5.b.a(Context)}，GP 7.4.3.32 = {@code e35.b.a(Context)}；
 *       返回 true 时宿主直接隐藏全屏按钮。</li>
 *   <li>平板横屏实验开关：{@code com.dragon.read.base.depend.NsUiDependImpl.enableActivityLandscape()}，
 *       返回 true 时宿主同样隐藏全屏按钮。</li>
 *   <li>平板判定 {@code needFitPadScreen()}：GP = {@code w95.d}/{@code n93.x}，
 *       国内 = {@code tk5.d}/{@code ig3.y}（实现类 + 包装类），统一返回 false。</li>
 * </ul>
 *
 * <p>另外横屏全屏页 {@code ShortSeriesLandActivity} 的清单方向是
 * {@code userLandscape}；宿主平板适配会给它设成 {@code fullUser}（跟随系统自动旋转），
 * 平板锁竖屏时会被改回竖屏。这里对横屏页跳过宿主的平板方向重设，保留清单里的横屏方向。
 */
final class PadFullscreen {

    /** 宽屏比例判定：返回 true 表示宿主认为当前是平板/折叠屏形态。 */
    private static final String[] ASPECT_GATE_CLASSES = {"e35.b", "oc5.b"};

    /** 平板横屏实验总开关（长类名，国内 / GP 同名）。 */
    private static final String[] LANDSCAPE_SWITCH_CLASSES = {
            "com.dragon.read.base.depend.NsUiDependImpl",
    };

    /** 平板判定实现类与包装类（实现 + 包装都挂，覆盖直接调用与委托调用）。 */
    private static final String[] PAD_HELPER_CLASSES = {"w95.d", "tk5.d", "n93.x", "ig3.y"};

    private static volatile boolean sInit;
    private static volatile String sStatus = "init";

    private PadFullscreen() {
    }

    static String status() {
        return sStatus;
    }

    static void hook(XposedModule mod, ClassLoader cl) {
        if (sInit) {
            return;
        }
        int n = 0;
        for (String cn : ASPECT_GATE_CLASSES) {
            if (hookFalse(mod, cl, cn, "a", new Class<?>[]{Context.class})) {
                n++;
            }
        }
        for (String cn : LANDSCAPE_SWITCH_CLASSES) {
            if (hookFalse(mod, cl, cn, "enableActivityLandscape", new Class<?>[0])) {
                n++;
            }
        }
        for (String cn : PAD_HELPER_CLASSES) {
            if (hookFalse(mod, cl, cn, "needFitPadScreen", new Class<?>[0])) {
                n++;
            }
            if (hookKeepLandOrientation(mod, cl, cn)) {
                n++;
            }
        }
        sStatus = "ok hooks=" + n;
        sInit = true;
        UiController.logFile("pad-fullscreen: " + sStatus);
    }

    /** 把无参/单参的 boolean 判定恒定改成 false。 */
    private static boolean hookFalse(XposedModule mod, ClassLoader cl, String clsName,
                                     String methodName, Class<?>[] params) {
        try {
            Class<?> cls = RGModule.tryLoad(cl, clsName);
            if (cls == null) {
                return false;
            }
            Method m = cls.getDeclaredMethod(methodName, params);
            if (m.getReturnType() != boolean.class) {
                return false;
            }
            m.setAccessible(true);
            mod.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> Boolean.FALSE);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 横屏全屏页跳过宿主的平板方向重设（fitActivityOrientation）：
     * 其它 Activity 原样放行。
     */
    private static boolean hookKeepLandOrientation(XposedModule mod, ClassLoader cl, String clsName) {
        try {
            Class<?> cls = RGModule.tryLoad(cl, clsName);
            if (cls == null) {
                return false;
            }
            Method m = cls.getDeclaredMethod("e", Activity.class);
            if (m.getReturnType() != void.class) {
                return false;
            }
            m.setAccessible(true);
            mod.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object arg = chain.getArg(0);
                        if (arg instanceof Activity
                                && ((Activity) arg).getClass().getName()
                                .contains("ShortSeriesLandActivity")) {
                            return null;
                        }
                        return chain.proceed();
                    });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}

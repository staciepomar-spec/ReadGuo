package com.aloi.mist;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 红果 7.4 播放设置弹层（KMP Compose MorePanel）原生项注入。
 *
 * <p>宿主 MorePanel 预留了「外部条目」扩展机制（7.4.7.32 实现类 a75.c 实现 sh5.c）：
 * 面板组装器 more.a 会把 a75.c.d(uh5.m) 返回的 sh5.b 列表按 MorePanelSlot 合进
 * 对应分组，行本身仍由宿主 Compose 组件按统一风格绘制（标题、前置图标、右箭头）。
 * 点击时宿主通过 a75.c.b(sh5.a) 把事件回调回来，随后自行关闭面板。
 *
 * <p>v3.66 起不再往弹层窗口上浮半透明胶囊，改为往 external provider 里追加两行：
 * 「ReadGuo 设置」和「定时关闭」，位置放在 OPTIONS 分组末尾（字体大小之后、画幅设置之前）。
 */
final class MorePanelInject {

    /**
     * 宿主外部项提供者：
     * <ul>
     *   <li>国内 7.4.7.32：{@code a75.c}（d(m) 返回 List、b(event) 处理点击）</li>
     *   <li>Google Play 7.4.3.32：{@code qx4.c}（c(m) 返回 List、d(event) 处理点击）</li>
     * </ul>
     */
    private static final String[] PROVIDERS = {"a75.c", "qx4.c"};
    private static final String[] ITEM_CLASSES = {"sh5.b$a", "d75.b$a"};
    private static final String[] VISUAL_CLASSES = {"sh5.d", "d75.d"};
    private static final String SLOT_CLASS =
            "com.dragon.read.component.shortvideo.ssbiz.panel.more.extension.MorePanelSlot";
    private static final String TONE_CLASS =
            "com.dragon.read.component.shortvideo.ssbiz.panel.more.extension.MorePanelItemTone";
    private static final String BITMAP_PAINTER_CLS = "androidx.compose.ui.graphics.i";

    private static final String ID_SETTINGS = "rgtools.open_settings";
    private static final String ID_TIMER = "rgtools.sleep_timer";

    private static String sStatus = "init";

    private static Class<?> sProviderCls;
    private static Class<?> sSlotCls;
    private static Class<?> sVisualCls;
    private static Class<?> sToneCls;
    private static Class<?> sPainterCls;
    private static ClassLoader sLoader;
    private static Constructor<?> sItemCtor;
    private static Constructor<?> sVisualCtor;
    private static Constructor<?> sBitmapCtor;
    private static Object sSlotOptions;
    private static Object sIconSettings;
    private static Object sIconTimer;
    private static boolean sErrorLogged;
    private static boolean sInjectedLogged;

    private MorePanelInject() {
    }

    static void hook(XposedModule mod, ClassLoader cl) {
        try {
            String providerName = null;
            Class<?> p = null;
            for (String n : PROVIDERS) {
                p = RGModule.tryLoad(cl, n);
                if (p != null) {
                    providerName = n;
                    break;
                }
            }
            if (p == null) {
                sStatus = "no " + PROVIDERS[0];
                return;
            }
            sProviderCls = p;
            sLoader = cl;
            Method listMethod = null;
            Method clickMethod = null;
            for (Method m : p.getDeclaredMethods()) {
                if (m.getParameterCount() != 1) {
                    continue;
                }
                if (List.class.isAssignableFrom(m.getReturnType())) {
                    // 返回外部条目列表（国内叫 d(m)，GP 叫 c(m)）
                    if (listMethod == null || "d".equals(m.getName())) {
                        listMethod = m;
                    }
                } else if (m.getReturnType() == void.class
                        && !m.getParameterTypes()[0].isPrimitive()
                        && m.getParameterTypes()[0] != String.class) {
                    // 点击事件回调（国内叫 b(event)，GP 叫 d(event)）
                    if (clickMethod == null || "b".equals(m.getName())) {
                        clickMethod = m;
                    }
                }
            }
            if (listMethod == null) {
                sStatus = "no list() in " + providerName;
                return;
            }
            initRefs(cl);
            listMethod.setAccessible(true);
            mod.hook(listMethod)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            List<Object> out = new ArrayList<>();
                            if (r instanceof List) {
                                out.addAll((List<?>) r);
                            }
                            appendItems(out);
                            if (!sInjectedLogged) {
                                sInjectedLogged = true;
                                UiController.logFile("morepanel: external items injected");
                            }
                            return out;
                        } catch (Throwable t) {
                            if (!sErrorLogged) {
                                sErrorLogged = true;
                                UiController.logFile("morepanel: append failed: " + t);
                            }
                            return r;
                        }
                    });
            if (clickMethod != null) {
                clickMethod.setAccessible(true);
                mod.hook(clickMethod)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            try {
                                Object ev = chain.getArg(0);
                                String id = itemId(ev);
                                if (ID_SETTINGS.equals(id) || ID_TIMER.equals(id)) {
                                    handleClick(id);
                                    return null;
                                }
                            } catch (Throwable ignored) {
                            }
                            return chain.proceed();
                        });
            }
            sStatus = "ok " + providerName + (clickMethod != null ? " list+click" : " list");
        } catch (Throwable t) {
            sStatus = "fail " + t;
        }
    }

    static String status() {
        return sStatus;
    }

    private static void initRefs(ClassLoader cl) throws Throwable {
        if (sItemCtor != null) {
            return;
        }
        Class<?> item = firstClass(cl, ITEM_CLASSES);
        Class<?> visual = firstClass(cl, VISUAL_CLASSES);
        Class<?> slot = RGModule.tryLoad(cl, SLOT_CLASS);
        Class<?> tone = RGModule.tryLoad(cl, TONE_CLASS);
        Class<?> bitmapPainter = RGModule.tryLoad(cl, BITMAP_PAINTER_CLS);
        if (item == null || visual == null || slot == null || tone == null
                || bitmapPainter == null) {
            throw new IllegalStateException("more panel classes missing");
        }
        sSlotCls = slot;
        sVisualCls = visual;
        sToneCls = tone;
        sSlotOptions = slot.getField("OPTIONS").get(null);

        // visual 构造器形如 (String title, Painter icon, Tone tone, int mask)；
        // Painter 的混淆名随 Compose 版本变化（国内 h1 / GP g1），直接从形参取。
        Constructor<?> visualCtor = null;
        for (Constructor<?> ctor : visual.getDeclaredConstructors()) {
            Class<?>[] ps = ctor.getParameterTypes();
            if (ps.length == 4 && ps[0] == String.class && ps[3] == int.class
                    && ps[2] == tone) {
                visualCtor = ctor;
                sPainterCls = ps[1];
                break;
            }
        }
        if (visualCtor == null) {
            throw new IllegalStateException("visual ctor not found");
        }
        sVisualCtor = visualCtor;
        sVisualCtor.setAccessible(true);
        sItemCtor = item.getDeclaredConstructor(
                String.class, slot, int.class, visual, boolean.class);
        sItemCtor.setAccessible(true);
        sBitmapCtor = bitmapPainter.getDeclaredConstructor(Bitmap.class);
        sBitmapCtor.setAccessible(true);
    }

    private static Class<?> firstClass(ClassLoader cl, String[] names) {
        for (String n : names) {
            Class<?> c = RGModule.tryLoad(cl, n);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    private static void appendItems(List<Object> out) throws Throwable {
        if (sItemCtor == null) {
            initRefs(sLoader);
        }
        // 宿主重组/重复调用时不叠加我们自己的行
        for (int i = out.size() - 1; i >= 0; i--) {
            String id = itemId(out.get(i));
            if (ID_SETTINGS.equals(id) || ID_TIMER.equals(id)) {
                out.remove(i);
            }
        }
        // 注入两行：隐雾设置 + 定时关闭（v3.95 恢复定时行：点它直接弹模块托盘，
        // 不走宿主官方弹窗，避免先闪一下官方托盘；宿主官方 SCHEDULED_STOP 行由
        // MorePanelFilter 隐藏，保证只有一行定时入口）
        out.add(buildItem(ID_SETTINGS, "隐雾设置", 0, icon(false)));
        // 横屏面板右上角已有模块的深色定时胶囊（SheetEntry.injectLandscapePanel），不再重复注入定时行
        Activity top = UiController.topActivity();
        boolean land = top != null && top.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if (!land) {
            out.add(buildItem(ID_TIMER, timerTitle(), 1, icon(true)));
        }
    }

    private static String timerTitle() {
        if (!SleepTimer.armed()) {
            return "定时关闭";
        }
        String brief = SleepTimer.briefStatus();
        return brief == null || brief.length() == 0 ? "定时关闭" : "定时关闭（" + brief + "）";
    }



    private static Object buildItem(String id, String title, int order, Object painter)
            throws Throwable {
        // mask=10：subtitle 取默认空串、tone 取 DEFAULT；只有 title / 图标 / showArrow 有效
        Object visual = sVisualCtor.newInstance(title, painter, null, 10);
        return sItemCtor.newInstance(id, sSlotOptions, order, visual, Boolean.TRUE);
    }

    private static String itemId(Object o) {
        if (o == null) {
            return null;
        }
        // 国内外部项/事件都是 getItemId()；GP 7.4.3.32 的条目是 getId()、事件是 getItemId()
        for (String mn : new String[]{"getItemId", "getId"}) {
            try {
                Method m = o.getClass().getMethod(mn);
                m.setAccessible(true);
                Object v = m.invoke(o);
                if (v instanceof String) {
                    return (String) v;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void handleClick(String id) {
        final boolean settings = ID_SETTINGS.equals(id);
        UiController.logFile("morepanel: click " + id);
        final Activity a = UiController.topActivity();
        if (a == null) {
            return;
        }
        // 宿主在回调后立刻关闭 MorePanel 窗口，等它收完动画再打开模块自己的面板，
        // 避免两个 Dialog 窗口叠在一起打架。
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (settings) {
                        SettingsPanel.show(a);
                    } else {
                        SheetEntry.showTimerDialog(a);
                    }
                } catch (Throwable t) {
                    UiController.logFile("morepanel: open failed: " + t);
                }
            }
        }, 220L);
    }

    /** 复用宿主 Compose 行里的 Painter 接口：白色单色字形，宿主自己按行文字色染色。 */
    private static Object icon(boolean timer) throws Throwable {
        Object cached = timer ? sIconTimer : sIconSettings;
        if (cached != null) {
            return cached;
        }
        Bitmap bmp = MistIcons.bitmap(timer ? MistIcons.CLOCK : MistIcons.GEAR, 72, Color.WHITE);
        Object painter = sBitmapCtor.newInstance(bmp);
        if (timer) {
            sIconTimer = painter;
        } else {
            sIconSettings = painter;
        }
        return painter;
    }
}

package com.aloi.mist;

import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 红果 7.4 「更多」面板（长按画面 / 点右上角 ⋮ 弹出的 KMP Compose 底部弹层）
 * 自定义隐藏：顶部分享渠道行 + 下方功能行。
 *
 * <p>宿主面板状态由 {@code com.dragon.read.component.shortvideo.ssbiz.panel.more.a}
 * 的 {@code c(uh5.m)} 组装成 {@code uh5.l}：
 * <ul>
 *   <li>{@code a}: {@code List<uh5.k>} 分享区（{@code uh5.k$a} 内 { @code b} 是
 *       {@code List<uh5.h>}，每项 {@code a}=渠道 id、{@code b}=标题</li>
 *   <li>{@code b/c/d/e}: {@code List<uh5.d>} 功能行分组，{@code d()} 返回
 *       {@code MoreItemKey.name()}（外部项为 {@code external:<id>}）</li>
 * </ul>
 * 在 {@code more.a.c} 返回处按配置过滤，不碰外部项（ReadGuo 设置 / 定时关闭）与
 * 其它未知项；列表为空的分组由宿主 UI 自己跳过，不会留下空卡片。
 *
 * <p>类名/字段名均按 7.4.7.32 混淆短名反射读取，找不到时静默放行。
 */
final class MorePanelFilter {

    private static final String CLS_ASSEMBLER =
            "com.dragon.read.component.shortvideo.ssbiz.panel.more.a";
    /**
     * 面板状态/条目模型类按版本不同：
     * <ul>
     *   <li>国内 7.4.7.32：{@code uh5.l} / {@code uh5.k$a} / {@code uh5.h} / {@code uh5.d}</li>
     *   <li>Google Play 7.4.3.32：{@code f75.l} / {@code f75.k$a} / {@code f75.h} / {@code f75.d}</li>
     * </ul>
     * 字段结构一致（a..f），逐个候选尝试即可。
     */
    private static final String[] STATE_CLASSES = {"uh5.l", "f75.l"};
    private static final String[] SHARE_SECTION_CLASSES = {"uh5.k$a", "f75.k$a"};
    private static final String[] SHARE_CHANNEL_CLASSES = {"uh5.h", "f75.h"};
    private static final String[] ITEM_CLASSES = {"uh5.d", "f75.d"};

    private static volatile boolean sInit;
    private static volatile String sStatus = "init";
    private static volatile String sLastLog;

    private static Field sFa;
    private static Field sFb;
    private static Field sFc;
    private static Field sFd;
    private static Field sFe;
    private static Field sFf;
    private static Constructor<?> sStateCtor;
    private static Field sShareTitle;
    private static Field sShareChannels;
    private static Field sShareStyle;
    private static Constructor<?> sSectionCtor;
    private static Field sChanId;
    private static Field sChanTitle;
    private static Method sItemTag;

    private MorePanelFilter() {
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
            Class<?> asm = RGModule.tryLoad(cl, CLS_ASSEMBLER);
            Class<?> state = firstClass(cl, STATE_CLASSES);
            if (asm == null || state == null) {
                sStatus = "absent";
                return;
            }
            Method target = null;
            for (Method m : asm.getDeclaredMethods()) {
                if ("c".equals(m.getName()) && m.getParameterCount() == 1
                        && !m.getParameterTypes()[0].isPrimitive()) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                sStatus = "no c()";
                return;
            }
            initRefs(cl, state);
            target.setAccessible(true);
            mod.hook(target)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            return filter(res);
                        } catch (Throwable t) {
                            UiController.logFile("morepanel: filter failed " + t);
                            return res;
                        }
                    });
            sStatus = "ok";
        } catch (Throwable t) {
            UiController.logFile("morepanel: filter hook failed " + t);
            sStatus = "fail";
        }
    }

    private static void initRefs(ClassLoader cl, Class<?> state) throws Throwable {
        sFa = state.getField("a");
        sFb = state.getField("b");
        sFc = state.getField("c");
        sFd = state.getField("d");
        sFe = state.getField("e");
        sFf = state.getField("f");
        sStateCtor = state.getDeclaredConstructor(List.class, List.class,
                List.class, List.class, List.class, sFf.getType());
        sStateCtor.setAccessible(true);

        Class<?> section = firstClass(cl, SHARE_SECTION_CLASSES);
        if (section != null) {
            sShareTitle = optionalField(section, "a");
            sShareChannels = optionalField(section, "b");
            sShareStyle = optionalField(section, "c");
            if (sShareChannels != null && sShareStyle != null) {
                sSectionCtor = section.getDeclaredConstructor(
                        String.class, List.class, sShareStyle.getType());
                sSectionCtor.setAccessible(true);
            }
        }
        Class<?> chan = firstClass(cl, SHARE_CHANNEL_CLASSES);
        if (chan != null) {
            sChanId = optionalField(chan, "a");
            sChanTitle = optionalField(chan, "b");
        }
        Class<?> item = firstClass(cl, ITEM_CLASSES);
        if (item != null) {
            sItemTag = optionalMethod(item, "d");
            if (sItemTag == null) {
                sItemTag = optionalMethod(item, "c");
            }
        }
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

    private static Field optionalField(Class<?> cls, String name) {
        try {
            return cls.getField(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method optionalMethod(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            return m.getParameterCount() == 0 ? m : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object filter(Object state) throws Throwable {
        if (state == null || sFa == null || !sFa.getDeclaringClass().isInstance(state)) {
            return state;
        }
        List<?> shares = asList(sFa.get(state));
        List<?> opt = asList(sFb.get(state));
        List<?> act = asList(sFc.get(state));
        List<?> sec = asList(sFd.get(state));
        List<?> pin = asList(sFe.get(state));

        Context c = UiController.appCtx();
        int mask = c != null ? Config.morePanelHideItems(c) : 0;
        Set<String> hiddenShares = c != null ? hiddenShares(c) : new HashSet<>();
        logIfChanged(shares, opt, act, sec, pin, mask, hiddenShares);
        // 即使没有配置任何隐藏项，也要把官方 SCHEDULED_STOP 行滤掉（由模块注入的定时行替代）
        List<?> newShares = filterShares(shares, hiddenShares);
        List<?> newOpt = filterItems(opt, mask);
        List<?> newAct = filterItems(act, mask);
        List<?> newSec = filterItems(sec, mask);
        List<?> newPin = filterItems(pin, mask);
        if (newShares == shares && newOpt == opt && newAct == act
                && newSec == sec && newPin == pin) {
            return state;
        }
        return sStateCtor.newInstance(newShares, newOpt, newAct, newSec, newPin, sFf.get(state));
    }

    private static List<?> asList(Object o) {
        return o instanceof List ? (List<?>) o : new ArrayList<Object>();
    }

    private static Set<String> hiddenShares(Context c) {
        HashSet<String> set = new HashSet<>();
        String raw = Config.morePanelHiddenShares(c);
        if (raw != null && raw.length() > 0) {
            for (String s : raw.split("\\|")) {
                s = s.trim();
                if (!s.isEmpty()) {
                    set.add(s);
                }
            }
        }
        return set;
    }

    private static List<?> filterItems(List<?> src, int mask) throws Throwable {
        if (src == null || src.isEmpty()) {
            return src;
        }
        ArrayList<Object> out = null;
        for (int i = 0; i < src.size(); i++) {
            Object item = src.get(i);
            boolean hide = false;
            if (item != null) {
                String tag = itemTag(item);
                // 官方「定时关闭」行由模块注入的 external:rgtools.sleep_timer 行替代
                if ("SCHEDULED_STOP".equals(tag)) {
                    hide = true;
                } else if (mask != 0) {
                    int bit = Config.morePanelItemBit(tag);
                    hide = bit >= 0 && (mask & (1 << bit)) != 0;
                }
            }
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
        return out == null ? src : out;
    }

    private static List<?> filterShares(List<?> src, Set<String> hidden) throws Throwable {
        if (src == null || src.isEmpty() || hidden.isEmpty()
                || sShareChannels == null || sSectionCtor == null) {
            return src;
        }
        ArrayList<Object> out = null;
        for (int i = 0; i < src.size(); i++) {
            Object section = src.get(i);
            Object chObj = sShareChannels.get(section);
            List<?> chs = chObj instanceof List ? (List<?>) chObj : null;
            boolean changed = false;
            Object newSection = section;
            if (chs != null && !chs.isEmpty()) {
                ArrayList<Object> kept = null;
                for (int j = 0; j < chs.size(); j++) {
                    Object ch = chs.get(j);
                    if (isHiddenShare(ch, hidden)) {
                        if (kept == null) {
                            kept = new ArrayList<>(chs.size());
                            for (int k = 0; k < j; k++) {
                                kept.add(chs.get(k));
                            }
                        }
                        continue;
                    }
                    if (kept != null) {
                        kept.add(ch);
                    }
                }
                if (kept != null) {
                    changed = true;
                    if (kept.isEmpty()) {
                        newSection = null;
                    } else {
                        Object title = sShareTitle != null ? sShareTitle.get(section) : null;
                        Object style = sShareStyle != null ? sShareStyle.get(section) : null;
                        newSection = sSectionCtor.newInstance(title, kept, style);
                    }
                }
            }
            if (changed) {
                if (out == null) {
                    out = new ArrayList<>(src.size());
                    for (int k = 0; k < i; k++) {
                        out.add(src.get(k));
                    }
                }
                if (newSection != null) {
                    out.add(newSection);
                }
            } else if (out != null) {
                out.add(section);
            }
        }
        return out == null ? src : out;
    }

    private static boolean isHiddenShare(Object ch, Set<String> hidden) {
        if (ch == null) {
            return false;
        }
        String id = strField(sChanId, ch);
        if (id != null && hidden.contains(id)) {
            return true;
        }
        String title = strField(sChanTitle, ch);
        return title != null && hidden.contains(title);
    }

    private static String strField(Field f, Object obj) {
        if (f == null || obj == null) {
            return null;
        }
        try {
            Object v = f.get(obj);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String itemTag(Object item) {
        if (sItemTag == null) {
            return null;
        }
        try {
            Object v = sItemTag.invoke(item);
            if (v instanceof Enum) {
                return ((Enum<?>) v).name();
            }
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void logIfChanged(List<?> shares, List<?> opt, List<?> act,
                                     List<?> sec, List<?> pin, int mask,
                                     Set<String> hidden) {
        StringBuilder sb = new StringBuilder();
        sb.append("shares=[");
        if (shares != null) {
            for (int i = 0; i < shares.size(); i++) {
                if (i > 0) {
                    sb.append(' ');
                }
                Object section = shares.get(i);
                sb.append('{');
                try {
                    Object chObj = sShareChannels != null ? sShareChannels.get(section) : null;
                    if (chObj instanceof List) {
                        List<?> chs = (List<?>) chObj;
                        for (int j = 0; j < chs.size(); j++) {
                            if (j > 0) {
                                sb.append(',');
                            }
                            Object ch = chs.get(j);
                            sb.append(strField(sChanId, ch)).append(':')
                                    .append(strField(sChanTitle, ch));
                        }
                    }
                } catch (Throwable ignored) {
                }
                sb.append('}');
            }
        }
        sb.append("] opt=").append(tags(opt))
                .append(" act=").append(tags(act))
                .append(" sec=").append(tags(sec))
                .append(" pin=").append(tags(pin))
                .append(" mask=").append(Integer.toHexString(mask))
                .append(" sharesHide=").append(hidden);
        String sig = sb.toString();
        if (sig.equals(sLastLog)) {
            return;
        }
        sLastLog = sig;
        UiController.logFile("morepanel: " + sig);
    }

    private static String tags(List<?> list) {
        StringBuilder sb = new StringBuilder("[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(itemTag(list.get(i)));
            }
        }
        return sb.append(']').toString();
    }
}

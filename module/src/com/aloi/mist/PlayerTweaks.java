package com.aloi.mist;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 播放器微调：默认最高画质 + 自定义倍速（1.0~4.0 无级）。
 *
 * 两个挂载点（7.3.9.32 实测，均为诊断日志确认过的真实调用路径）：
 *   1. 倍速  com.ss.ttm.player.PlaybackParams.setSpeed(F)
 *      弹层选倍速、起播时宿主都通过它把速度写进播放器（1.0 在起播时写）。
 *      启用自定义倍速时替换参数 —— 弹层按钮本身有限位，这里没有。
 *   2. 画质  com.ss.ttvideoengine.TTVideoEngineImpl.configResolution(Resolution)
 *      起播时宿主以所选画质（如 540p）调用；替换为 Resolution.ExtremelyHigh。
 *      引擎对不可用档位自带回退。
 * 设置改动对「下一个起播的视频」生效（短剧一集很短，自动连播即见效）。
 *
 * <h3>倍速 hook 为什么要「有条件」替换（v2.45 修正）</h3>
 * 宿主除「用户选速」外还有一条**临时倍速**通路：在画面边缘长按会临时提速，
 * 松手回落。该通路与选速走的是同一个 {@code PlaybackParams.setSpeed}。
 * 早期实现无条件把每次调用都改写为自定义值，等于把长按提速也一并抹平 ——
 * 表现为「设了自定义倍速后，长按边缘倍速不生效」。
 *
 * v2.42~2.44 曾按「调用值是否等于自定义值」区分，**该判据是错的**，已废弃：
 * 反编译 e55/l.smali:894 证实宿主长按目标值**硬编码为 2.0f**
 * （{@code const/high16 v0, 0x40000000}），与用户自定义值无关。于是：
 *   - 自定义 = 2.0x → 长按 2.0 与自定义同值，被判「临时倍速」放行 → 侥幸能用；
 *   - 自定义 ≠ 2.0x → 长按 2.0 被判「用户选速」，被改写成自定义值 → **长按失效**。
 * 实测现象「设置了自定义速度以后长按倍速就不生效」完全对应后者。
 *
 * 现在改用**调用来源**判据（数值同值不可区分，只能看来源）：
 *   钩子挂在 {@code PlaybackParams.setSpeed(F)}，命中时回溯调用栈，
 *   若栈中出现长按通路的专属帧（e55/l、e55/b、GESTURE 相关）则原样放行，
 *   否则视为用户选速 / 起播写速，改写为自定义值。
 * 判据不依赖具体数值，因此自定义值取任意档都不影响长按。
 *
 * 长按通路的调用链（7.3.9.32 实测反编译）：
 *   e55/l.onLongPress → l.c(...) → bs4/c.o1(...) 或 e55/b.a(...)
 *   → v2/view/adapter/d.a(...) → V4(...) → e65/f.setPlaySpeed(I)
 *   → e65/w.setPlaySpeed(I) → PlaybackParams.setSpeed(I/100f)
 */
final class PlayerTweaks {

    private static volatile boolean sInit;
    private static volatile Object sMaxRes;   // Resolution.ExtremelyHigh（兜底 SuperHigh/High）
    private static volatile String sStatus;   // 安装结果（Activity 出现后延迟落盘）

    /* ---- 7.4.x：宿主把「倍速变更来源」显式化了，用它替代失效的栈帧判据 ---- */

    /** PlaybackSpeedChangeSource 枚举常量（长按）。 */
    private static volatile Object sSrcLongPress;
    /** 是否装上了来源感知钩子；装上后不再依赖混淆类名。 */
    private static volatile boolean sSourceHook;
    /** 当前是否处在长按提速中（来源钩子维护；时间戳复用 sPressAt）。 */
    private static volatile boolean sPressActive;

    /** 供 onActivityCreated 延迟落盘：hook 安装在 Activity 出现前，logFile 当时不可用。 */
    static String status() {
        return sStatus;
    }

    static void hook(XposedModule mod, ClassLoader cl) throws Throwable {
        if (sInit) {
            return;
        }
        try {
            Class<?> resCls = Class.forName("com.ss.ttvideoengine.Resolution", false, cl);
            sMaxRes = staticRes(resCls, "ExtremelyHigh");
            if (sMaxRes == null) {
                sMaxRes = staticRes(resCls, "SuperHigh");
            }
            if (sMaxRes == null) {
                sMaxRes = staticRes(resCls, "High");
            }

            // 1) 倍速：PlaybackParams.setSpeed(F)
            Class<?> pp = Class.forName("com.ss.ttm.player.PlaybackParams", false, cl);
            Method setSpeed = pp.getDeclaredMethod("setSpeed", float.class);
            setSpeed.setAccessible(true);
            mod.hook(setSpeed)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        float orig = (Float) chain.getArg(0);
                        boolean customOn = speedOn();
                        if (sSourceHook) {
                            // 7.4.x：长按通路由 adapter.a#V2 的「来源」参数标记，
                            // 这里只按状态改写，不再回溯栈帧（混淆名每版都变）。
                            // 8 秒没有写入仍停在「长按中」视为状态残留（宿主偶尔
                            // 不给 LONG_PRESS_RELEASE），清掉以免把常规写入当提速。
                            if (sPressActive
                                    && android.os.SystemClock.uptimeMillis() - sPressAt > 8000L) {
                                sPressActive = false;
                            }
                            if (sPressActive) {
                                return onSourcePress(chain, orig, customOn);
                            }
                        } else if (isTemporarySpeed()) {
                            return onPressPath(chain, orig, customOn);
                        }
                        // 常规通路（用户选速 / 起播写速 / 宿主的其他设定）。
                        // 到达这里说明上一次长按已结束，清掉长按状态，
                        // 免得「回落值恰好等于提速值」时状态卡住。
                        sInPress = false;
                        if (!customOn) {
                            return chain.proceed();
                        }
                        float v = speedValue();
                        if (Math.abs(orig - v) <= 0.001f) {
                            logSpeedPassthrough(orig);
                            return chain.proceed();
                        }
                        UiController.logFile("player: speed " + orig + " -> " + v);
                        return chain.proceed(new Object[]{v});
                    });

            // 2) 画质：TTVideoEngineImpl.configResolution(Resolution)
            Class<?> impl = Class.forName("com.ss.ttvideoengine.TTVideoEngineImpl", false, cl);
            Method cfg = impl.getDeclaredMethod("configResolution", resCls);
            cfg.setAccessible(true);
            mod.hook(cfg)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (qualityOn() && sMaxRes != null && chain.getArg(0) != sMaxRes) {
                            Object orig = chain.getArg(0);
                            UiController.logFile("player: resolution " + orig + " -> " + sMaxRes);
                            return chain.proceed(new Object[]{sMaxRes});
                        }
                        return chain.proceed();
                    });

            // 2.5) 倍速来源（7.4.x）：adapter.a#V2(int, PlaybackSpeedChangeSource)
            hookSpeedSource(mod, cl);

            // 3) 播放 / 暂停状态（供「暂停时恢复原本透明度」使用）
            hookPlayPause(mod, cl);

            // 4) 直播播放器：只 GONE 卡片挡不住声音，这里直接从播放器层拦
            hookLive(mod, cl);

            sInit = true;
            sStatus = "ok maxRes=" + sMaxRes + " pauseHook=" + sPauseHook
                    + " live=" + sLiveHook + " src=" + sSourceHook;
        } catch (Throwable t) {
            sStatus = "FAILED: " + t;
            throw t;
        }
    }

    /* ---------------- 播放 / 暂停状态 ---------------- */

    /**
     * 当前是否处于「暂停」。
     *
     * <p>数据来源是**宿主自己的播放控制调用**，不是轮询状态：
     * 宿主暂停走 {@code com.ss.ttvideoengine.TTVideoEngine.pause()}，
     * 恢复走 {@code TTVideoEngine.play()}（7.3.9.32 实测：
     * {@code e65/w} 调 pause、{@code j65/d$e}、{@code ix4/e} 调 play）。
     * 两个都是 {@code TTVideoEngine} 上的 public 方法，用 {@code getMethod} 取
     * （可能有继承，getDeclaredMethod 取不到）。
     *
     * <p>用推模式而不是周期查询引擎状态，是因为后者要额外轮询、还要解码
     * {@code getPlaybackState()} 的整数含义；而 play/pause 是明确的语义事件。
     */
    private static volatile boolean sPaused;
    private static volatile String sPauseHook = "-";

    static boolean isPaused() {
        return sPaused;
    }

    /**
     * 主动暂停**所有正在播放**的引擎（全屏设置界面打开时调用）。
     *
     * <p>为什么要遍历：红果同时存在多个 {@code TTVideoEngine}（首页 feed、
     * 预加载邻页、二级页各一套）。只暂停「最近上报状态的那个」会打错目标 ——
     * 表现就是面板打开后画面还在走，随后宿主自己翻页，把面板顶掉。
     *
     * <p>先读 {@code getPlaybackState()}，只对 state==1（播放中）的下手，
     * 不碰本来就没播的引擎，避免把邻页设成「暂停」状态。
     *
     * @return 本次真正暂停了几个引擎
     */
    static int pauseAll() {
        java.util.List<Object> list = new java.util.ArrayList<>();
        synchronized (ENGINES) {
            for (java.util.Map.Entry<Object, Boolean> e : ENGINES.entrySet()) {
                if (e.getKey() != null && Boolean.TRUE.equals(e.getValue())) {
                    list.add(e.getKey());
                }
            }
        }
        int n = 0;
        Object last = null;
        for (Object eng : list) {
            try {
                eng.getClass().getMethod("pause").invoke(eng);
                last = eng;
                n++;
            } catch (Throwable ignored) {
            }
        }
        if (n > 0) {
            markPaused(true, "panel", last);
            long now = android.os.SystemClock.uptimeMillis();
            if (now - sLastPanelPauseLog > 5000L) {
                sLastPanelPauseLog = now;
                UiController.logFile("panel: 已暂停 " + n + " 个播放引擎");
            }
        }
        return n;
    }

    private static long sLastPanelPauseLog;

    /** 兼容旧调用点：面板打开时暂停一次。 */
    static boolean pauseCurrent() {
        return pauseAll() > 0;
    }

    /* ---------------- 直播播放器：真正停止播放 ---------------- */
    /*
     * 直播卡片是 AnnieX/Lynx 渲染的，模块只把卡片视图设为 INVISIBLE/GONE
     * **不会**触发它内部播放器的生命周期 —— 实测画面没了但声音还在。
     * 直播走的是字节的直播播放器（livesdk TTLivePlayer → videoarch
     * liveplayer2.VeLivePlayer），与短剧用的 TTVideoEngine 是两套东西，
     * 所以 pauseAll() 也管不到它。
     *
     * 处理方式：在播放器的 play() 入口直接拦截（面板里勾着「直播卡片隐藏」
     * 时，默认勾选），并把它后续的 setMute 一律改成 true 作双保险；
     * 已经起来的实例由 pauseLivePlayers() 兜底暂停。
     * 关闭该槽位的隐藏后完全不干预，直播按宿主原样播放。
     */

    /** 见过的直播播放器实例（弱引用，值无意义）。 */
    private static final java.util.WeakHashMap<Object, Boolean> LIVE_PLAYERS =
            new java.util.WeakHashMap<>();
    private static volatile String sLiveHook = "-";
    private static volatile long sLastLiveLogAt;
    private static volatile int sLiveBlockedCount;

    /** 直播屏蔽开关（与「组件显隐 → 直播卡片」共用同一个配置）。 */
    private static boolean liveBlocked() {
        Context c = UiController.appCtx();
        return c == null || Config.overlayHide(c, "live");
    }

    private static void hookLive(XposedModule mod, ClassLoader cl) {
        sLiveHook = "p2:" + hookLivePlayer(mod, cl,
                "com.ss.videoarch.liveplayer2.VeLivePlayer")
                + ",p1:" + hookLivePlayer(mod, cl,
                "com.ss.videoarch.liveplayer.VeLivePlayer")
                + ",mute:" + hookLiveMute(mod, cl,
                "com.bytedance.android.livesdk.player.TTLivePlayer")
                + "/" + hookLiveMute(mod, cl,
                "com.bytedance.android.livesdk.player.TTLivePlayer2");
    }

    /**
     * Hook 一个直播播放器实现类：play() 拦截 + setMute 强制静音 + 记录实例。
     *
     * @return ok / no-play / skip（类不存在或该版本改了方法名）
     */
    private static String hookLivePlayer(XposedModule mod, ClassLoader cl, String cn) {
        try {
            Class<?> cls = Class.forName(cn, false, cl);
            Method play = cls.getMethod("play");
            if (play.getParameterCount() != 0) {
                return "odd-play";
            }
            mod.hook(play)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object self = chain.getThisObject();
                        rememberLive(self);
                        if (!liveBlocked()) {
                            return chain.proceed();
                        }
                        muteLive(self);
                        logLiveBlocked(cn);
                        return null;   // 不进入宿主播放逻辑
                    });
            // 宿主自己调 setMute(false) 解除静音时也要拦住
            try {
                Method mute = cls.getMethod("setMute", boolean.class);
                mod.hook(mute)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            rememberLive(chain.getThisObject());
                            if (liveBlocked()) {
                                return chain.proceed(new Object[]{Boolean.TRUE});
                            }
                            return chain.proceed();
                        });
            } catch (Throwable ignored) {
            }
            // 记录实例：play 被拦时也要能对它下手（未来若出现自动起播通路）
            for (String n : new String[]{"pause", "stop"}) {
                try {
                    Method m = cls.getMethod(n);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                rememberLive(chain.getThisObject());
                                return chain.proceed();
                            });
                } catch (Throwable ignored) {
                }
            }
            return "ok";
        } catch (Throwable t) {
            return "skip";
        }
    }

    /** livesdk 包装层：屏蔽时把 setMute 一律改成 true（覆盖系统播放器降级通路）。 */
    private static String hookLiveMute(XposedModule mod, ClassLoader cl, String cn) {
        try {
            Class<?> cls = Class.forName(cn, false, cl);
            Method mute = cls.getMethod("setMute", boolean.class);
            mod.hook(mute)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        rememberLive(chain.getThisObject());
                        if (liveBlocked()) {
                            return chain.proceed(new Object[]{Boolean.TRUE});
                        }
                        return chain.proceed();
                    });
            return "ok";
        } catch (Throwable t) {
            return "skip";
        }
    }

    private static void rememberLive(Object o) {
        if (o == null) {
            return;
        }
        synchronized (LIVE_PLAYERS) {
            LIVE_PLAYERS.put(o, Boolean.TRUE);
        }
    }

    /** 对指定实例反射调用 setMute(true)（失败静默：老版本可能没有该方法）。 */
    private static void muteLive(Object player) {
        if (player == null) {
            return;
        }
        try {
            player.getClass().getMethod("setMute", boolean.class)
                    .invoke(player, Boolean.TRUE);
        } catch (Throwable ignored) {
        }
    }

    private static void logLiveBlocked(String cn) {
        sLiveBlockedCount++;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastLiveLogAt < 5000L) {
            return;
        }
        sLastLiveLogAt = now;
        UiController.logFile("live: play blocked " + cn + " n=" + sLiveBlockedCount);
    }

    /**
     * 暂停并静音所有见过的直播播放器实例。
     * 供「卡片刚被隐藏」时兜底（万一有实例在 play 拦截生效前已经起播）。
     *
     * @return 成功处理的实例数
     */
    static int pauseLivePlayers() {
        java.util.List<Object> list = new java.util.ArrayList<>();
        synchronized (LIVE_PLAYERS) {
            list.addAll(LIVE_PLAYERS.keySet());
        }
        int n = 0;
        for (Object p : list) {
            if (p == null) {
                continue;
            }
            try {
                p.getClass().getMethod("setMute", boolean.class).invoke(p, Boolean.TRUE);
            } catch (Throwable ignored) {
            }
            try {
                p.getClass().getMethod("pause").invoke(p);
                n++;
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    private static void hookPlayPause(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> eng = Class.forName("com.ss.ttvideoengine.TTVideoEngine", false, cl);
            int n = 0;
            Method play = findNoArg(eng, "play");
            if (play != null) {
                mod.hook(play)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            rememberEngine(chain.getThisObject());
                            setPlaying(chain.getThisObject(), true);
                            markPaused(false, "play", chain.getThisObject());
                            return chain.proceed();
                        });
                n++;
            }
            Method pause = findNoArg(eng, "pause");
            if (pause != null) {
                mod.hook(pause)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            rememberEngine(chain.getThisObject());
                            setPlaying(chain.getThisObject(), false);
                            markPaused(true, "pause", chain.getThisObject());
                            return chain.proceed();
                        });
                n++;
            }
            // 状态查询钩子：顺带记录引擎实例与状态码，并作为**主要**的播放/暂停判据。
            // 实测发现只靠 play/pause 事件不可靠：进二级页时会收到一次 pause，
            // 但随后的自动起播**没有走 TTVideoEngine.play()**，状态会错卡在「暂停」——
            // 那会让模块整体停止应用透明度。状态码（1=播放/2=暂停）可以纠正这种情况。
            try {
                Method st = findNoArg(eng, "getPlaybackState");
                if (st != null) {
                    mod.hook(st)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                rememberEngine(chain.getThisObject());
                                Object r = chain.proceed();
                                if (r instanceof Integer) {
                                    noteState(((Integer) r).intValue(), chain.getThisObject());
                                }
                                return r;
                            });
                }
            } catch (Throwable ignored) {
            }
            sPauseHook = (n == 2) ? "ok" : ("partial(" + n + ")");
        } catch (Throwable t) {
            sPauseHook = "FAILED: " + t;
        }
    }

    /** 引擎实例（弱引用），仅用于诊断时确认拿到的是哪个播放器。 */
    private static volatile java.lang.ref.WeakReference<Object> sEngineRef;
    private static volatile int sLastState = Integer.MIN_VALUE;

    /**
     * 见过的所有播放器引擎，值 = 该引擎当前是否在播。
     *
     * <p>红果同时存在多个引擎实例（首页 feed + 预加载的邻页 + 二级页各一个），
     * 只记「最后一个」在暂停时会打错目标 —— 实测面板打开后视频仍在播，就是
     * 只暂停了邻页引擎。这里全部收着，按各自状态只暂停真的在播的。
     *
     * <p>状态由 play/pause 钩子与 {@code getPlaybackState} 钩子维护，
     * 不在轮询里查 —— 每 1.2 秒查一次会返回 0（idle），把日志刷成 2/0 交替。
     */
    private static final java.util.WeakHashMap<Object, Boolean> ENGINES =
            new java.util.WeakHashMap<>();

    private static void rememberEngine(Object o) {
        if (o != null) {
            sEngineRef = new java.lang.ref.WeakReference<>(o);
            synchronized (ENGINES) {
                if (!ENGINES.containsKey(o)) {
                    ENGINES.put(o, Boolean.FALSE);
                }
            }
        }
    }

    private static void setPlaying(Object engine, boolean playing) {
        if (engine == null) {
            return;
        }
        synchronized (ENGINES) {
            ENGINES.put(engine, playing);
        }
    }

    /**
     * 状态码变化 → 直接作为播放/暂停判据。
     *
     * <p>实测（7.3.9.32）：
     * <ul>
     *   <li>{@code state == 1} = 播放中（与宿主 {@code e65/w.isPlaying()} 的判据一致）</li>
     *   <li>{@code state == 2} = 暂停（与宿主 {@code e65/w.B()} 的判据一致）</li>
     * </ul>
     * 其余取值（0 = idle、3 = error 等）**不改状态** —— 不确定时保持原状，
     * 避免在缓冲/出错时误判成暂停而让透明度设置整体失效。
     *
     * <h3>为什么不再用「播放位置在前进」兜底</h3>
     * 曾用位置兜底纠正漏掉的 play 事件，但实测**暂停后位置仍会短暂前进**
     * （实测 894ms / 1208ms，另一次甚至 190ms 内跳 33 秒），
     * 会把刚置上的暂停状态立刻清掉，导致暂停恢复永远不触发。
     * 状态码本身可靠，就不需要这个不可靠的兜底了。
     */
    private static void noteState(int st, Object engine) {
        // 先记「这个引擎在不在播」，再做「状态码没变就跳过」的去重 ——
        // 否则同一状态重复上报时，引擎的播放标记永远是第一次的值。
        if (st == 1) {
            setPlaying(engine, true);
        } else if (st == 2) {
            setPlaying(engine, false);
        }
        if (st == sLastState) {
            return;
        }
        sLastState = st;
        UiController.logFile("player: state=" + st + " paused=" + sPaused + " " + engTag(engine));
        if (st == 1) {
            markPaused(false, "state=1", engine);
        } else if (st == 2) {
            markPaused(true, "state=2", engine);
        }
    }

    /** 取无参方法（含继承来的 public 方法）。 */
    private static Method findNoArg(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            return m.getParameterCount() == 0 ? m : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 记录播放/暂停状态变化。只在**状态真的翻转**时落盘，
     * 避免宿主频繁调用 play/pause 时刷日志；同时也方便真机核对状态是否准确。
     */
    private static void markPaused(boolean paused, String how, Object engine) {
        if (sPaused == paused) {
            return;
        }
        sPaused = paused;
        UiController.logFile("player: " + (paused ? "PAUSED" : "PLAYING") + " (" + how + ") "
                + engTag(engine));
        try {
            UiController.onPlayStateChanged(paused);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 引擎实例标识（v2.71 起加进 play/pause/state 日志）。
     *
     * <p>为什么：播放页同时存在多个 TTVideoEngine 实例（首页 feed 播放器 +
     * 二级页播放器 + ViewPager 预加载的邻页），而 sPaused 是全局单例 ——
     * 任何一个引擎的 pause 都会翻转全局状态。用户反馈「从首页点看全集进去
     * 后自动暂停」，旧日志无法区分这次 pause 是可见引擎还是 feed/邻页引擎
     * 发出的，定位不了。带上 identityHashCode 后，新日志一眼可分。
     */
    private static String engTag(Object engine) {
        if (engine == null) {
            return "@null";
        }
        return "@e" + Integer.toHexString(System.identityHashCode(engine));
    }

    /**
     * 7.4.x 的倍速来源钩子。
     *
     * <p>新版宿主把「倍速为什么变了」显式建模成枚举
     * {@code PlaybackSpeedChangeSource}（LONG_PRESS / LONG_PRESS_RELEASE /
     * HORIZONTAL_DRAG / SPEED_LOCK / PLAYER_RESTORE …），并统一在
     * {@code com.dragon.read.component.shortvideo.impl.v2.view.adapter.a#V2(int, 来源)}
     * 落盘：长按控制器 {@code rb5.l}（旧版 e55/l）的按下 / 松手 / 横滑
     * 全部经它写进播放器（{@code E3().f202480f.setPlaySpeed(int)}）。
     *
     * <p>因此这里**只记录来源**、不改写数值：改写放在
     * {@code PlaybackParams.setSpeed} 那一层做。这么做是为了不污染宿主自己的
     * 状态 —— V2 里会把速度存进 {@code this.S} / {@code f202500s} 并回写偏好，
     * 若在 V2 改值，宿主会以为用户选的就是长按倍速，松手回落基准也跟着错。
     *
     * <p>钩子装不上时（未来版本改名/重构）自动退回栈帧判据，见
     * {@link #isTemporarySpeed()}。
     */
    private static void hookSpeedSource(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> src = Class.forName(
                    "com.dragon.read.component.shortvideo.api.controller.PlaybackSpeedChangeSource",
                    false, cl);
            Object lp = enumField(src, "LONG_PRESS");
            if (lp == null) {
                return;
            }
            sSrcLongPress = lp;

            StringBuilder ok = new StringBuilder();
            // a) 适配器落盘入口 a#V2(int, 来源)
            try {
                Class<?> adapter = Class.forName(
                        "com.dragon.read.component.shortvideo.impl.v2.view.adapter.a", false, cl);
                Method target = null;
                for (Method m : adapter.getDeclaredMethods()) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length != 2 || ps[0] != int.class || ps[1] != src) {
                        continue;
                    }
                    if ("V2".equals(m.getName())) {
                        target = m;
                        break;
                    }
                    if (target == null) {
                        target = m;
                    }
                }
                if (target != null) {
                    target.setAccessible(true);
                    mod.hook(target)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                markSource(chain.getArg(1));
                                return chain.proceed();
                            });
                    ok.append(target.getName());
                }
            } catch (Throwable ignored) {
            }
            // b) 适配器对外入口 d#a(float, z,z,z,z, 来源)：长按控制器 rb5.l 直接调它，
            //    比 a#V2 更靠上游；两个都挂，任一失效还有另一个。
            try {
                Class<?> wrap = Class.forName(
                        "com.dragon.read.component.shortvideo.impl.v2.view.adapter.d", false, cl);
                for (Method m : wrap.getDeclaredMethods()) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length != 6 || ps[ps.length - 1] != src) {
                        continue;
                    }
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                markSource(chain.getArg(5));
                                return chain.proceed();
                            });
                    ok.append(ok.length() == 0 ? "" : "+").append("d.a");
                    break;
                }
            } catch (Throwable ignored) {
            }

            if (ok.length() == 0) {
                return;
            }
            sSourceHook = true;
            UiController.logFile("player: 倍速来源钩子 " + ok + "(int,"
                    + src.getSimpleName() + ")");
        } catch (Throwable t) {
            sSourceHook = false;
            UiController.logFile("player: 倍速来源钩子不可用 " + t);
        }
    }

    /** 记录「本次倍速变更来自长按还是别处」。只看来源，不改数值。 */
    private static void markSource(Object source) {
        boolean press = (source == sSrcLongPress);
        if (press) {
            sPressAt = android.os.SystemClock.uptimeMillis();
        }
        sPressActive = press;
    }

    private static Object enumField(Class<?> en, String name) {
        try {
            Field f = en.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 长按提速中的写入（来源已由 {@link #hookSpeedSource} 判定）。
     *
     * <p>宿主这条通路写的是它自己硬编码的峰值，这里统一换成用户配置的
     * 「默认长按倍速」。值已经等于目标值时直接放行，避免无谓改写。
     */
    private static Object onSourcePress(XposedInterface.Chain chain, float orig, boolean customOn)
            throws Throwable {
        sPressAt = android.os.SystemClock.uptimeMillis();
        float boost = pressValue();
        if (Math.abs(orig - boost) <= 0.001f) {
            logSpeedPassthrough(orig);
            return chain.proceed();
        }
        UiController.logFile("player: press speed " + orig + " -> " + boost + " (来源:长按)");
        return chain.proceed(new Object[]{boost});
    }

    /**
     * 判断本次 {@code setSpeed} 是否来自「长按边缘临时倍速」通路。
     *
     * <p>为什么必须看调用栈：宿主长按目标值恒为 2.0f（e55/l.smali 里的
     * {@code const/high16 0x40000000}），而用户自定义值也可能是 2.0f，
     * 二者在 {@code setSpeed(float)} 的参数上**完全同值**，仅凭参数无法区分
     * （v2.42~2.44 用参数判据导致「自定义非 2.0x 时长按失效」）。
     *
     * <p>长按通路会经过以下专属帧（类名来自 7.3.9.32 反编译）：
     * <ul>
     *   <li>{@code e55/l} —— 长按手势控制器（onLongPress / 回落都经它）</li>
     *   <li>{@code e55/b} —— 其速率事件接口实现</li>
     *   <li>{@code bs4/c} —— 速率事件回调接口</li>
     * </ul>
     * 命中任一即为长按通路。用户选速走 {@code c65/c1}（顶部快捷）或弹层，
     * 栈里不会出现这些帧，故可区分。
     *
     * <p>栈帧数量上限 24：长按链路约 8~10 层，24 足够覆盖且控制开销。
     * 该判据只影响「是否改写倍速」，即便类名在某版本被混淆变化导致漏判，
     * 退化为「长按失效但选速正常」，不会引发崩溃。
     */
    private static boolean isTemporarySpeed() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        int limit = Math.min(stack.length, 24);
        for (int i = 0; i < limit; i++) {
            String cn = stack[i].getClassName();
            if (cn.equals("e55.l") || cn.equals("e55.b") || cn.equals("bs4.c")
                    || cn.endsWith("fullscreen.g") || cn.endsWith("fullscreen.i$d")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 长按边缘临时倍速通路（值必须来自 {@link #isTemporarySpeed()} 判定的调用）。
     *
     * <p>这条通路一次长按会产生两类写入：
     * <ol>
     *   <li><b>提速</b>：宿主把速率写成它**硬编码的峰值 2.0x**（`e55/l.smali` 里的
     *       `const/high16 0x40000000`），并持续以约 30Hz 重复写同一个值；</li>
     *   <li><b>回落</b>：松手时写回它自己记录的基准（通常是 1.0x）。</li>
     * </ol>
     *
     * <p>处理策略：
     * <ul>
     *   <li>提速 → 把 2.0x **改写成用户配置的「长按倍速」**（默认也是 2.0x，即不改动）；</li>
     *   <li>回落 → 改写成用户的常规倍速（若常规倍速开关关着则原样放行，
     *       否则宿主会把它冲成 1.0x，用户设定的倍速就丢了）。</li>
     * </ul>
     *
     * <p><b>为什么用状态机而不是比较数值大小</b>：回落值取决于宿主自己的基准，
     * 当用户常规倍速小于该基准时（例如常规 0.8x、回落写 1.0x），
     * 「谁大谁小」的判断会把回落误认成提速，进而把用户倍速顶成 2.0x。
     * 改为「一次长按内，首个写入即提速，值发生变化即回落」，与数值绝对大小无关。
     */
    private static Object onPressPath(XposedInterface.Chain chain, float orig, boolean customOn)
            throws Throwable {
        long now = android.os.SystemClock.uptimeMillis();
        boolean newPress = !sInPress || (now - sPressAt > 3000L);
        sPressAt = now;

        if (newPress) {
            // 新的一次长按：宿主长按提速首笔恒为硬编码峰值 2.0f（e55/l.smali）。
            // 若这一笔不是 2.0，绝不能当提速改写 —— 典型场景：按住超过 3 秒被
            // 下方超时切段，松手回落写 1.0 被误判成新长按，会把松手后的速度
            // 钉在长按倍速上（v2.68 日志实测大量 "press speed 1.0 -> 3.2"）。
            // 放行即可，退化情形（宿主未来改峰值）也只是长按不加速，不会错乱。
            if (Math.abs(orig - 2.0f) > 0.001f) {
                sInPress = false;
                logSpeedPassthrough(orig);
                return chain.proceed();
            }
            sInPress = true;
            sPressVal = orig;
            return applyPress(chain, orig);
        }
        if (Math.abs(orig - sPressVal) <= 0.001f) {
            // 提速持续重复写同一个值
            return applyPress(chain, orig);
        }

        // 值变了 → 本次长按结束，这是回落
        sInPress = false;
        if (!customOn) {
            logSpeedPassthrough(orig);
            return chain.proceed();
        }
        float base = speedValue();
        if (Math.abs(orig - base) <= 0.001f) {
            logSpeedPassthrough(orig);
            return chain.proceed();
        }
        UiController.logFile("player: speed " + orig + " -> " + base + " (长按回落)");
        return chain.proceed(new Object[]{base});
    }

    /** 把宿主的硬编码提速峰值改写成用户配置的长按倍速。 */
    private static Object applyPress(XposedInterface.Chain chain, float orig) throws Throwable {
        float boost = pressValue();
        if (Math.abs(orig - boost) <= 0.001f) {
            logSpeedPassthrough(orig);
            return chain.proceed();
        }
        UiController.logFile("player: press speed " + orig + " -> " + boost);
        return chain.proceed(new Object[]{boost});
    }

    /**
     * 放行日志做限流：边缘长按提速会**持续**以 30Hz 左右重复写同一个值，
     * 不去重会把 rgtools_log.txt 瞬间刷爆，反而看不到真正的选速记录。
     * 相同值 2 秒内只记一条。
     */
    private static volatile float sLastPassVal = Float.NaN;
    private static volatile long sLastPassAt;

    /** 长按状态机：是否处于一次长按中 / 本次长按的提速值 / 最近一次长按通路写入时间。 */
    private static volatile boolean sInPress;
    private static volatile float sPressVal = Float.NaN;
    private static volatile long sPressAt;

    private static void logSpeedPassthrough(float v) {
        long now = android.os.SystemClock.uptimeMillis();
        if (v == sLastPassVal && now - sLastPassAt < 2000L) {
            return;
        }
        sLastPassVal = v;
        sLastPassAt = now;
        UiController.logFile("player: speed " + v + " pass(临时倍速)");
    }

    /* ---------------- 配置读取（hook 回调里没有 Activity，用 appCtx） ---------------- */

    private static boolean qualityOn() {
        Context c = UiController.appCtx();
        return c == null || Config.maxQuality(c);   // 配置未就绪时按默认（开）
    }

    private static boolean speedOn() {
        Context c = UiController.appCtx();
        return c != null && Config.speedCustomOn(c);
    }

    private static float speedValue() {
        Context c = UiController.appCtx();
        return (c == null ? 200 : Config.speedCustom(c)) / 100f;
    }

    private static float pressValue() {
        Context c = UiController.appCtx();
        return (c == null ? 200 : Config.pressSpeedCustom(c)) / 100f;
    }

    /** 读引擎 Resolution 的静态常量（不一定是 public，用 declared + accessible）。 */
    private static Object staticRes(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            return null;
        }
    }
}

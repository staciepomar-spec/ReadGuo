package com.aloi.mist;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.widget.Toast;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 网易云游戏（{@code com.netease.android.cloudgame} 2.9.6）的广告 / 弹窗清理。
 *
 * <p>该宿主同时接了 TopOn / GroMore / UBiX 三家广告聚合，以及自己的开屏、激励视频、
 * 首页展示位和升级/福利弹窗。这里不逐个打点 SDK，而是从宿主自己的入口切：
 * <ul>
 *   <li>开屏：SplashActivity 启动 SplashAdActivity / SplashImageActivity 时改跳 MainActivity；</li>
 *   <li>广告总开关：PluginAd#t0() 恒 false，并跳过 SDK 初始化；</li>
 *   <li>激励视频 / 广告位请求：AbstractAdvertisementService 与 api.ad.x 直接失败回调；</li>
 *   <li>首页展示位：隐藏 game_banner_wrapper / game_notice_wrapper / game_txt_banner_wrapper
 *       以及 top_banner_iv、底部 banner 等；</li>
 *   <li>自动弹窗：屏蔽 GuideService 自动引导、福利弹窗、升级插件与升级弹窗；</li>
 *   <li>广告 SDK 的 Activity 一律拦掉。</li>
 * </ul>
 */
final class CloudGame {

    static final String PKG = "com.netease.android.cloudgame";

    private static final String MAIN =
            "com.netease.android.cloudgame.activity.MainActivity";
    private static final String SPLASH_AD =
            "com.netease.android.cloudgame.activity.SplashAdActivity";
    private static final String SPLASH_IMAGE =
            "com.netease.android.cloudgame.activity.SplashImageActivity";

    /** 广告聚合 / 第三方广告 SDK 的 Activity 前缀，一律拦截。 */
    private static final String[] AD_ACTIVITY_PREFIXES = {
            "com.anythink.",
            "com.qq.e.",
            "com.bytedance.sdk.openadsdk",
            "com.baidu.mobads",
            "com.sigmob.",
            "com.mbridge.",
            "com.kwad.",
            "com.adprof.",
            "com.alliance.ssp.",
            "com.netease.android.cloudgame.plugin.ad.",
            "com.netease.android.cloudgame.plugin.upgrade.ui.",
    };

    /** 首页 / 全局广告与推广展示位的 resource id 名（受「首页推广展示位」开关控制）。 */
    private static final String[] HOME_ID_NAMES = {
            "game_banner_wrapper",       // 首页大图轮播
            "game_banner_pager",         // 大图轮播 ViewPager
            "banner_point",              // 轮播指示点
            "game_notice_wrapper",       // 首页顶部滚动公告条
            "game_txt_banner_wrapper",   // 首页推广文字链 / 活动条
            "txt_banner_scroll",         // 推广 chips 横向滚动
            "txt_banner_container",      // 推广 chips 容器
            "start_mask",
            "end_mask",
            "top_banner_iv",             // 首页右上角推广角标
            "main_bottom_banner",        // 主界面底部 banner
            "main_unLogin_banner",       // 未登录引导 banner
            "notice_bottom_banner",      // 公告底部 banner
            "live_banner_wrapper",       // 直播页活动 banner
            "welfare_fragment_activity", // 福利页「更多活动推荐」（含广告 banner）
            "activity_entry_icon",        // 右下角悬浮活动入口
            "side_pendant_container",    // 侧边悬浮挂件
            "game_pendant_list",         // 挂件列表
            "ad_banner",
            "ad_container",
            "ad_view",
            "ads_info_bind_to_view",
            "jump_ad_banner",
    };

    /** 我的页 / 内购与会员相关展示位（受「我的页与内购精简」开关控制）。 */
    private static final String[] MINE_ID_NAMES = {
            "mine_banner_wrapper",       // 我的页活动轮播
            "mine_banner_content",
            "mine_banner_mask",
            "mine_top_banner",           // 我的页顶部推广 banner
            "mine_ui_banner_container",
            "mine_fragment_activity",     // 我的页悬浮活动容器
            "mine_ui_ad_container",
            "mine_ui_ad_layout",
            "pay_tab_view",               // 我的页会员/充值卡片
            "mine_ui_pay_container",
            "mobile_rights_container",
            "pay_btn",
            "pay_bottom_container",
            "mine_bottom_login_entry",    // 订单详情 / 云上商城
            "my_order",
            "my_present",
            "download_manage",            // 下载管理
            "invite_friend",              // 邀请有礼
            "exchange",                   // 兑换码
            // 云游戏内菜单 / 提示中的会员与充值项
            "gaming_menu_item_vip_btn",
            "gaming_menu_item_vip_expire_time",
            "gaming_menu_item_vip_icon",
            "gaming_menu_item_vip_info",
            "gaming_menu_time_vip",
            "gaming_menu_vip_ultimate_expire_date",
            "gaming_menu_vip_ultimate_layout",
            "gaming_menu_vip_ultimate_name",
            "gaming_view_notify_payment_layout",
            "gaming_view_notify_payment_button",
            "gaming_view_notify_payment_icon",
            "gaming_view_notify_payment_left",
            "gaming_view_notify_payment_fob_layout",
    };

    private static final int CAT_HOME = 1;
    private static final int CAT_MINE = 2;
    private static final int CAT_ADS = 3;
    private static final int CAT_POPUPS = 4;
    private static final int CAT_TABS = 5;
    private static final int CAT_AUTOSIGN = 6;
    private static final int CAT_VIP = 7;

    private static boolean catEnabled(int cat) {
        switch (cat) {
            case CAT_HOME:
                return cgCleanHome();
            case CAT_MINE:
                return cgSlimMine();
            case CAT_ADS:
                return cgBlockAds();
            case CAT_POPUPS:
                return cgBlockPopups();
            case CAT_TABS:
                return cgHideTabs();
            case CAT_AUTOSIGN:
                return cgAutoSign();
            case CAT_VIP:
                return cgUnlockVip();
            default:
                return false;
        }
    }

    private static volatile boolean sInit;
    private static volatile String sStatus;
    private static final Set<Integer> sHomeIds = new HashSet<>();
    private static final Set<Integer> sMineIds = new HashSet<>();
    private static volatile boolean sIdsReady;
    private static volatile ClassLoader sCl;
    private static volatile boolean sAutoSignScheduled;
    private static volatile String sAutoSignHandledDay;
    private static volatile boolean sVipLogged;
    private static final Handler UI_HANDLER = new Handler(Looper.getMainLooper());

    /** 我们隐藏过的视图 → {原 visibility, 原宽, 原高, 分类}，用于开关关闭时恢复。 */
    private static final java.util.WeakHashMap<View, int[]> TRACKED =
            new java.util.WeakHashMap<>();
    /** 被我们塞过合成会员信息的 UserInfoResponse → 原 vip 字段值。 */
    private static final java.util.WeakHashMap<Object, Object> VIP_ORIG =
            new java.util.WeakHashMap<>();
    /** 被我们改过的 UserInfoResponse → {原 bluray, 原 pcBluray}。 */
    private static final java.util.WeakHashMap<Object, boolean[]> VIP_BOOL_ORIG =
            new java.util.WeakHashMap<>();

    private static boolean cgBlockAds() {
        return Config.cgBlockAds(UiController.appCtx());
    }

    private static boolean cgBlockPopups() {
        return Config.cgBlockPopups(UiController.appCtx());
    }

    private static boolean cgCleanHome() {
        return Config.cgCleanHome(UiController.appCtx());
    }

    private static boolean cgHideTabs() {
        return Config.cgHideTabs(UiController.appCtx());
    }

    private static boolean cgSlimMine() {
        return Config.cgSlimMine(UiController.appCtx());
    }

    private static boolean cgAutoSign() {
        return Config.cgAutoSign(UiController.appCtx());
    }

    private static boolean cgUnlockVip() {
        return Config.cgUnlockVip(UiController.appCtx());
    }

    private CloudGame() {
    }

    static String status() {
        return sStatus;
    }

    static void hook(XposedModule mod, ClassLoader cl) {
        if (sInit) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("start=").append(hookStartActivity(mod));
        sb.append(" plugin=").append(hookPluginAd(mod, cl));
        sb.append(" ad=").append(hookReward(mod, cl));
        sb.append(" adhttp=").append(hookAdHttp(mod, cl));
        sb.append(" upgrade=").append(hookUpgrade(mod, cl));
        sb.append(" guide=").append(hookGuide(mod, cl));
        sb.append(" dialog=").append(hookDialog(mod, cl));
        sb.append(" presenter=").append(hookPresenters(mod, cl));
        sb.append(" stub=").append(hookStub(mod));
        sb.append(" view=").append(hookViewHide(mod));
        sb.append(" tabs=").append(hookBottomTabs(mod, cl));
        sb.append(" autosign=").append(hookAutoSign(mod, cl));
        sCl = cl;
        sb.append(" vip=").append(hookVipUnlock(mod, cl));
        sb.append(" entry=").append(hookLongPress(mod));
        sb.append(" highspec=").append(hookHighSpecBypass(mod, cl));
        sStatus = sb.toString();
        sInit = true;
        UiController.logFile("cloudgame: install " + sb);
    }

    /* ---------------- 开屏广告 / 广告 Activity ---------------- */

    private static String hookStartActivity(XposedModule mod) {
        try {
            Method m1 = Activity.class.getDeclaredMethod("startActivity", Intent.class);
            m1.setAccessible(true);
            mod.hook(m1)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (cgBlockAds() && handleStartRedirect(chain.getThisObject(),
                                (Intent) chain.getArg(0))) {
                            return null;
                        }
                        return chain.proceed();
                    });
            try {
                Method m2 = Activity.class.getDeclaredMethod(
                        "startActivity", Intent.class, Bundle.class);
                m2.setAccessible(true);
                mod.hook(m2)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (cgBlockAds() && handleStartRedirect(chain.getThisObject(),
                                    (Intent) chain.getArg(0))) {
                                return null;
                            }
                            return chain.proceed();
                        });
            } catch (Throwable ignored) {
            }
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: start hook failed " + t);
            return "fail";
        }
    }

    /**
     * Activity.startActivity 处理：开屏广告重定向到 MainActivity，广告 SDK 页面直接吞掉。
     * @return true 表示跳过原调用
     */
    private static boolean handleStartRedirect(Object self, Intent in) {
        try {
            if (in == null || in.getComponent() == null) {
                return false;
            }
            String cn = in.getComponent().getClassName();
            if (cn == null) {
                return false;
            }
            if (SPLASH_AD.equals(cn) || SPLASH_IMAGE.equals(cn)) {
                if (self instanceof Activity) {
                    Activity a = (Activity) self;
                    try {
                        Intent next = new Intent();
                        next.setClassName(a.getPackageName(), MAIN);
                        a.startActivity(next);
                        UiController.logFile("cloudgame: splash ad -> main (" + cn + ")");
                    } catch (Throwable t) {
                        UiController.logFile("cloudgame: redirect failed " + t);
                    }
                }
                return true;
            }
            if (isAdActivity(cn)) {
                UiController.logFile("cloudgame: block ad activity " + cn);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isAdActivity(String cn) {
        for (String p : AD_ACTIVITY_PREFIXES) {
            if (cn.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /* ---------------- 广告总开关 / SDK 初始化 ---------------- */

    private static String hookPluginAd(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.plugin.ad.PluginAd");
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            try {
                Method t0 = cls.getDeclaredMethod("t0");
                t0.setAccessible(true);
                mod.hook(t0)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> cgBlockAds() ? Boolean.FALSE : chain.proceed());
                n++;
            } catch (Throwable ignored) {
            }
            try {
                for (Method m : cls.getDeclaredMethods()) {
                    if ("r".equals(m.getName()) && m.getParameterCount() == 1) {
                        m.setAccessible(true);
                        mod.hook(m)
                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> cgBlockAds() ? null : chain.proceed());
                        n++;
                    }
                }
            } catch (Throwable ignored) {
            }
            UiController.logFile("cloudgame: plugin hooks=" + n);
            return n == 0 ? "nohook" : "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: PluginAd hook failed " + t);
            return "fail";
        }
    }

    /* ---------------- 激励视频 / 广告请求 ---------------- */

    private static String hookReward(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.api.ad.AbstractAdvertisementService");
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                String name = m.getName();
                boolean hit = ("I2".equals(name) && m.getParameterCount() == 4)
                        || ("K2".equals(name) && m.getParameterCount() == 3);
                if (!hit) {
                    continue;
                }
                m.setAccessible(true);
                final int cbIndex = m.getParameterCount() - 1;
                mod.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!cgBlockAds()) {
                                return chain.proceed();
                            }
                            try {
                                Object cb = chain.getArg(cbIndex);
                                invokeMethod(cb, "onError");
                            } catch (Throwable ignored) {
                            }
                            return null;
                        });
                n++;
            }
            return n == 0 ? "nohook" : "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: reward hook failed " + t);
            return "fail";
        }
    }

    private static String hookAdHttp(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.api.ad.x");
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                String name = m.getName();
                int pc = m.getParameterCount();
                if (("a4".equals(name) || "x0".equals(name) || "p".equals(name))
                        && pc == 1) {
                    // 展示「升级才能看广告」弹窗 / 预加载广告
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> cgBlockAds() ? null : chain.proceed());
                    n++;
                } else if ("h1".equals(name) && pc == 2) {
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                if (!cgBlockAds()) {
                                    return chain.proceed();
                                }
                                try {
                                    invokeMethod(chain.getArg(1), "call", (Object) null);
                                } catch (Throwable ignored) {
                                }
                                return null;
                            });
                    n++;
                } else if ("l2".equals(name) && pc == 3) {
                    // 嵌入式广告（首页/列表广告位）：直接回调失败，不展示
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                if (!cgBlockAds()) {
                                    return chain.proceed();
                                }
                                try {
                                    invokeOnFail(chain.getArg(2), 0, "blocked");
                                } catch (Throwable ignored) {
                                }
                                return null;
                            });
                    n++;
                }
            }
            return n == 0 ? "nohook" : "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: ad http hook failed " + t);
            return "fail";
        }
    }

    /* ---------------- 升级插件 ---------------- */

    private static String hookUpgrade(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl, "x8.d");
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                String name = m.getName();
                int pc = m.getParameterCount();
                boolean hit = ("v2".equals(name) && pc == 0)
                        || ("g0".equals(name) && pc == 0)
                        || ("i".equals(name) && pc == 1)
                        || ("X4".equals(name) && pc == 2)
                        || ("d4".equals(name) && pc == 3)
                        || ("L4".equals(name) && pc == 2);
                if (!hit) {
                    continue;
                }
                m.setAccessible(true);
                final boolean returnsBool = "v2".equals(name);
                mod.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!cgBlockPopups()) {
                                return chain.proceed();
                            }
                            return returnsBool ? Boolean.FALSE : null;
                        });
                n++;
            }
            return n == 0 ? "nohook" : "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: upgrade hook failed " + t);
            return "fail";
        }
    }

    /* ---------------- 自动弹窗（引导 / 福利 / 升级） ---------------- */

    private static String hookGuide(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.plugin.guide.service.GuideService");
            if (cls == null) {
                return "absent";
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                if ("N1".equals(m.getName()) && m.getParameterCount() == 1) {
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> cgBlockPopups() ? null : chain.proceed());
                    n++;
                }
            }
            return n == 0 ? "nohook" : "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: guide hook failed " + t);
            return "fail";
        }
    }

    private static String hookDialog(XposedModule mod, ClassLoader cl) {
        try {
            Method show = Dialog.class.getDeclaredMethod("show");
            show.setAccessible(true);
            mod.hook(show)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            String cn = self == null ? "" : self.getClass().getName();
                            boolean block = (isPopupDialog(cn) && cgBlockPopups())
                                    || (isAdActivity(cn) && cgBlockAds());
                            if (block) {
                                UiController.logFile("cloudgame: block dialog " + cn);
                                return null;
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: dialog hook failed " + t);
            return "fail";
        }
    }

    private static boolean isPopupDialog(String cn) {
        return cn.contains("UpgradeDetailDialog")
                || cn.contains("UpgradeProgressDialog")
                || cn.contains("TestFlightUpgradeDialog")
                || cn.equals("com.netease.android.cloudgame.dialog.WelfareDailyDialog");
    }

    /* ---------------- 首页 / 我的 / 直播 推广位加载入口 ---------------- */

    private static String hookPresenters(XposedModule mod, ClassLoader cl) {
        int n = 0;
        // 首页三个推广 presenter：公告条 / 文字 chips / 大图轮播
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.presenter.GameNoticePresenter", "O", 0, CAT_HOME);
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.presenter.GameTxtBannerPresenter", "N", 0, CAT_HOME);
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.presenter.GameBannerPresenter", "K", 0, CAT_HOME);
        // 首页右上角推广角标（top_banner_iv）及其气泡引导
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.fragment.GameUIFragment", "Z", 1, CAT_HOME);
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.fragment.GameUIFragment", "O", 0, CAT_HOME);
        // 我的页 / 直播页活动 banner
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.presenter.MineBannerPresenter", "G", 0, CAT_MINE);
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.presenter.LiveBannerPresenter", "E", 0, CAT_HOME);
        // 福利页「更多活动推荐」卡片（含广告 banner）
        n += hookWelfareActivity(mod, cl);
        // 我的页会员过期 / 免费时长到期提醒弹窗
        n += hookNoopVoid(mod, cl,
                "com.netease.android.cloudgame.fragment.MineUIFragment", "X", 1, CAT_MINE);
        return n >= 7 ? "ok" : ("n=" + n);
    }

    private static int hookWelfareActivity(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> cls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.presenter.WelfareActivityPresenter");
            if (cls == null) {
                return 0;
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                boolean hit = ("G".equals(m.getName()) && m.getParameterCount() == 0)
                        || ("I".equals(m.getName()) && m.getParameterCount() == 1);
                if (!hit) {
                    continue;
                }
                m.setAccessible(true);
                mod.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!cgCleanHome()) {
                                return chain.proceed();
                            }
                            try {
                                hidePresenterRoot(chain.getThisObject(), CAT_HOME);
                            } catch (Throwable ignored) {
                            }
                            return null;
                        });
                n++;
            }
            return n;
        } catch (Throwable t) {
            UiController.logFile("cloudgame: welfare presenter hook failed " + t);
            return 0;
        }
    }

    /** 反射找到 presenter 持有的 ViewBinding 根视图并整块隐藏。 */
    private static void hidePresenterRoot(Object presenter, int cat) {
        if (presenter == null) {
            return;
        }
        for (java.lang.reflect.Field f : presenter.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(presenter);
                if (val == null) {
                    continue;
                }
                Object root = invokeNoArg(val, "getRoot");
                if (root instanceof View) {
                    hideViewFully((View) root, cat);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static int hookNoopVoid(XposedModule mod, ClassLoader cl,
                                    String className, String methodName, int paramCount,
                                    int cat) {
        try {
            Class<?> cls = RGModule.tryLoad(cl, className);
            if (cls == null) {
                return 0;
            }
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
                if (!methodName.equals(m.getName()) || m.getParameterCount() != paramCount) {
                    continue;
                }
                m.setAccessible(true);
                mod.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> catEnabled(cat) ? null : chain.proceed());
                n++;
            }
            return n;
        } catch (Throwable t) {
            UiController.logFile("cloudgame: hook " + className + "." + methodName
                    + " failed " + t);
            return 0;
        }
    }

    /* ---------------- 被屏蔽的 ViewStub 不再 inflate ---------------- */

    private static String hookStub(XposedModule mod) {
        try {
            Method sv = ViewStub.class.getDeclaredMethod("setVisibility", int.class);
            sv.setAccessible(true);
            mod.hook(sv)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            if (self instanceof ViewStub && isBlockedStub((ViewStub) self)) {
                                return null;
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: stub hook failed " + t);
            return "fail";
        }
    }

    private static boolean isBlockedStub(ViewStub s) {
        if (!sIdsReady) {
            Context c = UiController.appCtx();
            ensureIds(c != null ? c : s.getContext());
        }
        int cat = categoryOf(s.getId());
        return cat != 0 && catEnabled(cat);
    }

    /* ---------------- 首页推广展示位隐藏 ---------------- */

    private static String hookViewHide(XposedModule mod) {
        try {
            Method attach = View.class.getDeclaredMethod("onAttachedToWindow");
            attach.setAccessible(true);
            mod.hook(attach)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Object self = chain.getThisObject();
                            if (self instanceof View) {
                                hideIfBlocked((View) self);
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });

            Method vis = View.class.getDeclaredMethod("setVisibility", int.class);
            vis.setAccessible(true);
            mod.hook(vis)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Object arg = chain.getArg(0);
                            if (arg instanceof Integer && (Integer) arg == View.VISIBLE) {
                                Object self = chain.getThisObject();
                                if (self instanceof View) {
                                    hideIfBlocked((View) self);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: view hide hook failed " + t);
            return "fail";
        }
    }

    private static int categoryOf(int id) {
        if (sHomeIds.contains(id)) {
            return CAT_HOME;
        }
        if (sMineIds.contains(id)) {
            return CAT_MINE;
        }
        return 0;
    }

    private static void hideIfBlocked(View v) {
        try {
            if (v == null) {
                return;
            }
            if (!sIdsReady) {
                Context c = UiController.appCtx();
                if (c == null) {
                    c = v.getContext();
                }
                ensureIds(c);
            }
            int id = v.getId();
            if (id == 0) {
                return;
            }
            int cat = categoryOf(id);
            if (cat == 0 || !catEnabled(cat)) {
                return;
            }
            if (hideViewFully(v, cat)) {
                UiController.logFile("cloudgame: hide view id="
                        + v.getResources().getResourceEntryName(id));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 置 GONE 并把占位压成 1px；记录原始状态，供开关关闭时恢复。 */
    private static boolean hideViewFully(View v, int cat) {
        if (v == null) {
            return false;
        }
        synchronized (TRACKED) {
            if (!TRACKED.containsKey(v)) {
                int vis = v.getVisibility();
                int ow = 0;
                int oh = 0;
                try {
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    if (lp != null) {
                        ow = lp.width;
                        oh = lp.height;
                    }
                } catch (Throwable ignored) {
                }
                TRACKED.put(v, new int[]{vis, ow, oh, cat});
            }
        }
        boolean changed = false;
        try {
            if (v.getVisibility() != View.GONE) {
                v.setVisibility(View.GONE);
                changed = true;
            }
        } catch (Throwable ignored) {
        }
        // 推广位的 ViewStub 带 ratio（如 height=0dp + 343:128），GONE 后
        // ConstraintLayout 仍会按比例留出整块空白；压成 1px 把占位收掉。
        try {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null && (lp.width != 1 || lp.height != 1)) {
                lp.width = 1;
                lp.height = 1;
                v.requestLayout();
                changed = true;
            }
        } catch (Throwable ignored) {
        }
        return changed;
    }

    private static void restoreView(View v, int[] info) {
        if (v == null || info == null) {
            return;
        }
        try {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null && (lp.width != info[1] || lp.height != info[2])) {
                lp.width = info[1];
                lp.height = info[2];
                v.requestLayout();
            }
            if (v.getVisibility() != info[0]) {
                v.setVisibility(info[0]);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 开关切换后即时应用：恢复关闭项、隐藏开启项。 */
    static void reapply(Activity a) {
        try {
            java.util.List<View> keys;
            synchronized (TRACKED) {
                keys = new java.util.ArrayList<>(TRACKED.keySet());
            }
            for (View v : keys) {
                if (v == null) {
                    continue;
                }
                int[] info;
                synchronized (TRACKED) {
                    info = TRACKED.get(v);
                }
                if (info == null) {
                    continue;
                }
                if (catEnabled(info[3])) {
                    hideViewFully(v, info[3]);
                } else {
                    restoreView(v, info);
                }
            }
            if (a != null && !a.isFinishing()) {
                walkHide(a.getWindow().getDecorView());
            }
            if (!cgUnlockVip()) {
                restoreAllVipFields();
            }
            UiController.logFile("cloudgame: reapply");
        } catch (Throwable t) {
            UiController.logFile("cloudgame: reapply err " + t);
        }
    }

    private static void walkHide(View v) {
        if (v == null) {
            return;
        }
        hideIfBlocked(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walkHide(g.getChildAt(i));
            }
        }
    }

    /** 底部 Tab 开关切换后刷新主界面（优先触发宿主 x0() 重建 Tab）。 */
    static void refreshTabs(Activity a) {
        if (a == null) {
            return;
        }
        try {
            Method x0 = a.getClass().getDeclaredMethod("x0");
            x0.setAccessible(true);
            x0.invoke(a);
        } catch (Throwable t) {
            try {
                a.recreate();
            } catch (Throwable ignored) {
            }
        }
    }

    static void onAutoSignToggle(boolean enabled) {
        if (enabled) {
            sAutoSignHandledDay = null;
            scheduleAutoSign();
        }
    }

    private static void ensureIds(Context c) {
        if (sIdsReady || c == null) {
            return;
        }
        try {
            Resources res = c.getResources();
            String pkg = c.getPackageName();
            for (String n : HOME_ID_NAMES) {
                int id = res.getIdentifier(n, "id", pkg);
                if (id != 0) {
                    sHomeIds.add(id);
                }
            }
            for (String n : MINE_ID_NAMES) {
                int id = res.getIdentifier(n, "id", pkg);
                if (id != 0) {
                    sMineIds.add(id);
                }
            }
            sIdsReady = true;
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 底部 Tab 只保留「游戏」「我的」 ---------------- */

    private static String hookBottomTabs(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> jc = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.activity.j");
            Class<?> fid = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.fragment.AbstractMainUIFragment$FragmentId");
            if (jc == null || fid == null) {
                return "absent";
            }
            final Object game = Enum.valueOf((Class) fid, "GAME");
            final Object mine = Enum.valueOf((Class) fid, "MINE");
            // 运行时字段名是短混淆名，不能写死；改 hook e()（tab 列表）与 a()（tab 下标）。
            Method e = jc.getDeclaredMethod("e");
            e.setAccessible(true);
            mod.hook(e)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!cgHideTabs()) {
                            return chain.proceed();
                        }
                        Object arr = Array.newInstance(fid, 2);
                        Array.set(arr, 0, game);
                        Array.set(arr, 1, mine);
                        return arr;
                    });
            Method a = jc.getDeclaredMethod("a", fid);
            a.setAccessible(true);
            mod.hook(a)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!cgHideTabs()) {
                            return chain.proceed();
                        }
                        Object id = chain.getArg(0);
                        if (game.equals(id)) {
                            return Integer.valueOf(0);
                        }
                        if (mine.equals(id)) {
                            return Integer.valueOf(1);
                        }
                        return Integer.valueOf(-1);
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: tabs hook failed " + t);
            return "fail";
        }
    }

    /* ---------------- 打开软件自动签到（含签到时长） ---------------- */

    private interface SignCallback {
        void onSuccess(Object obj);

        void onFail(int code, String msg);
    }

    private static String hookAutoSign(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> main = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.activity.MainActivity");
            if (main == null) {
                return "absent";
            }
            int n = 0;
            try {
                Method onCreate = main.getDeclaredMethod("onCreate", Bundle.class);
                onCreate.setAccessible(true);
                mod.hook(onCreate)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            try {
                                scheduleAutoSign();
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                n++;
            } catch (Throwable ignored) {
            }
            try {
                Method onResume = main.getDeclaredMethod("onResume");
                onResume.setAccessible(true);
                mod.hook(onResume)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            try {
                                scheduleAutoSign();
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                n++;
            } catch (Throwable ignored) {
            }
            return n > 0 ? "ok" : "nohook";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: autosign hook failed " + t);
            return "fail";
        }
    }

    private static void scheduleAutoSign() {
        if (!cgAutoSign()) {
            return;
        }
        String today = todayStr();
        if (today.equals(sAutoSignHandledDay) || sAutoSignScheduled) {
            return;
        }
        sAutoSignScheduled = true;
        UI_HANDLER.postDelayed(() -> {
            sAutoSignScheduled = false;
            try {
                runAutoSign();
            } catch (Throwable t) {
                UiController.logFile("cloudgame: autosign err " + t);
            }
        }, 1800L);
    }

    private static void runAutoSign() {
        if (!cgAutoSign()) {
            return;
        }
        ClassLoader cl = sCl;
        if (cl == null) {
            return;
        }
        if (!isLoggedIn(cl)) {
            UiController.logFile("cloudgame: autosign skip not-login");
            return;
        }
        final String today = todayStr();
        if (today.equals(sAutoSignHandledDay)) {
            return;
        }
        sAutoSignHandledDay = today;
        final Class<?> signIface = RGModule.tryLoad(cl, "u8.a");
        final Object svc = getSignService(cl, signIface);
        final Class<?> kIface = RGModule.tryLoad(cl,
                "com.netease.android.cloudgame.network.SimpleHttp$k");
        final Class<?> bIface = RGModule.tryLoad(cl,
                "com.netease.android.cloudgame.network.SimpleHttp$b");
        if (svc == null || signIface == null || kIface == null || bIface == null) {
            sAutoSignHandledDay = null;
            UiController.logFile("cloudgame: autosign service missing");
            return;
        }
        try {
            Object k = newCallback(cl, kIface, new SignCallback() {
                @Override
                public void onSuccess(Object obj) {
                    try {
                        handleSignRecords(cl, svc, signIface, kIface, obj, today);
                    } catch (Throwable t) {
                        UiController.logFile("cloudgame: autosign records err " + t);
                    }
                }

                @Override
                public void onFail(int code, String msg) {
                    sAutoSignHandledDay = null;
                    UiController.logFile("cloudgame: autosign records fail "
                            + code + " " + msg);
                }
            });
            Object b = newCallback(cl, bIface, new SignCallback() {
                @Override
                public void onSuccess(Object obj) {
                }

                @Override
                public void onFail(int code, String msg) {
                    sAutoSignHandledDay = null;
                    UiController.logFile("cloudgame: autosign records fail "
                            + code + " " + msg);
                }
            });
            if (k == null) {
                sAutoSignHandledDay = null;
                return;
            }
            Method h5 = signIface.getMethod("h5", kIface, bIface);
            h5.setAccessible(true);
            h5.invoke(svc, k, b);
            UiController.logFile("cloudgame: autosign query records");
        } catch (Throwable t) {
            sAutoSignHandledDay = null;
            UiController.logFile("cloudgame: autosign query err " + t);
        }
    }

    private static void handleSignRecords(ClassLoader cl, Object svc, Class<?> signIface,
                                          Class<?> kIface, Object recordsObj, String today) {
        boolean hasToday = false;
        StringBuilder dates = new StringBuilder();
        if (recordsObj instanceof List) {
            for (Object r : (List<?>) recordsObj) {
                String d = readDateField(r);
                if (d != null) {
                    if (dates.length() > 0) {
                        dates.append(',');
                    }
                    dates.append(d);
                    if (d.contains(today)) {
                        hasToday = true;
                    }
                }
            }
        }
        if (hasToday) {
            setSignedTodayLocal(cl);
            StringBuilder detail = new StringBuilder();
            if (recordsObj instanceof List) {
                for (Object r : (List<?>) recordsObj) {
                    String d = readDateField(r);
                    if (d != null && d.contains(today)) {
                        detail.append(describeAwards(readListField(r)));
                    }
                }
            }
            UiController.logFile("cloudgame: autosign already-signed records=[" + dates
                    + "] awards=" + detail);
            return;
        }
        UiController.logFile("cloudgame: autosign records=[" + dates + "] -> sign-today");
        invokeSignToday(cl, svc, signIface, kIface);
    }

    private static void invokeSignToday(final ClassLoader cl, Object svc, Class<?> signIface,
                                        Class<?> kIface) {
        try {
            Object k = newCallback(cl, kIface, new SignCallback() {
                @Override
                public void onSuccess(Object obj) {
                    try {
                        String summary = summarizeAwards(obj);
                        setSignedTodayLocal(cl);
                        UiController.logFile("cloudgame: autosign success " + summary);
                        final String msg = summary.isEmpty()
                                ? "隐雾：今日自动签到成功"
                                : "隐雾：今日自动签到（" + summary + "）";
                        UI_HANDLER.post(() -> {
                            try {
                                Context c = UiController.appCtx();
                                if (c != null) {
                                    Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
                                }
                            } catch (Throwable ignored) {
                            }
                        });
                    } catch (Throwable t) {
                        UiController.logFile("cloudgame: autosign success err " + t);
                    }
                }

                @Override
                public void onFail(int code, String msg) {
                    UiController.logFile("cloudgame: autosign sign fail " + code + " " + msg);
                }
            });
            if (k == null) {
                return;
            }
            Method z0 = signIface.getMethod("z0", kIface);
            z0.setAccessible(true);
            z0.invoke(svc, k);
            UiController.logFile("cloudgame: autosign sign-today requested");
        } catch (Throwable t) {
            UiController.logFile("cloudgame: autosign sign req err " + t);
        }
    }

    private static String readDateField(Object record) {
        if (record == null) {
            return null;
        }
        try {
            Field target = null;
            Field[] fs = record.getClass().getDeclaredFields();
            for (Field f : fs) {
                if ("f90061c".equals(f.getName())) {
                    target = f;
                    break;
                }
            }
            if (target == null) {
                for (Field f : fs) {
                    if (f.getType() == String.class) {
                        target = f;
                        break;
                    }
                }
            }
            if (target == null) {
                return null;
            }
            target.setAccessible(true);
            Object v = target.get(record);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object readListField(Object record) {
        if (record == null) {
            return null;
        }
        try {
            for (Field f : record.getClass().getDeclaredFields()) {
                if (List.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f.get(record);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String describeAwards(Object obj) {
        if (!(obj instanceof List)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Object award : (List<?>) obj) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            Object title = invokeNoArg(award, "getTitle");
            Boolean pc = (Boolean) invokeNoArg(award, "isPcGameFree");
            Boolean high = (Boolean) invokeNoArg(award, "isHighPcGameFree");
            Object pcInfo = invokeNoArg(award, "getPcFreeGameInfo");
            Object await = invokeNoArg(award, "getAwaitReceived");
            Object msg = invokeNoArg(award, "getSignMsg");
            sb.append(title)
                    .append("[pc=").append(Boolean.TRUE.equals(pc) || Boolean.TRUE.equals(high))
                    .append(",pcInfo=").append(pcInfo != null)
                    .append(",await=").append(await)
                    .append(",msg=").append(msg).append(']');
        }
        return sb.toString();
    }

    private static String summarizeAwards(Object obj) {
        if (!(obj instanceof List)) {
            return "";
        }
        StringBuilder first = new StringBuilder();
        StringBuilder all = new StringBuilder();
        for (Object award : (List<?>) obj) {
            Object title = invokeNoArg(award, "getTitle");
            String t = title == null ? "" : String.valueOf(title).trim();
            if (t.isEmpty()) {
                continue;
            }
            if (all.length() > 0) {
                all.append("；");
            }
            all.append(t);
            if (first.length() == 0) {
                first.append(t);
            }
        }
        if (all.length() > 0) {
            UiController.logFile("cloudgame: autosign awards " + all);
        }
        if (first.length() > 26) {
            return first.substring(0, 26) + "…";
        }
        return first.toString();
    }

    private static boolean isLoggedIn(ClassLoader cl) {
        try {
            Class<?> ya = RGModule.tryLoad(cl, "y5.a");
            if (ya == null) {
                return false;
            }
            Object inst = ya.getMethod("g").invoke(null);
            if (inst == null) {
                return false;
            }
            return Boolean.TRUE.equals(ya.getMethod("n").invoke(inst));
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object accountStore(ClassLoader cl, Class<?> jIface) {
        try {
            Class<?> d5b = RGModule.tryLoad(cl, "d5.b");
            if (d5b == null) {
                return null;
            }
            Method a = d5b.getDeclaredMethod("a", Class.class);
            a.setAccessible(true);
            return a.invoke(null, jIface);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isSignedTodayLocal(ClassLoader cl) {
        try {
            Class<?> jIface = RGModule.tryLoad(cl, "b6.j");
            Class<?> keyCls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.db.AccountKey");
            if (jIface == null || keyCls == null) {
                return false;
            }
            Object store = accountStore(cl, jIface);
            if (store == null) {
                return false;
            }
            Object key = Enum.valueOf((Class) keyCls, "SIGNED_TODAY");
            Object r = jIface.getMethod("K", keyCls, boolean.class).invoke(store, key, false);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setSignedTodayLocal(ClassLoader cl) {
        try {
            Class<?> jIface = RGModule.tryLoad(cl, "b6.j");
            Class<?> keyCls = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.db.AccountKey");
            if (jIface == null || keyCls == null) {
                return;
            }
            Object store = accountStore(cl, jIface);
            if (store == null) {
                return;
            }
            Object key = Enum.valueOf((Class) keyCls, "SIGNED_TODAY");
            jIface.getMethod("j0", keyCls, boolean.class).invoke(store, key, true);
        } catch (Throwable t) {
            UiController.logFile("cloudgame: autosign set local failed " + t);
        }
    }

    private static Object getSignService(ClassLoader cl, Class<?> signIface) {
        if (signIface == null) {
            return null;
        }
        try {
            Class<?> d5b = RGModule.tryLoad(cl, "d5.b");
            if (d5b != null) {
                Method b = d5b.getDeclaredMethod("b", String.class, Class.class);
                b.setAccessible(true);
                Object svc = b.invoke(null, "sign", signIface);
                if (svc != null) {
                    return svc;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> impl = RGModule.tryLoad(cl, "u8.o");
            if (impl != null) {
                return impl.newInstance();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object newCallback(ClassLoader cl, Class<?> iface, final SignCallback cb) {
        try {
            return Proxy.newProxyInstance(cl, new Class<?>[]{iface}, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    try {
                        String name = method.getName();
                        if ("onSuccess".equals(name) && args != null && args.length == 1) {
                            cb.onSuccess(args[0]);
                        } else if ("onFail".equals(name) && args != null && args.length == 2) {
                            int code = args[0] instanceof Integer ? (Integer) args[0] : -1;
                            cb.onFail(code, args[1] == null ? "" : String.valueOf(args[1]));
                        }
                    } catch (Throwable t) {
                        UiController.logFile("cloudgame: autosign cb err " + t);
                    }
                    return defaultValue(method.getReturnType());
                }
            });
        } catch (Throwable t) {
            UiController.logFile("cloudgame: autosign proxy failed " + t);
            return null;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0f);
        }
        if (type == double.class) {
            return Double.valueOf(0d);
        }
        if (type == short.class) {
            return Short.valueOf((short) 0);
        }
        if (type == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (type == char.class) {
            return Character.valueOf('\0');
        }
        return null;
    }

    private static String todayStr() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /* ---------------- 高配游戏启动兜底（跳过空 frame_tips 导致的静默中断） ---------------- */

    private static String hookHighSpecBypass(XposedModule mod, ClassLoader cl) {
        try {
            Class<?> sgp = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.gaming.core.launcher.StartGameProcess");
            if (sgp == null) {
                return "absent";
            }
            for (Method m : sgp.getDeclaredMethods()) {
                if (!"e".equals(m.getName()) || m.getParameterCount() != 2) {
                    continue;
                }
                m.setAccessible(true);
                mod.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            try {
                                Object arg0 = chain.getArg(0);
                                int code = arg0 instanceof Integer ? (Integer) arg0 : -1;
                                if (code == 37 && cgUnlockVip()) {
                                    if (bypassHighSpec(chain.getThisObject())) {
                                        UiController.logFile("cloudgame: highspec bypass -> c0");
                                        return null;
                                    }
                                } else if (code == 11 && cgUnlockVip()) {
                                    Object payload = chain.getArg(1);
                                    if (payload instanceof Object[]) {
                                        Object[] arr = (Object[]) payload;
                                        int errCode = arr.length > 0 && arr[0] instanceof Integer
                                                ? (Integer) arr[0] : -1;
                                        String errMsg = arr.length > 1 && arr[1] != null
                                                ? String.valueOf(arr[1]) : "";
                                        if (errCode == 33101 || errMsg.contains("极致版")
                                                || errMsg.contains("用户没时间")) {
                                            if (fallbackHighSpec(chain.getThisObject())) {
                                                UiController.logFile("cloudgame: highspec fallback normal ("
                                                        + errCode + " " + errMsg + ")");
                                                return null;
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable t) {
                                UiController.logFile("cloudgame: highspec err " + t);
                            }
                            return chain.proceed();
                        });
                return "ok";
            }
            return "nohook";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: highspec hook failed " + t);
            return "fail";
        }
    }

    private static boolean bypassHighSpec(Object process) {
        try {
            Class<?> c0 = RGModule.tryLoad(sCl,
                    "com.netease.android.cloudgame.gaming.core.launcher.state.c0");
            if (c0 == null || process == null) {
                return false;
            }
            Object info = null;
            for (Field f : process.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(process);
                if (v != null && "com.netease.android.cloudgame.plugin.export.data.l"
                        .equals(v.getClass().getName())) {
                    info = v;
                    break;
                }
            }
            if (info == null) {
                return false;
            }
            Method k = process.getClass().getDeclaredMethod("k", Class.class);
            k.setAccessible(true);
            k.invoke(process, c0);
            Method send = process.getClass().getDeclaredMethod("f", int.class, Object.class, int.class);
            send.setAccessible(true);
            send.invoke(process, 19, info, 0);
            return true;
        } catch (Throwable t) {
            UiController.logFile("cloudgame: highspec bypass failed " + t);
            return false;
        }
    }

    /** 高配（极致版）服务端无时长时，退回同游戏普通版启动，避免点了没反应。 */
    private static boolean fallbackHighSpec(Object process) {
        try {
            Object info = findGameInfo(process);
            if (info == null) {
                return false;
            }
            Object codeObj = invokeNoArg(info, "r");
            String code = codeObj == null ? "" : String.valueOf(codeObj);
            if (!code.endsWith("_gp") || code.length() <= 3) {
                return false;
            }
            final String normalCode = code.substring(0, code.length() - 3);
            Object activity = findActivity(process);
            if (activity == null) {
                return false;
            }
            ClassLoader cl = sCl;
            Class<?> mIface = RGModule.tryLoad(cl, "b6.m");
            Class<?> d5b = RGModule.tryLoad(cl, "d5.b");
            if (mIface == null || d5b == null) {
                return false;
            }
            Method a = d5b.getDeclaredMethod("a", Class.class);
            a.setAccessible(true);
            Object svc = a.invoke(null, mIface);
            if (svc == null) {
                return false;
            }
            for (Method m : svc.getClass().getMethods()) {
                if ("A".equals(m.getName()) && m.getParameterCount() == 4) {
                    m.setAccessible(true);
                    m.invoke(svc, activity, normalCode, "highspec_fallback", null);
                    break;
                }
            }
            UI_HANDLER.post(() -> {
                try {
                    Context c = UiController.appCtx();
                    if (c != null) {
                        Toast.makeText(c,
                                "高配时长不足，已自动切换普通版游玩",
                                Toast.LENGTH_LONG).show();
                    }
                } catch (Throwable ignored) {
                }
            });
            return true;
        } catch (Throwable t) {
            UiController.logFile("cloudgame: highspec fallback failed " + t);
            return false;
        }
    }

    private static Object findGameInfo(Object process) {
        if (process == null) {
            return null;
        }
        for (Field f : process.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object v = f.get(process);
                if (v != null && "com.netease.android.cloudgame.plugin.export.data.l"
                        .equals(v.getClass().getName())) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object findActivity(Object process) {
        if (process == null) {
            return null;
        }
        try {
            for (Field f : process.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object v = f.get(process);
                if (v instanceof Activity) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* ---------------- 本地会员解锁 ---------------- */

    private static String hookVipUnlock(XposedModule mod, ClassLoader cl) {
        int n = 0;
        try {
            Class<?> ui = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.plugin.export.data.UserInfoResponse");
            if (ui != null) {
                for (Method m : ui.getDeclaredMethods()) {
                    if (m.getParameterCount() != 0) {
                        continue;
                    }
                    String name = m.getName();
                    final boolean isBool = "isVip".equals(name) || "isPcVip".equals(name);
                    final boolean isPrimaryVip = "isVip".equals(name);
                    boolean isLong = "getMobileVipEndTime".equals(name)
                            || "getMobileVipTime".equals(name);
                    if (!isBool && !isLong) {
                        continue;
                    }
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                boolean on = cgUnlockVip();
                                applySyntheticVip(chain.getThisObject(), on);
                                if (isBool && on) {
                                    if (isPrimaryVip && !sVipLogged) {
                                        sVipLogged = true;
                                        UiController.logFile("cloudgame: vip local unlock on");
                                    }
                                    return Boolean.TRUE;
                                }
                                return chain.proceed();
                            });
                    n++;
                }
            }
        } catch (Throwable t) {
            UiController.logFile("cloudgame: vip userinfo hook failed " + t);
        }
        try {
            Class<?> mq = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.gaming.view.menu.MobileMenuQualityView");
            if (mq != null) {
                for (Method m : mq.getDeclaredMethods()) {
                    if (!"j".equals(m.getName()) || m.getParameterCount() != 3) {
                        continue;
                    }
                    m.setAccessible(true);
                    mod.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                if (cgUnlockVip()) {
                                    try {
                                        applySyntheticVip(chain.getArg(2), true);
                                    } catch (Throwable ignored) {
                                    }
                                }
                                return chain.proceed();
                            });
                    n++;
                }
            }
        } catch (Throwable t) {
            UiController.logFile("cloudgame: vip quality hook failed " + t);
        }
        try {
            Class<?> z1 = RGModule.tryLoad(cl,
                    "com.netease.android.cloudgame.plugin.account.z1");
            if (z1 != null) {
                for (Method m : z1.getDeclaredMethods()) {
                    if ("K".equals(m.getName()) && m.getParameterCount() == 2) {
                        m.setAccessible(true);
                        mod.hook(m)
                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> {
                                    if (cgUnlockVip()) {
                                        Object key = chain.getArg(0);
                                        String kn = key == null ? "" : key.toString();
                                        if ("IS_VIP".equals(kn) || "IS_PC_VIP".equals(kn)
                                                || "ULTIMATE_VIP".equals(kn)) {
                                            return Boolean.TRUE;
                                        }
                                    }
                                    return chain.proceed();
                                });
                        n++;
                    } else if ("I0".equals(m.getName()) && m.getParameterCount() == 0) {
                        m.setAccessible(true);
                        mod.hook(m)
                                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> cgUnlockVip()
                                        ? Boolean.TRUE : chain.proceed());
                        n++;
                    }
                }
            }
        } catch (Throwable t) {
            UiController.logFile("cloudgame: vip account hook failed " + t);
        }
        return n == 0 ? "nohook" : "ok";
    }

    /** 给 UserInfoResponse 塞入合成 vip 对象（或开关关闭时还原），避免本地判空崩溃。 */
    private static void applySyntheticVip(Object obj, boolean enabled) {
        if (obj == null) {
            return;
        }
        try {
            Field vipF = findAnnotatedField(obj.getClass(), "vip");
            Field bluF = findAnnotatedField(obj.getClass(), "bluray");
            Field pcBluF = findAnnotatedField(obj.getClass(), "pc_bluray");
            if (vipF != null) {
                vipF.setAccessible(true);
            }
            if (bluF != null) {
                bluF.setAccessible(true);
            }
            if (pcBluF != null) {
                pcBluF.setAccessible(true);
            }
            synchronized (VIP_ORIG) {
                if (vipF != null) {
                    Object cur = vipF.get(obj);
                    if (enabled) {
                        if (cur == null) {
                            if (!VIP_ORIG.containsKey(obj)) {
                                VIP_ORIG.put(obj, null);
                            }
                            vipF.set(obj, makeVipInfo(vipF.getType()));
                        } else if (!VIP_ORIG.containsKey(obj)) {
                            VIP_ORIG.put(obj, cur);
                        }
                    } else if (VIP_ORIG.containsKey(obj)) {
                        vipF.set(obj, VIP_ORIG.remove(obj));
                    }
                }
            }
            synchronized (VIP_BOOL_ORIG) {
                if (bluF != null || pcBluF != null) {
                    if (enabled) {
                        if (!VIP_BOOL_ORIG.containsKey(obj)) {
                            boolean ob = bluF != null && bluF.getBoolean(obj);
                            boolean op = pcBluF != null && pcBluF.getBoolean(obj);
                            VIP_BOOL_ORIG.put(obj, new boolean[]{ob, op});
                        }
                        if (bluF != null) {
                            bluF.setBoolean(obj, true);
                        }
                        if (pcBluF != null) {
                            pcBluF.setBoolean(obj, true);
                        }
                    } else if (VIP_BOOL_ORIG.containsKey(obj)) {
                        boolean[] orig = VIP_BOOL_ORIG.remove(obj);
                        if (bluF != null) {
                            bluF.setBoolean(obj, orig != null && orig[0]);
                        }
                        if (pcBluF != null) {
                            pcBluF.setBoolean(obj, orig != null && orig[1]);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object makeVipInfo(Class<?> cls) throws Exception {
        java.lang.reflect.Constructor<?> ctor = cls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object v = ctor.newInstance();
        long now = System.currentTimeMillis() / 1000L;
        for (Field f : cls.getDeclaredFields()) {
            if (f.getType() != long.class) {
                continue;
            }
            f.setAccessible(true);
            String key = jsonKeyOf(f);
            if ("end_time".equals(key)) {
                f.setLong(v, now + 366L * 24L * 3600L);
            } else if ("current_time".equals(key)) {
                f.setLong(v, now);
            } else {
                f.setLong(v, now - 86400L);
            }
        }
        return v;
    }

    private static void restoreAllVipFields() {
        try {
            java.util.List<Object> keys;
            synchronized (VIP_ORIG) {
                keys = new java.util.ArrayList<>(VIP_ORIG.keySet());
            }
            for (Object o : keys) {
                if (o != null) {
                    applySyntheticVip(o, false);
                }
            }
            synchronized (VIP_BOOL_ORIG) {
                keys = new java.util.ArrayList<>(VIP_BOOL_ORIG.keySet());
            }
            for (Object o : keys) {
                if (o != null) {
                    applySyntheticVip(o, false);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Field findAnnotatedField(Class<?> cls, String key) {
        if (cls == null) {
            return null;
        }
        for (Field f : cls.getDeclaredFields()) {
            if (key.equals(jsonKeyOf(f))) {
                return f;
            }
        }
        Class<?> sup = cls.getSuperclass();
        if (sup != null && sup != Object.class) {
            return findAnnotatedField(sup, key);
        }
        return null;
    }

    private static String jsonKeyOf(Field f) {
        try {
            for (java.lang.annotation.Annotation an : f.getDeclaredAnnotations()) {
                Class<?> at = an.annotationType();
                if (!at.getName().startsWith("f1.")) {
                    continue;
                }
                try {
                    Method vm = at.getMethod("value");
                    Object v = vm.invoke(an);
                    if (v instanceof String) {
                        return (String) v;
                    }
                    if (v instanceof String[] && ((String[]) v).length > 0) {
                        return ((String[]) v)[0];
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* ---------------- 长按底部「游戏」打开隐雾面板 ---------------- */

    private static final long ENTRY_LONG_MS = 650L;
    private static int sEntryZone;
    private static boolean sEntryFired;
    private static float sEntryDownX;
    private static float sEntryDownY;
    private static Activity sEntryAct;
    private static final Runnable ENTRY_FIRE = new Runnable() {
        @Override
        public void run() {
            if (sEntryZone == 0 || sEntryFired) {
                return;
            }
            Activity a = (sEntryAct != null && !sEntryAct.isFinishing())
                    ? sEntryAct : UiController.topActivity();
            if (a == null || a.isFinishing()) {
                return;
            }
            sEntryFired = true;
            try {
                FanqiePanel.showCloudGame(a);
            } catch (Throwable t) {
                UiController.logFile("cloudgame: panel failed " + t);
            }
        }
    };

    private static String hookLongPress(XposedModule mod) {
        try {
            Method dispatch = Activity.class.getDeclaredMethod(
                    "dispatchTouchEvent", MotionEvent.class);
            dispatch.setAccessible(true);
            mod.hook(dispatch)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object self = chain.getThisObject();
                        if (self instanceof Activity) {
                            Activity a = (Activity) self;
                            if (MAIN.equals(a.getClass().getName())) {
                                try {
                                    MotionEvent ev = (MotionEvent) chain.getArg(0);
                                    if (onEntryTouch(a, ev)) {
                                        return Boolean.TRUE;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        return chain.proceed();
                    });
            return "ok";
        } catch (Throwable t) {
            UiController.logFile("cloudgame: entry hook failed " + t);
            return "fail";
        }
    }

    private static boolean onEntryTouch(Activity a, MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                sEntryDownX = ev.getRawX();
                sEntryDownY = ev.getRawY();
                sEntryFired = false;
                sEntryAct = a;
                int w = a.getResources().getDisplayMetrics().widthPixels;
                int h = a.getResources().getDisplayMetrics().heightPixels;
                if (sEntryDownY > h * 0.90f && sEntryDownX < w * 0.5f) {
                    sEntryZone = 1;
                    try {
                        a.getWindow().getDecorView().postDelayed(ENTRY_FIRE, ENTRY_LONG_MS);
                    } catch (Throwable ignored) {
                    }
                } else {
                    sEntryZone = 0;
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (sEntryZone != 0 && !sEntryFired) {
                    float slop = 20f * a.getResources().getDisplayMetrics().density;
                    if (Math.abs(ev.getRawX() - sEntryDownX) > slop
                            || Math.abs(ev.getRawY() - sEntryDownY) > slop) {
                        cancelEntry();
                    }
                }
                return false;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean fired = sEntryFired;
                cancelEntry();
                return fired;
            }
            default:
                return false;
        }
    }

    private static void cancelEntry() {
        sEntryZone = 0;
        if (sEntryAct != null) {
            try {
                sEntryAct.getWindow().getDecorView().removeCallbacks(ENTRY_FIRE);
            } catch (Throwable ignored) {
            }
        }
        sEntryAct = null;
    }

    /* ---------------- 反射小工具 ---------------- */

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void invokeMethod(Object target, String name, Object... args) {
        if (target == null) {
            return;
        }
        try {
            for (Method m : target.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    m.invoke(target, args);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void invokeOnFail(Object target, int code, String msg) {
        if (target == null) {
            return;
        }
        try {
            for (Method m : target.getClass().getMethods()) {
                if ("onFail".equals(m.getName()) && m.getParameterCount() == 2) {
                    m.setAccessible(true);
                    m.invoke(target, code, msg);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }
}

package com.aloi.mist;

import android.app.Dialog;
import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 番茄免费小说 / 番茄畅听：拦掉「一进软件」时弹出来的一切浮层。
 *
 * <h3>为什么用「启动后的时间窗」而不是内容白名单</h3>
 * 宿主每次活动都换一套文案（签到、限时福利、会员日、青少年提示、升级提示…），
 * 靠关键词列表永远追不上，而且写死的关键词还会误伤正常内容。反过来，这些弹出全部集中在
 * 进程起来后的头十几秒 —— 用时间窗反而更准、更省事。
 *
 * <p>窗口取 30 秒：宿主的启动弹层经常不是立刻弹，而是等首屏数据 / 网络回包后
 * 才陆续弹出（实测更新弹窗、小组件加桌引导常在 10~20 秒后才出现，旧版 10 秒
 * 窗口正好漏掉）。30 秒既能盖住这一段，又不至于把用户几分钟后主动点的分享/确认
 * Dialog 一起吞掉。
 *
 * <h3>时间窗之外：按内容识别两类高频推广弹窗</h3>
 * 更新弹窗与小组件加桌引导可能在用户进入播放页/稍晚才触发，单靠时间窗仍会漏。
 * 因此在窗口外再对 Dialog 文本做一次很窄的内容签名匹配：
 * <ul>
 *   <li>更新：含「发现新版本 / 版本更新通知 / 新版本发布 / 邀您体验新版本 / 升级版本」等</li>
 *   <li>小组件：含「追剧组件 / 小组件 / 小部件」+「添加 / 桌面 / 入口 / 拖入」等</li>
 * </ul>
 * 只认这两类强特征，不碰普通业务弹窗。
 *
 * <h3>不拦什么</h3>
 * <ul>
 *   <li>模块自己的面板（{@code com.aloi.mist.*}）—— 否则一点就自己消失</li>
 *   <li>窗口之外与上述特征无关的 Dialog —— 用户主动触发的交互不能被吞</li>
 * </ul>
 *
 * <p>升级弹窗在番茄小说另有 {@link NoUpdate} 走内容签名，任何时间都能认出来；
 * 这里负责启动时间窗与畅听没有装 NoUpdate 时的兜底。
 */
final class FanqiePopup {

    /** 启动后的拦截窗口（毫秒）。 */
    private static final long WINDOW_MS = 30_000;

    private static long sBootAt;

    private FanqiePopup() {
    }

    static void hook(XposedModule mod) {
        sBootAt = SystemClock.uptimeMillis();
        try {
            Method show = Dialog.class.getDeclaredMethod("show");
            mod.hook(show)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            Dialog d = (Dialog) chain.getThisObject();
                            if (d == null) {
                                return r;
                            }
                            // 模块自己的面板（番茄/畅听精简面板）：显式登记过的窗口
                            // 一律放行；它是 android.app.Dialog 本体，不能只靠类名前缀判断
                            if (SheetEntry.isOwnWindow(d)) {
                                return r;
                            }
                            Context c = UiController.appCtx();
                            if (c == null || !Config.blockFanqiePopups(c)) {
                                return r;
                            }
                            String cn = d.getClass().getName();
                            // 模块自己的面板（番茄精简）不能拦，否则点开就没了
                            if (cn.startsWith("com.aloi.mist")) {
                                return r;
                            }
                            long since = SystemClock.uptimeMillis() - sBootAt;
                            if (since >= 0 && since <= WINDOW_MS) {
                                scheduleWindowDismiss(d, cn, since);
                            } else {
                                scheduleContentCheck(d, cn);
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
        } catch (Throwable t) {
            diag("popup hook failed " + t);
        }
    }

    /**
     * 启动窗内的弹窗先等内容挂树再判定。
     *
     * <p>Play 版首次启动会先弹「是否年满 18 岁」与「个人信息保护指引」，
     * 这两个必须用户自己点同意才能进主界面；早期在 show() 里直接 dismiss
     * 会让宿主卡在开屏（用户永远点不到确认）。因此这里延迟一帧读文案，
     * 命中 {@link #isEssentialConsent} 就放行，其余仍按原逻辑关掉。
     */
    private static void scheduleWindowDismiss(final Dialog d, final String cn, final long since) {
        try {
            final View decor = d.getWindow() != null ? d.getWindow().getDecorView() : null;
            if (decor == null) {
                d.dismiss();
                diag("dismiss popup +" + since + "ms " + cn);
                return;
            }
            decor.post(new Runnable() {
                @Override
                public void run() {
                    checkWindowDismiss(d, decor, cn, since, 0);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void checkWindowDismiss(final Dialog d, final View decor,
                                           final String cn, final long since, final int retry) {
        try {
            if (!d.isShowing()) {
                return;
            }
            Context c = UiController.appCtx();
            if (c == null || !Config.blockFanqiePopups(c)) {
                return;
            }
            String text = collectText(decor);
            if (text.isEmpty() && retry < 3) {
                decor.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        checkWindowDismiss(d, decor, cn, since, retry + 1);
                    }
                }, 150);
                return;
            }
            if (isEssentialConsent(text)) {
                return;
            }
            d.dismiss();
            diag("dismiss popup +" + since + "ms " + cn);
        } catch (Throwable ignored) {
        }
    }

    /** 首启必须由用户确认的弹窗：年龄确认、隐私政策 / 用户协议。 */
    private static boolean isEssentialConsent(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return containsAny(text, "年满18", "已满18", "未满18", "满18岁",
                "用户服务协议", "个人信息保护", "隐私政策", "同意并继续");
    }

    /**
     * 窗口外再按内容识别更新弹窗 / 小组件加桌引导。
     *
     * <p>Dialog 内容在 show() 的 onCreate 里 inflate；post 到下一帧再读，确保
     * TextView 已经挂上树。部分引导的内容由配置异步填充，延迟再查一次。
     */
    private static void scheduleContentCheck(final Dialog d, final String cn) {
        try {
            final View decor = d.getWindow() != null ? d.getWindow().getDecorView() : null;
            if (decor == null) {
                return;
            }
            Runnable check = new Runnable() {
                @Override
                public void run() {
                    checkContent(d, decor, cn);
                }
            };
            decor.post(check);
            decor.postDelayed(check, 500);
        } catch (Throwable ignored) {
        }
    }

    private static void checkContent(Dialog d, View decor, String cn) {
        try {
            if (!d.isShowing()) {
                return;
            }
            Context c = UiController.appCtx();
            if (c == null || !Config.blockFanqiePopups(c)) {
                return;
            }
            String text = collectText(decor);
            String hit = promoHit(text);
            if (hit != null) {
                diag("dismiss promo(" + hit + ") " + cn);
                d.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String collectText(View v) {
        StringBuilder sb = new StringBuilder();
        collectText(v, sb, 0);
        return sb.toString();
    }

    private static void collectText(View v, StringBuilder sb, int depth) {
        if (v == null || depth > 40) {
            return;
        }
        try {
            if (v instanceof TextView) {
                CharSequence t = ((TextView) v).getText();
                if (t != null && t.length() > 0) {
                    sb.append(t).append('\n');
                }
            }
            CharSequence cd = v.getContentDescription();
            if (cd != null && cd.length() > 0) {
                sb.append(cd).append('\n');
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0, n = g.getChildCount(); i < n; i++) {
                    collectText(g.getChildAt(i), sb, depth + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 返回命中的类型标签（update / widget），未命中返回 null。 */
    private static String promoHit(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        // 1) 更新弹窗：启动后延迟弹出的官方 / 改版升级框
        if (containsAny(text, "发现新版本", "版本更新通知", "新版本发布",
                "邀您体验新版本", "已下载新版本", "升级版本才能")) {
            return "update";
        }
        if (text.contains("新版本") && containsAny(text, "立即更新", "立即下载",
                "现在安装", "点击查看", "稍后再说", "暂不更新", "更新内容")) {
            return "update";
        }
        if (text.contains("更新内容") && containsAny(text, "立即更新", "立即下载", "现在安装")) {
            return "update";
        }
        // 2) 小组件加桌引导：番茄「追剧组件」/ 畅听「番茄畅听小组件」
        if (text.contains("追剧组件")) {
            return "widget";
        }
        if (text.contains("添加到桌面") && containsAny(text, "小组件", "小部件",
                "组件", "番茄畅听")) {
            return "widget";
        }
        if ((text.contains("小组件") || text.contains("小部件"))
                && containsAny(text, "添加", "立即添加", "暂不添加", "拖入", "入口",
                "找到", "番茄畅听")) {
            return "widget";
        }
        return null;
    }

    private static boolean containsAny(String text, String... keys) {
        for (String k : keys) {
            if (text.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private static void diag(String msg) {
        java.io.FileOutputStream fos = null;
        try {
            // 路径跟着当前宿主走：同一套代码给番茄小说（com.dragon.read）和
            // 畅听（com.xs.fm）共用，硬编码包名会让另一边静默丢日志。
            java.io.File dir = null;
            android.content.Context c = UiController.appCtx();
            if (c != null) {
                dir = c.getFilesDir();
            }
            java.io.File f = dir != null
                    ? new java.io.File(dir, "rg_fq.txt")
                    : new java.io.File("/data/data/" + Hosts.modifiedBy() + "/files/rg_fq.txt");
            fos = new java.io.FileOutputStream(f, true);
            fos.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}

package com.aloi.mist;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 配置读写。宿主进程与模块自身进程共用同一份配置：
 * 优先使用「模块自己包」的 SharedPreferences，取不到时回退到当前进程 Context。
 */
public final class Config {

    public static final String MODULE_PKG = "com.aloi.mist";
    private static final String PREF = "rg_tools_cfg";

    /* ---------------- 组件槽位表 ---------------- */

    /**
     * 槽位的顺序即面板里的显示顺序。
     *
     * <p>前 3 项 + 末 3 项是首页（MainFragmentActivity）的浮层，中间 6 项是二级界面
     * （ShortSeriesActivity，即短剧播放页）的浮层。注意首页信息流里的视频卡片
     * 用的是同一套 ShortSeries 组件，所以「播放页」那几项在首页卡片上同样生效。
     */
    public static final String[] SLOT_KEYS = {
            "top", "right", "bottom",
            "plbar", "pldanmaku", "plheader", "plhot", "plbottom", "plprogress",
            "feedfull", "feedrec", "feedtag", "luckybag", "seedentry", "live",
    };

    public static final String[] SLOT_NAMES = {
            "顶部导航栏（首页）",
            "右侧互动栏（通用）",
            "底部选集条（首页）",
            "顶部信息栏（播放页）",
            "弹幕输入条（播放页）",
            "标题行（播放页 / 首页卡片）",
            "热评行（播放页）",
            "底部信息/选集条（播放页）",
            "底部进度条（播放页）",
            "全屏观看按钮（首页卡片）",
            "备案号水印（首页卡片）",
            "类型标签（剧名下方）",
            "右侧「领取」挂件（福袋）",
            "同款商品入口（卡片）",
            "直播卡片（抖音直播）",
    };

    /**
     * 每个槽位的候选匹配规则，**全部生效（并集）**。
     * 前缀含义见 {@link #resolveHint()}：
     *   cls:  类名后缀        pcls: 类名后缀节点的父级
     *   text: 文案包含（多个用 | 分隔）   bar: 文案 → 满宽可点击祖先
     *   id:   资源 id 名       @xxx: 等价 text:xxx
     *
     * 播放页（ShortSeriesActivity）会预 inflation 多个 ViewPager 页，
     * 同一个组件的可见实例与不可见实例并存，所以按类名/文案全量匹配才稳。
     * 少数组件没有稳定类名，只能退到资源 id；红果升级后若失效，
     * 用面板里的「扫描当前页面…」重新取一条即可。
     */
    public static final String[][] SLOT_RULES = {
            // 首页顶部导航栏 = SlidingTabLayout 的父级（同时含 ☰ 与搜索）
            {"pcls:SlidingTabLayout"},
            // 右侧互动栏（关注/收藏/评论/点赞/分享），首页与播放页共用同一个类。
            // 7.4.7.32：播放页换成了自绘结构，类名规则落空 —— 实测树
            //   播放页：FrameLayout(id=hlg, 175x1011 @x=1025) > z > ConstraintLayout
            //           > LimitHeightByChildrenConstraintLayout(id=g8h) > 四格按钮
            //   首页  ：没有 hlg 那层，右栏直接是 LimitHeightByChildrenConstraintLayout(id=g8h)
            // 故补 id:hlg 与 id:g8h（旧版类名规则保留，各版本各自命中）。
            {"cls:com.dragon.read.component.shortvideo.impl.rightview.ShortSeriesRightView",
             "id:hlg",
             "id:g8h",
             // 结构兜底：g8h 的真实类名没有混淆，且两版都在包里。
             // 它落在 hlg 内部，所以现在不会改变任何表现；哪天 hlg/g8h 被换掉，
             // 这条还能把右侧互动栏接住（实测 7.3.9.32 / 7.4.7.32 都存在）。
             "cls:com.dragon.read.component.shortvideo.impl.rightview.LimitHeightByChildrenConstraintLayout"},
            // 首页底部「观看完整漫剧 · 全N集」条
            {"bar:观看完整|观看全集|立即观看"},
            // 播放页顶部信息栏：← 第N集 / 1.0x / ⋮
            // 7.4.7.32：外层改成 FrameLayout(id=j4t, 1200x143 @y=140)
            //   > b > ConstraintLayout > 返回箭头 + 标题 + VideoSpeedLayout + ⋮
            {"cls:com.dragon.read.component.seriessdk.ui.titlebar.CommonTitleBar",
             "id:j4t",
             // 结构兜底：倍速控件 VideoSpeedLayout 的类名没混淆，且两版都在包里；
             // 取它的父级 = 顶栏那一行（← 第N集 / 倍速 / ⋮）。落在 j4t 内部，
             // 现在不影响表现，j4t 失效时至少还能把这一行接住。
             "pcls:VideoSpeedLayout"},
            // 播放页「弹」弹幕输入入口
            {"cls:com.dragon.read.component.shortvideo.danmaku.PublishDanmakuEntranceView"},
            // 播放页标题行（剧名 + 标签行）：header 是占位行，真正显示的是同级的 g41；
            // 首页信息流视频卡片上是 ShortSeriesExtendTextView（实测 7.3.9.32），
            // 只写 header 会命中一个 0 尺寸占位行、调了透明度却看不到任何变化。
            {"cls:com.dragon.read.component.shortvideo.impl.infoheader.ShortSeriesInfoHeaderView",
             "id:g41",
             "cls:com.dragon.read.component.seriessdk.ui.infolayer.ShortSeriesExtendTextView"},
            // 播放页「热评」行
            {"cls:com.dragon.read.component.shortvideo.impl.comment.view.InfoPanelHotCommentView",
             "cls:com.dragon.read.component.shortvideo.impl.infopanel.hotcomment.SeriesHotCommentView"},
            // 播放页底部信息区：作者声明行 + 「选集·已完结·全N集」条
            {"cls:com.dragon.read.component.shortvideo.impl.infobottom.ShortSeriesInfoBottomView",
             "cls:com.dragon.read.component.shortvideo.impl.bottombar.view.BottomRelateSeriesView",
             "id:hh"},
            // 播放页屏幕最下方那条细进度条（含拖动圆点）：
            // 7.3.9.32：外层 op4.h1（id=i47，1280x65）> FrameLayout(hw9) > SeriesProhibitVerticalScrollSeekBar。
            // 7.4.7.32：容器换成 h1（id=i97，1200x65）> FrameLayout > SeriesProhibitVerticalScrollSeekBar。
            // 用容器 id 而不是 SeekBar 类名 —— 圆点(c6)是 SeekBar 的**兄弟节点**，
            // 只改 SeekBar 的话圆点不会跟着变淡，容器才是「整条进度条」。
            // （清屏空闲收起里也一直在用同一个 id 定位这条进度条。）
            {"id:i47", "id:i97",
             // Google Play 7.4.3.32：同一位置的容器资源名未混淆
             "id:short_series_seek_bar_view",
             // 结构兜底：SeekBar 的类名没混淆，且两版都在包里。
             // 取它的父级 —— 拖动圆点是 SeekBar 的兄弟节点，父级那层才是「整条进度条」。
             // 这一层落在 i97 容器内部，所以现在不影响表现；i97 失效时由它接手。
             "pcls:SeriesProhibitVerticalScrollSeekBar"},
            // 首页卡片上那枚「全屏观看」浮起按钮（图标 + 文字，可点击祖先由 text: 规则回捞）
            {"text:全屏观看"},
            // 视频画面右上角的「（番茄）微短剧备字（2026）第N号」备案号水印。
            // 它是盖在视频上面的一个 AppCompatTextView（id=i0a），可以单独隐藏/降透明度。
            // 注意：它上面那行「内容纯属虚构 无不良引导」**不属于本模块能控制的范围** ——
            // 整棵视图树里没有对应控件，是画在视频画面上的（片源自带/播放器自绘）。
            //
            // 7.4.7.32 实测：文案从「网微剧备字」改成了「微短剧备字」，旧规则于是全程
            // MISS（日志 `MISS [slot]feedrec text:网微剧备字|id:i0a`），备案号再也藏不掉。
            // 两种牌照写法都保留，短剧/网剧两类内容都能命中；`id:i0a` 只作加速提示，
            // 宿主改版后失效也不影响文案匹配。
            {"text:微短剧备字|网微剧备字", "id:i0a"},
            // 剧名下方那排类型标签（「异界 玄幻 系统 穿越」这种圆角 chip）。
            // 它是 com.dragon.read.widget.tag.PriorityTagLayout，实测全树只有 1 个实例。
            // 这排标签之前不在任何槽位里，所以全局透明度拉到底它也不动。
            {"cls:com.dragon.read.widget.tag.PriorityTagLayout"},
            // 播放页右侧那条竖排「领取」福袋挂件（金币/红包入口）。
            // 实测树：c42.e[135x261] > ConstraintLayout > root_view
            //          > SimpleDraweeView(背景) + SimpleDraweeView(图标)
            //          + LottieAnimationView + d42.d > TextView「领取」
            // 只有「领取」两个字是文案节点，其余全是图 —— 所以用文案规则交给
            // boxOf 上溯到容器（高度上限 4×文字高、且子树里没有别的文案，正好停在
            // c42.e 这一层）。类名 c42.e 是混淆短名，换渠道会变，故不按类名匹配。
            {"text:领取"},
            // 首页卡片「全屏观看」下方那条同款商品胶囊（电商 AI 种草入口，
            // 文案形如「上身厚实质感 >」「日常好搭穿着舒服 >」，左侧挂商品图）。
            // 它是 Lynx 渲染的 AnnieX 卡片：整棵子树里只有外层容器
            // sameproduct.aiseed.p 是原生 View，里面全部由 Lynx 自绘，
            // 树里看不到子节点 —— 所以只能隐藏这一层。
            // 末段 p 是混淆短名（每次发版换字母），故用 pkg: 按包名包含匹配。
            {"pkg:sameproduct.aiseed."},
            // 抖音直播卡片：整张卡片是 RecyclerView 的一个 item，内部没有稳定类名，
            // 「直播中」「点击进入直播间」是两处稳定文案。liveroot: 会从文案节点
            // 上溯到「RecyclerView 的直接子节点」把整张卡片 GONE 掉，而不是只藏按钮。
            {"liveroot:点击进入直播间|直播中"},
    };

    public static String resolveHint() {
        return "规则写法：类名（可只写后半段）/ @文案 / text:文案 / bar:文案 / liveroot:文案 / pkg:包名片段 / id:名字，多个用 | 分隔";
    }

    private static SharedPreferences sp;

    private Config() {
    }

    /**
     * 注意：不能用 createPackageContext 去拿模块自己的 SharedPreferences——
     * 宿主进程与模块包不是同一个 UID，读到的是无法写入的目录，set 会静默失败。
     * 面板与 Hook 都跑在宿主进程里，因此直接用宿主自己的存储即可。
     *
     * <p><b>v3.07：跨进程导入已移除。</b>原先这里会从公共目录读一份模块 App 导出的
     * 配置，实测那条通道在 Android 11+ 上<b>根本不成立</b>：
     * <ul>
     *   <li>文件是模块 App 用 MediaStore 建的，属主是它的 uid、权限 770，
     *       宿主属于 others → {@code File.exists()} 恒 false；</li>
     *   <li>MediaStore 兜底也读不了：宿�� targetSdk 35 且没有「所有文件访问」
     *       授权，{@code openInputStream} 打不开别的 App 写的非媒体文件。</li>
     * </ul>
     * 留着只会静默失败，让用户以为「改了没生效」。设置一律在红果内面板里改，
     * 那是唯一真正连通的通道。
     */
    public static synchronized void init(Context ctx) {
        if (sp != null || ctx == null) {
            return;
        }
        Context app = ctx.getApplicationContext();
        sp = (app != null ? app : ctx).getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static SharedPreferences sp(Context fallback) {
        if (sp == null) {
            init(fallback);
        }
        return sp;
    }

    public static boolean ready() {
        return sp != null;
    }

    /** 包内取底层 SharedPreferences（EditGuard 拍配置快照用），别在别处复制 PREF 名。 */
    static SharedPreferences prefs(Context c) {
        return sp(c);
    }

    /* ---------------- 长按入口 ---------------- */

    public static boolean entryEnabled(Context c) {
        return get(c, "entry", true);
    }

    /** 播放设置弹层（清晰度/弹幕设置那一块）里是否显示「ReadGuo 设置」入口。 */
    public static boolean sheetEntry(Context c) {
        return get(c, "sheet_entry", true);
    }

    /* ---------------- 状态栏 ---------------- */

    public static boolean hideStatusBar(Context c) {
        return get(c, "sb_hide", true);
    }

    /* 状态栏「点击显示数字」配置（sb_tap）已移除 —— 该功能整体下线。 */

    /* ---------------- 统一透明度 ---------------- */

    /**
     * 界面透明度：**首页 / 二级播放页上视频以外的所有浮层**统一乘这个系数，
     * 100 表示保持宿主原样。
     *
     * <p>与单项透明度是乘法关系：先按层（视频的兄弟节点整体）降一次，
     * 命中槽位的单个组件再乘自己的 {@code *_alpha}。写在这里即持久化，
     * 每次启动 / 切页都会重新应用，只有用户把滑杆拉回 100（或点重置）才还原。
     */
    public static int alphaPercent(Context c) {
        return getInt(c, "alpha", 100);
    }

    /**
     * 横屏播放页是否也参与「界面透明度」。默认关闭。
     *
     * <p>横屏是沉浸式观看场景，控件本来就少，整体压到低透明度会让画面像蒙了层灰。
     * 开启后横竖屏保持一致。
     */
    public static boolean alphaLandscape(Context c) {
        return get(c, "alpha_land", false);
    }

    public static void setAlphaLandscape(Context c, boolean v) {
        set(c, "alpha_land", v);
    }

    /* ---------------- 双击 ---------------- */

    public static boolean doubleTapComment(Context c) {
        return get(c, "dt_comment", true);
    }

    /*
     * 横屏「三击打开评论区」（旧键 dt_land）在 v3.62 已整体下线，读写入口一并删除。
     *
     * 下线原因：它要求 900ms 内连吞三次点击才能接住第三击，而横屏宿主手势很密
     * （单击暂停 / 双击 / 横向拖动进度），真机接不上；更糟的是为接第三击必须吞掉
     * 前两击，会把宿主的单击暂停一起吃掉。留一个「点了没反应、还会抢手势」的开关
     * 比没有更糟，所以连同配置键一起移除。
     * 老用户存过的 dt_land 值不再被任何代码读取，不会造成幽灵行为。
     */

    /**
     * 红果自带「定时关闭」到点时，是否由本模块直接把屏幕熄灭（默认开）。
     *
     * <p>适用于红果自带的定时关闭（本模块只负责到点熄屏，宿主自己只停播、不灭屏），
     * 也适用于模块自建定时关闭（见 {@link #sleepTimerMin}，到点停播后复用同一套熄屏逻辑）。
     */
    public static boolean sleepScreenOff(Context c) {
        return get(c, "sleep_off", true);
    }

    /**
     * 模块自建定时关闭：多少分钟后停播并熄屏。0 = 关。
     *
     * <p><b>为什么不复用红果自己的定时关闭：</b>宿主最低只能设 5 分钟、以 5 分钟递增，
     * 想验一次要等 5 分钟；更关键的是 7.4.7.32 把归零标记类换掉了（实测归零时
     * {@code ix4.l} 根本不会被构造），挂在它上面等于永久失效。
     * 模块自己计时不依赖任何宿主混淆类，跨版本稳定，且能提供 1 分钟这种短档位。
     */
    public static int sleepTimerMin(Context c) {
        return getInt(c, "sleep_min", 0);
    }

    public static void setSleepTimerMin(Context c, int v) {
        setInt(c, "sleep_min", v);
    }

    /* ---------------- 组件槽位：隐藏 / 透明度 ---------------- */

    /** 某个槽位是否隐藏。默认 false = 显示；「领取」福袋例外（默认隐藏）。 */
    public static boolean overlayHide(Context c, String k) {
        if ("luckybag".equals(k)) {
            return hideLuckyBag(c);
        }
        // 抖音直播卡片默认隐藏：用户要的就是信息流里不出现直播。
        if ("live".equals(k)) {
            return get(c, "live_hide", true);
        }
        // 同款商品入口是宿主热更新后新塞进卡片的电商推广位，默认隐藏。
        if ("seedentry".equals(k)) {
            return get(c, "seedentry_hide", true);
        }
        return get(c, k + "_hide", false);
    }

    /** 写槽位隐藏状态。福袋槽位与「净化」页开关共用同一个配置键。 */
    public static void setOverlayHide(Context c, String k, boolean v) {
        if ("luckybag".equals(k)) {
            setHideLuckyBag(c, v);
            return;
        }
        set(c, k + "_hide", v);
    }

    /** 某个槽位的不透明度百分比。默认 100。 */
    public static int overlayAlpha(Context c, String k) {
        return getInt(c, k + "_alpha", 100);
    }

    /* ---------------- 自定义隐藏清单 ---------------- */
    /*
     * 存成一段文本，一行一条：  match|hide|alpha
     * 默认空串 —— 即「不填就全部显示」。
     */

    private static final String KEY_OVL = "ovl_list";

    /** 返回 [match, hide(0/1), alpha]，顺序即用户添加顺序。 */
    public static List<String[]> overlayList(Context c) {
        List<String[]> out = new ArrayList<>();
        String raw = "";
        try {
            raw = sp(c).getString(KEY_OVL, "");
        } catch (Throwable ignored) {
        }
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] p = line.split("\\|");
            if (p.length < 3 || p[0].trim().isEmpty()) {
                continue;
            }
            String hide = "1".equals(p[1]) ? "1" : "0";
            String alpha = "100";
            try {
                int v = Integer.parseInt(p[2]);
                alpha = String.valueOf(Math.max(0, Math.min(100, v)));
            } catch (Throwable ignored) {
            }
            out.add(new String[]{p[0].trim(), hide, alpha});
        }
        return out;
    }

    public static void setOverlayList(Context c, List<String[]> list) {
        StringBuilder sb = new StringBuilder();
        for (String[] it : list) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(it[0]).append('|').append(it[1]).append('|').append(it[2]);
        }
        try {
            sp(c).edit().putString(KEY_OVL, sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 往清单里追加一条（去重）。 */
    public static void addOverlay(Context c, String match) {
        if (match == null || match.trim().isEmpty()) {
            return;
        }
        match = match.trim();
        List<String[]> list = overlayList(c);
        for (String[] it : list) {
            if (it[0].equals(match)) {
                return;
            }
        }
        list.add(new String[]{match, "1", "100"});
        setOverlayList(c, list);
    }

    /* ---------------- 面板卡片折叠 ---------------- */
    /*
     * 只影响面板自身的浏览形态，与 Hook 行为无关。
     * 不写 init 标记：key 不存在时返回调用方给的默认值，
     * 用户一旦点过标题栏，记录就落到 key 上，之后完全按用户操作记忆。
     */

    /** 面板里某张卡片是否处于折叠状态。 */
    public static boolean folded(Context c, String cardKey, boolean def) {
        return get(c, "fold_" + cardKey, def);
    }

    public static void setFolded(Context c, String cardKey, boolean v) {
        set(c, "fold_" + cardKey, v);
    }

    /* ---------------- 底部标签栏：按文字隐藏单个 tab ---------------- */
    /*
     * 存成一段文本，标签文字之间用 | 分隔（如 "商城|赚钱"）。
     * 默认空串 —— 即底部标签全部显示。
     */

    private static final String KEY_BTAB = "btab_hidden";

    /** 当前配置要隐藏的底部标签（原文，含分隔符；空 = 全部显示）。 */
    public static String hiddenBottomTabs(Context c) {
        try {
            return sp(c).getString(KEY_BTAB, "");
        } catch (Throwable t) {
            return "";
        }
    }

    public static void setHiddenBottomTabs(Context c, List<String> labels) {
        StringBuilder sb = new StringBuilder();
        for (String s : labels) {
            s = s == null ? "" : s.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(s);
        }
        try {
            sp(c).edit().putString(KEY_BTAB, sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 播放器：最高画质 / 自定义倍速 ---------------- */

    /** 起播时强制最高画质（autoplay.o.setResolution 首参替换为 ExtremelyHigh）。 */
    public static boolean maxQuality(Context c) {
        return get(c, "max_quality", true);
    }

    public static void setMaxQuality(Context c, boolean v) {
        set(c, "max_quality", v);
    }

    /** 常规倍速开关（关 = 跟随宿主；开 = 模块按下方的「默认倍数」覆盖起播速度）。 */
    public static boolean speedCustomOn(Context c) {
        return get(c, "speed_on", false);
    }

    public static void setSpeedCustomOn(Context c, boolean v) {
        set(c, "speed_on", v);
    }

    /**
     * 常规播放速率 ×100（50~300 = 0.5~3.0 倍，0.25 一档）。
     *
     * <p><b>v3.60 实测修正（7.3.9.32 / Xiaomi 15）</b>：旧结论「引擎 2.0x 硬上限」
     * 已不成立。用播放位置推进量实采（pos/t 比值）：
     * <ul>
     *   <li>3.0x → 实测 2.9995x，真实生效；</li>
     *   <li>3.5x / 4.0x → 实测 1.00x，引擎直接丢弃该速率并回落到 1.0x。</li>
     * </ul>
     * 因此上限钳到 3.0x；超过 3.0 会被宿主引擎丢弃，反而比原速更慢。
     *
     * <p>存储键 v3.61 起改为 {@code speed_x100}（0.25 档需要两位小数），
     * 读不到时回退旧键 {@code speed_x10}×10。
     */
    public static int speedCustom(Context c) {
        int v = getInt(c, "speed_x100", -1);
        if (v < 0) {
            v = getInt(c, "speed_x10", 20) * 10;
        }
        return Math.max(50, Math.min(300, v));
    }

    public static void setSpeedCustom(Context c, int v) {
        setInt(c, "speed_x100", Math.max(50, Math.min(300, v)));
    }

    /**
     * 长按边缘临时倍速 ×100（125~300 = 1.25~3.0 倍），默认 200 = 2.0x
     * （与宿主自身的长按提速峰值一致，即默认不改变宿主行为）。
     *
     * <p>下限 1.25x：低于常规倍速的长按没有加速意义，不再是可选档位。
     *
     * <p>宿主的长按提速峰值是**硬编码 2.0x**，PlayerTweaks 会把该值改写成这里的配置值。
     * 实测 3.0x 长按生效（2.9995x）；3.5/4.0 被引擎丢弃并回落 1.0x，故上限 3.0x。
     */
    public static int pressSpeedCustom(Context c) {
        int v = getInt(c, "press_x100", -1);
        if (v < 0) {
            v = getInt(c, "press_x10", 20) * 10;
        }
        return Math.max(125, Math.min(300, v));
    }

    public static void setPressSpeedCustom(Context c, int v) {
        setInt(c, "press_x100", Math.max(125, Math.min(300, v)));
    }

    /** 清屏态下「无操作多少秒」自动收起其余控件（3~60 秒，默认 10）。 */
    public static int clearIdleSec(Context c) {
        return getInt(c, "clear_idle_s", 10);
    }

    public static void setClearIdleSec(Context c, int v) {
        setInt(c, "clear_idle_s", Math.max(3, Math.min(60, v)));
    }

    /**
     * 清屏态下「无操作自动收起控件」总开关。默认开启 —— 关闭后清屏状态
     * 不再定时收起，已收起的立即恢复；收起秒数仍由 {@link #clearIdleSec} 控制。
     */
    public static boolean idleHideOn(Context c) {
        return get(c, "idle_hide_on", true);
    }

    public static void setIdleHideOn(Context c, boolean v) {
        set(c, "idle_hide_on", v);
    }

    /** 播放页双指放大清屏 / 缩小恢复。默认开启。 */
    public static boolean pinchClear(Context c) {
        return get(c, "pinch_clear", true);
    }

    public static void setPinchClear(Context c, boolean v) {
        set(c, "pinch_clear", v);
    }

    /** 屏蔽「发现新版本」升级弹窗。默认开启（用户明确提出要屏蔽）。 */
    public static boolean blockUpdate(Context c) {
        return get(c, "no_update", true);
    }

    public static void setBlockUpdate(Context c, boolean v) {
        set(c, "no_update", v);
    }

    /**
     * 「暂停时还原组件显示」。默认关闭（v2.70 起：多数用户不需要，被反馈「暂停回弹」）。
     *
     * <p>效果：视频暂停时把模块改过的 alpha 全部还原成宿主原值，被模块隐藏的组件
     * 也临时显示出来，方便看清界面（读剧名、挑选集等）；恢复播放时重新套用透明度
     * 并重新隐藏。清屏（清屏省心）模式下不强制显示隐藏的组件。
     * 首页信息流与二级播放页都生效。
     */
    public static boolean pauseRestore(Context c) {
        return get(c, "pause_restore", false);
    }

    public static void setPauseRestore(Context c, boolean v) {
        set(c, "pause_restore", v);
    }

    /* ---------------- 底部导航栏 / 小白条：自动隐藏 ---------------- */

    /**
     * 底部导航栏（小白条）隐藏开关。
     *
     * <p>开启后：进入红果即隐藏导航栏，**软件内全程不显示**，只有退出红果时才恢复。
     * 默认关闭 —— 不填就保持宿主原样。
     */
    public static boolean autoHideNav(Context c) {
        return get(c, "nav_auto", false);
    }

    public static void setAutoHideNav(Context c, boolean v) {
        set(c, "nav_auto", v);
    }

    /* ---------------- 暗色模式 ---------------- */

    /** 跟随系统（不干预宿主自身的深浅色判断）。 */
    public static final int DARK_FOLLOW = 0;
    /** 强制浅色。 */
    public static final int DARK_LIGHT = 1;
    /** 强制深色。 */
    public static final int DARK_DARK = 2;

    /**
     * 暗色模式选择：0 跟随系统 / 1 浅色 / 2 深色。
     *
     * <p>默认 0 —— 不填就完全保持宿主原样。宿主自身有「跟随系统」开关，
     * 且该开关打开时会覆盖偏好值，所以模块必须在运行时纠正而不是写偏好，
     * 实现见 {@link DarkMode}。
     */
    public static int darkMode(Context c) {
        return getInt(c, "dark_mode", DARK_FOLLOW);
    }

    public static void setDarkMode(Context c, int v) {
        setInt(c, "dark_mode", v < 0 || v > 2 ? DARK_FOLLOW : v);
    }

    /* ---------------- 屏幕密度（DPI） ---------------- */

    /**
     * 目标 DPI；0 = 跟随系统（不干预）。
     *
     * <p>只影响界面尺寸，视频画面不受影响。改动在下一个 Activity 创建时生效。
     */
    public static int dpi(Context c) {
        int v = getInt(c, "dpi", 0);
        if (v <= 0) {
            return 0;
        }
        return Math.max(DpiTweak.MIN_DPI, Math.min(DpiTweak.MAX_DPI, v));
    }

    /**
     * 用 {@code commit()} 而不是 {@code apply()}：密度改完紧接着就要重建界面、
     * 用户也可能随时杀掉红果，异步落盘会把这一个值丢掉（表现就是「拖了没生效」）。
     */
    public static void setDpi(Context c, int v) {
        int val = v <= 0 ? 0 : Math.max(DpiTweak.MIN_DPI, Math.min(DpiTweak.MAX_DPI, v));
        try {
            sp(c).edit().putInt("dpi", val).commit();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 弹幕：强制显示 ---------------- */

    /**
     * 强制显示弹幕。默认关闭 —— 不开就完全保持宿主原样。
     *
     * <p>见 {@link Danmaku}：实现是写宿主自己的 SharedPreferences，不是 hook。
     */
    public static boolean danmakuForce(Context c) {
        return get(c, "danmaku_force", false);
    }

    public static void setDanmakuForce(Context c, boolean v) {
        set(c, "danmaku_force", v);
    }

    /**
     * 强制打开之前，宿主那两个弹幕开关键的原始值（用于关闭时还原）。
     *
     * <p>格式 {@code <user键是否存在>|<user值>|<ab键是否存在>|<ab值>}，
     * 空串表示「还没强制过」，即无需还原。
     */
    public static String danmakuBak(Context c) {
        try {
            return sp(c).getString("danmaku_force_bak", "");
        } catch (Throwable t) {
            return "";
        }
    }

    public static void setDanmakuBak(Context c, String v) {
        try {
            sp(c).edit().putString("danmaku_force_bak", v == null ? "" : v).commit();
        } catch (Throwable ignored) {
        }
    }

    public static void clearDanmakuBak(Context c) {
        setDanmakuBak(c, "");
    }

    /* ---------------- 净化：去广告 / 福袋 / 热更新 ---------------- */

    /**
     * 拦截全部广告位总闸。默认开启。
     *
     * <p>对应 {@code checkAdAvailable(position, source)} 恒返回 false ——
     * 宿主所有广告位「能不能出广告」的判定都汇聚在这一处，拦它等于全拦，
     * 宿主以后新增的广告位也自动生效。代价是「看视频得金币」这类用户主动
     * 的激励入口也会失效（那里已无广告可播）。
     */
    public static boolean adGate(Context c) {
        return get(c, "ad_gate", true);
    }

    public static void setAdGate(Context c, boolean v) {
        set(c, "ad_gate", v);
    }

    /** 拦截开屏广告。默认开启（用户明确要求）。 */
    public static boolean blockSplashAd(Context c) {
        return get(c, "ad_splash", true);
    }

    public static void setBlockSplashAd(Context c, boolean v) {
        set(c, "ad_splash", v);
    }

    /** 隐藏信息流里的广告卡片。默认开启。 */
    public static boolean blockFeedAd(Context c) {
        return get(c, "ad_feed", true);
    }

    public static void setBlockFeedAd(Context c, boolean v) {
        set(c, "ad_feed", v);
    }

    /** 隐藏播放页的福袋挂件（右侧竖排「领取」浮标）。默认开启。 */
    public static boolean hideLuckyBag(Context c) {
        return get(c, "luckybag_hide", true);
    }

    public static void setHideLuckyBag(Context c, boolean v) {
        set(c, "luckybag_hide", v);
    }

    /** 禁用热更新（Reparo）。默认开启 —— Play 版本身没有该框架，此项自动 n/a。 */
    public static boolean blockHotfix(Context c) {
        return get(c, "no_hotfix", true);
    }

    public static void setBlockHotfix(Context c, boolean v) {
        set(c, "no_hotfix", v);
    }

    /* ---------------- 「我的」页金刚位 ---------------- */

    /**
     * 金刚位隐藏掩码：位号 = 宿主 {@code JgZoneItemId.value}
     * （Gold=0, Order=2, Message=3, Withdraw=4, Appointment=6,
     * GameCenter=16, FollowUpdate=17, Coupon=18）。
     *
     * <p>宿主枚举没有 id=1，这里把 bit 1 借给同列表里的「更多功能」卡。
     */
    public static final int JG_GOLD = 0;
    public static final int JG_MORE = 1;
    public static final int JG_ORDER = 2;
    public static final int JG_MESSAGE = 3;
    public static final int JG_WITHDRAW = 4;
    public static final int JG_APPOINTMENT = 6;
    public static final int JG_GAME_CENTER = 16;
    public static final int JG_FOLLOW_UPDATE = 17;
    public static final int JG_COUPON = 18;

    /** 面板展示顺序，与 {@link #MINE_JG_NAMES} 一一对应。 */
    public static final int[] MINE_JG_IDS = {
            JG_ORDER, JG_MESSAGE, JG_GAME_CENTER, JG_GOLD, JG_FOLLOW_UPDATE,
            JG_APPOINTMENT, JG_WITHDRAW, JG_COUPON, JG_MORE,
    };

    public static final String[] MINE_JG_NAMES = {
            "订单", "消息", "游戏中心", "福利", "追更",
            "预约", "提现", "优惠券", "更多功能",
    };

    /** 默认隐藏全部金刚位入口（含「更多功能」）。 */
    public static final int MINE_JG_ALL = (1 << JG_GOLD) | (1 << JG_MORE)
            | (1 << JG_ORDER) | (1 << JG_MESSAGE) | (1 << JG_WITHDRAW)
            | (1 << JG_APPOINTMENT) | (1 << JG_GAME_CENTER)
            | (1 << JG_FOLLOW_UPDATE) | (1 << JG_COUPON);

    /**
     * 当前隐藏掩码。旧版本只有独立的「屏蔽游戏中心」布尔键，
     * 首次读取时把它迁移进来（旧键显式关闭则放开游戏中心，其余维持默认全隐藏）。
     */
    public static int mineJgMask(Context c) {
        try {
            SharedPreferences p = sp(c);
            if (p.contains("mine_jg_hide")) {
                return p.getInt("mine_jg_hide", MINE_JG_ALL);
            }
            if (p.contains("hide_game_center") && !p.getBoolean("hide_game_center", true)) {
                return MINE_JG_ALL & ~(1 << JG_GAME_CENTER);
            }
            return MINE_JG_ALL;
        } catch (Throwable t) {
            return MINE_JG_ALL;
        }
    }

    public static boolean mineJgHidden(Context c, int jgId) {
        if (jgId < 0 || jgId > 30) {
            return false;
        }
        return (mineJgMask(c) & (1 << jgId)) != 0;
    }

    public static void setMineJgHidden(Context c, int jgId, boolean hidden) {
        if (jgId < 0 || jgId > 30) {
            return;
        }
        int bit = 1 << jgId;
        int mask = mineJgMask(c);
        setInt(c, "mine_jg_hide", hidden ? (mask | bit) : (mask & ~bit));
    }

    /* ---------------- 「更多」面板（长按 / ⋮）自定义隐藏 ---------------- */

    /**
     * 功能行展示顺序（与宿主 7.4.7.32 弹出面板从上到下大致一致），
     * 同时作为隐藏掩码的位号；{@link #MORE_PANEL_ITEM_NAMES} 一一对应。
     */
    public static final String[] MORE_PANEL_ITEM_KEYS = {
            "SPEED", "RESOLUTION", "DISLIKE", "CLEAR_SCREEN", "DANMAKU",
            "DANMAKU_OPTION", "DOWNLOAD", "FONT_SCALE", "DISPLAY_SETTINGS",
            "SCREEN_MIRROR", "SCHEDULED_STOP", "SEARCH_PRODUCT", "FLOATING_WINDOW",
            "REPORT", "LISTEN_MODE", "MUTE", "LANDING_MUTE", "FILL_SCREEN",
            "SUPPORT_LISTEN_EXIT", "ONE_CLICK_PUBLISH", "SHARE",
            "SCHEDULED_STOP_OPTION", "VIDEO_ASPECT_RATIO",
    };

    public static final String[] MORE_PANEL_ITEM_NAMES = {
            "当前倍速", "清晰度", "不感兴趣", "清屏播放", "弹幕",
            "弹幕设置", "下载到本地", "字体大小", "画幅设置",
            "投屏", "定时关闭", "识图找同款", "小窗播放",
            "举报", "听视频", "静音", "静音进短剧", "满屏播放",
            "退出播放器支持可听", "一键发评", "分享",
            "定时播放选项", "画面比例",
    };

    /** 分享渠道 id 与显示名；id 与宿主 share SDK 的 channel id 一致。 */
    public static final String[] MORE_PANEL_SHARE_IDS = {
            "wechat", "moments", "douyin_im", "qq", "qzone",
            "long_image", "copy_link", "sys_share",
            "douyin_feed", "weibo", "xhs", "image_share",
    };

    public static final String[] MORE_PANEL_SHARE_NAMES = {
            "微信", "朋友圈", "抖音好友", "QQ", "QQ空间",
            "海报分享", "复制链接", "更多（系统分享）",
            "抖音", "微博", "小红书", "生成分享图",
    };

    /** 功能行隐藏掩码（位号 = {@link #MORE_PANEL_ITEM_KEYS} 下标）。默认 0：全部显示。 */
    public static int morePanelHideItems(Context c) {
        return getInt(c, "more_hide_items", 0);
    }

    public static boolean morePanelItemHidden(Context c, int idx) {
        return idx >= 0 && idx < 31 && (morePanelHideItems(c) & (1 << idx)) != 0;
    }

    public static void setMorePanelItemHidden(Context c, int idx, boolean hidden) {
        if (idx < 0 || idx > 30) {
            return;
        }
        int bit = 1 << idx;
        int mask = morePanelHideItems(c);
        setInt(c, "more_hide_items", hidden ? (mask | bit) : (mask & ~bit));
    }

    /** 宿主 MoreItemKey 枚举名 → 位下标；未知 key 返回 -1（不隐藏）。 */
    public static int morePanelItemBit(String keyName) {
        if (keyName == null) {
            return -1;
        }
        for (int i = 0; i < MORE_PANEL_ITEM_KEYS.length; i++) {
            if (MORE_PANEL_ITEM_KEYS[i].equals(keyName)) {
                return i;
            }
        }
        return -1;
    }

    /** 隐藏的分享渠道 token（id 或标题），用 | 分隔；默认空串 = 全部显示。 */
    public static String morePanelHiddenShares(Context c) {
        try {
            return sp(c).getString("more_hide_shares", "");
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean morePanelShareHidden(Context c, String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        for (String s : morePanelHiddenShares(c).split("\\|")) {
            if (s.trim().equals(key)) {
                return true;
            }
        }
        return false;
    }

    public static void setMorePanelShareHidden(Context c, String key, boolean hidden) {
        if (key == null || key.isEmpty()) {
            return;
        }
        List<String> cur = new ArrayList<>();
        for (String s : morePanelHiddenShares(c).split("\\|")) {
            s = s.trim();
            if (!s.isEmpty() && !s.equals(key)) {
                cur.add(s);
            }
        }
        if (hidden) {
            cur.add(key);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : cur) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(s);
        }
        try {
            sp(c).edit().putString("more_hide_shares", sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 「我的」页右侧边栏（☰ 菜单）自定义隐藏 ---------------- */

    /** 展示顺序（按 7.4.7.32 侧边栏从上到下），与 MINE_SIDEBAR_NAMES 对齐；位号即数组下标。 */
    public static final int[] MINE_SIDEBAR_IDS = {
            140, 146, 128, 129, 139, 130, 109, 135, 124, 112, 114, 144, 113,
    };

    public static final String[] MINE_SIDEBAR_NAMES = {
            "添加好友", "分享主页", "设置", "扫一扫", "创作者中心", "看剧偏好",
            "我的下载", "我的评论", "我的钱包", "我的公益", "会员中心",
            "未成年保护", "用户反馈",
    };

    /** 侧边栏隐藏掩码（位号 = MINE_SIDEBAR_IDS 下标）。默认 0：全部显示。 */
    public static int mineSidebarHideMask(Context c) {
        return getInt(c, "mine_sidebar_hide", 0);
    }

    public static boolean mineSidebarHiddenAt(Context c, int idx) {
        return idx >= 0 && idx < 31 && (mineSidebarHideMask(c) & (1 << idx)) != 0;
    }

    public static void setMineSidebarHiddenAt(Context c, int idx, boolean hidden) {
        if (idx < 0 || idx > 30) {
            return;
        }
        int bit = 1 << idx;
        int mask = mineSidebarHideMask(c);
        setInt(c, "mine_sidebar_hide", hidden ? (mask | bit) : (mask & ~bit));
    }

    /** 宿主条目 cellType → 是否隐藏（未收录的新条目一律不隐藏）。 */
    public static boolean mineSidebarHiddenCell(Context c, int cellType) {
        for (int i = 0; i < MINE_SIDEBAR_IDS.length; i++) {
            if (MINE_SIDEBAR_IDS[i] == cellType) {
                return mineSidebarHiddenAt(c, i);
            }
        }
        return false;
    }

    /**
     * 屏蔽「我的」页的游戏中心模块。默认开启。
     *
     * <p>7.4 KMP 我的页由 {@link MineTab} 过滤金刚位列表实现；
     * 同时保留宿主 AB 配置（{@code eggplant_my_tab_game_center.enable}）拦截，
     * 覆盖旧版 View 我的页。这里是掩码 bit 16 的兼容入口。
     */
    public static boolean hideGameCenter(Context c) {
        return mineJgHidden(c, JG_GAME_CENTER);
    }

    public static void setHideGameCenter(Context c, boolean v) {
        setMineJgHidden(c, JG_GAME_CENTER, v);
    }

    /* ---------------- 番茄免费小说（com.dragon.read） ---------------- */

    /**
     * 屏蔽番茄底部「赚钱」tab（{@code BottomTabBarItemType.LuckyBenefit}）。默认开启。
     *
     * <p>做法是让宿主的 tab 工厂返回 null —— 这个方法本来就会返回 null（商城/福利关掉时
     * 也这么返回），所以底栏不会留空位。见 {@link Fanqie}。
     */
    public static boolean hideFanqieEarnTab(Context c) {
        return get(c, "fq_hide_earn_tab", true);
    }

    public static void setHideFanqieEarnTab(Context c, boolean v) {
        set(c, "fq_hide_earn_tab", v);
    }

    /**
     * 番茄畅听（{@code com.xs.fm}）：底栏只留「首页」「我的」。
     *
     * <p>要去的三项在 6.7.8 上是「商城 / 听歌 / 领现金」（不同灰度还会出现
     * 「领金币」「福利」），见 {@link Ct#HIDE_WORDS}。默认开启。
     */
    public static boolean ctHideTabs(Context c) {
        return get(c, "ct_hide_tabs", true);
    }

    public static void setCtHideTabs(Context c, boolean v) {
        set(c, "ct_hide_tabs", v);
    }

    /**
     * 番茄畅听：关掉全部广告位。默认开启。
     *
     * <p>锚点是 {@code com.dragon.read.base.ad.AdConfigManager#checkAdAvailable(String,String)}
     * —— 和红果 7.x 的 {@code NsAdImpl#checkAdAvailable} 同一语义（true=该广告位可用），
     * 只是 6.7.8 换了个类。宿主的每一个广告位在展示前都会问它一次。
     */
    public static boolean ctBlockAds(Context c) {
        return get(c, "ct_block_ads", true);
    }

    public static void setCtBlockAds(Context c, boolean v) {
        set(c, "ct_block_ads", v);
    }

    /** 番茄畅听：「我的」页去掉金刚位（电商卡）和「我的资产」两块。默认开启。 */
    public static boolean ctSlimMine(Context c) {
        return get(c, "ct_slim_mine", true);
    }

    public static void setCtSlimMine(Context c, boolean v) {
        set(c, "ct_slim_mine", v);
    }

    /** 番茄畅听：去掉「我的」页右上角的四宫格（全部功能入口）。默认开启。 */
    public static boolean ctHideAllFunc(Context c) {
        return get(c, "ct_hide_allfunc", true);
    }

    public static void setCtHideAllFunc(Context c, boolean v) {
        set(c, "ct_hide_allfunc", v);
    }

    /**
     * 精简番茄「我的」页的功能入口格（{@code isCellTypeShowable} 恒 false）。默认开启。
     *
     * <p>只影响"功能入口"那一列（视频创作/兴趣偏好/我的笔记/活动中心…），
     * 头像、右上角设置、我的消息不在这一套里。
     */
    public static boolean hideFanqieMineCells(Context c) {
        return get(c, "fq_hide_mine_cells", true);
    }

    public static void setHideFanqieMineCells(Context c, boolean v) {
        set(c, "fq_hide_mine_cells", v);
    }

    /**
     * 「我的」页功能入口的白名单：返回 true 的 cell 保留。
     *
     * <p>宿主用 {@code MyTabCellType} 的 int 值标识每格。目前需求是"除了头像/设置/我的消息
     * 其余全去"，而这三项都不走 cell 通道，所以这里暂时一律返回 false。
     * 若实测发现某项被误删，把它的编号加进来即可。
     */
    public static boolean fanqieMineKeep(int cell) {
        return false;
    }

    /**
     * 拦掉番茄启动时的各种弹窗（活动、签到、福利、升级、青少年提示…）。默认开启。
     *
     * <p>启动后 30 秒窗口内一律关闭；窗口外再按很窄的内容特征拦更新弹窗与
     * 小组件加桌引导（这两类常在 10 秒后才弹）。不做全局内容拦截，否则分享、
     * 登录确认这些真需要点的 Dialog 也会被吞掉。
     */
    public static boolean blockFanqiePopups(Context c) {
        return get(c, "fq_block_popups", true);
    }

    public static void setBlockFanqiePopups(Context c, boolean v) {
        set(c, "fq_block_popups", v);
    }

    /* ---------------- 网易云游戏（com.netease.android.cloudgame） ---------------- */

    /** 广告拦截总开关：开屏 / 广告 SDK / 激励视频 / 嵌入式广告。默认开启。 */
    public static boolean cgBlockAds(Context c) {
        return get(c, "cg_block_ads", true);
    }

    public static void setCgBlockAds(Context c, boolean v) {
        set(c, "cg_block_ads", v);
    }

    /** 弹窗与升级拦截：升级插件 / 升级弹窗 / 自动引导 / 每日福利弹窗。默认开启。 */
    public static boolean cgBlockPopups(Context c) {
        return get(c, "cg_block_popups", true);
    }

    public static void setCgBlockPopups(Context c, boolean v) {
        set(c, "cg_block_popups", v);
    }

    /** 首页 / 直播 / 福利推广展示位清理。默认开启。 */
    public static boolean cgCleanHome(Context c) {
        return get(c, "cg_clean_home", true);
    }

    public static void setCgCleanHome(Context c, boolean v) {
        set(c, "cg_clean_home", v);
    }

    /** 底部 Tab 只留「游戏」「我的」。默认开启。 */
    public static boolean cgHideTabs(Context c) {
        return get(c, "cg_hide_tabs", true);
    }

    public static void setCgHideTabs(Context c, boolean v) {
        set(c, "cg_hide_tabs", v);
    }

    /** 「我的」页与内购入口精简（会员/订单/商城/下载/邀请/兑换/游戏内会员项）。默认开启。 */
    public static boolean cgSlimMine(Context c) {
        return get(c, "cg_slim_mine", true);
    }

    public static void setCgSlimMine(Context c, boolean v) {
        set(c, "cg_slim_mine", v);
    }

    /** 打开软件自动签到（含签到时长）。默认开启。 */
    public static boolean cgAutoSign(Context c) {
        return get(c, "cg_auto_sign", true);
    }

    public static void setCgAutoSign(Context c, boolean v) {
        set(c, "cg_auto_sign", v);
    }

    /** 本地会员解锁（仅本地判定，不涉及服务端）。默认开启。 */
    public static boolean cgUnlockVip(Context c) {
        return get(c, "cg_unlock_vip", true);
    }

    public static void setCgUnlockVip(Context c, boolean v) {
        set(c, "cg_unlock_vip", v);
    }

    /* ---------------- 写 ---------------- */

    public static void set(Context c, String key, boolean v) {
        try {
            sp(c).edit().putBoolean(key, v).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void setInt(Context c, String key, int v) {
        try {
            sp(c).edit().putInt(key, v).apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean get(Context c, String key, boolean def) {
        try {
            return sp(c).getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static int getInt(Context c, String key, int def) {
        try {
            return sp(c).getInt(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 冷启动默认落到哪个 tab；-1 表示跟随宿主。取值见 {@link LandingTab}。 */
    public static int landingTab(Context c) {
        return getInt(c, "landing_tab", -1);
    }

    public static void setLandingTab(Context c, int v) {
        try {
            sp(c).edit().putInt("landing_tab", v).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 清空**整个模块**的配置（面板里「重置所有设置」）。
     *
     * <p>用 {@code commit()} 而不是 {@code apply()}：紧随其后就要让宿主重建界面，
     * 异步落盘可能赶在重建之后，出现「重置了但这一轮还是旧值」。
     */
    public static boolean resetAll(Context c) {
        try {
            return sp(c).edit().clear().commit();
        } catch (Throwable t) {
            return false;
        }
    }
}

package com.aloi.mist;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 模块 App 自身的视觉层（iOS 原生设置页 / ChatGPT 设置页的极简风格）。
 *
 * <p>与 {@link Theme} 的分工：{@code Theme} 服务的是跑在红果进程里的设置面板，
 * 那里必须自带颜色与形状（宿主主题不可控）；这里是模块自己的 Activity，
 * 有完整 framework 环境，可以放心用尺寸换算与动画。
 *
 * <h3>版式规范（全部单位 dp）</h3>
 * <pre>
 *   页面底色      #F4F4F5
 *   卡片          纯白、圆角 16、无边框、无阴影
 *   分组标题      #8E8E93、13sp、粗体、左缩进 16
 *   列表行        高 52（带副标题 62），左内边距 16
 *   行内图标      24×24 线框、描边 1.5
 *   行内文字      17sp、#111111、无衬线
 *   右侧状态      15sp、#8E8E93
 *   分割线        #E5E5EA、厚 1px、左右各缩进 16（与卡内文字起点对齐）
 *   强调色        仅「特殊项」用 #007AFF，其余纯黑白灰
 * </pre>
 *
 * <p>全局左对齐线：分组标题、卡内文字、底部说明统一从屏幕左边缘 32dp 起排
 * （页面左右留白 16 + 卡内/文字左内边距 16），只有带真实应用图标的应用行例外。
 */
final class MiUi {

    private MiUi() {
    }

    /* ==================== 调色板 ==================== */

    static final class Palette {
        int bg;         // 页面底色 #F5F5F7
        int card;       // 卡片
        int title;      // 正文（近黑）
        int sub;        // 分组标题 / 右侧状态
        int hint;       // 更弱的提示
        int divider;    // 分割线
        int blue;       // 强调色（仅极少数需要吸引眼球的地方使用）
        int green;      // 状态点缀（如「已适配」）
        int greenSoft;  // 保留：旧版激活卡底色（新 UI 不再使用）
        int navSelBg;   // 底栏选中态
        int trackOff;   // 开关关态轨道
        int press;      // 按下叠加
        int segSlot;    // 分段控件底槽
        int segSel;     // 分段控件选中块
        int accentSoft; // 中性选中浅底
        int iconBg;     // 行内图标圆角底（中性灰）
        int stroke;     // 卡片描边
        int glass;      // 悬浮毛玻璃底栏填充
        int glassStroke;// 悬浮毛玻璃描边
        int danger;     // 危险操作（唯一常规使用的语义色）
        int switchOn;   // 开关打开态轨道（墨黑 / 深色下近白）
        int knobOn;     // 开关打开态滑块（深色下用深色滑块，避免白上白）
    }

    private static final Palette LIGHT = new Palette();
    private static final Palette DARK = new Palette();

    static {
        LIGHT.bg = 0xFFF5F5F7;
        LIGHT.card = 0xFFFFFFFF;
        LIGHT.title = 0xFF0A0A0A;
        LIGHT.sub = 0xFF6E6E73;
        LIGHT.hint = 0xFFB0B0B5;
        LIGHT.divider = 0xFFECECEF;
        LIGHT.blue = 0xFF007AFF;
        LIGHT.green = 0xFF34C759;
        LIGHT.greenSoft = 0xFFEAF7ED;
        LIGHT.navSelBg = 0xFF111111;
        LIGHT.trackOff = 0xFFE5E5EA;
        LIGHT.press = 0x0D000000;
        LIGHT.segSlot = 0xFFF0F0F2;
        LIGHT.segSel = 0xFFFFFFFF;
        LIGHT.accentSoft = 0x0F000000;
        LIGHT.iconBg = 0xFFF2F2F4;
        LIGHT.stroke = 0xFFEFEFF2;
        LIGHT.glass = 0xE6FFFFFF;
        LIGHT.glassStroke = 0x12000000;
        LIGHT.danger = 0xFFFF3B30;
        LIGHT.switchOn = 0xFF111111;
        LIGHT.knobOn = 0xFFFFFFFF;

        DARK.bg = 0xFF000000;
        DARK.card = 0xFF1C1C1E;
        DARK.title = 0xFFF5F5F7;
        DARK.sub = 0xFF98989F;
        DARK.hint = 0xFF5A5A5E;
        DARK.divider = 0xFF2C2C2E;
        DARK.blue = 0xFF0A84FF;
        DARK.green = 0xFF30D158;
        DARK.greenSoft = 0xFF14281A;
        DARK.navSelBg = 0xFFF5F5F7;
        DARK.trackOff = 0xFF3A3A3C;
        DARK.press = 0x1FFFFFFF;
        DARK.segSlot = 0xFF2C2C2E;
        DARK.segSel = 0xFF4A4A4E;
        DARK.accentSoft = 0x1FFFFFFF;
        DARK.iconBg = 0xFF2C2C2E;
        DARK.stroke = 0xFF2C2C2E;
        DARK.glass = 0xD9202023;
        DARK.glassStroke = 0x26FFFFFF;
        DARK.danger = 0xFFFF453A;
        DARK.switchOn = 0xFFF2F2F7;
        DARK.knobOn = 0xFF1C1C1E;
    }

    static Palette pal(Context c) {
        int mode = c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES ? DARK : LIGHT;
    }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 发丝线：0.5dp 在 2.75 密度下取 1px，再粗就是不折不扣的「描边」了。 */
    static int hairline(Context c) {
        return Math.max(1, dp(c, 0.5f));
    }

    /* ==================== 基础图形 ==================== */

    static GradientDrawable round(int fill, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** 带细描边的圆角块（卡片 / 弹窗 / 输入框底）。 */
    static GradientDrawable roundStroke(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable g = round(fill, radiusDp, c);
        g.setStroke(Math.max(1, dp(c, 0.6f)), stroke);
        return g;
    }

    /** 页面底色：非常轻的上下渐变，避免整页死白/死灰。 */
    static GradientDrawable pageBg(Context c, Palette p) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        boolean light = brightness(p.bg);
        if (light) {
            g.setColors(new int[]{0xFFF8F8FA, 0xFFF5F5F7});
        } else {
            g.setColors(new int[]{0xFF0A0A0C, 0xFF000000});
        }
        return g;
    }

    private static boolean brightness(int color) {
        return (0.299f * Color.red(color) + 0.587f * Color.green(color)
                + 0.114f * Color.blue(color)) > 128f;
    }

    /** 悬浮毛玻璃底栏底：半透明 + 细亮边 + 大圆角。 */
    static GradientDrawable glassBar(Context c, Palette p) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        boolean light = brightness(p.bg);
        if (light) {
            g.setColors(new int[]{0xF7FFFFFF, 0xEEFFFFFF});
        } else {
            g.setColors(new int[]{0xF228282C, 0xE61C1C1F});
        }
        g.setCornerRadius(dp(c, 30));
        g.setStroke(Math.max(1, dp(c, 0.8f)), p.glassStroke);
        return g;
    }

    /** 底栏选中胶囊：纯墨色（深色下近白），不引入彩色。 */
    static GradientDrawable navIndicator(Context c, Palette p) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(p.title);
        g.setCornerRadius(dp(c, 24));
        return g;
    }

    /**
     * 亚克力（Acrylic）底栏材质 —— 真·背景模糊，不是单纯半透明。
     *
     * <p>Windows Fluent / MIUI 亚克力 = <b>背景模糊 + 着色层 + 细噪点 + 高光/描边</b>。
     * 之前只画了半透明白 + 噪点，底下的页面文字还是清晰的，看起来就是普通半透明。
     * 这里把底栏后方的页面内容缩到 1/4 画进离屏 Bitmap，做两遍盒式模糊（近似高斯），
     * 再以胶囊路径裁切绘制，最后叠着色渐变、噪点、柔光与双向描边。
     * 纯代码实现，不依赖 Android 12 的 Window blur API（那个只能模糊整个窗口）。
     */
    static final class AcrylicDrawable extends android.graphics.drawable.Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint noisePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shotPaint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final float radius;
        private final boolean light;
        private final float density;
        private View hostView;
        private View sourceView;
        private Bitmap shot;

        private static final int DOWNSCALE = 4;
        private static final int BLUR_RADIUS = 8;

        AcrylicDrawable(Context c, Palette p) {
            density = c.getResources().getDisplayMetrics().density;
            radius = 28f * density;
            light = brightness(p.bg);
            int n = 72;
            int[] px = new int[n * n];
            java.util.Random rnd = new java.util.Random(20261216L);
            for (int i = 0; i < px.length; i++) {
                int v = rnd.nextInt(256);
                int a = 12;
                px[i] = (a << 24) | (v << 16) | (v << 8) | v;
            }
            Bitmap noise = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
            noisePaint.setShader(new android.graphics.BitmapShader(
                    noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            noisePaint.setAlpha(80);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Math.max(1f, 0.6f * density));
            stroke.setColor(light ? 0x12000000 : 0x22FFFFFF);
            innerStroke.setStyle(Paint.Style.STROKE);
            innerStroke.setStrokeWidth(Math.max(1f, 0.6f * density));
            innerStroke.setColor(light ? 0x78FFFFFF : 0x30FFFFFF);
        }

        /** 指定被模糊的底栏宿主视图与它后面要模糊的内容根视图。 */
        void setBackdrop(View host, View source) {
            hostView = host;
            sourceView = source;
        }

        @Override
        public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            fill.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }

        @Override
        public void getOutline(Outline outline) {
            if (rect.isEmpty()) {
                rect.set(getBounds());
            }
            outline.setRoundRect(getBounds(), radius);
            outline.setAlpha(0.92f);
        }

        @Override
        public void draw(Canvas canvas) {
            rect.set(getBounds());
            if (rect.width() <= 0 || rect.height() <= 0) {
                return;
            }
            path.reset();
            path.addRoundRect(rect, radius, radius, Path.Direction.CW);

            /* 1) 背景模糊：把底栏后方内容截图 → 缩小 → 盒式模糊 → 画进胶囊 */
            boolean blurred = false;
            if (hostView != null && sourceView != null) {
                blurred = drawBlurredBackdrop(canvas, path);
            }

            /* 2) 着色层：模糊之上叠半透明色（未取到背景时退回纯色半透明） */
            int[] colors = light
                    ? new int[]{blurred ? 0x9EFFFFFF : 0xD9FFFFFF,
                    blurred ? 0x8AF6F6F8 : 0xCCF6F6F8,
                    blurred ? 0x80ECECEF : 0xC2ECECEF}
                    : new int[]{blurred ? 0xA6262629 : 0xD9262629,
                    blurred ? 0x961F1F22 : 0xCC1F1F22,
                    blurred ? 0x8A19191C : 0xC219191C};
            fill.setShader(new android.graphics.LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    colors, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawPath(path, fill);

            /* 3) 噪点 + 柔光 + 双向描边（亚克力的磨砂颗粒与边缘高光） */
            canvas.save();
            canvas.clipPath(path);
            canvas.drawRect(rect, noisePaint);
            sheen.setShader(new android.graphics.LinearGradient(
                    rect.left, rect.top, rect.left + rect.width() * 0.75f,
                    rect.top + rect.height() * 0.85f,
                    light ? 0x42FFFFFF : 0x2CFFFFFF, 0x00FFFFFF,
                    Shader.TileMode.CLAMP));
            canvas.drawRect(rect, sheen);
            canvas.restore();

            canvas.drawPath(path, stroke);
            float inset = 1.3f * density;
            RectF in = new RectF(rect.left + inset, rect.top + inset,
                    rect.right - inset, rect.bottom - inset);
            Path p2 = new Path();
            p2.addRoundRect(in, radius - inset, radius - inset, Path.Direction.CW);
            canvas.drawPath(p2, innerStroke);
        }

        private boolean drawBlurredBackdrop(Canvas canvas, Path clip) {
            int w = (int) rect.width();
            int h = (int) rect.height();
            if (w <= 0 || h <= 0) {
                return false;
            }
            int bw = Math.max(1, w / DOWNSCALE);
            int bh = Math.max(1, h / DOWNSCALE);
            if (shot == null || shot.getWidth() != bw || shot.getHeight() != bh) {
                shot = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            }
            int[] hv = new int[2];
            int[] sv = new int[2];
            hostView.getLocationInWindow(hv);
            sourceView.getLocationInWindow(sv);
            int dx = hv[0] - sv[0] + (int) rect.left;
            int dy = hv[1] - sv[1] + (int) rect.top;
            Canvas sc = new Canvas(shot);
            sc.drawColor(light ? 0xFFF4F5F7 : 0xFF0A0A0C,
                    android.graphics.PorterDuff.Mode.SRC);
            float s = 1f / DOWNSCALE;
            sc.save();
            sc.scale(s, s);
            sc.translate(-dx, -dy);
            try {
                sourceView.draw(sc);
            } catch (Throwable ignored) {
            }
            sc.restore();
            boxBlur(shot, BLUR_RADIUS);
            canvas.save();
            canvas.clipPath(clip);
            canvas.drawBitmap(shot, null, rect, shotPaint);
            canvas.restore();
            return true;
        }

        /** 两遍盒式模糊（近似高斯），作用在 1/4 缩小的截图上，开销可忽略。 */
        private static void boxBlur(Bitmap bmp, int radius) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w <= 1 || h <= 1 || radius <= 0) {
                return;
            }
            int[] pix = new int[w * h];
            bmp.getPixels(pix, 0, w, 0, 0, w, h);
            int[] tmp = new int[w * h];
            for (int pass = 0; pass < 2; pass++) {
                boxBlurH(pix, tmp, w, h, radius);
                boxBlurV(tmp, pix, w, h, radius);
            }
            bmp.setPixels(pix, 0, w, 0, 0, w, h);
        }

        private static void boxBlurH(int[] src, int[] dst, int w, int h, int r) {
            int div = r * 2 + 1;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int a = 0, rr = 0, gg = 0, bb = 0;
                for (int i = -r; i <= r; i++) {
                    int p = src[row + clamp(i, 0, w - 1)];
                    a += (p >>> 24) & 0xFF;
                    rr += (p >> 16) & 0xFF;
                    gg += (p >> 8) & 0xFF;
                    bb += p & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    dst[row + x] = ((a / div) << 24) | ((rr / div) << 16)
                            | ((gg / div) << 8) | (bb / div);
                    int po = src[row + clamp(x - r, 0, w - 1)];
                    int pi = src[row + clamp(x + r + 1, 0, w - 1)];
                    a += ((pi >>> 24) & 0xFF) - ((po >>> 24) & 0xFF);
                    rr += ((pi >> 16) & 0xFF) - ((po >> 16) & 0xFF);
                    gg += ((pi >> 8) & 0xFF) - ((po >> 8) & 0xFF);
                    bb += (pi & 0xFF) - (po & 0xFF);
                }
            }
        }

        private static void boxBlurV(int[] src, int[] dst, int w, int h, int r) {
            int div = r * 2 + 1;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, gg = 0, bb = 0;
                for (int i = -r; i <= r; i++) {
                    int p = src[clamp(i, 0, h - 1) * w + x];
                    a += (p >>> 24) & 0xFF;
                    rr += (p >> 16) & 0xFF;
                    gg += (p >> 8) & 0xFF;
                    bb += p & 0xFF;
                }
                for (int y = 0; y < h; y++) {
                    dst[y * w + x] = ((a / div) << 24) | ((rr / div) << 16)
                            | ((gg / div) << 8) | (bb / div);
                    int po = src[clamp(y - r, 0, h - 1) * w + x];
                    int pi = src[clamp(y + r + 1, 0, h - 1) * w + x];
                    a += ((pi >>> 24) & 0xFF) - ((po >>> 24) & 0xFF);
                    rr += ((pi >> 16) & 0xFF) - ((po >> 16) & 0xFF);
                    gg += ((pi >> 8) & 0xFF) - ((po >> 8) & 0xFF);
                    bb += (pi & 0xFF) - (po & 0xFF);
                }
            }
        }

        private static int clamp(int v, int lo, int hi) {
            return v < lo ? lo : (v > hi ? hi : v);
        }
    }

    /** 悬浮亚克力底栏材质。 */
    static AcrylicDrawable acrylicBar(Context c, Palette p) {
        return new AcrylicDrawable(c, p);
    }

    /** 底栏选中胶囊；未选中透明，按下叠一层轻按压色。 */
    static StateListDrawable navItem(Context c, Palette p, boolean selected) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                round(selected ? p.accentSoft : p.press, 22, c));
        s.addState(new int[]{}, round(selected ? p.accentSoft : 0x00000000, 22, c));
        return s;
    }

    /** 按下时叠一层淡色，代替 selector 资源。 */
    static StateListDrawable pressable(Context c, Palette p, float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                round(p.press, radiusDp, c));
        s.addState(new int[]{}, round(0x00000000, radiusDp, c));
        return s;
    }

    /* ==================== 文本 ==================== */

    /** iOS Large Title：34sp 粗体、左对齐。 */
    static TextView bigTitle(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setLetterSpacing(-0.02f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 列表行主标题。 */
    static TextView rowTitle(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 列表行副标题。 */
    static TextView rowSub(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.sub);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setLineSpacing(dp(c, 2), 1f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 行尾状态文字（如「个人」「已隐藏」）。 */
    static TextView value(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.sub);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    /** 分组标题：卡片外、左缩进 16（与卡内文字同一条左对齐线）、#8E8E93、12.5sp、粗体。 */
    static TextView groupLabel(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.sub);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        t.setLetterSpacing(0.02f);
        t.setIncludeFontPadding(false);
        t.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        return t;
    }

    /** 段落正文（免责声明一类）。 */
    static TextView body(Context c, Palette p, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.sub);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setLineSpacing(dp(c, 4), 1f);
        t.setIncludeFontPadding(false);
        return t;
    }

    /* ==================== 容器 ==================== */

    /**
     * 分组标题 + 白卡。返回卡片容器。
     *
     * <p>标题在卡片**外面**（iOS 原生版式），卡内不加任何内边距 ——
     * 左右留白由每一行自己给，这样分割线才能「左缩进 48、右侧顶到卡片边缘」。
     *
     * @param label 分组标题，可为 null（无标题的独立卡片）
     */
    static LinearLayout group(Context c, Palette p, LinearLayout parent, String label) {
        if (label != null && !label.isEmpty()) {
            TextView h = groupLabel(c, p, label);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = dp(c, 24);
            hlp.bottomMargin = dp(c, 8);
            parent.addView(h, hlp);
        }
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundStroke(p.card, p.stroke, 18, c));
        try {
            card.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        parent.addView(card, lp);
        return card;
    }

    /** 兼容旧调用：无标题白卡（不再自带内边距）。 */
    static LinearLayout card(Context c, Palette p, LinearLayout parent) {
        return group(c, p, parent, null);
    }

    /**
     * 卡片内的一行：可选图标 + 主标题（+ 副标题）+ 右侧插槽。
     *
     * @param iconType {@link #I_NONE} 表示不放图标
     */
    static LinearLayout row(Context c, Palette p, LinearLayout card,
                            String title, String sub, int iconType) {
        LinearLayout line = new LinearLayout(c);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(c, sub == null || sub.isEmpty() ? 56 : 68));
        line.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        line.setBackground(pressable(c, p, 0));

        if (iconType != I_NONE) {
            // 单色圆角图标块：中性灰底 + 墨色线性图标
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30));
            blp.rightMargin = dp(c, 12);
            line.addView(iconTile(c, p, iconType, 30), blp);
        }

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = rowTitle(c, p, title);
        texts.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = rowSub(c, p, sub);
            s.setPadding(0, dp(c, 2), 0, 0);
            texts.addView(s);
        }
        line.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        card.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return line;
    }

    /**
     * 单色圆角图标块：中性灰底 + 墨色线性图标（全模块统一，不再使用彩色应用图标）。
     *
     * @param sizeDp 方块边长（dp）；图标自动取约 54% 大小
     */
    static View iconTile(Context c, Palette p, int iconType, int sizeDp) {
        android.widget.FrameLayout tile = new android.widget.FrameLayout(c);
        tile.setBackground(round(p.iconBg, sizeDp >= 34 ? 10 : 8, c));
        Icon ic = new Icon(c);
        ic.setType(iconType);
        ic.setColor(p.title);
        int is = Math.max(16, Math.round(sizeDp * 0.54f));
        tile.addView(ic, new android.widget.FrameLayout.LayoutParams(dp(c, is), dp(c, is),
                Gravity.CENTER));
        return tile;
    }

    /**
     * 带单色图标块的列表行：统一用中性灰圆角方块 + 墨色线性图标，
     * 不再展示宿主彩色桌面图标，保证整页黑白灰的克制观感。
     */
    static LinearLayout appRow(Context c, Palette p, LinearLayout card,
                               String title, String sub, int iconType) {
        LinearLayout line = new LinearLayout(c);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(c, sub == null || sub.isEmpty() ? 56 : 68));
        line.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        line.setBackground(pressable(c, p, 0));

        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
        ilp.rightMargin = dp(c, 12);
        line.addView(iconTile(c, p, iconType, 36), ilp);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.addView(rowTitle(c, p, title));
        if (sub != null && !sub.isEmpty()) {
            TextView s = rowSub(c, p, sub);
            s.setPadding(0, dp(c, 2), 0, 0);
            texts.addView(s);
        }
        line.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        card.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return line;
    }

    /**
     * 行间分割线：厚 1px、色 #E5E5EA、左右各缩进 16（与卡内文字起点对齐）。
     *
     * <p>用 {@code addView} 直接挂在卡片里；调用方只需在「两条行之间」调一次。
     */
    static View divider(Context c, Palette p, LinearLayout card) {
        View v = new View(c);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, hairline(c));
        lp.leftMargin = dp(c, 16);
        lp.rightMargin = dp(c, 16);
        card.addView(v, lp);
        return v;
    }

    /** 行尾箭头：Miuix 风格细箭头（替代字符「›」）。 */
    static View chevron(Context c, Palette p) {
        View v = MistIcons.view(c, MistIcons.CHEVRON_RIGHT, p.hint, 18);
        v.setPadding(dp(c, 8), 0, 0, 0);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return v;
    }

    /** 卡片底部说明小字（iOS 的 footer 文案）。 */
    static TextView footer(Context c, Palette p, String text) {
        TextView t = body(c, p, text);
        t.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 4));
        return t;
    }

    /* ==================== 图标 ==================== */

    static final int I_NONE = -1;
    static final int I_HOME = 0;
    static final int I_SLIDERS = 1;
    static final int I_GEAR = 2;
    static final int I_INFO = 3;
    static final int I_REFRESH = 4;
    static final int I_LOG = 5;
    static final int I_APPS = 6;
    static final int I_BOOK = 7;
    static final int I_RING_CHECK = 8;
    static final int I_LINK = 9;
    static final int I_HEART = 10;
    static final int I_CLOCK = MistIcons.CLOCK;
    static final int I_CHECK = MistIcons.CHECK;
    static final int I_EYE = MistIcons.EYE;
    static final int I_LAYERS = MistIcons.LAYERS;
    static final int I_PLAY = MistIcons.PLAY;
    static final int I_SPEED = MistIcons.SPEED;
    static final int I_SHIELD = MistIcons.SHIELD;
    static final int I_GRID = MistIcons.GRID;
    static final int I_SIDEBAR = MistIcons.SIDEBAR;
    static final int I_MORE = MistIcons.MORE;
    static final int I_HAND = MistIcons.HAND;
    static final int I_EXPORT = MistIcons.EXPORT;
    static final int I_IMPORT = MistIcons.IMPORT;
    static final int I_DOC = MistIcons.DOC;
    static final int I_TRASH = MistIcons.TRASH;
    static final int I_LIST = MistIcons.LIST;
    static final int I_CODE = MistIcons.CODE;
    static final int I_GIFT = MistIcons.GIFT;
    static final int I_EYE_OFF = MistIcons.EYE_OFF;
    static final int I_TAB = MistIcons.TAB;
    static final int I_VIDEO = MistIcons.VIDEO;
    static final int I_COMMENT = MistIcons.COMMENT;
    static final int I_DANMAKU = MistIcons.DANMAKU;
    static final int I_MOON = MistIcons.MOON;
    static final int I_STATUS_BAR = MistIcons.STATUS_BAR;
    static final int I_NAV_BAR = MistIcons.NAV_BAR;
    static final int I_SEARCH = MistIcons.SEARCH;

    /** 24dp 网格上的线性图标，全部用 Path 现画（模块没有 res/，也没有图标字体）。 */
    static final class Icon extends View {

        private int type = I_HOME;
        private int color = 0xFF111111;
        private float stroke;

        Icon(Context c) {
            super(c);
            stroke = dp(c, 1.75f);
        }

        void setType(int t) {
            type = t;
            invalidate();
        }

        void setColor(int c) {
            color = c;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int s = dp(getContext(), 24);
            setMeasuredDimension(resolveSize(s, wSpec), resolveSize(s, hSpec));
        }

        @Override
        protected void onDraw(Canvas cv) {
            int size = Math.min(getWidth(), getHeight());
            if (size <= 0) {
                return;
            }
            float u = size / 24f;
            cv.save();
            cv.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
            cv.scale(u, u);
            MistIcons.draw(cv, type, color, stroke / u);
            cv.restore();
        }
    }


    /* ==================== 分段控件 ==================== */

    interface OnSegment {
        void onSelect(int index);
    }

    /** iOS 分段控件：浅灰底槽 + 白色选中块 + 轻微投影。 */
    static LinearLayout segment(Context c, Palette p, String[] items, int selected,
                                final OnSegment cb) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(round(p.segSlot, 9, c));
        box.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));

        final TextView[] tabs = new TextView[items.length];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView t = new TextView(c);
            t.setText(items[i]);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(c, 30));
            t.setIncludeFontPadding(false);
            t.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (int k = 0; k < tabs.length; k++) {
                        styleSegment(tabs[k], p, k == idx);
                    }
                    if (cb != null) {
                        cb.onSelect(idx);
                    }
                }
            });
            box.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tabs[i] = t;
        }
        for (int i = 0; i < tabs.length; i++) {
            styleSegment(tabs[i], p, i == selected);
        }
        return box;
    }

    private static void styleSegment(TextView t, Palette p, boolean on) {
        t.setTextColor(on ? p.title : p.sub);
        t.setTypeface(Typeface.create("sans-serif",
                on ? Typeface.BOLD : Typeface.NORMAL));
        if (on) {
            t.setBackground(round(p.segSel, 7, t.getContext()));
            t.setElevation(dp(t.getContext(), 1));
        } else {
            t.setBackground(null);
            t.setElevation(0);
        }
    }

    /* ==================== 开关 ==================== */

    /**
     * iOS 风格开关：51×31dp 轨道 + 27dp 白色滑块，带 180ms 位移与配色过渡。
     *
     * <p>不用 framework {@code Switch}：它的轨道/滑块 drawable 来自系统主题，
     * 尺寸与配色都不可控，这里自己画更贴近 iOS 的观感。
     */
    static final class MiSwitch extends View {

        private final Palette p;
        private boolean on;
        private float pos;
        private ValueAnimator anim;

        MiSwitch(Context c, Palette p, boolean checked) {
            super(c);
            this.p = p;
            this.on = checked;
            this.pos = checked ? 1f : 0f;
            setClickable(true);
        }

        boolean isOn() {
            return on;
        }

        void setOnSilently(boolean v) {
            on = v;
            pos = v ? 1f : 0f;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(resolveSize(dp(getContext(), 51), wSpec),
                    resolveSize(dp(getContext(), 31), hSpec));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP && isEnabled()) {
                performClick();
                animateTo(!on);
                on = !on;
                // 用 instanceof 而不是直接强转：调用方一旦往 tag 里塞了别的东西，
                // 直接 (OnToggle) getTag() 就是 ClassCastException，
                // 而这里正处在点击事件里 —— 一次强转就把整个设置页点崩（v3.07 实测）。
                Object tag = getTag();
                if (tag instanceof OnToggle) {
                    ((OnToggle) tag).onChanged(on);
                } else if (tag != null) {
                    android.util.Log.e("RGTools",
                            "MiSwitch tag must be MiUi.OnToggle, got " + tag.getClass().getName());
                }
            }
            return true;
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        private void animateTo(final boolean target) {
            if (anim != null) {
                anim.cancel();
            }
            anim = ValueAnimator.ofFloat(pos, target ? 1f : 0f);
            anim.setDuration(180);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    pos = (Float) a.getAnimatedValue();
                    invalidate();
                }
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float trackR = h / 2f;
            cv.drawRoundRect(new RectF(0, 0, w, h), trackR, trackR,
                    fillPaint(blend(p.trackOff, p.switchOn, pos)));

            float inset = dp(getContext(), 2);
            float r = h / 2f - inset;
            float cx = trackR + pos * (w - 2 * trackR);
            cv.drawCircle(cx, trackR, r, fillPaint(blend(0xFFFFFFFF, p.knobOn, pos)));
        }

        private Paint fillPaint(final int color) {
            Paint p2 = new Paint(Paint.ANTI_ALIAS_FLAG);
            p2.setStyle(Paint.Style.FILL);
            p2.setColor(color);
            return p2;
        }
    }

    private static int blend(int from, int to, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = (int) (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
        int r = (int) (Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = (int) (Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = (int) (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(a, r, g, b);
    }

    /** 开关回调（由调用方实现，避免匿名内部类泛滥）。 */
    interface OnToggle {
        void onChanged(boolean on);
    }

    /** 次要操作按钮：墨色文字，不加底色（iOS 的 plain button，单色版）。 */
    static TextView ghostButton(Context c, Palette p, String text, View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(p.title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        t.setBackground(pressable(c, p, 12));
        if (l != null) {
            t.setOnClickListener(l);
        }
        return t;
    }

    /** 轻量胶囊按钮：中性灰底 + 墨色文字，用于行内「重启」这类需要明确可点的次级操作。 */
    static TextView pillButton(Context c, Palette p, String text, View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextColor(p.title);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setPadding(dp(c, 14), dp(c, 7), dp(c, 14), dp(c, 7));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(p.trackOff, 16, c));
        s.addState(new int[]{}, round(p.segSlot, 16, c));
        t.setBackground(s);
        if (l != null) {
            t.setOnClickListener(l);
        }
        return t;
    }

    /** 文字行（单色，不再使用主题色）。 */
    static TextView accentRow(Context c, Palette p, String text, View.OnClickListener l) {
        TextView t = rowTitle(c, p, text);
        t.setTextColor(p.title);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        t.setMinHeight(dp(c, 52));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(pressable(c, p, 0));
        if (l != null) {
            t.setOnClickListener(l);
        }
        return t;
    }
}

package com.aloi.mist;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 隐雾统一的 Miuix 风格线性图标集（24 网格 / 1.75 描边 / 圆头圆角）。
 *
 * <p>全模块（模块 App 页面、宿主内面板、MorePanel 外部行、定时托盘）都走这一套，
 * 避免出现 emoji 图标和手绘风格不一致的问题。
 */
final class MistIcons {

    static final int HOME = 0;
    static final int SLIDERS = 1;
    static final int GEAR = 2;
    static final int INFO = 3;
    static final int REFRESH = 4;
    static final int LOG = 5;
    static final int APPS = 6;
    static final int BOOK = 7;
    static final int RING_CHECK = 8;
    static final int LINK = 9;
    static final int HEART = 10;
    static final int CLOCK = 11;
    static final int CHECK = 12;
    static final int PLUS = 13;
    static final int MINUS = 14;
    static final int CHEVRON_RIGHT = 15;
    static final int CLOSE = 16;
    static final int CHEVRON_DOWN = 17;
    static final int EYE = 18;
    static final int LAYERS = 19;
    static final int PLAY = 20;
    static final int SPEED = 21;
    static final int SHIELD = 22;
    static final int GRID = 23;
    static final int SIDEBAR = 24;
    static final int MORE = 25;
    static final int HAND = 26;
    static final int EXPORT = 27;
    static final int IMPORT = 28;
    static final int DOC = 29;
    static final int TRASH = 30;
    static final int DANMAKU = 31;
    static final int COMMENT = 32;
    static final int VIDEO = 33;
    static final int MOON = 34;
    static final int TEXT = 35;
    static final int STATUS_BAR = 36;
    static final int NAV_BAR = 37;
    static final int GIFT = 38;
    static final int CODE = 39;
    static final int LIST = 40;
    static final int EYE_OFF = 41;
    static final int TAB = 42;
    static final int SEARCH = 43;
    static final int HEADPHONE = 44;
    static final int GAMEPAD = 45;

    private MistIcons() {
    }

    /** 在已经缩放到 24×24 坐标系的 Canvas 上画图标。stroke 单位为 24 网格单位。 */
    static void draw(Canvas cv, int type, int color, float stroke) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        p.setStrokeWidth(stroke);
        Path path = new Path();
        switch (type) {
            case HOME:
                path.moveTo(3.4f, 11.2f);
                path.lineTo(12f, 4.4f);
                path.lineTo(20.6f, 11.2f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(6.4f, 10.2f);
                path.lineTo(6.4f, 19.4f);
                path.lineTo(17.6f, 19.4f);
                path.lineTo(17.6f, 10.2f);
                cv.drawPath(path, p);
                break;

            case SLIDERS:
                cv.drawLine(4f, 6.8f, 20f, 6.8f, p);
                cv.drawLine(4f, 12f, 20f, 12f, p);
                cv.drawLine(4f, 17.2f, 20f, 17.2f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(9f, 6.8f, 1.9f, p);
                cv.drawCircle(15f, 12f, 1.9f, p);
                cv.drawCircle(7.4f, 17.2f, 1.9f, p);
                break;

            case GEAR:
                cv.drawCircle(12f, 12f, 6.2f, p);
                cv.drawCircle(12f, 12f, 2.2f, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI * 2 * i / 8 + Math.PI / 8;
                    float c = (float) Math.cos(a);
                    float s = (float) Math.sin(a);
                    cv.drawLine(12f + c * 6.5f, 12f + s * 6.5f,
                            12f + c * 9.0f, 12f + s * 9.0f, p);
                }
                break;

            case INFO:
                cv.drawCircle(12f, 12f, 8.4f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(12f, 7.8f, 1.15f, p);
                p.setStyle(Paint.Style.STROKE);
                cv.drawLine(12f, 10.8f, 12f, 16.2f, p);
                break;

            case REFRESH: {
                RectF arc = new RectF(4.6f, 4.6f, 19.4f, 19.4f);
                cv.drawArc(arc, 55, 275, false, p);
                path.moveTo(19.4f, 3.8f);
                path.lineTo(20.2f, 8.6f);
                path.lineTo(15.5f, 7.8f);
                cv.drawPath(path, p);
                break;
            }

            case LOG:
                path.moveTo(6.2f, 3.6f);
                path.lineTo(13.2f, 3.6f);
                path.lineTo(18f, 8.4f);
                path.lineTo(18f, 20.4f);
                path.lineTo(6.2f, 20.4f);
                path.close();
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(13f, 3.8f);
                path.lineTo(13f, 8.6f);
                path.lineTo(17.8f, 8.6f);
                cv.drawPath(path, p);
                cv.drawLine(8.8f, 12.6f, 15.2f, 12.6f, p);
                cv.drawLine(8.8f, 16f, 15.2f, 16f, p);
                break;

            case APPS:
                cv.drawRoundRect(new RectF(4.4f, 4.4f, 11.4f, 11.4f), 2f, 2f, p);
                cv.drawRoundRect(new RectF(12.6f, 4.4f, 19.6f, 11.4f), 2f, 2f, p);
                cv.drawRoundRect(new RectF(4.4f, 12.6f, 11.4f, 19.6f), 2f, 2f, p);
                cv.drawRoundRect(new RectF(12.6f, 12.6f, 19.6f, 19.6f), 2f, 2f, p);
                break;

            case BOOK:
                cv.drawRoundRect(new RectF(4.4f, 3.6f, 19.6f, 20.4f), 2f, 2f, p);
                cv.drawLine(12f, 3.8f, 12f, 20.2f, p);
                cv.drawLine(6.6f, 9f, 9.8f, 9f, p);
                cv.drawLine(6.6f, 13f, 9.8f, 13f, p);
                cv.drawLine(14.2f, 9f, 17.4f, 9f, p);
                cv.drawLine(14.2f, 13f, 17.4f, 13f, p);
                break;

            case RING_CHECK:
                cv.drawCircle(12f, 12f, 8.5f, p);
                path.moveTo(7.8f, 12.2f);
                path.lineTo(10.8f, 15.2f);
                path.lineTo(16.4f, 8.8f);
                cv.drawPath(path, p);
                break;

            case LINK:
                cv.drawRoundRect(new RectF(3.6f, 9.4f, 13f, 14.6f), 2.6f, 2.6f, p);
                cv.drawRoundRect(new RectF(11f, 9.4f, 20.4f, 14.6f), 2.6f, 2.6f, p);
                break;

            case HEART:
                path.moveTo(12f, 19.8f);
                path.cubicTo(6.8f, 15.4f, 4f, 12.6f, 4f, 9.4f);
                path.cubicTo(4f, 6.9f, 5.9f, 5f, 8.2f, 5f);
                path.cubicTo(9.9f, 5f, 11.3f, 5.9f, 12f, 7.3f);
                path.cubicTo(12.7f, 5.9f, 14.1f, 5f, 15.8f, 5f);
                path.cubicTo(18.1f, 5f, 20f, 6.9f, 20f, 9.4f);
                path.cubicTo(20f, 12.6f, 17.2f, 15.4f, 12f, 19.8f);
                path.close();
                cv.drawPath(path, p);
                break;

            case CLOCK:
                cv.drawCircle(12f, 12f, 8.5f, p);
                cv.drawLine(12f, 12f, 12f, 7.4f, p);
                cv.drawLine(12f, 12f, 15.2f, 13.6f, p);
                break;

            case CHECK:
                path.moveTo(6.2f, 12.4f);
                path.lineTo(10.2f, 16.4f);
                path.lineTo(17.8f, 8.0f);
                cv.drawPath(path, p);
                break;

            case PLUS:
                cv.drawLine(12f, 5.5f, 12f, 18.5f, p);
                cv.drawLine(5.5f, 12f, 18.5f, 12f, p);
                break;

            case MINUS:
                cv.drawLine(5.5f, 12f, 18.5f, 12f, p);
                break;

            case CHEVRON_RIGHT:
                path.moveTo(9.2f, 5.8f);
                path.lineTo(15.4f, 12f);
                path.lineTo(9.2f, 18.2f);
                cv.drawPath(path, p);
                break;

            case CLOSE:
                cv.drawLine(6.2f, 6.2f, 17.8f, 17.8f, p);
                cv.drawLine(17.8f, 6.2f, 6.2f, 17.8f, p);
                break;

            case CHEVRON_DOWN:
                path.moveTo(5.8f, 9.2f);
                path.lineTo(12f, 15.4f);
                path.lineTo(18.2f, 9.2f);
                cv.drawPath(path, p);
                break;

            case EYE:
                path.moveTo(2.8f, 12f);
                path.cubicTo(5.8f, 7.2f, 8.7f, 5.4f, 12f, 5.4f);
                path.cubicTo(15.3f, 5.4f, 18.2f, 7.2f, 21.2f, 12f);
                path.cubicTo(18.2f, 16.8f, 15.3f, 18.6f, 12f, 18.6f);
                path.cubicTo(8.7f, 18.6f, 5.8f, 16.8f, 2.8f, 12f);
                path.close();
                cv.drawPath(path, p);
                cv.drawCircle(12f, 12f, 2.6f, p);
                break;

            case LAYERS:
                path.moveTo(12f, 3.6f);
                path.lineTo(20.4f, 8f);
                path.lineTo(12f, 12.4f);
                path.lineTo(3.6f, 8f);
                path.close();
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(3.6f, 12.2f);
                path.lineTo(12f, 16.6f);
                path.lineTo(20.4f, 12.2f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(3.6f, 15.8f);
                path.lineTo(12f, 20.2f);
                path.lineTo(20.4f, 15.8f);
                cv.drawPath(path, p);
                break;

            case PLAY:
                path.moveTo(8.4f, 5.4f);
                path.lineTo(18.8f, 12f);
                path.lineTo(8.4f, 18.6f);
                path.close();
                cv.drawPath(path, p);
                break;

            case SPEED:
                cv.drawArc(new RectF(3.6f, 5.4f, 20.4f, 22.2f), 155f, 230f, false, p);
                cv.drawLine(12f, 14.6f, 16.2f, 9.6f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(12f, 14.6f, 1.6f, p);
                p.setStyle(Paint.Style.STROKE);
                break;

            case SHIELD:
                path.moveTo(12f, 3.2f);
                path.lineTo(19.2f, 6f);
                path.lineTo(19.2f, 11.8f);
                path.cubicTo(19.2f, 16.2f, 16.2f, 19.4f, 12f, 20.8f);
                path.cubicTo(7.8f, 19.4f, 4.8f, 16.2f, 4.8f, 11.8f);
                path.lineTo(4.8f, 6f);
                path.close();
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(9.2f, 12f);
                path.lineTo(11.2f, 14f);
                path.lineTo(15f, 10f);
                cv.drawPath(path, p);
                break;

            case GRID:
                p.setStyle(Paint.Style.FILL);
                for (int r = 0; r < 3; r++) {
                    for (int c = 0; c < 3; c++) {
                        cv.drawCircle(6.2f + c * 5.8f, 6.2f + r * 5.8f, 1.7f, p);
                    }
                }
                p.setStyle(Paint.Style.STROKE);
                break;

            case SIDEBAR:
                cv.drawRoundRect(new RectF(3.4f, 4.6f, 20.6f, 19.4f), 3f, 3f, p);
                cv.drawLine(14.6f, 5f, 14.6f, 19f, p);
                break;

            case MORE:
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(5.8f, 12f, 1.6f, p);
                cv.drawCircle(12f, 12f, 1.6f, p);
                cv.drawCircle(18.2f, 12f, 1.6f, p);
                p.setStyle(Paint.Style.STROKE);
                break;

            case HAND:
                cv.drawRoundRect(new RectF(10.2f, 3.4f, 13.8f, 12.6f), 1.8f, 1.8f, p);
                path.moveTo(6.4f, 11.6f);
                path.lineTo(6.4f, 14.8f);
                path.cubicTo(6.4f, 18f, 8.8f, 20.4f, 12f, 20.4f);
                path.cubicTo(15.2f, 20.4f, 17.4f, 18f, 17.4f, 14.8f);
                path.lineTo(17.4f, 11.4f);
                cv.drawPath(path, p);
                break;

            case EXPORT:
                cv.drawLine(12f, 15f, 12f, 4.4f, p);
                path.moveTo(8f, 8.2f);
                path.lineTo(12f, 4.2f);
                path.lineTo(16f, 8.2f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(5f, 13.4f);
                path.lineTo(5f, 19.6f);
                path.lineTo(19f, 19.6f);
                path.lineTo(19f, 13.4f);
                cv.drawPath(path, p);
                break;

            case IMPORT:
                cv.drawLine(12f, 4.4f, 12f, 15f, p);
                path.moveTo(8f, 11.2f);
                path.lineTo(12f, 15.2f);
                path.lineTo(16f, 11.2f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(5f, 13.4f);
                path.lineTo(5f, 19.6f);
                path.lineTo(19f, 19.6f);
                path.lineTo(19f, 13.4f);
                cv.drawPath(path, p);
                break;

            case DOC:
                cv.drawRoundRect(new RectF(5.4f, 3.6f, 18.6f, 20.4f), 2.2f, 2.2f, p);
                cv.drawLine(9f, 8.6f, 15f, 8.6f, p);
                cv.drawLine(9f, 12.2f, 15f, 12.2f, p);
                cv.drawLine(9f, 15.8f, 13f, 15.8f, p);
                break;

            case TRASH:
                cv.drawLine(4.6f, 6.6f, 19.4f, 6.6f, p);
                path.moveTo(9.4f, 6.6f);
                path.lineTo(9.4f, 4.8f);
                path.lineTo(14.6f, 4.8f);
                path.lineTo(14.6f, 6.6f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(6.6f, 6.6f);
                path.lineTo(7.5f, 19.6f);
                path.lineTo(16.5f, 19.6f);
                path.lineTo(17.4f, 6.6f);
                cv.drawPath(path, p);
                cv.drawLine(10.2f, 10.4f, 10.6f, 16.4f, p);
                cv.drawLine(13.8f, 10.4f, 13.4f, 16.4f, p);
                break;

            case DANMAKU:
                cv.drawRoundRect(new RectF(3.6f, 5f, 20.4f, 16.6f), 3.2f, 3.2f, p);
                path.moveTo(8.4f, 16.6f);
                path.lineTo(8.4f, 20.2f);
                path.lineTo(12.4f, 16.6f);
                cv.drawPath(path, p);
                cv.drawLine(7.6f, 9.4f, 16.4f, 9.4f, p);
                cv.drawLine(7.6f, 12.8f, 14f, 12.8f, p);
                break;

            case COMMENT:
                cv.drawRoundRect(new RectF(4f, 5.2f, 20f, 17f), 3.6f, 3.6f, p);
                path.moveTo(9f, 17f);
                path.lineTo(9f, 20.4f);
                path.lineTo(13f, 17f);
                cv.drawPath(path, p);
                break;

            case VIDEO:
                cv.drawRoundRect(new RectF(3.4f, 5.4f, 20.6f, 18.6f), 3f, 3f, p);
                path.moveTo(10.2f, 9.2f);
                path.lineTo(15.4f, 12f);
                path.lineTo(10.2f, 14.8f);
                path.close();
                cv.drawPath(path, p);
                break;

            case MOON:
                path.moveTo(20.2f, 14.4f);
                path.cubicTo(19f, 18.4f, 15.4f, 21f, 11.4f, 20.6f);
                path.cubicTo(6.8f, 20.2f, 3.4f, 16.2f, 3.8f, 11.6f);
                path.cubicTo(4.1f, 8.2f, 6.4f, 5.2f, 9.6f, 4.1f);
                path.cubicTo(7.4f, 8.4f, 8.4f, 13.2f, 12.2f, 15.8f);
                path.cubicTo(14.6f, 17.4f, 17.4f, 17.6f, 20.2f, 14.4f);
                path.close();
                cv.drawPath(path, p);
                break;

            case TEXT:
                cv.drawLine(5.2f, 6.4f, 18.8f, 6.4f, p);
                cv.drawLine(12f, 6.4f, 12f, 18.6f, p);
                cv.drawLine(9f, 18.6f, 15f, 18.6f, p);
                break;

            case STATUS_BAR:
                cv.drawRoundRect(new RectF(3f, 4.2f, 21f, 19.8f), 3f, 3f, p);
                cv.drawLine(3.2f, 8.6f, 20.8f, 8.6f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(6.4f, 6.4f, 0.9f, p);
                cv.drawCircle(9f, 6.4f, 0.9f, p);
                p.setStyle(Paint.Style.STROKE);
                break;

            case NAV_BAR:
                cv.drawRoundRect(new RectF(3f, 4.2f, 21f, 19.8f), 3f, 3f, p);
                cv.drawLine(3.2f, 15.8f, 20.8f, 15.8f, p);
                p.setStrokeWidth(stroke * 1.4f);
                cv.drawLine(10.2f, 17.8f, 13.8f, 17.8f, p);
                p.setStrokeWidth(stroke);
                break;

            case GIFT:
                cv.drawRoundRect(new RectF(4f, 8.6f, 20f, 20f), 1.6f, 1.6f, p);
                cv.drawRoundRect(new RectF(3.2f, 5.4f, 20.8f, 8.6f), 1.4f, 1.4f, p);
                cv.drawLine(12f, 5.6f, 12f, 19.8f, p);
                path.moveTo(12f, 5.4f);
                path.cubicTo(10.6f, 2.8f, 6.8f, 3.2f, 7.8f, 5.4f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(12f, 5.4f);
                path.cubicTo(13.4f, 2.8f, 17.2f, 3.2f, 16.2f, 5.4f);
                cv.drawPath(path, p);
                break;

            case CODE:
                path.moveTo(8.4f, 7.6f);
                path.lineTo(3.8f, 12f);
                path.lineTo(8.4f, 16.4f);
                cv.drawPath(path, p);
                path.reset();
                path.moveTo(15.6f, 7.6f);
                path.lineTo(20.2f, 12f);
                path.lineTo(15.6f, 16.4f);
                cv.drawPath(path, p);
                cv.drawLine(13.6f, 5.4f, 10.4f, 18.6f, p);
                break;

            case LIST:
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(5.4f, 7f, 1.3f, p);
                cv.drawCircle(5.4f, 12f, 1.3f, p);
                cv.drawCircle(5.4f, 17f, 1.3f, p);
                p.setStyle(Paint.Style.STROKE);
                cv.drawLine(9f, 7f, 19.4f, 7f, p);
                cv.drawLine(9f, 12f, 19.4f, 12f, p);
                cv.drawLine(9f, 17f, 19.4f, 17f, p);
                break;

            case EYE_OFF:
                path.moveTo(2.8f, 12f);
                path.cubicTo(5.8f, 7.2f, 8.7f, 5.4f, 12f, 5.4f);
                path.cubicTo(15.3f, 5.4f, 18.2f, 7.2f, 21.2f, 12f);
                path.cubicTo(18.2f, 16.8f, 15.3f, 18.6f, 12f, 18.6f);
                path.cubicTo(8.7f, 18.6f, 5.8f, 16.8f, 2.8f, 12f);
                path.close();
                cv.drawPath(path, p);
                cv.drawCircle(12f, 12f, 2.6f, p);
                cv.drawLine(4.6f, 4.6f, 19.4f, 19.4f, p);
                break;

            case TAB:
                cv.drawRoundRect(new RectF(3.4f, 4.4f, 20.6f, 19.6f), 2.6f, 2.6f, p);
                cv.drawLine(3.6f, 14.6f, 20.4f, 14.6f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(8f, 17.1f, 1f, p);
                cv.drawCircle(12f, 17.1f, 1f, p);
                cv.drawCircle(16f, 17.1f, 1f, p);
                p.setStyle(Paint.Style.STROKE);
                break;

            case SEARCH:
                cv.drawCircle(10.6f, 10.6f, 5.6f, p);
                cv.drawLine(14.8f, 14.8f, 19.6f, 19.6f, p);
                break;

            case HEADPHONE:
                cv.drawArc(new RectF(4f, 4.6f, 20f, 20.6f), 180f, 180f, false, p);
                cv.drawRoundRect(new RectF(3.6f, 12.4f, 7.6f, 19f), 2f, 2f, p);
                cv.drawRoundRect(new RectF(16.4f, 12.4f, 20.4f, 19f), 2f, 2f, p);
                break;

            case GAMEPAD:
                cv.drawRoundRect(new RectF(3.2f, 7.2f, 20.8f, 16.8f), 4.6f, 4.6f, p);
                cv.drawLine(7.6f, 10.6f, 7.6f, 13.8f, p);
                cv.drawLine(6f, 12.2f, 9.2f, 12.2f, p);
                p.setStyle(Paint.Style.FILL);
                cv.drawCircle(15.6f, 11.2f, 1.05f, p);
                cv.drawCircle(17.6f, 13.2f, 1.05f, p);
                p.setStyle(Paint.Style.STROKE);
                break;

            default:
                cv.drawCircle(12f, 12f, 8f, p);
                break;
        }
    }

    /** 生成一个按 dp 定尺寸的图标 View（自动缩放到 24 网格）。 */
    static View view(Context c, final int type, final int color, final int sizeDp) {
        return new View(c) {
            @Override
            protected void onMeasure(int wSpec, int hSpec) {
                int s = Theme.dp(getContext(), sizeDp);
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
                MistIcons.draw(cv, type, color, 1.75f);
                cv.restore();
            }
        };
    }

    /** 生成指定像素尺寸的透明底图标 Bitmap（供宿主 Compose Painter 使用）。 */
    static Bitmap bitmap(int type, int sizePx, int color) {
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        float u = sizePx / 24f;
        cv.scale(u, u);
        draw(cv, type, color, 1.75f);
        return bmp;
    }
}

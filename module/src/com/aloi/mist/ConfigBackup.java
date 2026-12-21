package com.aloi.mist;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Xml;
import android.widget.Toast;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 模块配置的导出 / 导入（在宿主内面板里使用，走系统文件选择器 SAF，不需要 root）。
 *
 * <p>每个宿主的模块配置都保存在它自己的 SharedPreferences 里
 * （{@code rg_tools_cfg}）。国内版和 Google Play 版用的是同一套配置键，
 * 所以把国内版配置导出成 XML 文件，再到 Play 版里导入即可原样搬过去。
 *
 * <p>为什么走 SAF（{@code ACTION_CREATE_DOCUMENT} / {@code ACTION_OPEN_DOCUMENT}）：
 * Android 11+ 分区存储下宿主进程没有「所有文件访问」权限，无法直接读写公共目录；
 * 让用户通过系统文件选择器挑一个文件是唯一不需要 root、也不依赖包可见性的官方通道。
 * 文件选择结果由 {@link RGModule} 里 hook 的 {@code Activity.onActivityResult} 转交过来。
 *
 * <p>导入采用「解析后逐项写回 SharedPreferences」而不是直接覆盖 XML 文件：
 * 宿主进程里 SharedPreferences 有内存缓存，直接改文件会被缓存盖掉或读不到；
 * 解析后 {@code clear + put + commit} 能同时更新内存与磁盘。
 */
final class ConfigBackup {

    /** 导出用的请求码（< 0x10000，避免被 FragmentActivity 当成 fragment requestCode 分发）。 */
    private static final int REQ_EXPORT = 0x4D49;
    private static final int REQ_IMPORT = 0x4D4A;

    /** 导入文件大小上限（正常配置只有几 KB，防止误选大文件卡主线程）。 */
    private static final int MAX_XML_BYTES = 1024 * 1024;

    private static volatile boolean sExportPending;
    private static volatile boolean sImportPending;
    private static volatile String sPendingExportXml;

    private ConfigBackup() {
    }

    /** 弹出系统「保存到」界面，导出当前模块配置为 XML。 */
    static void exportConfig(Activity a) {
        if (a == null) {
            return;
        }
        try {
            SharedPreferences sp = Config.prefs(a);
            Map<String, ?> all = sp.getAll();
            if (all == null || all.isEmpty()) {
                toast(a, "当前没有自定义配置（全部为默认值），无需导出");
                return;
            }
            sPendingExportXml = buildXml(all);
            sExportPending = true;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/xml");
            i.putExtra(Intent.EXTRA_TITLE, suggestName(a));
            a.startActivityForResult(i, REQ_EXPORT);
        } catch (Throwable t) {
            sExportPending = false;
            sPendingExportXml = null;
            UiController.logFile("config: export start failed " + t);
            toast(a, "导出失败：" + t.getMessage());
        }
    }

    /** 弹出系统文件选择器，从导出的 XML 恢复配置。 */
    static void importConfig(Activity a) {
        if (a == null) {
            return;
        }
        try {
            sImportPending = true;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            a.startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable t) {
            sImportPending = false;
            UiController.logFile("config: import start failed " + t);
            toast(a, "无法打开文件选择器：" + t.getMessage());
        }
    }

    /**
     * 由 {@link RGModule} 的 {@code Activity.onActivityResult} 钩子调用。
     *
     * @return true 表示这是本模块的请求，已消费（调用方不要再把结果交给宿主）
     */
    static boolean handleResult(Activity a, int req, int res, Intent data) {
        if (req == REQ_EXPORT && sExportPending) {
            sExportPending = false;
            handleExportResult(a, res, data);
            return true;
        }
        if (req == REQ_IMPORT && sImportPending) {
            sImportPending = false;
            handleImportResult(a, res, data);
            return true;
        }
        return false;
    }

    private static void handleExportResult(Activity a, int res, Intent data) {
        String xml = sPendingExportXml;
        sPendingExportXml = null;
        if (a == null || res != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;   // 用户取消
        }
        if (xml == null) {
            toast(a, "导出内容已失效，请重试");
            return;
        }
        OutputStream os = null;
        try {
            Uri uri = data.getData();
            os = a.getContentResolver().openOutputStream(uri);
            if (os == null) {
                toast(a, "导出失败：无法写入所选文件");
                return;
            }
            os.write(xml.getBytes("UTF-8"));
            os.flush();
            UiController.logFile("config: exported " + xml.length() + " chars");
            toast(a, "已导出配置，可到 Play 版 / 国内版里点「导入配置」选择该文件");
        } catch (Throwable t) {
            UiController.logFile("config: export write failed " + t);
            toast(a, "导出失败：" + t.getMessage());
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void handleImportResult(final Activity a, int res, Intent data) {
        if (a == null || res != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;   // 用户取消
        }
        try {
            Uri uri = data.getData();
            InputStream in = a.getContentResolver().openInputStream(uri);
            if (in == null) {
                toast(a, "导入失败：无法读取所选文件");
                return;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > MAX_XML_BYTES) {
                        toast(a, "导入失败：文件过大（不是隐雾配置文件？）");
                        return;
                    }
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            String xml = new String(bos.toByteArray(), "UTF-8");
            final Map<String, Object> parsed;
            try {
                parsed = parseXml(xml);
            } catch (Throwable t) {
                UiController.logFile("config: parse failed " + t);
                toast(a, "导入失败：不是有效的隐雾配置文件");
                return;
            }
            if (parsed.isEmpty()) {
                toast(a, "导入失败：文件里没有任何配置项");
                return;
            }
            new AlertDialog.Builder(a)
                    .setTitle("导入配置")
                    .setMessage("将用该文件覆盖当前全部模块配置（共 " + parsed.size()
                            + " 项），重启应用后生效。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("导入", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dlg, int which) {
                            int applied = apply(a, parsed);
                            if (applied >= 0) {
                                UiController.logFile("config: imported " + applied + " keys");
                                toast(a, "已导入 " + applied + " 项配置，请重启应用使全部设置生效");
                            } else {
                                toast(a, "导入失败：写入配置时出错");
                            }
                        }
                    })
                    .show();
        } catch (Throwable t) {
            UiController.logFile("config: import read failed " + t);
            toast(a, "导入失败：" + t.getMessage());
        }
    }

    /** 按 SharedPreferences 的 XML 格式生成导出内容（键按字典序，结果稳定）。 */
    private static String buildXml(Map<String, ?> all) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n");
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            sorted.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, Object> e : sorted.entrySet()) {
            String name = escapeAttr(e.getKey());
            Object v = e.getValue();
            if (v instanceof Boolean) {
                sb.append("    <boolean name=\"").append(name).append("\" value=\"")
                        .append(((Boolean) v) ? "true" : "false").append("\" />\n");
            } else if (v instanceof Integer) {
                sb.append("    <int name=\"").append(name).append("\" value=\"")
                        .append(v).append("\" />\n");
            } else if (v instanceof Long) {
                sb.append("    <long name=\"").append(name).append("\" value=\"")
                        .append(v).append("\" />\n");
            } else if (v instanceof Float) {
                sb.append("    <float name=\"").append(name).append("\" value=\"")
                        .append(v).append("\" />\n");
            } else if (v instanceof String) {
                sb.append("    <string name=\"").append(name).append("\">")
                        .append(escapeText((String) v)).append("</string>\n");
            } else if (v instanceof Set) {
                sb.append("    <set name=\"").append(name).append("\">\n");
                for (Object o : (Set<?>) v) {
                    sb.append("        <string>").append(escapeText(String.valueOf(o)))
                            .append("</string>\n");
                }
                sb.append("    </set>\n");
            }
        }
        sb.append("</map>\n");
        return sb.toString();
    }

    /** 解析 SharedPreferences 格式 XML；失败抛异常。 */
    private static Map<String, Object> parseXml(String xml) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(new StringReader(xml));
        Map<String, Object> out = new LinkedHashMap<>();
        boolean sawMap = false;
        String setKey = null;
        HashSet<String> setValues = null;
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("map".equals(tag)) {
                    sawMap = true;
                } else if ("set".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    if (name == null) {
                        throw new IllegalArgumentException("set without name");
                    }
                    setKey = name;
                    setValues = new HashSet<>();
                } else if ("string".equals(tag) && setValues != null) {
                    String s = p.nextText();
                    setValues.add(s == null ? "" : s);
                } else if ("boolean".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    String val = p.getAttributeValue(null, "value");
                    if (name != null) {
                        out.put(name, "true".equalsIgnoreCase(val));
                    }
                } else if ("int".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    String val = p.getAttributeValue(null, "value");
                    if (name != null) {
                        out.put(name, Integer.parseInt(val.trim()));
                    }
                } else if ("long".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    String val = p.getAttributeValue(null, "value");
                    if (name != null) {
                        out.put(name, Long.parseLong(val.trim()));
                    }
                } else if ("float".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    String val = p.getAttributeValue(null, "value");
                    if (name != null) {
                        out.put(name, Float.parseFloat(val.trim()));
                    }
                } else if ("string".equals(tag)) {
                    String name = p.getAttributeValue(null, "name");
                    String s = p.nextText();
                    if (name != null) {
                        out.put(name, s == null ? "" : s);
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                if ("set".equals(p.getName()) && setValues != null) {
                    out.put(setKey, setValues);
                    setKey = null;
                    setValues = null;
                }
            }
            ev = p.next();
        }
        if (!sawMap) {
            throw new IllegalArgumentException("no <map>");
        }
        return out;
    }

    /** 把解析出的配置写回当前宿主（清空旧键 → 写入新键 → commit），并清掉编辑草稿状态。 */
    @SuppressWarnings("unchecked")
    private static int apply(Activity a, Map<String, Object> data) {
        try {
            SharedPreferences.Editor ed = Config.prefs(a).edit();
            ed.clear();
            for (Map.Entry<String, Object> e : data.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Boolean) {
                    ed.putBoolean(e.getKey(), (Boolean) v);
                } else if (v instanceof Integer) {
                    ed.putInt(e.getKey(), (Integer) v);
                } else if (v instanceof Long) {
                    ed.putLong(e.getKey(), (Long) v);
                } else if (v instanceof Float) {
                    ed.putFloat(e.getKey(), (Float) v);
                } else if (v instanceof String) {
                    ed.putString(e.getKey(), (String) v);
                } else if (v instanceof Set) {
                    ed.putStringSet(e.getKey(), (Set<String>) v);
                }
            }
            if (!ed.commit()) {
                return -1;
            }
            // 清掉编辑模式草稿：否则下次启动 EditGuard.recover 会用旧快照把导入的配置盖回去
            a.getSharedPreferences("rg_confirm_state", Context.MODE_PRIVATE)
                    .edit().clear().commit();
            return data.size();
        } catch (Throwable t) {
            UiController.logFile("config: apply failed " + t);
            return -1;
        }
    }

    private static String suggestName(Activity a) {
        String pkg = a.getPackageName();
        String fam = Hosts.isFanqie(pkg) ? "番茄" : "红果";
        String ver = pkg != null && pkg.endsWith(".oversea.gp") ? "-Play" : "-国内";
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        return "隐雾配置-" + fam + ver + "-" + ts + ".xml";
    }

    private static String escapeAttr(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeText(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void toast(Activity a, String msg) {
        try {
            Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }
}

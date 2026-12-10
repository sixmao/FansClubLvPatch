package com.sixmao.fansclublv;

import android.app.Application;
import android.app.Instrumentation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * v11 (versionCode 11 / 1.11)
 *
 * v10 日志实证：ImageModel.getUri / UserBadge.Rr / Lr 全部 hook ok，但
 *   ImageModel.getUri 零调用，页面仍不变。
 *
 * 关键突破（主人指点）：页面是 Lynx 渲染，不走 Java 图片模型！
 *   实证：/data/data/.../offlineX/5fb33.../starfans_lynx_douyin/
 *          7717208121688522778/res/pages/starfans_user/template.js
 *         里 110 处 badge，其中 group_badge_url 5 次：
 *           (f.group_badge_url) ? eI(hI,null,[f.group_badge_url, ...]) : null
 *   => 灯牌图 URL 是服务端数据字段 f.group_badge_url，由 Lynx 直接渲染。
 *
 * v11 方案：在 Lynx 数据层拦截
 *   1) TemplateData.fromString(String)   —— before 改 args[0] 的 JSON 字符串（主力）
 *   2) TemplateData.fromMap(Map)         —— 递归改 Map 里的 badge url
 *   3) 保留 Rr()/Lr()/getUri() 三层（对其它页面仍有效）
 *
 * 纯字符串/Map 值替換，不碰任何业务对象，零副作用。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";
    private static final int TARGET_LEVEL = 12;

    private static final String CLS_USERBADGE =
            "com.bytedance.android.live.base.model.user.FansClubData$UserBadge";
    private static final String CLS_IMAGEMODEL =
            "com.bytedance.android.live.base.model.ImageModel";
    private static final String CLS_TEMPLATEDATA = "com.lynx.tasm.TemplateData";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    /** JSON 里的 URL 字符串（宽松匹配 badge 到 .png/引号） */
    private static final Pattern P_JSON_BADGE = Pattern.compile(
            "((?:https?:)?\\\\?/\\\\?/[^\"\\\\s]{0,200}?badge[^\"\\\\s]{0,60}?)_(\\d{1,2})((?:_xmp)?\\.png)");

    private static volatile boolean sInstalled = false;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        log("v11 loaded, process=" + lpparam.processName + " (defer install)");

        final ClassLoader cl = lpparam.classLoader;
        try {
            XposedHelpers.findAndHookMethod(Instrumentation.class,
                    "callApplicationOnCreate", Application.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (sInstalled) return;
                                sInstalled = true;
                                log("v11 onCreate done, installing hooks");
                                installHooks(cl);
                            } catch (Throwable t) {
                                log("v11 install err: " + t);
                            }
                        }
                    });
            log("v11 defer hook ok");
        } catch (Throwable t) {
            log("v11 defer hook FAIL: " + t);
        }
    }

    private void installHooks(ClassLoader cl) {
        hookTemplateDataFromString(cl);
        hookTemplateDataFromMap(cl);
        hookImageModelGetUri(cl);
        hookRr(cl);
        hookLr(cl);
    }

    // ============ 主力 1：TemplateData.fromString(String) ============
    private void hookTemplateDataFromString(ClassLoader cl) {
        try {
            Class<?> td = XposedHelpers.findClass(CLS_TEMPLATEDATA, cl);
            XposedHelpers.findAndHookMethod(td, "fromString", String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object a0 = param.args[0];
                                if (!(a0 instanceof String)) return;
                                String json = (String) a0;
                                if (!json.contains("badge")) return;
                                String neu = patchJson(json);
                                if (neu != null && !neu.equals(json)) {
                                    param.args[0] = neu;
                                    log("fromString PATCHED json " + json.length() + " -> " + neu.length());
                                }
                            } catch (Throwable t) {
                                log("fromString inner err: " + t);
                            }
                        }
                    });
            log("v11 hook fromString ok");
        } catch (Throwable t) {
            log("v11 hook fromString FAIL: " + t);
        }
    }

    // ============ 主力 2：TemplateData.fromMap(Map) ============
    private void hookTemplateDataFromMap(ClassLoader cl) {
        try {
            Class<?> td = XposedHelpers.findClass(CLS_TEMPLATEDATA, cl);
            XposedHelpers.findAndHookMethod(td, "fromMap", Map.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object a0 = param.args[0];
                                if (!(a0 instanceof Map)) return;
                                int n = walkMap((Map<?, ?>) a0, 0);
                                if (n > 0) log("fromMap PATCHED=" + n);
                            } catch (Throwable t) {
                                log("fromMap inner err: " + t);
                            }
                        }
                    });
            log("v11 hook fromMap ok");
        } catch (Throwable t) {
            log("v11 hook fromMap FAIL: " + t);
        }
    }

    @SuppressWarnings("unchecked")
    private int walkMap(Map<?, ?> m, int depth) {
        if (m == null || depth > 8) return 0;
        int n = 0;
        try {
            for (Map.Entry e : m.entrySet()) {
                Object k = e.getKey();
                Object v = e.getValue();
                if (v instanceof String) {
                    String s = (String) v;
                    if (s.contains("badge")) {
                        String ns = to12(s);
                        if (ns != null && !ns.equals(s)) {
                            try {
                                e.setValue(ns);
                                n++;
                                if (sVerbose < 40) {
                                    sVerbose++;
                                    log("fromMap key=" + k + " " + shortU(s) + " -> " + shortU(ns));
                                }
                            } catch (Throwable ignored) { }
                        }
                    }
                } else if (v instanceof Map) {
                    n += walkMap((Map<?, ?>) v, depth + 1);
                } else if (v instanceof List) {
                    n += walkList((List<?>) v, depth + 1);
                }
            }
        } catch (Throwable ignored) { }
        return n;
    }

    @SuppressWarnings("unchecked")
    private int walkList(List<?> l, int depth) {
        if (l == null || depth > 8) return 0;
        int n = 0;
        try {
            for (Object o : l) {
                if (o instanceof Map) n += walkMap((Map<?, ?>) o, depth + 1);
                else if (o instanceof List) n += walkList((List<?>) o, depth + 1);
            }
        } catch (Throwable ignored) { }
        return n;
    }

    /** JSON 字符串里的 badge url 级别替換 */
    private String patchJson(String json) {
        try {
            Matcher m = P_JSON_BADGE.matcher(json);
            StringBuffer sb = new StringBuffer();
            boolean hit = false;
            while (m.find()) {
                int old;
                try { old = Integer.parseInt(m.group(2)); } catch (Throwable t) { continue; }
                if (old == TARGET_LEVEL) continue;
                String rep;
                if (old < 0 || old > 20) {
                    rep = m.group(0);
                } else {
                    rep = m.group(1) + "_" + TARGET_LEVEL + m.group(3);
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
                hit = true;
            }
            if (!hit) return null;
            m.appendTail(sb);
            return sb.toString();
        } catch (Throwable t) {
            log("patchJson err: " + t);
            return null;
        }
    }

    // ============ 保留：ImageModel.getUri ============
    private void hookImageModelGetUri(ClassLoader cl) {
        try {
            Class<?> im = XposedHelpers.findClass(CLS_IMAGEMODEL, cl);
            XposedHelpers.findAndHookMethod(im, "getUri", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String uri = (String) r;
                        String n = to12(uri);
                        if (n != null && !n.equals(uri)) {
                            param.setResult(n);
                            if (sVerbose < 40) {
                                sVerbose++;
                                log("getUri " + shortU(uri) + " -> " + shortU(n));
                            }
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v11 hook ImageModel.getUri ok");
        } catch (Throwable t) {
            log("v11 hook getUri FAIL: " + t);
        }
    }

    // ============ 保留：UserBadge.Rr ============
    private void hookRr(ClassLoader cl) {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, cl);
            XposedHelpers.findAndHookMethod(badge, "Rr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object model = param.getResult();
                        if (model == null) return;
                        force12(model);
                    } catch (Throwable ignored) { }
                }
            });
            log("v11 hook Rr ok");
        } catch (Throwable t) {
            log("v11 hook Rr FAIL: " + t);
        }
    }

    // ============ 保留：UserBadge.Lr ============
    private void hookLr(ClassLoader cl) {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, cl);
            XposedHelpers.findAndHookMethod(badge, "Lr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof Map)) return;
                        Map<?, ?> mp = (Map<?, ?>) r;
                        if (mp.isEmpty()) return;
                        for (Object v : mp.values()) {
                            if (v != null) force12(v);
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v11 hook Lr ok");
        } catch (Throwable t) {
            log("v11 hook Lr FAIL: " + t);
        }
    }

    // ==================== 共用工具 ====================
    private boolean force12(Object model) {
        if (model == null) return false;
        String uri = readUri(model);
        if (uri != null) {
            String lv12 = to12(uri);
            if (lv12 != null && !lv12.equals(uri)) writeUri(model, lv12);
        }
        rewriteUrls(model);
        String after = readUri(model);
        return after != null && after.contains("_" + TARGET_LEVEL);
    }

    private String readUri(Object model) {
        try {
            Object r = XposedHelpers.callMethod(model, "getUri");
            return r instanceof String ? (String) r : null;
        } catch (Throwable t) { return null; }
    }

    private void writeUri(Object model, String uri) {
        try {
            XposedHelpers.callMethod(model, "setUri", uri);
            if (uri.equals(readUri(model))) return;
        } catch (Throwable ignored) { }
        Class<?> c = model.getClass();
        for (Method m : c.getMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != String.class) continue;
            String nm = m.getName();
            if (!(nm.startsWith("set") || nm.equals("x6") || nm.equals("bQ"))) continue;
            try {
                m.invoke(model, uri);
                if (uri.equals(readUri(model))) return;
            } catch (Throwable ignored) { }
        }
    }

    private void rewriteUrls(Object model) {
        try {
            Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
            if (!(urlsObj instanceof List)) return;
            List<?> src = (List<?>) urlsObj;
            if (src.isEmpty()) return;
            List<String> neu = new ArrayList<>();
            boolean changed = false;
            for (Object u : src) {
                if (u instanceof String) {
                    String nu = to12((String) u);
                    if (nu != null && !nu.equals(u)) { neu.add(nu); changed = true; }
                    else neu.add((String) u);
                }
            }
            if (changed) XposedHelpers.callMethod(model, "x6", neu);
        } catch (Throwable ignored) { }
    }

    private String to12(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        if (!uri.contains("badge")) return null;
        if (!(uri.contains("fansclub") || uri.contains("webcast"))) return null;
        int dot = uri.lastIndexOf('.');
        String head, ext = "", tail = "";
        if (dot >= 0) {
            head = uri.substring(0, dot);
            String rest = uri.substring(dot);
            int q = rest.indexOf('?');
            if (q >= 0) { ext = rest.substring(0, q); tail = rest.substring(q); }
            else ext = rest;
        } else head = uri;
        Matcher m = P_LV.matcher(head);
        if (!m.matches()) return null;
        int old;
        try { old = Integer.parseInt(m.group(2)); } catch (Throwable t) { return null; }
        if (old < 0 || old > 20) return null;
        return m.group(1) + "_" + TARGET_LEVEL + m.group(3) + ext + tail;
    }

    private static String shortU(String u) {
        if (u == null) return "null";
        int i = u.lastIndexOf('/');
        return i >= 0 ? u.substring(i + 1) : u;
    }

    private static void log(String s) {
        try { XposedBridge.log(TAG + ": " + s); } catch (Throwable ignored) { }
    }
}

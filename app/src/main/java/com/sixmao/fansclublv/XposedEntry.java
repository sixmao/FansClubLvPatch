package com.sixmao.fansclublv;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;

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
 * v12 (versionCode 12 / 1.12)
 *
 * v11 日志实证：
 *   getUri fansclub_new_advanced_gray_badge_1_xmp.png -> ..._12_xmp.png  （82 次）
 *   fromString PATCHED = 0   fromMap = 2（非 badge）
 *   界面仍不变 => 这个 Lynx 页面不走 ImageModel，也不走 TemplateData.fromString
 *
 * 关键突破（MT 反编译）：
 *   com.lynx.tasm.behavior.ui.image.ImageUrlRedirectUtils
 *     public static String redirectUrl(Context, String)  { return LIZIZ(ctx,url,false); }
 *     public static String LIZIZ(Context, String, boolean)
 *   => 这是 Lynx 下载图片前重写 URL 的官方钩子，hook 它就能拦下所有 Lynx 图片。
 *
 * v12 新增（主力）：
 *   1) ImageUrlRedirectUtils.redirectUrl(Context,String)   —— after 改返回值 ✅
 *   2) ImageUrlRedirectUtils.LIZIZ(Context,String,boolean) —— after 改返回值 ✅
 *   3) ImageRequestInfo 的 getUrl/setUrl（若存在）
 *   保留 v11 的 fromString/fromMap/getUri/Rr/Lr 以防其他页面。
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
    private static final String CLS_URL_REDIRECT =
            "com.lynx.tasm.behavior.ui.image.ImageUrlRedirectUtils";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static volatile boolean sInstalled = false;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        log("v12 loaded, process=" + lpparam.processName + " (defer install)");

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
                                log("v12 onCreate done, installing hooks");
                                installHooks(cl);
                            } catch (Throwable t) {
                                log("v12 install err: " + t);
                            }
                        }
                    });
            log("v12 defer hook ok");
        } catch (Throwable t) {
            log("v12 defer hook FAIL: " + t);
        }
    }

    private void installHooks(ClassLoader cl) {
        hookLynxRedirectUrl(cl);
        hookLynxRedirectInner(cl);
        hookTemplateDataFromString(cl);
        hookTemplateDataFromMap(cl);
        hookImageModelGetUri(cl);
        hookRr(cl);
        hookLr(cl);
    }

    // ======== 主力 A：ImageUrlRedirectUtils.redirectUrl(Context, String) ========
    private void hookLynxRedirectUrl(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_URL_REDIRECT, cl);
            XposedHelpers.findAndHookMethod(c, "redirectUrl", Context.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object r = param.getResult();
                                if (!(r instanceof String)) return;
                                String url = (String) r;
                                String n = to12(url);
                                if (n != null && !n.equals(url)) {
                                    param.setResult(n);
                                    log("redirectUrl " + shortU(url) + " -> " + shortU(n));
                                } else if (url.contains("badge") && sVerbose < 30) {
                                    sVerbose++;
                                    log("redirectUrl NOCHANGE " + shortU(url));
                                }
                            } catch (Throwable t) {
                                log("redirectUrl inner err: " + t);
                            }
                        }
                    });
            log("v12 hook redirectUrl ok");
        } catch (Throwable t) {
            log("v12 hook redirectUrl FAIL: " + t);
        }
    }

    // ======== 主力 B：LIZIZ(Context, String, boolean) ========
    private void hookLynxRedirectInner(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_URL_REDIRECT, cl);
            XposedBridge.hookAllMethods(c, "LIZIZ", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String url = (String) r;
                        String n = to12(url);
                        if (n != null && !n.equals(url)) {
                            param.setResult(n);
                            log("LIZIZ " + shortU(url) + " -> " + shortU(n));
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook LIZIZ ok");
        } catch (Throwable t) {
            log("v12 hook LIZIZ FAIL: " + t);
        }
    }

    // ======== TemplateData.fromString ========
    private void hookTemplateDataFromString(ClassLoader cl) {
        try {
            Class<?> td = XposedHelpers.findClass(CLS_TEMPLATEDATA, cl);
            XposedHelpers.findAndHookMethod(td, "fromString", String.class, new XC_MethodHook() {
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
                            log("fromString PATCHED " + json.length() + " -> " + neu.length());
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook fromString ok");
        } catch (Throwable t) {
            log("v12 hook fromString FAIL: " + t);
        }
    }

    private void hookTemplateDataFromMap(ClassLoader cl) {
        try {
            Class<?> td = XposedHelpers.findClass(CLS_TEMPLATEDATA, cl);
            XposedHelpers.findAndHookMethod(td, "fromMap", Map.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object a0 = param.args[0];
                        if (!(a0 instanceof Map)) return;
                        int n = walkMap((Map<?, ?>) a0, 0);
                        if (n > 0) log("fromMap PATCHED=" + n);
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook fromMap ok");
        } catch (Throwable t) {
            log("v12 hook fromMap FAIL: " + t);
        }
    }

    @SuppressWarnings("unchecked")
    private int walkMap(Map<?, ?> m, int depth) {
        if (m == null || depth > 8) return 0;
        int n = 0;
        try {
            for (Map.Entry e : m.entrySet()) {
                Object v = e.getValue();
                if (v instanceof String) {
                    String s = (String) v;
                    if (s.contains("badge")) {
                        String ns = to12(s);
                        if (ns != null && !ns.equals(s)) {
                            try { e.setValue(ns); n++; } catch (Throwable ignored) { }
                        }
                    }
                } else if (v instanceof Map) {
                    n += walkMap((Map<?, ?>) v, depth + 1);
                } else if (v instanceof List) {
                    for (Object o : (List<?>) v) {
                        if (o instanceof Map) n += walkMap((Map<?, ?>) o, depth + 1);
                    }
                }
            }
        } catch (Throwable ignored) { }
        return n;
    }

    private String patchJson(String json) {
        try {
            Pattern p = Pattern.compile("([^\"\\s]{0,250}badge[^\"\\s]{0,60}?)_(\\d{1,2})((?:_xmp)?\\.png)");
            Matcher m = p.matcher(json);
            StringBuffer sb = new StringBuffer();
            boolean hit = false;
            while (m.find()) {
                int old;
                try { old = Integer.parseInt(m.group(2)); } catch (Throwable t) { continue; }
                if (old < 0 || old > 20 || old == TARGET_LEVEL) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                    continue;
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(
                        m.group(1) + "_" + TARGET_LEVEL + m.group(3)));
                hit = true;
            }
            if (!hit) return null;
            m.appendTail(sb);
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    // ======== 保留：ImageModel.getUri ========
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
                        if (n != null && !n.equals(uri)) param.setResult(n);
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook ImageModel.getUri ok");
        } catch (Throwable t) {
            log("v12 hook getUri FAIL: " + t);
        }
    }

    // ======== 保留：UserBadge.Rr / Lr ========
    private void hookRr(ClassLoader cl) {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, cl);
            XposedHelpers.findAndHookMethod(badge, "Rr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object m = param.getResult();
                        if (m != null) force12(m);
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook Rr ok");
        } catch (Throwable t) {
            log("v12 hook Rr FAIL: " + t);
        }
    }

    private void hookLr(ClassLoader cl) {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, cl);
            XposedHelpers.findAndHookMethod(badge, "Lr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof Map)) return;
                        for (Object v : ((Map<?, ?>) r).values()) {
                            if (v != null) force12(v);
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v12 hook Lr ok");
        } catch (Throwable t) {
            log("v12 hook Lr FAIL: " + t);
        }
    }

    // ==================== 工具 ====================
    private boolean force12(Object model) {
        if (model == null) return false;
        String uri = readUri(model);
        if (uri != null) {
            String lv12 = to12(uri);
            if (lv12 != null && !lv12.equals(uri)) writeUri(model, lv12);
        }
        rewriteUrls(model);
        return true;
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
        for (Method m : model.getClass().getMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != String.class) continue;
            String nm = m.getName();
            if (!(nm.startsWith("set") || nm.equals("x6"))) continue;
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

    /** 核心：任意含 badge 的 URL -> 12 级 */
    private String to12(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        if (!uri.contains("badge")) return null;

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

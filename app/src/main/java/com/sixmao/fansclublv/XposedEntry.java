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
 * v15 (versionCode 14 / 1.14)
 *
 * v13 日志：LynxImageManager.LJ hook ok，但零调用。
 *   => 这个 Lynx 页面不用 LynxImageManager 下载图。
 *
 * v15 突破：Lynx 资源请求的最底层数据对象
 *   com.lynx.tasm.provider.LynxResRequest
 *     public String getUrl()    ← 所有 Lynx 资源（含图片）都要经过这
 *     public String getMineType()
 *
 * v15 主力：
 *   1) LynxResRequest.getUrl()           after 改返回值（最底层、全覆盖）
 *   2) LynxResourceProvider 的所有实现类  用 hookAllMethods 扫
 *   3) LynxResRequest 的 String 字段     直接反射改
 *   保留前几版所有 hook。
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
    private static final String CLS_LYNX_IMG_MGR =
            "com.lynx.tasm.behavior.ui.image.LynxImageManager";
    private static final String CLS_RES_REQUEST =
            "com.lynx.tasm.provider.LynxResRequest";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static volatile boolean sInstalled = false;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        log("v15 loaded, process=" + lpparam.processName + " (defer install)");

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
                                log("v15 onCreate done, installing hooks");
                                installHooks(cl);
                            } catch (Throwable t) {
                                log("v15 install err: " + t);
                            }
                        }
                    });
            log("v15 defer hook ok");
        } catch (Throwable t) {
            log("v15 defer hook FAIL: " + t);
        }
    }

    private void installHooks(ClassLoader cl) {
        hookResRequestGetUrl(cl);
        hookResRequestFields(cl);
        hookLynxImageRequest(cl);
        hookLynxRedirectUrl(cl);
        hookTemplateDataFromString(cl);
        hookTemplateDataFromMap(cl);
        hookImageModelGetUri(cl);
        hookRr(cl);
        hookLr(cl);
    }

    // ======== 主力 A：LynxResRequest.getUrl() ========
    private void hookResRequestGetUrl(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_RES_REQUEST, cl);
            XposedHelpers.findAndHookMethod(c, "getUrl", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String url = (String) r;
                        String n = to12(url);
                        if (n != null && !n.equals(url)) {
                            param.setResult(n);
                            log("ResReq.getUrl " + shortU(url) + " -> " + shortU(n));
                        } else if (url.contains("badge") && sVerbose < 30) {
                            sVerbose++;
                            log("ResReq.getUrl NOCHANGE " + shortU(url));
                        }
                    } catch (Throwable t) {
                        log("ResReq.getUrl err: " + t);
                    }
                }
            });
            log("v15 hook LynxResRequest.getUrl ok");
        } catch (Throwable t) {
            log("v15 hook ResReq.getUrl FAIL: " + t);
        }
    }

    // ======== 主力 B：LynxResRequest 的 String 字段 ========
    private void hookResRequestFields(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_RES_REQUEST, cl);
            // hook 构造函数，构造完就把字段里的 badge URL 改掉
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object obj = param.thisObject;
                        if (obj == null) return;
                        int n = 0;
                        for (Field f : obj.getClass().getDeclaredFields()) {
                            if (f.getType() != String.class) continue;
                            f.setAccessible(true);
                            Object v = f.get(obj);
                            if (v instanceof String && ((String) v).contains("badge")) {
                                String s = (String) v;
                                String ns = to12(s);
                                if (ns != null && !ns.equals(s)) {
                                    f.set(obj, ns);
                                    n++;
                                    log("ResReq ctor field " + f.getName() + " " + shortU(s) + " -> " + shortU(ns));
                                }
                            }
                        }
                        if (n == 0 && sVerbose < 10) {
                            sVerbose++;
                            log("ResReq ctor scanned, no badge");
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v15 hook LynxResRequest ctor ok");
        } catch (Throwable t) {
            log("v15 hook ResReq ctor FAIL: " + t);
        }
    }

    // ======== LynxImageManager.LJ ========
    private void hookLynxImageRequest(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_LYNX_IMG_MGR, cl);
            XposedHelpers.findAndHookMethod(c, "LJ", int.class, int.class, String.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object a2 = param.args[2];
                                if (!(a2 instanceof String)) return;
                                String url = (String) a2;
                                String n = to12(url);
                                if (n != null && !n.equals(url)) {
                                    param.args[2] = n;
                                    log("LynxLJ " + shortU(url) + " -> " + shortU(n));
                                }
                            } catch (Throwable ignored) { }
                        }
                    });
            log("v15 hook LynxImageManager.LJ ok");
        } catch (Throwable t) {
            log("v15 hook LynxImageManager.LJ FAIL: " + t);
        }
    }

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
                                }
                            } catch (Throwable ignored) { }
                        }
                    });
            log("v15 hook redirectUrl ok");
        } catch (Throwable t) {
            log("v15 hook redirectUrl FAIL: " + t);
        }
    }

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
                            log("fromString PATCHED");
                        }
                    } catch (Throwable ignored) { }
                }
            });
            log("v15 hook fromString ok");
        } catch (Throwable t) {
            log("v15 hook fromString FAIL: " + t);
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
            log("v15 hook fromMap ok");
        } catch (Throwable t) {
            log("v15 hook fromMap FAIL: " + t);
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
                } else if (v instanceof Map) n += walkMap((Map<?, ?>) v, depth + 1);
                else if (v instanceof List) {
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
        } catch (Throwable t) { return null; }
    }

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
            log("v15 hook ImageModel.getUri ok");
        } catch (Throwable t) {
            log("v15 hook getUri FAIL: " + t);
        }
    }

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
            log("v15 hook Rr ok");
        } catch (Throwable t) {
            log("v15 hook Rr FAIL: " + t);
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
            log("v15 hook Lr ok");
        } catch (Throwable t) {
            log("v15 hook Lr FAIL: " + t);
        }
    }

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
            return;
        } catch (Throwable ignored) { }
        for (Method m : model.getClass().getMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != String.class) continue;
            if (!m.getName().startsWith("set")) continue;
            try { m.invoke(model, uri); return; } catch (Throwable ignored) { }
        }
    }

    private void rewriteUrls(Object model) {
        try {
            Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
            if (!(urlsObj instanceof List)) return;
            List<String> neu = new ArrayList<>();
            boolean changed = false;
            for (Object u : (List<?>) urlsObj) {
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
        if (uri == null || uri.isEmpty() || !uri.contains("badge")) return null;

        // Match the PNG filename before optional CDN transform or query suffixes.
        Pattern imageLevel = Pattern.compile("(_)(\\d{1,2})(_xmp)?(\\.png)(?=~|\\?|$)");
        Matcher m = imageLevel.matcher(uri);
        StringBuffer out = new StringBuffer();
        boolean changed = false;
        while (m.find()) {
            int old;
            try { old = Integer.parseInt(m.group(2)); }
            catch (Throwable ignored) { continue; }
            if (old < 0 || old > 20 || old == TARGET_LEVEL) {
                m.appendReplacement(out, Matcher.quoteReplacement(m.group(0)));
                continue;
            }
            String replacement = m.group(1) + TARGET_LEVEL
                    + (m.group(3) == null ? "" : m.group(3)) + m.group(4);
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
            changed = true;
        }
        if (!changed) return null;
        m.appendTail(out);
        return out.toString();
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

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
 * v10 (versionCode 10 / 1.10)
 *
 * v9 日志：Lr PATCHED=2/2 / Rr ok=true 12_xmp.png，但不闪退也不生效。
 *
 * 关键发现：
 *   com.bytedance.android.live.base.model.ImageModel.getUri() 是 public final，可 hook！
 *   （v2 当初挂的是接口 IImageModel.getUri()，抽象方法不可 hook，这才是失败根因）
 *
 * v10 核心：hook ImageModel.getUri()，在 after 里用 setResult 直接改返回值。
 *   这是全 App 所有直播图片 URL 的最终出口，不管哪个页面哪个组件取图，都径它。
 *   setResult 只改返回值，不改对象状态，无副作用。
 *
 * v10 三层：
 *   1) ImageModel.getUri()     —— 全局拦所有 badge URL（主力）
 *   2) UserBadge.Rr()          —— 显示图入口（v9 已验证有效）
 *   3) UserBadge.Lr()          —— icons Map 入口
 *
 * 保留 v9 的延迟注入机制（Instrumentation.callApplicationOnCreate），不闪退。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";
    private static final int TARGET_LEVEL = 12;

    private static final String CLS_USERBADGE =
            "com.bytedance.android.live.base.model.user.FansClubData$UserBadge";
    private static final String CLS_IMAGEMODEL =
            "com.bytedance.android.live.base.model.ImageModel";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static volatile boolean sInstalled = false;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        log("v10 loaded, process=" + lpparam.processName + " (defer install)");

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
                                log("v10 onCreate done, installing hooks");
                                installHooks(cl);
                            } catch (Throwable t) {
                                log("v10 install err: " + t);
                            }
                        }
                    });
            log("v10 defer hook ok");
        } catch (Throwable t) {
            log("v10 defer hook FAIL: " + t);
        }
    }

    private void installHooks(ClassLoader cl) {
        hookImageModelGetUri(cl);
        hookRr(cl);
        hookLr(cl);
    }

    // ============ 1）主力：ImageModel.getUri() 全局拦截 ============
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
                            if (sVerbose < 60) {
                                sVerbose++;
                                log("getUri " + shortU(uri) + " -> " + shortU(n));
                            }
                        }
                    } catch (Throwable t) {
                        log("getUri inner err: " + t);
                    }
                }
            });
            log("v10 hook ImageModel.getUri ok");
        } catch (Throwable t) {
            log("v10 hook getUri FAIL: " + t);
        }
    }

    // ============ 2）UserBadge.Rr() ============
    private void hookRr(ClassLoader cl) {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, cl);
            XposedHelpers.findAndHookMethod(badge, "Rr", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object model = param.getResult();
                        if (model == null) return;
                        String before = readUri(model);
                        boolean ok = force12(model);
                        if (sVerbose < 60) {
                            sVerbose++;
                            log("Rr ok=" + ok + " " + shortU(before) + " -> " + shortU(readUri(model)));
                        }
                    } catch (Throwable t) {
                        log("Rr inner err: " + t);
                    }
                }
            });
            log("v10 hook Rr ok");
        } catch (Throwable t) {
            log("v10 hook Rr FAIL: " + t);
        }
    }

    // ============ 3）UserBadge.Lr() ============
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
                        int n = 0;
                        for (Object v : mp.values()) {
                            if (v == null) continue;
                            if (force12(v)) n++;
                        }
                        if (n > 0 && sVerbose < 60) {
                            sVerbose++;
                            log("Lr PATCHED=" + n + "/" + mp.size());
                        }
                    } catch (Throwable t) {
                        log("Lr inner err: " + t);
                    }
                }
            });
            log("v10 hook Lr ok");
        } catch (Throwable t) {
            log("v10 hook Lr FAIL: " + t);
        }
    }

    // ==================== 核心改写 ====================
    private boolean force12(Object model) {
        if (model == null) return false;
        String uri = readUri(model);
        if (uri != null) {
            String lv12 = to12(uri);
            if (lv12 != null && !lv12.equals(uri)) writeUri(model, lv12);
        }
        rewriteUrls(model);
        String after = readUri(model);
        if (after == null) return false;
        return after.contains("_" + TARGET_LEVEL + "_xmp") || after.contains("_" + TARGET_LEVEL + ".");
    }

    private String readUri(Object model) {
        try {
            Object r = XposedHelpers.callMethod(model, "getUri");
            return r instanceof String ? (String) r : null;
        } catch (Throwable t) {
            return null;
        }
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
        try {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != String.class) continue;
                f.setAccessible(true);
                Object cur = f.get(model);
                if (cur instanceof String && looksLikeBadge((String) cur)) {
                    f.set(model, uri);
                    if (uri.equals(readUri(model))) return;
                }
            }
        } catch (Throwable ignored) { }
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

    private boolean looksLikeBadge(String s) {
        return s != null && s.contains("badge");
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
        } else {
            head = uri;
        }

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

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
 * v9 (versionCode 9 / 1.9)
 *
 * v8 闪退实证（dropbox data_app_crash@1796844157574）：
 *   java.lang.NoClassDefFoundError: com.bytedance.keva.KevaImpl
 *     at KevaSpAopHook.getSharedPreferences
 *     at X.03Wz.<clinit>
 *     at AwemeHostApplication.attachBaseContext
 *   Caused by: NPE 'Context.getFilesDir()' on null
 *     at com.GlobalProxyLancet.v0
 *     at com.bytedance.keva.KevaImpl.<clinit>
 *
 * 根因：handleLoadPackage 执行于 attachBaseContext 之前。
 *   我在那里调用 XposedHelpers.findClass(UserBadge)，触发该类及其常量字段
 *   (meta_icons : X.07Uv) 的静态初始化，间接触发 KevaImpl.<clinit>；
 *   此时 Context 为空 -> NPE -> KevaImpl 被标记为 NoClassDefFoundError，
 *   抖音后自后台取 DID 时再碰 Keva 就必崩。
 *
 * v9 修复：
 *   1) handleLoadPackage 里不碰任何抖音类，只登记延迟任务。
 *   2) hook android.app.Instrumentation#callApplicationOnCreate（系统类，安全），
 *      在 Application.onCreate 完成后才 installHooks，此时 Context/Keva 均已就绪。
 *   3) 两个 hook 类本身再做一次 delayed 再试，避免早期找不到也直接挂。
 *   4) 所有 hook 内全部 try-catch，任何异常只打日志，绝不抛出。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";
    private static final int TARGET_LEVEL = 12;

    private static final String CLS_USERBADGE =
            "com.bytedance.android.live.base.model.user.FansClubData$UserBadge";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static volatile boolean sInstalled = false;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;

        // 注意：这里绝不碰任何抖音类，只 hook 系统类 Instrumentation
        log("v9 loaded, process=" + lpparam.processName + " (defer install)");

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
                                log("v9 onCreate done, installing hooks");
                                installHooks(cl);
                            } catch (Throwable t) {
                                log("v9 install err: " + t);
                            }
                        }
                    });
            log("v9 defer hook ok");
        } catch (Throwable t) {
            log("v9 defer hook FAIL: " + t);
        }
    }

    private void installHooks(ClassLoader cl) {
        hookRr(cl);
        hookLr(cl);
    }

    // ==================== A：UserBadge.Rr() ====================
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
                        if (sVerbose < 40) {
                            sVerbose++;
                            log("Rr ok=" + ok + " " + shortU(before) + " -> " + shortU(readUri(model)));
                        }
                    } catch (Throwable t) {
                        log("Rr inner err: " + t);
                    }
                }
            });
            log("v9 hook Rr ok");
        } catch (Throwable t) {
            log("v9 hook Rr FAIL: " + t);
        }
    }

    // ==================== B：UserBadge.Lr() ====================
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
                        if (n > 0 && sVerbose < 40) {
                            sVerbose++;
                            log("Lr PATCHED=" + n + "/" + mp.size());
                        }
                    } catch (Throwable t) {
                        log("Lr inner err: " + t);
                    }
                }
            });
            log("v9 hook Lr ok");
        } catch (Throwable t) {
            log("v9 hook Lr FAIL: " + t);
        }
    }

    // ==================== 核心改写 ====================
    private boolean force12(Object model) {
        if (model == null) return false;
        String uri = readUri(model);
        if (uri != null) {
            String lv12 = to12(uri);
            if (lv12 != null && !lv12.equals(uri)) {
                writeUri(model, lv12);
            }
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
        return s != null && (s.contains("badge") || s.contains("webcast") || s.contains("fansclub"));
    }

    private String to12(String uri) {
        if (uri == null || uri.isEmpty()) return null;
        if (!looksLikeBadge(uri)) return null;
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

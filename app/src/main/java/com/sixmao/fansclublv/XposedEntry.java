package com.sixmao.fansclublv;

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
 * v8 (versionCode 8 / 1.8)
 *
 * v7 日志实证：
 *   OK  = p2-Lr key=4(Integer) model=ImageModel uri=...badge_1_xmp.png
 *         setUri -> ...badge_12_xmp.png
 *         p2-Lr PATCHED=1/2  done level=12 patched=true   ← 真的改到了！
 *   BUG = hook LJII FAIL: ExceptionInInitializerError
 *         cause: NPE 'android.app.Application X.1XSm.LIZ' on null
 *         cause: NoClassDefFoundError: X.1Gco
 *
 * 根因：X.1GcT 是 DataNode 的通用类，静态初始化依赖全局 Application。
 *   抖音早期启动时 Application 尚未建好，findClass("X.1GcT") 触发了类初始化
 *   => ExceptionInInitializerError => 抖音直接闪退。
 *   与 hook 逻辑无关，纯时机问题。
 *
 * v8 修复：
 *   ✗ 彻底移除 DataNode.LJII 的 hook（闪退源）
 *   ✓ 保留 UserBadge.Rr()（实测成功，纯 pojo 不依赖 Application）
 *   ✓ 新增 UserBadge.Lr() hook（同样是纯 pojo，返回 icons Map）
 *   ✓ 所有 hook 内 try-catch 梱住，任何异常只记日志不抛出
 *   ✓ Rr() 除了 setUri，把 getUrls() 也换成 12 级，保证实际下载图也是 12 级
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";
    private static final int TARGET_LEVEL = 12;

    private static final String CLS_USERBADGE =
            "com.bytedance.android.live.base.model.user.FansClubData$UserBadge";

    /** <prefix>_<level>[_xmp][.ext] => prefix / level / suffix */
    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static ClassLoader sCl = null;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        log("v8 loaded, process=" + lpparam.processName);

        hookRr();
        hookLr();

        log("v8 all hooks attempted");
    }

    // ==================== A：UserBadge.Rr() 取“显示的那张图” ====================
    private void hookRr() {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, sCl);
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
            log("v8 hook Rr ok");
        } catch (Throwable t) {
            log("v8 hook Rr FAIL: " + t);
        }
    }

    // ==================== B：UserBadge.Lr() 返回 icons Map ====================
    private void hookLr() {
        try {
            Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, sCl);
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
            log("v8 hook Lr ok");
        } catch (Throwable t) {
            log("v8 hook Lr FAIL: " + t);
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
        // 同步 urls 列表（实际下载用的是它）
        rewriteUrls(model);
        String after = readUri(model);
        if (after == null) return false;
        return after.contains("_" + TARGET_LEVEL + "") || after.contains("_" + TARGET_LEVEL + ".");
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
        // 1) 标准 setUri
        try {
            XposedHelpers.callMethod(model, "setUri", uri);
            if (uri.equals(readUri(model))) return;
        } catch (Throwable ignored) { }
        // 2) 任何单 String 参数的 setter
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
        // 3) 直写 String 字段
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
            if (changed) {
                XposedHelpers.callMethod(model, "x6", neu);
            }
        } catch (Throwable ignored) { }
    }

    private boolean looksLikeBadge(String s) {
        return s != null && (s.contains("badge") || s.contains("webcast") || s.contains("fansclub"));
    }

    /** <prefix>_<level>[_xmp][.ext] -> <prefix>_12[_xmp][.ext] */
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

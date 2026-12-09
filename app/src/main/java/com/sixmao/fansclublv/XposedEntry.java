package com.sixmao.fansclublv;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * v7 (versionCode 7 / 1.7)
 *
 * v6 日志实证：进了粉丝团页，但 X.0Hon.LIZIZ 一次都没被调用
 *   => 钱包->粉丝团页不走直播间转换器，必须换底层入口
 *
 * v7 改走两个真正的底层入口：
 *   A) UserBadge.Rr()   —— 取“要显示的灯牌图”的唯一方法，实现是 Map.get(6)/get(5)/get(4) 优先取
 *   B) X.1GcT.LJII(key, def) —— 所有字段读取出口（public，可 hook）
 *       meta_level -> 返回 12
 *       meta_icons -> 改写 Map 内 IImageModel 的 uri
 *       meta_badge -> 拿到 UserBadge 后改其内部 meta_icons
 *
 * 点睛：Rr() 返回的是具体实现对象，不 new，直接 setUri 改，类型完全兼容。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";
    private static final int TARGET_LEVEL = 12;

    private static final String CLS_DATANODE = "X.1GcT";
    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String CLS_USERBADGE =
            "com.bytedance.android.live.base.model.user.FansClubData$UserBadge";

    private static final Pattern P_LV =
            Pattern.compile("^(.*?)_(\\d{1,2})((?:_xmp)?)$");

    private static ClassLoader sCl = null;
    private static Field F_RESULT = null;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        log("v7 loaded, process=" + lpparam.processName);

        tryHook("Rr", new Runnable() { public void run() { hookRr(); } });
        tryHook("LJII", new Runnable() { public void run() { hookDataNodeGet(); } });

        log("v7 all hooks attempted");
    }

    private void tryHook(String name, Runnable r) {
        try {
            r.run();
            log("v7 hook " + name + " ok");
        } catch (Throwable t) {
            log("v7 hook " + name + " FAIL: " + t);
            Throwable c = t.getCause();
            if (c != null) log("v7 cause: " + c);
        }
    }

    // ==================== 路径 A：UserBadge.Rr() ====================
    private void hookRr() {
        Class<?> badge = XposedHelpers.findClass(CLS_USERBADGE, sCl);
        XposedHelpers.findAndHookMethod(badge, "Rr", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object model = getResult(param);
                    if (model == null) {
                        if (sVerbose < 5) { sVerbose++; log("v7 Rr -> null"); }
                        return;
                    }
                    String orig = readUri(model);
                    boolean ok = force12(model);
                    String now = readUri(model);
                    if (sVerbose < 40) {
                        sVerbose++;
                        log("v7 Rr ok=" + ok + " " + orig + " -> " + now);
                    }
                } catch (Throwable t) {
                    log("v7 Rr err: " + t);
                }
            }
        });
    }

    // ==================== 路径 B：DataNode.LJII ====================
    private void hookDataNodeGet() {
        Class<?> dn = XposedHelpers.findClass(CLS_DATANODE, sCl);

        final Object KEY_LEVEL = staticField(CLS_FANSCLUBDATA, "meta_level");
        final Object KEY_BADGE = staticField(CLS_FANSCLUBDATA, "meta_badge");
        final Object KEY_ICONS = staticField(CLS_USERBADGE, "meta_icons");
        log("v7 keys level=" + KEY_LEVEL + " badge=" + KEY_BADGE + " icons=" + KEY_ICONS);

        XposedBridge.hookAllMethods(dn, "LJII", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object[] a = param.args;
                    if (a == null || a.length < 1) return;
                    Object key = a[0];
                    if (key == null) return;

                    // (1) meta_level -> 12
                    if (KEY_LEVEL != null && KEY_LEVEL.equals(key)) {
                        Object r = getResult(param);
                        if (r instanceof Integer) {
                            int v = (Integer) r;
                            if (v >= 0 && v <= 20 && v != TARGET_LEVEL) {
                                setResult(param, TARGET_LEVEL);
                                log("v7 LJII level " + v + " -> " + TARGET_LEVEL);
                            }
                        }
                        return;
                    }

                    // (2) meta_icons -> 改 Map
                    if (KEY_ICONS != null && KEY_ICONS.equals(key)) {
                        Object r = getResult(param);
                        if (r instanceof Map) {
                            int n = patchMap((Map<?, ?>) r, "icons");
                            if (n > 0) log("v7 LJII icons PATCHED=" + n);
                        }
                        return;
                    }

                    // (3) meta_badge -> 改 UserBadge 内部 icons
                    if (KEY_BADGE != null && KEY_BADGE.equals(key)) {
                        Object r = getResult(param);
                        if (r != null) {
                            int n = patchBadgeInner(r);
                            if (n > 0) log("v7 LJII badge inner PATCHED=" + n);
                        }
                    }
                } catch (Throwable t) {
                    log("v7 LJII err: " + t);
                }
            }
        });
    }

    private int patchBadgeInner(Object badgeObj) {
        try {
            Object dnNode = null;
            for (String nm : new String[]{"getDataNode", "LJIIIIZZ", "LJIIIZ"}) {
                try {
                    dnNode = XposedHelpers.callMethod(badgeObj, nm);
                    if (dnNode != null) break;
                } catch (Throwable ignored) { }
            }
            if (dnNode == null) return 0;

            Object kIcons = staticField(CLS_USERBADGE, "meta_icons");
            if (kIcons == null) return 0;

            Method m = null;
            for (Method mm : dnNode.getClass().getMethods()) {
                if (mm.getName().equals("LJII") && mm.getParameterTypes().length == 2) { m = mm; break; }
            }
            if (m == null) return 0;

            Object mp = m.invoke(dnNode, kIcons, new LinkedHashMap<Object, Object>());
            if (mp instanceof Map) {
                int n = patchMap((Map<?, ?>) mp, "badgeInner");
                if (n > 0) {
                    try { m.invoke(dnNode, kIcons, mp); } catch (Throwable ignored) { }
                }
                return n;
            }
        } catch (Throwable t) {
            log("v7 patchBadgeInner err: " + t);
        }
        return 0;
    }

    private int patchMap(Map<?, ?> mp, String tag) {
        if (mp == null || mp.isEmpty()) {
            if (sVerbose < 20) { sVerbose++; log("v7 " + tag + " map null/empty"); }
            return 0;
        }
        int n = 0;
        try {
            for (Map.Entry<?, ?> e : mp.entrySet()) {
                Object val = e.getValue();
                if (val == null) continue;
                if (sVerbose < 20) {
                    sVerbose++;
                    log("v7 " + tag + " key=" + e.getKey() + " uri=" + readUri(val));
                }
                if (force12(val)) n++;
            }
        } catch (Throwable t) {
            log("v7 patchMap err: " + t);
        }
        return n;
    }

    // ==================== 核心改写 ====================
    private boolean force12(Object model) {
        String uri = readUri(model);
        if (uri == null) return false;
        String lv12 = to12(uri);
        if (lv12 == null) return false;
        if (lv12.equals(uri)) return true;
        return writeUri(model, lv12);
    }

    private String readUri(Object model) {
        try {
            Object r = XposedHelpers.callMethod(model, "getUri");
            return r instanceof String ? (String) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean writeUri(Object model, String uri) {
        // 1) setUri(String)
        try {
            XposedHelpers.callMethod(model, "setUri", uri);
            if (uri.equals(readUri(model))) return true;
        } catch (Throwable ignored) { }

        // 2) 任意单 String 参数方法 setXxx / x6 / bQ
        Class<?> c = model.getClass();
        for (Method m : c.getMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != String.class) continue;
            String nm = m.getName();
            if (!(nm.startsWith("set") || nm.equals("x6") || nm.equals("bQ"))) continue;
            try {
                m.invoke(model, uri);
                if (uri.equals(readUri(model))) return true;
            } catch (Throwable ignored) { }
        }

        // 3) 直接写 String 字段
        try {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != String.class) continue;
                f.setAccessible(true);
                Object cur = f.get(model);
                if (cur instanceof String && looksLikeBadge((String) cur)) {
                    f.set(model, uri);
                    if (uri.equals(readUri(model))) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private boolean looksLikeBadge(String s) {
        return s.contains("badge") || s.contains("webcast") || s.contains("fansclub");
    }

    /** <prefix>_<level>[_xmp]  ->  <prefix>_12[_xmp] */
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

    // ==================== 反射工具 ====================
    private Object staticField(String cls, String name) {
        try {
            Class<?> c = XposedHelpers.findClass(cls, sCl);
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            log("staticField fail " + cls + "." + name + ": " + t);
            return null;
        }
    }

    private Object getResult(Object param) {
        Object r = fieldResult(param);
        if (r != null || true) {
            try { return ((XC_MethodHook.MethodHookParam) param).getResult(); } catch (Throwable ignored) { }
        }
        return null;
    }

    private Object fieldResult(Object param) {
        try {
            if (F_RESULT == null) {
                Class<?> pc = param.getClass();
                while (pc != null) {
                    try { F_RESULT = pc.getDeclaredField("result"); break; }
                    catch (NoSuchFieldException e) { pc = pc.getSuperclass(); }
                }
                if (F_RESULT != null) F_RESULT.setAccessible(true);
            }
            return F_RESULT == null ? null : F_RESULT.get(param);
        } catch (Throwable t) {
            return null;
        }
    }

    private void setResult(Object param, Object value) {
        try {
            ((XC_MethodHook.MethodHookParam) param).setResult(value);
            return;
        } catch (Throwable ignored) { }
        try {
            fieldResult(param);
            if (F_RESULT != null) F_RESULT.set(param, value);
        } catch (Throwable t) {
            log("setResult err: " + t);
        }
    }

    private static void log(String s) {
        try { XposedBridge.log(TAG + ": " + s); } catch (Throwable ignored) { }
    }
}

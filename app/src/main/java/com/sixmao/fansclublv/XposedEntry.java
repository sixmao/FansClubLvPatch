package com.sixmao.fansclublv;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * v5：
 *  - 修正 key bug：icons 不在 UserBadge.icons 字段里（运行期为 null），
 *    必须调 UserBadge.Lr() 走 DataNode.LJII(meta_icons) 拿 Map
 *  - 去掉次数限制，改为按 level 值精确过滤
 *  - 把读到的 Map 内容全部打日志（前若干次）
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLv";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    private static final int MIN_LEVEL = 1;
    private static final int MAX_LEVEL = 20;
    private static final int TO_LEVEL = 12;

    private static final String CLS_CONVERTER = "X.0Hon";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String FLD_META_LEVEL = "meta_level";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static final Pattern P_BADGE =
            Pattern.compile("badge_\\d+(_xmp)?\\.png");
    private static final Pattern P_LUNA =
            Pattern.compile("luna_badge(?:_v\\d+|_with_tail)?_\\d+_xmp\\.png");

    private static ClassLoader sCl = null;
    private static int sLog = 0;
    private static int sHit = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": v5 loaded, process=" + lpparam.processName);

        try {
            final Class<?> cls = XposedHelpers.findClass(CLS_CONVERTER, sCl);
            XposedBridge.hookAllMethods(cls, "LIZIZ", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length == 0) return;
                        Object a0 = param.args[0];
                        if (a0 == null || !isFansClubData(a0)) return;
                        handle(a0);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": err " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": v5 hook ok");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook fail " + t);
        }
    }

    private boolean isFansClubData(Object obj) {
        Class<?> c = obj.getClass();
        while (c != null) {
            if (CLS_FANSCLUBDATA.equals(c.getName())) return true;
            c = c.getSuperclass();
        }
        return false;
    }

    private void handle(Object data) {
        Object node = XposedHelpers.callMethod(data, "getDataNode");
        Object metaLevel = getStatic(data, FLD_META_LEVEL);
        if (node == null || metaLevel == null) return;

        Object raw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaLevel, 0);
        if (!(raw instanceof Integer)) return;
        int level = (Integer) raw;

        boolean verbose = sLog < 15;
        if (verbose) sLog++;

        if (level < MIN_LEVEL || level > MAX_LEVEL) {
            if (verbose) XposedBridge.log(TAG + " skip level=" + level);
            return;
        }

        // === 1. 取 badge ===
        Object badge = null;
        try {
            badge = XposedHelpers.callMethod(data, "Lr");
        } catch (Throwable t) {
            if (verbose) XposedBridge.log(TAG + " Lr() fail " + t);
        }

        // === 2. 用 UserBadge.Lr() 拿 icons Map（关键修正）===
        Map<?, ?> icons = null;
        if (badge != null) {
            try {
                Object m = XposedHelpers.callMethod(badge, "Lr");
                if (m instanceof Map) icons = (Map<?, ?>) m;
            } catch (Throwable t) {
                if (verbose) XposedBridge.log(TAG + " badge.Lr() fail " + t);
            }
        }

        if (verbose) {
            XposedBridge.log(TAG + " level=" + level + " badge=" + badge
                    + " iconsMap=" + (icons == null ? "NULL" : icons.getClass().getSimpleName() + " size=" + icons.size()));
        }

        if (icons == null || icons.isEmpty()) {
            // 实在没有，至少把 level 改掉
            patchLevel(data, node, metaLevel, level, verbose);
            return;
        }

        // === 3. 打印内容 + 改写 ===
        int changed = 0;
        int i = 0;
        for (Map.Entry<?, ?> e : icons.entrySet()) {
            Object k = e.getKey();
            Object v = e.getValue();
            String uri = null;
            if (v != null) {
                try {
                    Object u = XposedHelpers.callMethod(v, "getUri");
                    if (u instanceof String) uri = (String) u;
                } catch (Throwable ignored) { }
            }
            if (verbose && i++ < 10) {
                XposedBridge.log(TAG + "   key=" + k + "(" + (k == null ? "?" : k.getClass().getSimpleName())
                        + ") model=" + (v == null ? "null" : v.getClass().getSimpleName())
                        + " uri=" + uri);
            }
            if (v != null && uri != null && patchImageModel(v, uri, verbose)) changed++;
        }

        XposedBridge.log(TAG + " level=" + level + " PATCHED_ICONS=" + changed + "/" + icons.size());

        patchLevel(data, node, metaLevel, level, verbose);
        sHit++;
    }

    private void patchLevel(Object data, Object node, Object metaLevel, int level, boolean verbose) {
        try {
            if (level == TO_LEVEL) return;
            XposedHelpers.callMethod(node, MTH_NODE_SET, metaLevel, TO_LEVEL);
            if (verbose) XposedBridge.log(TAG + " level " + level + " -> " + TO_LEVEL);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " patchLevel fail " + t);
        }
    }

    private boolean patchImageModel(Object model, String uri, boolean verbose) {
        String newUri = rewriteUri(uri);
        if (newUri == null) return false;

        boolean ok = false;
        try {
            XposedHelpers.callMethod(model, "setUri", newUri);
            ok = true;
            if (verbose) XposedBridge.log(TAG + "   setUri OK -> " + newUri);
        } catch (Throwable t) {
            if (verbose) XposedBridge.log(TAG + "   setUri FAIL " + t);
        }

        try {
            Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
            if (urlsObj instanceof List) {
                List<String> neu = new ArrayList<>();
                boolean lc = false;
                for (Object u : (List<?>) urlsObj) {
                    if (u instanceof String) {
                        String nu = rewriteUri((String) u);
                        if (nu != null) { neu.add(nu); lc = true; }
                        else neu.add((String) u);
                    }
                }
                if (lc) {
                    XposedHelpers.callMethod(model, "x6", neu);
                    ok = true;
                    if (verbose) XposedBridge.log(TAG + "   setUrls OK " + neu.size());
                }
            }
        } catch (Throwable t) {
            if (verbose) XposedBridge.log(TAG + "   setUrls FAIL " + t);
        }
        return ok;
    }

    private Object getStatic(Object data, String field) {
        Class<?> c = data.getClass();
        while (c != null) {
            try {
                return XposedHelpers.getStaticObjectField(c, field);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static String rewriteUri(String uri) {
        if (uri == null || !uri.contains("fansclub")) return null;
        String out = uri;
        String lv = String.valueOf(TO_LEVEL);
        if (P_BADGE.matcher(out).find()) {
            out = P_BADGE.matcher(out).replaceAll("badge_" + lv + "$1.png");
        }
        if (out.contains("luna_badge") && P_LUNA.matcher(out).find()) {
            out = P_LUNA.matcher(out).replaceAll("luna_badge$1_" + lv + "_xmp.png");
        }
        if (out.equals(uri)) return null;
        return out;
    }
}

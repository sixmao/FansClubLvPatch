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
 * v4 调试版：把 patchBadge 每一步都打日志，定位到底卡在哪
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FCLvPatch";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    private static final int MIN_LEVEL = 0;
    private static final int MAX_LEVEL = 20;
    private static final int TO_LEVEL = 12;

    private static final String CLS_CONVERTER = "X.0Hon";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String FLD_META_LEVEL = "meta_level";
    private static final String FLD_META_BADGE = "meta_badge";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static final Pattern P_BADGE =
            Pattern.compile("badge_\\d+(_xmp)?\\.png");
    private static final Pattern P_LUNA =
            Pattern.compile("luna_badge(?:_v\\d+|_with_tail)?_\\d+_xmp\\.png");

    private static ClassLoader sCl = null;
    private static int sCount = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": v4 loaded, process=" + lpparam.processName);

        try {
            Class<?> cls = XposedHelpers.findClass(CLS_CONVERTER, sCl);
            XposedBridge.log(TAG + ": found converter " + cls);
            XposedBridge.hookAllMethods(cls, "LIZIZ", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length == 0) return;
                        Object a0 = param.args[0];
                        if (a0 == null || !isFansClubData(a0)) return;
                        int n = ++sCount;
                        if (n > 12) return;   // 只详细打前 12 次
                        XposedBridge.log(TAG + "#" + n + " enter, cls=" + a0.getClass().getName());
                        dumpState(a0, n);
                        patchLevel(a0, n);
                        patchBadge(a0, n);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": before error " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": v4 hook installed");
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

    private void dumpState(Object data, int n) {
        try {
            Object node = XposedHelpers.callMethod(data, "getDataNode");
            XposedBridge.log(TAG + "#" + n + " node=" + node);

            Object metaLevel = getStatic(data, FLD_META_LEVEL);
            Object metaBadge = getStatic(data, FLD_META_BADGE);
            XposedBridge.log(TAG + "#" + n + " metaLevel=" + metaLevel + " metaBadge=" + metaBadge);

            if (node != null && metaLevel != null) {
                Object raw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaLevel, 0);
                XposedBridge.log(TAG + "#" + n + " levelRaw=" + raw);
            }
            if (node != null && metaBadge != null) {
                Object badgeRaw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaBadge, null);
                XposedBridge.log(TAG + "#" + n + " badgeRaw=" + (badgeRaw == null ? "null" : badgeRaw.getClass().getName()));
            }

            Object badge = XposedHelpers.callMethod(data, "Lr");
            XposedBridge.log(TAG + "#" + n + " Lr()=" + badge);
            if (badge != null) {
                Object icons = XposedHelpers.getObjectField(badge, "icons");
                XposedBridge.log(TAG + "#" + n + " icons=" + (icons == null ? "null" : icons.getClass().getName()));
                if (icons instanceof Map) {
                    Map<?, ?> m = (Map<?, ?>) icons;
                    XposedBridge.log(TAG + "#" + n + " icons.size=" + m.size());
                    int i = 0;
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        if (i++ >= 8) break;
                        Object k = e.getKey();
                        Object v = e.getValue();
                        String vs = v == null ? "null" : v.getClass().getName();
                        String uri = null;
                        if (v != null) {
                            try {
                                Object u = XposedHelpers.callMethod(v, "getUri");
                                uri = String.valueOf(u);
                            } catch (Throwable ignored) { }
                        }
                        XposedBridge.log(TAG + "#" + n + "   key[" + k + "(" + (k == null ? "?" : k.getClass().getSimpleName()) + ")] " + vs + " uri=" + uri);
                    }
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "#" + n + " dumpState error " + t);
        }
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

    private void patchLevel(Object data, int n) {
        try {
            Object node = XposedHelpers.callMethod(data, "getDataNode");
            Object metaLevel = getStatic(data, FLD_META_LEVEL);
            if (node == null || metaLevel == null) return;
            Object raw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaLevel, 0);
            if (!(raw instanceof Integer)) return;
            int lv = (Integer) raw;
            if (lv < MIN_LEVEL || lv > MAX_LEVEL || lv == TO_LEVEL) return;
            XposedHelpers.callMethod(node, MTH_NODE_SET, metaLevel, TO_LEVEL);
            XposedBridge.log(TAG + "#" + n + " level " + lv + "->" + TO_LEVEL);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "#" + n + " patchLevel err " + t);
        }
    }

    private void patchBadge(Object data, int n) {
        try {
            Object badge = XposedHelpers.callMethod(data, "Lr");
            if (badge == null) {
                XposedBridge.log(TAG + "#" + n + " badge NULL, fallback via meta_badge");
                return;
            }
            Object iconsObj = XposedHelpers.getObjectField(badge, "icons");
            if (iconsObj == null) {
                XposedBridge.log(TAG + "#" + n + " icons NULL");
                return;
            }
            if (!(iconsObj instanceof Map)) {
                XposedBridge.log(TAG + "#" + n + " icons not Map: " + iconsObj.getClass().getName());
                return;
            }
            Map<?, ?> icons = (Map<?, ?>) iconsObj;
            int changed = 0;
            for (Object v : icons.values()) {
                if (v != null && patchImageModel(v, n)) changed++;
            }
            XposedBridge.log(TAG + "#" + n + " ICONS PATCHED count=" + changed + "/" + icons.size());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "#" + n + " patchBadge err " + t);
        }
    }

    private boolean patchImageModel(Object model, int n) {
        try {
            Object uriObj = XposedHelpers.callMethod(model, "getUri");
            if (!(uriObj instanceof String)) return false;
            String uri = (String) uriObj;

            String newUri = rewriteUri(uri);
            if (newUri == null) return false;

            boolean changed = false;
            try {
                XposedHelpers.callMethod(model, "setUri", newUri);
                changed = true;
                XposedBridge.log(TAG + "#" + n + " setUri OK " + uri + " -> " + newUri);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "#" + n + " setUri FAIL " + t);
            }

            try {
                Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
                if (urlsObj instanceof List) {
                    List<String> neu = new ArrayList<>();
                    boolean lc = false;
                    for (Object u : (List<?>) urlsObj) {
                        if (u instanceof String) {
                            String su = (String) u;
                            String nu = rewriteUri(su);
                            if (nu != null) { neu.add(nu); lc = true; }
                            else neu.add(su);
                        }
                    }
                    if (lc) {
                        try {
                            XposedHelpers.callMethod(model, "x6", neu);
                            changed = true;
                            XposedBridge.log(TAG + "#" + n + " setUrls OK size=" + neu.size());
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "#" + n + " setUrls FAIL " + t);
                        }
                    }
                }
            } catch (Throwable ignored) { }
            return changed;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "#" + n + " patchImageModel err " + t);
            return false;
        }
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

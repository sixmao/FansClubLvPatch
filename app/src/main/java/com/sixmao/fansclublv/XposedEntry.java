package com.sixmao.fansclublv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * v6 (versionCode 6 / 1.6)
 *
 * v4 日志实证：
 *   levelRaw=0/12  Lr()=UserBadge@xxx  icons=null
 *
 * 原因分析：
 *   FansClubData.Lr() = badgeDelegate.LIZ()   ← 走缓存委托，可能返回空壳 badge
 *   UserBadge.icons 字段运行期恒为 null（只是旧字段）
 *   图标真源 = DataNode.LJII(UserBadge.meta_icons)
 *
 * v6 三条路径依次尝试：
 *   1) FansClubData.Lr()                    —— 老路径
 *   2) DataNode.LJII(meta_badge)            —— 绕过 badgeDelegate
 *   3) DataNode.LJII(meta_icons) + LJIJ 回流 —— 直接改 DataNode 里的 icons Map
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
    private static final String FLD_META_BADGE = "meta_badge";
    private static final String FLD_META_ICONS = "meta_icons";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static final Pattern P_BADGE =
            Pattern.compile("badge_\\d+(_xmp)?\\.png");
    private static final Pattern P_LUNA =
            Pattern.compile("luna_badge(?:_v\\d+|_with_tail)?_\\d+_xmp\\.png");

    private static ClassLoader sCl = null;
    private static int sVerbose = 0;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": v6 loaded, process=" + lpparam.processName);

        try {
            Class<?> cls = XposedHelpers.findClass(CLS_CONVERTER, sCl);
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
            XposedBridge.log(TAG + ": v6 hook ok");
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
        if (level < MIN_LEVEL || level > MAX_LEVEL) return;

        boolean v = sVerbose < 20;
        if (v) sVerbose++;

        if (v) XposedBridge.log(TAG + " enter level=" + level + " node=" + node);

        // ============ 路径 1：FansClubData.Lr() -> UserBadge ============
        boolean done = false;
        try {
            Object badge = XposedHelpers.callMethod(data, "Lr");
            if (v) XposedBridge.log(TAG + "  p1 badge=" + badge);
            if (badge != null) {
                done = patchViaUserBadge(badge, v, "p1");
            }
        } catch (Throwable t) {
            if (v) XposedBridge.log(TAG + "  p1 fail " + t);
        }

        // ============ 路径 2：DataNode.LJII(meta_badge) ============
        if (!done) {
            try {
                Object metaBadge = getStatic(data, FLD_META_BADGE);
                if (metaBadge != null) {
                    Object badge2 = XposedHelpers.callMethod(node, MTH_NODE_GET, metaBadge, null);
                    if (v) XposedBridge.log(TAG + "  p2 badge=" + badge2);
                    if (badge2 != null) {
                        done = patchViaUserBadge(badge2, v, "p2");
                    }
                }
            } catch (Throwable t) {
                if (v) XposedBridge.log(TAG + "  p2 fail " + t);
            }
        }

        // ============ 路径 3：直接改 DataNode 里的 meta_icons ============
        if (!done) {
            try {
                done = patchViaBadgeDataNode(node, v);
            } catch (Throwable t) {
                if (v) XposedBridge.log(TAG + "  p3 fail " + t);
            }
        }

        // ============ 统一改数字等级 ============
        try {
            if (level != TO_LEVEL) {
                XposedHelpers.callMethod(node, MTH_NODE_SET, metaLevel, TO_LEVEL);
                if (v) XposedBridge.log(TAG + "  level " + level + " -> " + TO_LEVEL);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "  setLevel fail " + t);
        }

        if (v) XposedBridge.log(TAG + " done level=" + level + " patched=" + done);
    }

    /** 给 UserBadge 对象处理：先 Lr() 拿 Map，失败再走它的 DataNode */
    private boolean patchViaUserBadge(Object badge, boolean v, String tag) {
        // a) UserBadge.Lr() -> Map
        try {
            Object m = XposedHelpers.callMethod(badge, "Lr");
            if (v) XposedBridge.log(TAG + "  " + tag + " Lr()=" + descMap(m));
            if (m instanceof Map && !((Map<?, ?>) m).isEmpty()) {
                int n = patchMap((Map<?, ?>) m, v, tag + "-Lr");
                if (n > 0) return true;
            }
        } catch (Throwable t) {
            if (v) XposedBridge.log(TAG + "  " + tag + " Lr fail " + t);
        }

        // b) badge.icons 字段
        try {
            Object m2 = XposedHelpers.getObjectField(badge, "icons");
            if (v) XposedBridge.log(TAG + "  " + tag + " iconsField=" + descMap(m2));
            if (m2 instanceof Map && !((Map<?, ?>) m2).isEmpty()) {
                int n = patchMap((Map<?, ?>) m2, v, tag + "-field");
                if (n > 0) return true;
            }
        } catch (Throwable ignored) { }

        return false;
    }

    /** 直接改 UserBadge 的 DataNode：读 meta_icons 换图后 LJIJ 写回 */
    private boolean patchViaBadgeDataNode(Object dataNode, boolean v) {
        try {
            Object metaBadge = getStaticByCls(
                    "com.bytedance.android.live.base.model.user.FansClubData", FLD_META_BADGE);
            if (metaBadge == null) return false;

            Object badge = XposedHelpers.callMethod(dataNode, MTH_NODE_GET, metaBadge, null);
            if (badge == null) return false;

            Object badgeNode = XposedHelpers.callMethod(badge, "getDataNode");
            if (badgeNode == null) return false;

            Object metaIcons = getStaticByCls(
                    "com.bytedance.android.live.base.model.user.FansClubData$UserBadge", FLD_META_ICONS);
            if (metaIcons == null) {
                if (v) XposedBridge.log(TAG + "  p3 meta_icons null");
                return false;
            }

            Object iconsRaw = XposedHelpers.callMethod(badgeNode, MTH_NODE_GET, metaIcons, null);
            if (v) XposedBridge.log(TAG + "  p3 iconsRaw=" + descMap(iconsRaw));
            if (!(iconsRaw instanceof Map)) return false;

            Map<?, ?> src = (Map<?, ?>) iconsRaw;
            if (src.isEmpty()) return false;

            // 逐条改 IImageModel
            int changed = patchMap(src, v, "p3");

            // 写回 DataNode（即使 model 改过也保险再写一次）
            if (changed > 0) {
                try {
                    XposedHelpers.callMethod(badgeNode, MTH_NODE_SET, metaIcons, src);
                    if (v) XposedBridge.log(TAG + "  p3 LJIJ writeback ok");
                } catch (Throwable t) {
                    if (v) XposedBridge.log(TAG + "  p3 LJIJ fail " + t);
                }
            }
            return changed > 0;
        } catch (Throwable t) {
            if (v) XposedBridge.log(TAG + "  p3 err " + t);
            return false;
        }
    }

    private int patchMap(Map<?, ?> icons, boolean v, String tag) {
        int changed = 0;
        int i = 0;
        for (Map.Entry<?, ?> e : icons.entrySet()) {
            Object k = e.getKey();
            Object val = e.getValue();
            String uri = null;
            if (val != null) {
                try {
                    Object u = XposedHelpers.callMethod(val, "getUri");
                    if (u instanceof String) uri = (String) u;
                } catch (Throwable ignored) { }
            }
            if (v && i++ < 12) {
                XposedBridge.log(TAG + "   " + tag + " key=" + k
                        + "(" + (k == null ? "?" : k.getClass().getSimpleName()) + ")"
                        + " model=" + (val == null ? "null" : val.getClass().getSimpleName())
                        + " uri=" + uri);
            }
            if (val != null && uri != null && doPatch(val, uri, v)) changed++;
        }
        if (v) XposedBridge.log(TAG + "   " + tag + " PATCHED=" + changed + "/" + icons.size());
        return changed;
    }

    private boolean doPatch(Object model, String uri, boolean v) {
        String newUri = rewriteUri(uri);
        if (newUri == null) return false;
        boolean ok = false;
        try {
            XposedHelpers.callMethod(model, "setUri", newUri);
            ok = true;
            if (v) XposedBridge.log(TAG + "    setUri -> " + newUri);
        } catch (Throwable t) {
            if (v) XposedBridge.log(TAG + "    setUri fail " + t);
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
                    if (v) XposedBridge.log(TAG + "    setUrls " + neu.size());
                }
            }
        } catch (Throwable ignored) { }
        return ok;
    }

    private String descMap(Object o) {
        if (o == null) return "null";
        if (o instanceof Map) return o.getClass().getSimpleName() + " size=" + ((Map<?, ?>) o).size();
        return o.getClass().getName();
    }

    private Object getStatic(Object data, String field) {
        Class<?> c = data.getClass();
        while (c != null) {
            try { return XposedHelpers.getStaticObjectField(c, field); }
            catch (Throwable ignored) { c = c.getSuperclass(); }
        }
        return null;
    }

    private Object getStaticByCls(String clsName, String field) {
        try {
            Class<?> c = XposedHelpers.findClass(clsName, sCl);
            return XposedHelpers.getStaticObjectField(c, field);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String rewriteUri(String uri) {
        if (uri == null || !uri.contains("fansclub")) return null;
        String out = uri;
        String lv = String.valueOf(TO_LEVEL);
        if (P_BADGE.matcher(out).find())
            out = P_BADGE.matcher(out).replaceAll("badge_" + lv + "$1.png");
        if (out.contains("luna_badge") && P_LUNA.matcher(out).find())
            out = P_LUNA.matcher(out).replaceAll("luna_badge$1_" + lv + "_xmp.png");
        if (out.equals(uri)) return null;
        return out;
    }
}

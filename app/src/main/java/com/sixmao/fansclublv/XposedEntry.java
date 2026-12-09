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

public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FansClubLvPatch";
    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    private static final int MIN_LEVEL = 0;
    private static final int MAX_LEVEL = 20;
    private static final int TO_LEVEL = 12;

    private static final String CLS_CONVERTER = "X.0Hon";
    private static final String MTH_LIZIZ = "LIZIZ";
    private static final String MTH_LIZJ = "LIZJ";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String FLD_META_LEVEL = "meta_level";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    /** badge_N[_xmp].png */
    private static final Pattern P_BADGE =
            Pattern.compile("badge_\\d+(_xmp)?\\.png");
    /** luna_badge[_v4|_v5|_with_tail]_N_xmp.png */
    private static final Pattern P_LUNA =
            Pattern.compile("luna_badge(?:_v\\d+|_with_tail)?_\\d+_xmp\\.png");

    private static ClassLoader sCl = null;
    private static boolean sHooked = false;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) return;
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": loaded, process=" + lpparam.processName);

        hookConverter();
        if (!sHooked) hookFansClubDataClass();
    }

    private void hookConverter() {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(CLS_CONVERTER, sCl);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": findClass failed: " + t);
            return;
        }
        if (cls == null) return;

        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args == null) return;
                    for (Object arg : param.args) {
                        if (arg != null && isFansClubData(arg)) {
                            patchLevel(arg);
                            patchBadge(arg);
                            break;
                        }
                    }
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": before error: " + t);
                }
            }
        };

        XposedBridge.hookAllMethods(cls, MTH_LIZIZ, hook);
        XposedBridge.hookAllMethods(cls, MTH_LIZJ, hook);
        sHooked = true;
        XposedBridge.log(TAG + ": converter hooked " + cls.getName());
    }

    private boolean isFansClubData(Object obj) {
        Class<?> c = obj.getClass();
        while (c != null) {
            if (CLS_FANSCLUBDATA.equals(c.getName())) return true;
            c = c.getSuperclass();
        }
        return false;
    }

    private void hookFansClubDataClass() {
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_FANSCLUBDATA, sCl);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        patchLevel(param.thisObject);
                        patchBadge(param.thisObject);
                    } catch (Throwable ignored) { }
                }
            };
            int n = 0;
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                if (m.getParameterCount() == 0) {
                    XposedBridge.hookMethod(m, hook);
                    n++;
                }
            }
            XposedBridge.log(TAG + ": fallback hooked " + n);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fallback failed: " + t);
        }
    }

    private void patchLevel(Object fansClubData) {
        try {
            Object node = XposedHelpers.callMethod(fansClubData, "getDataNode");
            if (node == null) return;

            Object metaLevel = null;
            Class<?> c = fansClubData.getClass();
            while (c != null && metaLevel == null) {
                try {
                    metaLevel = XposedHelpers.getStaticObjectField(c, FLD_META_LEVEL);
                } catch (Throwable ignored) {
                    c = c.getSuperclass();
                }
            }
            if (metaLevel == null) return;

            Object raw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaLevel, 0);
            if (!(raw instanceof Integer)) return;
            int level = (Integer) raw;
            if (level < MIN_LEVEL || level > MAX_LEVEL) return;
            if (level == TO_LEVEL) return;

            XposedHelpers.callMethod(node, MTH_NODE_SET, metaLevel, TO_LEVEL);
            XposedBridge.log(TAG + ": patched meta_level " + level + " -> " + TO_LEVEL);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchLevel error: " + t);
        }
    }

    /** UserBadge.icons(Map) 里所有 IImageModel 的 uri/urls 换成 TO_LEVEL 版本 */
    private void patchBadge(Object fansClubData) {
        try {
            Object badge = XposedHelpers.callMethod(fansClubData, "Lr");
            if (badge == null) return;

            Object iconsObj;
            try {
                iconsObj = XposedHelpers.getObjectField(badge, "icons");
            } catch (Throwable t) {
                return;
            }
            if (!(iconsObj instanceof Map)) return;

            int changed = 0;
            for (Object v : ((Map<?, ?>) iconsObj).values()) {
                if (v != null && patchImageModel(v)) changed++;
            }
            if (changed > 0)
                XposedBridge.log(TAG + ": badge icons patched count=" + changed);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchBadge error: " + t);
        }
    }

    private boolean patchImageModel(Object model) {
        try {
            Object uriObj = XposedHelpers.callMethod(model, "getUri");
            if (!(uriObj instanceof String)) return false;
            String uri = (String) uriObj;
            if (!uri.contains("fansclub")) return false;

            boolean changed = false;

            String newUri = rewriteUri(uri);
            if (newUri != null) {
                try {
                    XposedHelpers.callMethod(model, "setUri", newUri);
                    changed = true;
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": setUri failed: " + t);
                }
            }

            try {
                Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
                if (urlsObj instanceof List) {
                    List<String> neu = new ArrayList<>();
                    boolean listChanged = false;
                    for (Object u : (List<?>) urlsObj) {
                        if (u instanceof String) {
                            String su = (String) u;
                            String nu = rewriteUri(su);
                            if (nu != null) {
                                neu.add(nu);
                                listChanged = true;
                            } else {
                                neu.add(su);
                            }
                        }
                    }
                    if (listChanged) {
                        try {
                            XposedHelpers.callMethod(model, "x6", neu);
                            changed = true;
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + ": setUrls failed: " + t);
                        }
                    }
                }
            } catch (Throwable ignored) { }

            if (changed)
                XposedBridge.log(TAG + ": img " + uri + " -> " + newUri);
            return changed;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchImageModel error: " + t);
            return false;
        }
    }

    /** 只在命中已知粉丝团灯牌命名时改写；返回 null 表示不改 */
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

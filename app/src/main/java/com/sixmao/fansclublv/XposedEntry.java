package com.sixmao.fansclublv;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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

    private static ClassLoader sCl = null;
    private static boolean sHooked = false;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": loaded, process=" + lpparam.processName);

        hookConverter();
        if (!sHooked) {
            hookFansClubDataClass();
        }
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
                    } catch (Throwable ignored) {
                    }
                }
            };
            int n = 0;
            for (Method m : cls.getDeclaredMethods()) {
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

    /** 把 UserBadge.icons 里所有 IImageModel 的 uri/urls 改成 TO_LEVEL 版本 */
    private void patchBadge(Object fansClubData) {
        try {
            Object badge = XposedHelpers.callMethod(fansClubData, "Lr");
            if (badge == null) return;

            // UserBadge.icons 是 public Map
            Object iconsObj = null;
            try {
                iconsObj = XposedHelpers.getObjectField(badge, "icons");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": get icons failed: " + t);
                return;
            }
            if (!(iconsObj instanceof Map)) return;

            Map<?, ?> icons = (Map<?, ?>) iconsObj;
            int changed = 0;
            for (Object v : icons.values()) {
                if (v == null) continue;
                if (patchImageModel(v)) changed++;
            }
            if (changed > 0) {
                XposedBridge.log(TAG + ": badge icons patched, count=" + changed);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchBadge error: " + t);
        }
    }

    /** 改写单个 IImageModel 的 uri + urls */
    private boolean patchImageModel(Object model) {
        try {
            Object uriObj = XposedHelpers.callMethod(model, "getUri");
            if (!(uriObj instanceof String)) return false;
            String uri = (String) uriObj;
            if (!uri.contains("fansclub")) return false;

            String newUri = rewriteUri(uri);
            boolean changed = false;

            if (newUri != null && !newUri.equals(uri)) {
                try {
                    XposedHelpers.callMethod(model, "setUri", newUri);
                    changed = true;
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": setUri failed: " + t);
                }
            }

            // 同步改 urls 列表
            try {
                Object urlsObj = XposedHelpers.callMethod(model, "getUrls");
                if (urlsObj instanceof List) {
                    List<?> urls = (List<?>) urlsObj;
                    List<String> neu = new ArrayList<>();
                    boolean listChanged = false;
                    for (Object u : urls) {
                        if (u instanceof String) {
                            String su = (String) u;
                            String nu = rewriteUri(su);
                            if (nu != null && !nu.equals(su)) {
                                neu.add(nu);
                                listChanged = true;
                                continue;
                            }
                            neu.add(su);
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
            } catch (Throwable ignored) {
            }

            if (changed) {
                XposedBridge.log(TAG + ": imageModel " + uri + " -> " + newUri);
            }
            return changed;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchImageModel error: " + t);
            return false;
        }
    }

    /** 把 uri 里的等级位换成 TO_LEVEL */
    private static String rewriteUri(String uri) {
        if (uri == null) return null;
        String out = uri;

        // ranklist_fansclub_pop_super_badge_5.png / _5_xmp.png
        out = out.replaceAll("badge_(\\d+)(_xmp)?\\.png", "badge_" + TO_LEVEL + "$2.png");

        // fansclub_live_luna_badge_v4_5_xmp.png / _v5_5_xmp / _with_tail_5_xmp
        out = out.replaceAll("luna_badge(?:_(v\\d+|with_tail))?_(\\d+)_xmp\\.png",
                "luna_badge_$1_" + TO_LEVEL + "_xmp.png");

        // 处理不带 v 前缀简写
        out = out.replaceAll("luna_badge_" + TO_LEVEL + "_(\\d+)_xmp",
                "luna_badge_" + TO_LEVEL + "_xmp_marker_" + TO_LEVEL + "_$1");

        // 兜底：把任意 _<数字>_xmp 换成 _12_xmp（仅限 fansclub 图片）
        if (out.equals(uri) && uri.contains("fansclub") && uri.contains(".png")) {
            out = uri.replaceAll("_(\\d{1,2})(_xmp)?\\.png", "_" + TO_LEVEL + "$2.png");
        }

        if (out.equals(uri)) return null;
        return out;
    }
}

package com.sixmao.fansclublv;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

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

    private static final String CLS_IMG_MODEL = "com.bytedance.android.live.api.IImageModel";
    private static final String MTH_GET_URI = "getUri";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String FLD_META_LEVEL = "meta_level";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static ClassLoader sCl = null;
    private static boolean sHooked = false;
    private static boolean sImgHooked = false;

    private static Object getResult(Object param) {
        try {
            Field f = param.getClass().getField("result");
            return f.get(param);
        } catch (Throwable t) {
            try {
                Method m = param.getClass().getMethod("getResult");
                return m.invoke(param);
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        sCl = lpparam.classLoader;
        XposedBridge.log(TAG + ": loaded, process=" + lpparam.processName);

        hookConverter();
        hookImageModel();
        if (!sHooked) {
            hookFansClubDataClass();
        }
    }

    /** hook IImageModel.getUri()：把图标 uri 里的等级位换成 TO_LEVEL */
    private void hookImageModel() {
        if (sImgHooked) return;
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_IMG_MODEL, sCl);
            if (cls == null) {
                XposedBridge.log(TAG + ": IImageModel null");
                return;
            }
            XposedBridge.hookAllMethods(cls, MTH_GET_URI, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object ret = getResult(param);
                        if (!(ret instanceof String)) return;
                        String uri = (String) ret;
                        if (!uri.contains("fansclub")) return;

                        String neu = rewriteUri(uri);
                        if (neu == null || neu.equals(uri)) return;

                        setResultStr(param, neu);
                        XposedBridge.log(TAG + ": uri " + uri + " -> " + neu);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": getUri error: " + t);
                    }
                }
            });
            sImgHooked = true;
            XposedBridge.log(TAG + ": IImageModel.getUri hooked");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookImageModel failed: " + t);
        }
    }

    private static void setResultStr(Object param, String value) {
        try {
            Field f = param.getClass().getField("result");
            f.set(param, value);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Method m = param.getClass().getMethod("setResult", Object.class);
            m.invoke(param, value);
        } catch (Throwable ignored) {
        }
    }

    /** 把 uri 里的 _<数字>_xmp / _<数字>.png / _v4_<数字>_xmp 等统一换成 TO_LEVEL */
    private static String rewriteUri(String uri) {
        String out = uri;

        // ranklist_fansclub_pop_super_badge_5.png -> _12.png
        // ranklist_fansclub_pop_super_badge_5_xmp.png -> _12_xmp.png
        out = out.replaceAll("badge_(\\d+)(_xmp)?\\.png", "badge_" + TO_LEVEL + "$2.png");

        // fansclub_live_luna_badge_v4_5_xmp.png -> _v4_12_xmp.png
        // fansclub_live_luna_badge_with_tail_5_xmp.png -> _with_tail_12_xmp.png
        // fansclub_live_luna_badge_v5_5_xmp.png
        out = out.replaceAll("luna_badge(?:_(?:v\\d+|with_tail))?_(\\d+)_xmp\\.png",
                "luna_badge$1_" + TO_LEVEL + "_xmp.png");

        if (out.equals(uri)) return null;
        return out;
    }

    private void hookConverter() {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(CLS_CONVERTER, sCl);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": findClass " + CLS_CONVERTER + " failed: " + t);
            return;
        }
        if (cls == null) {
            XposedBridge.log(TAG + ": " + CLS_CONVERTER + " is null");
            return;
        }

        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args == null) return;
                    for (Object arg : param.args) {
                        if (arg != null && isFansClubData(arg)) {
                            patchLevel(arg);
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
            XposedBridge.log(TAG + ": fallback, FansClubData = " + cls);

            XC_MethodHook hook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        patchLevel(param.thisObject);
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
            XposedBridge.log(TAG + ": fallback hooked " + n + " no-arg methods");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fallback failed: " + t);
        }
    }

    private void patchLevel(Object fansClubData) {
        try {
            Object node = XposedHelpers.callMethod(fansClubData, "getDataNode");
            if (node == null) return;

            Class<?> clsData = fansClubData.getClass();
            Object metaLevel = null;
            Class<?> c = clsData;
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
}

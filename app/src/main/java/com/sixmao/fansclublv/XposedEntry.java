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

    private static final String CLS_MODEL = "X.0JIr";
    private static final String FLD_MODEL_LEVEL = "z";
    private static final String FLD_MODEL_NAME = "v";
    private static final String FLD_MODEL_A = "A";
    private static final String FLD_MODEL_B = "B";
    private static final String FLD_MODEL_C = "C";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";
    private static final String FLD_META_LEVEL = "meta_level";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static ClassLoader sCl = null;
    private static boolean sHooked = false;

    /** 用反射拿 MethodHookParam.result，避开 API stub 字段访问问题 */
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

    private static void setResult(Object param, Object value) {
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

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object ret = getResult(param);
                    if (ret == null) return;
                    if (!CLS_MODEL.equals(ret.getClass().getName())) return;

                    int cur = XposedHelpers.getIntField(ret, FLD_MODEL_LEVEL);
                    if (cur < MIN_LEVEL || cur > MAX_LEVEL) return;
                    if (cur == TO_LEVEL) return;

                    Object v = XposedHelpers.getObjectField(ret, FLD_MODEL_NAME);
                    Object a = XposedHelpers.getObjectField(ret, FLD_MODEL_A);
                    Object b = XposedHelpers.getObjectField(ret, FLD_MODEL_B);
                    Object c = XposedHelpers.getObjectField(ret, FLD_MODEL_C);

                    Class<?> mc = ret.getClass();
                    Constructor<?> ctor = null;
                    for (Constructor<?> ct : mc.getDeclaredConstructors()) {
                        Class<?>[] ps = ct.getParameterTypes();
                        if (ps.length == 5 && ps[0] == String.class && ps[1] == int.class) {
                            ctor = ct;
                            break;
                        }
                    }
                    if (ctor == null) {
                        XposedBridge.log(TAG + ": no matching ctor");
                        return;
                    }
                    ctor.setAccessible(true);
                    setResult(param, ctor.newInstance(v, TO_LEVEL, a, b, c));
                    XposedBridge.log(TAG + ": rebuilt model " + cur + " -> " + TO_LEVEL);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": after error: " + t);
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

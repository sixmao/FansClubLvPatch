package com.sixmao.fansclublv;

import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * 抖音粉丝团等级显示替换模块
 *
 * 基于 抖音 41.4.0（versionCode 410401）真实反编译结果：
 *
 *   FansClubData.<clinit>:
 *     meta_level = new 1GcV("level", 2, 1Fia.LIZJ, null);
 *
 *   X.0Hon.LIZIZ(LX/08kV;)LX/0JIr;   <- 粉丝团数据转 UI 模型的唯一转换器
 *     int r7 = ((Integer) r12.getDataNode().LJII(FansClubData.meta_level, 0)).intValue();
 *     return new 0JIr(r6, r7, r8, r9, r10);   // 第二项就是页面显示的等级
 *
 *   LX/1GcT;（ModelX DataNode）
 *     LJII(LX/07Uv;Ljava/lang/Object;)Ljava/lang/Object;   <- 读
 *     LJIJ(LX/07Uv;Ljava/lang/Object;)V                    <- 写
 *
 * 策略：在 X.0Hon.LIZIZ 执行前，把 FansClubData 的 level 11 改写为 12，
 *      其他等级原样保留。所有粉丝团场景都经过该转换器，故一处生效全局。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = "FansClubLvPatch";

    private static final String TARGET_PACKAGE = "com.ss.android.ugc.aweme";

    /** 等级范围 [MIN_LEVEL, MAX_LEVEL] 全部替换为 TO_LEVEL */
    private static final int MIN_LEVEL = 0;
    private static final int MAX_LEVEL = 20;
    private static final int TO_LEVEL = 16;

    /** 转换器可能的类名写法（X.0Hon 对应 descriptor LX/0Hon;） */
    private static final String[] CONVERTER_NAMES = {
            "X.0Hon",
            "X/0Hon",
            "0Hon"
    };

    private static final String MTH_CONVERTER = "LIZIZ";

    private static final String CLS_FANSCLUBDATA =
            "com.bytedance.android.live.base.model.user.FansClubData";

    private static final String FLD_META_LEVEL = "meta_level";
    private static final String MTH_NODE_GET = "LJII";
    private static final String MTH_NODE_SET = "LJIJ";

    private static boolean sHooked = false;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {

        XposedBridge.log(TAG + ": load -> " + lpparam.packageName);

        if (!TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        // === 主路：hook 转换器 X.0Hon.LIZIZ ===
        for (String name : CONVERTER_NAMES) {
            try {
                Class<?> cls = XposedHelpers.findClass(name, lpparam.classLoader);
                if (cls == null) continue;

                hookConverter(cls);
                XposedBridge.log(TAG + ": converter hooked via \"" + name + "\"");
                sHooked = true;
                break;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": try \"" + name + "\" failed: " + t);
            }
        }

        if (!sHooked) {
            hookFansClubDataClass(lpparam);
        }
    }

    /** 给转换器挂 hook：所有名为 LIZIZ 的方法，第一个参数是 FansClubData */
    private void hookConverter(Class<?> cls) {
        XposedBridge.hookAllMethods(cls, MTH_CONVERTER, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args == null || param.args.length == 0) return;
                    Object data = param.args[0];
                    if (data == null) return;
                    if (!isFansClubData(data)) return;

                    patchLevel(data);
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": before error: " + t);
                }
            }
        });
    }

    private boolean isFansClubData(Object obj) {
        Class<?> c = obj.getClass();
        while (c != null) {
            if (CLS_FANSCLUBDATA.equals(c.getName())) return true;
            c = c.getSuperclass();
        }
        return false;
    }

    /** 兜底：转换器找不到时，挂 FansClubData 的无参 String getter 作为触发器 */
    private void hookFansClubDataClass(LoadPackageParam lpparam) {
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_FANSCLUBDATA, lpparam.classLoader);
            XposedBridge.log(TAG + ": fallback, FansClubData = " + cls);

            for (Method m : cls.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                patchLevel(param.thisObject);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    XposedBridge.log(TAG + ": fallback hook " + m.getName());
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": fallback failed: " + t);
        }
    }

    /** 把 FansClubData 的 level 从 11 改成 12 */
    private void patchLevel(Object fansClubData) {
        try {
            Object node = XposedHelpers.callMethod(fansClubData, "getDataNode");
            if (node == null) return;

            Class<?> clsData = fansClubData.getClass();
            Object metaLevel = XposedHelpers.getStaticObjectField(clsData, FLD_META_LEVEL);
            if (metaLevel == null) return;

            Object raw = XposedHelpers.callMethod(node, MTH_NODE_GET, metaLevel, 0);
            if (!(raw instanceof Integer)) return;

            int level = (Integer) raw;
            if (level < MIN_LEVEL || level > MAX_LEVEL) return;

            XposedHelpers.callMethod(node, MTH_NODE_SET, metaLevel, TO_LEVEL);

            XposedBridge.log(TAG + ": patched " + level + " -> " + TO_LEVEL);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": patchLevel error: " + t);
        }
    }
}
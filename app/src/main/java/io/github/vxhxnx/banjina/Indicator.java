package io.github.vxhxnx.banjina;

import android.content.Context;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Interface système : si l'option est activée, retire Banjina (et elle seule) du voyant caméra.
 * Les autres applis restent signalées.
 */
final class Indicator {
    static void hook(ClassLoader loader) {
        filter(loader, "com.android.systemui.privacy.AppOpsPrivacyItemMonitor", "getActivePrivacyItems");
        filter(loader, "com.android.systemui.appops.AppOpsControllerImpl", "getActiveAppOps");
        filter(loader, "com.android.systemui.appops.AppOpsControllerImpl", "getActiveAppOpsForUser");
    }

    private static void filter(ClassLoader loader, String type, String method) {
        try {
            int hooked = XposedBridge.hookAllMethods(XposedHelpers.findClass(type, loader), method,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.getResult() instanceof List) || !enabled()) return;
                                List<Object> kept = new ArrayList<>();
                                for (Object item : (List<?>) param.getResult()) {
                                    if (!Hook.PKG.equals(packageOf(item))) kept.add(item);
                                }
                                param.setResult(kept);
                            } catch (Throwable t) {
                                XposedBridge.log("Banjina: " + t);
                            }
                        }
                    }).size();
            XposedBridge.log("Banjina: " + method + " hooks=" + hooked);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
        }
    }

    private static boolean enabled() {
        Class<?> at = XposedHelpers.findClass("android.app.ActivityThread", null);
        Context app = (Context) XposedHelpers.callStaticMethod(at, "currentApplication");
        return app != null && Settings.Global.getInt(app.getContentResolver(), Hook.HIDE_DOT, 0) == 1;
    }

    private static String packageOf(Object item) {
        try { // PrivacyItem
            return (String) XposedHelpers.getObjectField(
                    XposedHelpers.getObjectField(item, "application"), "packageName");
        } catch (Throwable t) { // AppOpItem
            return (String) XposedHelpers.callMethod(item, "getPackageName");
        }
    }
}

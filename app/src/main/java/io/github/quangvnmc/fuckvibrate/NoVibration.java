package io.github.quangvnmc.fuckvibrate;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Completely disables Android vibration by no-oping the framework vibrator service in
 * system_server. No app is injected into and no sensor/sysfs/HAL file is touched.
 *
 * <p>Android 12+ uses {@code com.android.server.vibrator.VibratorManagerService}; Android 9–11
 * use {@code com.android.server.VibratorService}. Both are handled.</p>
 */
public final class NoVibration implements IXposedHookLoadPackage {

    private static final String TAG = "NoVibration";
    private static final String VMS_CLASS =
            "com.android.server.vibrator.VibratorManagerService";
    private static final String LEGACY_VIBRATOR_SERVICE =
            "com.android.server.VibratorService";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // system_server is reported to legacy modules as the "android" package.
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        if (hookModern(lpparam.classLoader)) {
            return;
        }
        hookLegacy(lpparam.classLoader);
    }

    /** Android 12 (API 31) and newer. */
    private static boolean hookModern(ClassLoader classLoader) {
        try {
            Class<?> vms = XposedHelpers.findClass(VMS_CLASS, classLoader);

            // Binder entry points (apps, SystemUI, Telecom, shell, accessibility, ...).
            noop(vms, "vibrate");
            noop(vms, "performHapticFeedback");
            noop(vms, "performHapticFeedbackForInputDevice");
            noop(vms, "startVendorVibrationSession");
            noop(vms, "startHapticGeneratorSession");

            // Internal funnels, covering LocalService / shell / haptic paths that may not go
            // through the public binder methods. Missing names simply find no methods.
            noop(vms, "vibrateInternal");
            noop(vms, "vibrateWithPermissionCheck");
            noop(vms, "vibrateWithoutPermissionCheck");
            noop(vms, "startVendorVibrationSessionInternal");
            noop(vms, "startHapticGeneratorSessionInternal");

            // Always-on effects must never be installed.
            XposedBridge.hookAllMethods(vms, "setAlwaysOnEffect", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(false);
                }
            });

            XposedBridge.log(TAG + ": VibratorManagerService hooks installed (Android 12+)");
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": VibratorManagerService not present: " + t);
            return false;
        }
    }

    /** Android 9–11 fallback: the old VibratorService, whose entry point is vibrate(...). */
    private static void hookLegacy(ClassLoader classLoader) {
        try {
            Class<?> service = XposedHelpers.findClass(LEGACY_VIBRATOR_SERVICE, classLoader);
            noop(service, "vibrate");
            XposedBridge.log(TAG + ": VibratorService hook installed (Android 9-11)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": failed to install any vibration hook: " + t);
        }
    }

    /** Makes every overload of the named method return immediately without doing anything. */
    private static void noop(Class<?> clazz, String methodName) {
        XposedBridge.hookAllMethods(clazz, methodName, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
            }
        });
    }
}

package io.github.quangvnmc.fuckvibrate;

import android.os.Build;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class FuckVibrate extends XposedModule {

    private static final String VIBRATOR_MANAGER_SERVICE =
            "com.android.server.vibrator.VibratorManagerService";
    private static final String LEGACY_VIBRATOR_SERVICE =
            "com.android.server.VibratorService";

    private static final int SCALE_MUTE = -100;

    private static final String[] MODERN_METHODS = {
            // Binder entry points.
            "vibrate",
            "performHapticFeedback",
            "performHapticFeedbackForInputDevice",
            "performHapticFeedbackWithEffect",
            "startVendorVibrationSession",
            "startHapticGeneratorSession",
            "setAlwaysOnEffect",

            // Internal funnels also used by system services and shell commands.
            "vibrateInternal",
            "vibrateWithPermissionCheck",
            "vibrateWithoutPermissionCheck",
            "performHapticFeedbackInternal",
            "performHapticFeedbackForInputDeviceInternal",
            "startVendorVibrationSessionInternal",
            "startHapticGeneratorSessionInternal",
    };

    private static final String[] LEGACY_METHODS = {
            "vibrate",
            "setAlwaysOnEffect",
    };

    private static final String EXTERNAL_VIBRATION_START = "onExternalVibrationStart";

    // Reference return types that callers treat as nullable (or whose state is optional).
    private static final Set<String> SAFE_REFERENCE_RETURN_TYPES = new HashSet<>(Arrays.asList(
            "android.os.ICancellationSignal",
            "android.os.IBinder",
            "com.android.server.vibrator.HalVibration",
            "com.android.server.vibrator.VendorVibrationSession",
            "android.os.ExternalVibrationScale"
    ));

    private boolean mInstalled;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            install(param.getClassLoader());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (!"android".equals(param.getPackageName())) {
            return;
        }
        ClassLoader classLoader = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                classLoader = param.getDefaultClassLoader();
            } catch (Throwable ignored) {
            }
        }
        if (classLoader == null) {
            classLoader = getClass().getClassLoader();
        }
        try {
            install(classLoader);
        } catch (Throwable ignored) {
        }
    }

    private synchronized void install(ClassLoader classLoader) {
        if (mInstalled) {
            return;
        }

        ClassLoader moduleLoader = getClass().getClassLoader();
        Class<?> service = findService(classLoader);
        if (service == null && moduleLoader != classLoader) {
            service = findService(moduleLoader);
        }
        if (service == null) {
            return;
        }

        boolean modern = VIBRATOR_MANAGER_SERVICE.equals(service.getName());
        int hooked = hookMethods(service, modern ? MODERN_METHODS : LEGACY_METHODS);
        hooked += hookExternalVibrationStart(service);

        if (hooked > 0) {
            mInstalled = true;
        }
    }

    private static Class<?> findService(ClassLoader classLoader) {
        if (classLoader == null) {
            return null;
        }
        Class<?> service = findClass(VIBRATOR_MANAGER_SERVICE, classLoader);
        return service != null ? service : findClass(LEGACY_VIBRATOR_SERVICE, classLoader);
    }

    private static Class<?> findClass(String name, ClassLoader classLoader) {
        try {
            return Class.forName(name, false, classLoader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int hookMethods(Class<?> clazz, String[] names) {
        Set<String> targets = new HashSet<>(Arrays.asList(names));
        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (Throwable ignored) {
            return 0;
        }

        int hooked = 0;
        for (Method method : methods) {
            if (!targets.contains(method.getName())
                    || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            Class<?> returnType = method.getReturnType();
            if (!isSafeReturnType(returnType)) {
                continue;
            }
            final Object result = defaultValue(returnType);
            try {
                hook(method)
                        .setId(hookId(method))
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> result);
                hooked++;
            } catch (Throwable ignored) {
            }
        }
        return hooked;
    }

    private static boolean isSafeReturnType(Class<?> type) {
        if (type == void.class || type == boolean.class || type == int.class) {
            return true;
        }
        return !type.isPrimitive() && SAFE_REFERENCE_RETURN_TYPES.contains(type.getName());
    }

    private int hookExternalVibrationStart(Class<?> service) {
        int hooked = 0;
        Set<Class<?>> visited = new HashSet<>();

        ClassLoader loader = service.getClassLoader();
        if (loader == null) {
            loader = getClass().getClassLoader();
        }
        Class<?> external = findClass(service.getName() + "$ExternalVibratorService", loader);
        if (external != null && visited.add(external)) {
            hooked += hookExternalVibrationStartOn(external);
        }

        try {
            for (Class<?> inner : service.getDeclaredClasses()) {
                if (visited.add(inner)) {
                    hooked += hookExternalVibrationStartOn(inner);
                }
            }
        } catch (Throwable ignored) {
        }
        return hooked;
    }

    private int hookExternalVibrationStartOn(Class<?> clazz) {
        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (Throwable ignored) {
            return 0;
        }

        int hooked = 0;
        for (Method method : methods) {
            if (!EXTERNAL_VIBRATION_START.equals(method.getName())
                    || method.isSynthetic() || method.isBridge()) {
                continue;
            }

            Class<?> returnType = method.getReturnType();
            try {
                if (returnType == int.class) {
                    hook(method)
                            .setId(hookId(method))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> SCALE_MUTE);
                    hooked++;
                } else if (!returnType.isPrimitive()) {
                    hook(method)
                            .setId(hookId(method))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> mutedExternalVibrationScale(returnType, chain));
                    hooked++;
                }
            } catch (Throwable ignored) {
            }
        }
        return hooked;
    }

    /**
     * Always returns a muted scale. Prefer a freshly constructed muted instance; if the
     * scale class shape changed, fall back to muting the scale returned by the original method.
     */
    private static Object mutedExternalVibrationScale(Class<?> scaleClass,
            XposedInterface.Chain chain) {
        try {
            return createMutedExternalVibrationScale(scaleClass);
        } catch (Throwable createFailure) {
            try {
                Object original = chain.proceed();
                if (original != null) {
                    muteExternalVibrationScale(original);
                }
                return original;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static Object createMutedExternalVibrationScale(Class<?> scaleClass) throws Exception {
        Constructor<?> constructor = scaleClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object scale = constructor.newInstance();
        muteExternalVibrationScale(scale);
        return scale;
    }

    private static void muteExternalVibrationScale(Object scale) throws Exception {
        Class<?> scaleClass = scale.getClass();
        Field level = findField(scaleClass, "scaleLevel");
        if (level == null) {
            throw new IllegalStateException(scaleClass.getName() + " has no scaleLevel field");
        }
        level.setAccessible(true);
        if (level.getType() == int.class) {
            level.setInt(scale, SCALE_MUTE);
        } else {
            Object muted = findNamedConstant(level.getType(), "SCALE_MUTE");
            if (muted == null) {
                throw new IllegalStateException(
                        "No SCALE_MUTE constant in " + level.getType().getName());
            }
            level.set(scale, muted);
        }

        // Zero every instance float scale field (future Android versions may add/rename them).
        for (Field field : scaleClass.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == float.class) {
                field.setAccessible(true);
                field.setFloat(scale, 0f);
            }
        }
    }

    private static Object findNamedConstant(Class<?> type, String name) {
        if (type.isEnum()) {
            for (Object constant : type.getEnumConstants()) {
                if (constant instanceof Enum<?> && name.equals(((Enum<?>) constant).name())) {
                    return constant;
                }
            }
            return null;
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) || !name.equals(field.getName())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(null);
                    if (value != null && type.isInstance(value)) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object defaultValue(Class<?> type) {
        if (type == void.class || !type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> current = clazz; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static String hookId(Method method) {
        StringBuilder id = new StringBuilder(method.getDeclaringClass().getName())
                .append('#').append(method.getName()).append('(');
        Class<?>[] parameters = method.getParameterTypes();
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                id.append(',');
            }
            id.append(parameters[i].getName());
        }
        return id.append(')').toString();
    }
}

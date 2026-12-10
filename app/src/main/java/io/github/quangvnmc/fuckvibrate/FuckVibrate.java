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
import io.github.libxposed.api.XposedModuleInterface;

public final class FuckVibrate extends XposedModule {

    private static final String VIBRATOR_MANAGER_SERVICE =
            "com.android.server.vibrator.VibratorManagerService";
    private static final String LEGACY_VIBRATOR_SERVICE =
            "com.android.server.VibratorService";

    private static final int SCALE_MUTE = -100;

    private static final String[] MODERN_METHODS = {

            "vibrate",
            "performHapticFeedback",
            "performHapticFeedbackForInputDevice",
            "startVendorVibrationSession",

            "vibrateInternal",
            "vibrateWithPermissionCheck",
            "vibrateWithoutPermissionCheck",
            "performHapticFeedbackInternal",
            "performHapticFeedbackForInputDeviceInternal",
            "startVendorVibrationSessionInternal",

            "setAlwaysOnEffect",
    };

    private static final String[] LEGACY_METHODS = {
            "vibrate",
            "setAlwaysOnEffect",
    };

    private static final String EXTERNAL_VIBRATION_START = "onExternalVibrationStart";

    private boolean mInstalled;

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        install(param.getClassLoader());
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if ("android".equals(param.getPackageName())) {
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
            install(classLoader);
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

        mInstalled = true;
        boolean modern = VIBRATOR_MANAGER_SERVICE.equals(service.getName());
        hookMethods(service, modern ? MODERN_METHODS : LEGACY_METHODS);
        hookExternalVibrationStart(service);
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

    private void hookMethods(Class<?> clazz, String[] names) {
        Set<String> targets = new HashSet<>(Arrays.asList(names));

        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (Throwable ignored) {
            return;
        }

        for (Method method : methods) {
            if (!targets.contains(method.getName()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            final Object result = defaultValue(method.getReturnType());
            try {
                hook(method)
                        .setId(hookId(method))
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> result);
            } catch (Throwable ignored) {

            }
        }
    }

    private void hookExternalVibrationStart(Class<?> service) {
        Set<Class<?>> visited = new HashSet<>();

        ClassLoader loader = service.getClassLoader();
        if (loader == null) {
            loader = getClass().getClassLoader();
        }
        Class<?> external = findClass(service.getName() + "$ExternalVibratorService", loader);
        if (external != null) {
            visited.add(external);
            hookExternalVibrationStartOn(external);
        }

        try {
            for (Class<?> inner : service.getDeclaredClasses()) {
                if (visited.add(inner)) {
                    hookExternalVibrationStartOn(inner);
                }
            }
        } catch (Throwable ignored) {

        }
    }

    private void hookExternalVibrationStartOn(Class<?> clazz) {
        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (Throwable ignored) {
            return;
        }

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
                } else if (!returnType.isPrimitive()) {

                    final Object fallback = createMutedExternalVibrationScale(returnType);
                    hook(method)
                            .setId(hookId(method))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> mutedExternalVibrationScale(returnType, fallback));
                }

            } catch (Throwable ignored) {

            }
        }
    }

    private static Object mutedExternalVibrationScale(Class<?> scaleClass, Object fallback) {
        try {
            return createMutedExternalVibrationScale(scaleClass);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object createMutedExternalVibrationScale(Class<?> scaleClass) throws Exception {
        Constructor<?> constructor = scaleClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object scale = constructor.newInstance();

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

        for (Field field : scaleClass.getDeclaredFields()) {
            if (field.getType() != float.class) {
                continue;
            }
            String name = field.getName();
            if ("adaptiveHapticsScale".equals(name) || "scaleFactor".equals(name)) {
                field.setAccessible(true);
                field.setFloat(scale, 0f);
            }
        }

        return scale;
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

# Keep the libxposed entry class and callbacks referenced from META-INF/xposed/java_init.list.
-dontwarn io.github.libxposed.annotation.**
-keep,allowoptimization public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
    public *;
}

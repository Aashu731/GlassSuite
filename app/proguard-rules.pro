# libxposed API 102 entry point rules
-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# Keep GlassSuite module & settings reflection fields intact
-keep class com.glasssuite.xposed.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Skysplit 2.0 ProGuard / R8 rules (hardened for AGP 9.x R8 full mode)

# Keep generic signatures, annotations, and nested class metadata required by
# kotlinx.serialization (including private nested DTOs), WorkManager, and OkHttp.
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature

# Kotlinx Serialization
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.brunoalumn.skysplit.**$$serializer { *; }
-keepclassmembers class io.github.brunoalumn.skysplit.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.brunoalumn.skysplit.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# Preserve @Serializable enum classes and their exact constant names (serialized by
# kotlinx.serialization and matched by AppStore.decodeAppSettingsTolerant).
-keepclassmembers @kotlinx.serialization.Serializable enum io.github.brunoalumn.skysplit.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep,allowoptimization @kotlinx.serialization.Serializable enum io.github.brunoalumn.skysplit.**

# Preserve non-@Serializable enums persisted by .name across Intent extras & SharedPreferences
-keepclassmembers enum io.github.brunoalumn.skysplit.core.model.SkysplitTab {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum io.github.brunoalumn.skysplit.widget.WidgetHorizon {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# WorkManager CoroutineWorkers (instantiated reflectively by WorkerFactory)
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class io.github.brunoalumn.skysplit.data.work.SkysplitBackgroundWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Home-screen AppWidgetProviders (instantiated reflectively by Android from AndroidManifest.xml)
-keep class io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider {
    public <init>();
}
-keep class io.github.brunoalumn.skysplit.widget.SparklineWidgetProvider {
    public <init>();
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Strip verbose/debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

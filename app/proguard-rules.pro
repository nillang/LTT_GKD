# MLKit
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }

# Moshi（KSP codegen）：只保留 @JsonClass 标注的类型与其注解，去掉全局 <fields> keep
-keepclassmembers class * {
    @com.squareup.moshi.JsonClass *;
}
-keep @com.squareup.moshi.JsonClass class * { *; }

# Moshi 反射枚举：EnumJsonAdapter 通过 Class.getField(常量名) 读取枚举常量，
# 缺此规则时 R8 会重命名/裁掉 LOCAL 等字段，导致启动即 AssertionError: Missing field
-keepclassmembers enum * {
    *;
}

# Kotlin Metadata
-keep class kotlin.Metadata { *; }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# DataStore
-keep class androidx.datastore.** { *; }

# Application & 保留入口
-keep class com.ltt.gkd.App { *; }
-keep class com.ltt.gkd.service.SkipAccessibilityService { *; }

# Moshi 反射回退（KSP 生成的 adapter 已覆盖，此为兜底）
-keep class com.squareup.moshi.adapters.** { *; }

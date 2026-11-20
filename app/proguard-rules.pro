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

# Shizuku UserService（§5.64）：由 Shizuku 在特权进程里通过 Class.newInstance() 反射实例化。
# R8 看不到任何 new 调用，会删掉构造器并重命名类，实测报
# `InstantiationException: java.lang.Class<B3.w> cannot be instantiated`，
# 导致 pm grant / cmd notification 等特权命令全部失败（release 包静默不生效）。
-keep class com.ltt.gkd.service.ShellServiceImpl { <init>(); *; }
-keep interface com.ltt.gkd.service.IShellService { *; }
-keep class com.ltt.gkd.service.IShellService$Stub { *; }
-keep class com.ltt.gkd.service.IShellService$Stub$Proxy { *; }

# S4：UiAutomation 常驻 UserService（同样由 Shizuku 反射实例化，R8 看不到 new 调用）
-keep class com.ltt.gkd.automation.AutomationServiceImpl { <init>(); *; }
-keep interface com.ltt.gkd.service.IUiAutomationService { *; }
-keep class com.ltt.gkd.service.IUiAutomationService$Stub { *; }
-keep class com.ltt.gkd.service.IUiAutomationService$Stub$Proxy { *; }
-keep interface com.ltt.gkd.service.IUiAutomationCallback { *; }
-keep class com.ltt.gkd.service.IUiAutomationCallback$Stub { *; }
-keep class com.ltt.gkd.service.IUiAutomationCallback$Stub$Proxy { *; }
# Shizuku 客户端（binder 通过 ContentProvider 暴露，反射面需保留）
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**

# Moshi 反射回退（KSP 生成的 adapter 已覆盖，此为兜底）
-keep class com.squareup.moshi.adapters.** { *; }

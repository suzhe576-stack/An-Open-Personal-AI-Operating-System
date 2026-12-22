# Desk Hub V1 默认不混淆（release 未开启 minify）。
# 如后续开启 minify，请保留 ML Kit / OkHttp 相关类。
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

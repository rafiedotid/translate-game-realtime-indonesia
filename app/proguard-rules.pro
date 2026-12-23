# ML Kit / Play services membawa consumer rules sendiri; jaga refleksi
# dan JNI translate supaya tidak ke-obfuscate R8.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
-keep class com.google.android.gms.vision.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

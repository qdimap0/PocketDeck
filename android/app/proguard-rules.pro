
# Google Code Scanner / ML Kit (QR pairing): its components are found by class name through
# manifest meta-data (ComponentRegistrar) and reflection. Without these rules the release build
# crashes with a NullPointerException as soon as the scanner starts.
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_code_scanner.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.firebase.components.** { *; }
-dontwarn com.google.mlkit.**

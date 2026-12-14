# Kineto release shrinking rules.
#
# Nothing in Kineto uses reflection for its own routing: the server routes are plain
# Kotlin lambdas, and JSON is built with the platform org.json classes. These rules keep
# the libraries that do resolve classes or members at runtime, so a shrunk build behaves
# exactly like a debug build.

# ------------------------------------------------------------------ embedded server

# Ktor loads plugins, engines and coroutine helpers by name.
-keep class io.ktor.** { *; }
-keepclassmembers class io.ktor.** { volatile <fields>; }
-keep class kotlinx.coroutines.** { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }

# ------------------------------------------------------------------ QR codes

# ZXing looks up formats and hint maps through reflection.
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**

# ------------------------------------------------------------------ JSON

# org.json is a platform API. Keep the calls that the server builds bodies with.
-keep class org.json.** { *; }

# ------------------------------------------------------------------ phone to phone

# Nearby Connections resolves its own callbacks by name.
-keep class com.google.android.gms.nearby.** { *; }
-dontwarn com.google.android.gms.**

# ------------------------------------------------------------------ app models

# Queued items cross the service and the UI, and NFC payloads are parsed from strings.
-keep class com.example.kineto.model.** { *; }
-keep class com.example.kineto.network.LanPeer { *; }
-keep class com.example.kineto.nfc.** { *; }

# ------------------------------------------------------------------ general

-keepattributes *Annotation*, InnerClasses, Signature, Exceptions

-dontwarn org.slf4j.**
-dontwarn io.ktor.**
-dontwarn kotlinx.**

# Don't obfuscate code
-dontobfuscate

# Our code
-keep class app.kynthos.stream.binding.input.evdev.* {*;}

# KeyMapper - keep all VK_* fields for reflection
-keep class app.kynthos.stream.utils.KeyMapper {*;}

# KeyConfigHelper - keep classes and fields for Gson
-keep class app.kynthos.stream.utils.KeyConfigHelper {*;}
-keep class app.kynthos.stream.utils.KeyConfigHelper$ShortcutFile {*;}
-keep class app.kynthos.stream.utils.KeyConfigHelper$Shortcut {*;}

# Keep TensorFlow Lite GPU delegate classes that R8 might incorrectly remove
-keep class org.tensorflow.lite.gpu.** { *; }
-keep class org.opencv.** { *; }

# Profiles
-keep class app.kynthos.stream.profiles.ProfilesManager$ProfilesData {*;}
-keep class app.kynthos.stream.profiles.SettingsProfile {*;}

# Stream engine
-keep class app.kynthos.stream.nvstream.jni.* {*;}

# Okio
-keep class sun.misc.Unsafe {*;}
-dontwarn java.nio.file.*
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okio.**

# BouncyCastle
-keep class org.bouncycastle.jcajce.provider.asymmetric.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.util.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.* {*;}
-keep class org.bouncycastle.jcajce.provider.digest.** {*;}
-keep class org.bouncycastle.jcajce.provider.symmetric.** {*;}
-keep class org.bouncycastle.jcajce.spec.* {*;}
-keep class org.bouncycastle.jce.** {*;}
-dontwarn javax.naming.**

# jMDNS
-dontwarn javax.jmdns.impl.DNSCache
-dontwarn org.slf4j.**

# MPAndroidChart
-keep class com.github.mikephil.charting.** { *; }
-dontwarn com.github.mikephil.charting.**
# Kynthos tab: KynthosApi response classes are filled in by Gson
-keep class app.kynthos.home.KynthosApi$* {*;}
# Gson in the rest of app.kynthos.home (saved endpoints, adapters, sketches, tonight row...):
# keep field names so saved JSON reads back after an update, and keep generic signatures so
# TypeToken<List<X>> stays a List<X>. Without these, EndpointStore.adapters() returned raw
# maps and KynthosWake.homeMacs crashed with ClassCastException on the Note20 (2026-12-11).
-keepattributes Signature
# Gson builds these classes by their no-arg constructor: keep it, or R8 removes it and /pc/info fails
# to parse (EndpointStore$Adapter, 2026-12-13), which silently stopped wake data being saved.
-keepclassmembers class app.kynthos.home.** { <init>(); }
# KynthosHardware (lights, fans) is filled by Gson with List<Part>/List<Effect>/Map fields: keep it whole,
# or R8 drops the generic signatures and the Lights page crashes (ClassCastException, 2026-12-13).
-keep class app.kynthos.home.KynthosHardware$* {*;}
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers class app.kynthos.home.** { !static !transient <fields>; }

# Reached by class name from PhoneHooks (the phone-only screens, absent in the TV build).
-keep class app.kynthos.home.WallEditorActivity { public static void open(android.content.Context); }
-keep class app.kynthos.home.ScreensaverSettingsActivity { public static void open(android.content.Context); }
# Round 65 screens (PhoneHooks.WALL_STUDIO, TV_SETTINGS): without these R8 strips open() and the TV tab says
# "not in this build yet" (found on 0449, 2026-11-15).
-keep class app.kynthos.home.WallStudioActivity { public static void open(android.content.Context); }
-keep class app.kynthos.home.TvSettingsActivity { public static void open(android.content.Context); }

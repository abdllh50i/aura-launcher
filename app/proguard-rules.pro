# Aura launcher — no reflection-heavy libraries are used, defaults are enough.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Views inflated from XML by name
-keep class com.abdllh.aura.ui.** { *; }

# Notification listener is bound by the system
-keep class com.abdllh.aura.media.AuraNotificationListener { *; }

# BRouter (offline routing): a profile names its path model class ("---model:btools.router.KinematicModel"),
# which the engine creates by name; the engine is kept whole (it is small)
-keep class btools.** { *; }
-dontwarn btools.**

# Valhalla's library: its symbols name this class and these methods (nav/route)
-keep class com.valhalla.valhalla.ValhallaKotlin { *; }
# the assistant's ear: libaura-ear.so finds its methods by their names (tools/ear/ear_jni.c)
-keepclasseswithmembernames class com.abdllh.aura.voice.Ear* { native <methods>; }
# its log names the kind of a request, and nothing of what was said
-keepnames class com.abdllh.aura.voice.Command$*

# The map's glass (nav/MapGlass) finds the library's renderer in its view by the field's type
-keepclassmembers class com.mapbox.mapboxsdk.maps.MapView { com.mapbox.mapboxsdk.maps.renderer.MapRenderer *; }
-keep class com.mapbox.mapboxsdk.maps.renderer.MapRenderer { *; }

# UniFFI Kotlin bindings + JNA bridge.
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure { <fields>; <methods>; }
-keepclassmembers class * extends com.sun.jna.Callback { *; }
-keepclassmembers class * implements com.sun.jna.Library { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

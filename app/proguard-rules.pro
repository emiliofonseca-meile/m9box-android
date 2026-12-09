# M9 Box - R8 keep rules for the store build
# SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
#
# Google Play's DEX code optimization check wants at least 25% obfuscation, shrinking and
# optimization (enforced from February 2027). First round, lowest risk: the app's own code
# (Nextcloud upstream + M9 Box) stays whole, as it was without R8, so its reflection, Gson
# models, WorkManager class names, EventBus, JNI and SSO serialization keep working and stack
# traces stay readable. R8 renames, shrinks and optimizes the libraries, which ship their own
# consumer rules. The libraries below do reflection without shipping rules, so they are kept.

-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable

# App code, including the Nextcloud android-library and android-common (same packages)
-keep class com.owncloud.android.** { *; }
-keep class com.nextcloud.** { *; }
-keep class com.nmc.** { *; }
-keep class org.nextcloud.** { *; }
-keep class thirdparties.** { *; }

# ical4j: ServiceLoader factories and the classes named in ical4j.properties (DAVx5 keeps it too)
-keep class net.fortuna.ical4j.** { *; }
-dontwarn java.time.zone.ZoneRulesProvider
-dontwarn org.joda.convert.ToString

# ez-vcard: scribes, properties and parameters are looked up by reflection
-keep class ezvcard.** { *; }

# Optional integrations of the kept libraries. These classes were never on the classpath, before
# R8 either: the code that needs them only fails if called, and the app does not call it.
-dontwarn aQute.bnd.annotation.**
-dontwarn javax.servlet.**
-dontwarn com.github.benmanes.caffeine.**
-dontwarn groovy.**
-dontwarn org.codehaus.groovy.**
-dontwarn org.jparsec.**
-dontwarn java.beans.**
-dontwarn com.fasterxml.jackson.**
-dontwarn com.google.re2j.**
-dontwarn org.python.**
-dontwarn org.jaxen.**
-dontwarn java.rmi.**
-dontwarn javax.swing.**
-dontwarn org.apache.xml.utils.**
-dontwarn com.sun.org.apache.xml.internal.**
-dontwarn org.zeroturnaround.javarebel.**

# Legacy WebDAV stack of the Nextcloud library: class lookups by name
-keep class org.apache.jackrabbit.webdav.** { *; }
-keep class org.apache.commons.httpclient.** { *; }
-keep class org.apache.commons.logging.** { *; }

# M9 Box: the release build keeps no log line in logcat at any level. The Conversas code logs tokens, user ids and
# websocket frames at v/d/i, and its w/e lines print exceptions (e.message, e) that carry the host name of the
# account's server (UnknownHostException). Crash reports do not depend on these calls.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}

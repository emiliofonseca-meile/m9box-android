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

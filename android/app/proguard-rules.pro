# Started by TV Home's service inside the TV's debugging shell via app_process; nothing in the app calls main().
-keep class com.mytvhome.adb.KeyInjector { public static void main(java.lang.String[]); }

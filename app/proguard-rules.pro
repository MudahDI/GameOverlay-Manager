# Keep the Shizuku UserService entry point: it is loaded by class name in a
# separate app_process and must retain its public no-argument constructor.
-keep class com.mudah.gameoverlay.ShellUserService {
    public <init>();
    *;
}
-keep interface com.mudah.gameoverlay.IShizukuShellService { *; }
-keep class com.mudah.gameoverlay.IShizukuShellService$* { *; }

# Keep provider and Shizuku API names stable if release minification is enabled.
-keep class rikka.shizuku.ShizukuProvider { *; }
-keep class rikka.shizuku.** { *; }

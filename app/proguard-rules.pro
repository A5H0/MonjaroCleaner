# What the helper process does (see RootMain).
-keep class app.mcleaner.privileged.ShellUserService { <init>(...); *; }
-keep class app.mcleaner.IShellService { *; }
-keep class app.mcleaner.IShellService$* { *; }

# The root helper is started by class name from its own app_process.
-keep class app.mcleaner.privileged.RootMain { public static void main(java.lang.String[]); }

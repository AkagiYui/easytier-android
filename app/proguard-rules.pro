-keep class io.github.akagiyui.easytier.engine.Native { *; }
-keep class io.github.akagiyui.easytier.diagnostics.RouteInspector { public <init>(); }
-keepclassmembers class io.github.akagiyui.easytier.engine.TunnelService {
    boolean protectSocket(int);
}

package io.github.akagiyui.easytier.diagnostics;

interface IRouteInspector {
    String inspect() = 1;
    void destroy() = 16777114;
}

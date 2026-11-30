# JNI symbols in libpty.so are bound by class and method name.
-keep class dev.shingwong08.mioterminal.pty.Pty {
    native <methods>;
}

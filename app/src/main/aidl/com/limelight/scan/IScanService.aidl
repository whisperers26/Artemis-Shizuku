package com.limelight.scan;

// An app-owned Binder is the lifetime token. No shell command or package name crosses IPC.
interface IScanService {
    int plan(int requested) = 1;
    void begin(IBinder owner, int changes) = 2;
    int restore(IBinder owner, int journal) = 3;
    void destroy() = 16777114;
}

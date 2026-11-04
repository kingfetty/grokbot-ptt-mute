package com.kingfetty.grokptt;

import com.kingfetty.grokptt.IPowerKeyCallback;

interface IPowerKeyService {
    void destroy() = 16777114; // Reserved by Shizuku: called when the user service is replaced/unbound
    void exit() = 1;
    boolean start(IPowerKeyCallback callback) = 2;
    void stop() = 3;
    boolean isRunning() = 4;
}

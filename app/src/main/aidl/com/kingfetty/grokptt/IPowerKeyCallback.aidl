package com.kingfetty.grokptt;

// Called from the Shizuku user service (shell uid) back into the app process.
oneway interface IPowerKeyCallback {
    void onPowerKey(boolean down, String rawLine);
    void onStatus(String message);
}

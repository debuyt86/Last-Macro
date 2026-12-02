package com.example.macrohud;

interface ITouchService {
    void injectDown(float x, float y) = 1;
    void injectMove(float x, float y) = 2;
    void injectUp(float x, float y) = 3;
    void injectTap(float x, float y) = 4;
    String getStatus() = 5;
    boolean startPassiveMonitor(float centerX, float centerY, float radius, int screenW, int screenH, int rotation) = 6;
    void stopPassiveMonitor() = 7;
    int pollPassiveTriggerEvent() = 8;
    void destroy() = 16777114;
}

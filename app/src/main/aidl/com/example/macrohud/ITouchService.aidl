package com.example.macrohud;

interface ITouchService {
    void injectDown(float x, float y) = 1;
    void injectMove(float x, float y) = 2;
    void injectUp(float x, float y) = 3;
    void injectTap(float x, float y) = 4;
    String getStatus() = 5;
    void destroy() = 16777114;
}

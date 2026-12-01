package com.example.macrohud;

interface ITouchService {
    void injectDown(float x, float y);
    void injectMove(float x, float y);
    void injectUp(float x, float y);
    void injectTap(float x, float y);
    void destroy() = 16777114;
}

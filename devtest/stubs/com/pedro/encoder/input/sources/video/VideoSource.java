package com.pedro.encoder.input.sources.video; public abstract class VideoSource {
 public final android.graphics.SurfaceTexture getSurfaceTexture(){return null;} public final void setSurfaceTexture(android.graphics.SurfaceTexture t){}
 public final int getWidth(){return 0;} public final int getHeight(){return 0;} public final boolean init(int w,int h,int f,int r){return true;}
 protected abstract boolean create(int w, int h, int fps, int rotation); public abstract void start(android.graphics.SurfaceTexture t);
 public abstract void stop(); public abstract void release(); public abstract boolean isRunning();
 public com.pedro.encoder.input.sources.OrientationConfig getOrientationConfig(){return null;} }
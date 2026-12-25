package com.pedro.library.base; public abstract class StreamBase {
 public final boolean isStreaming(){return false;} public final boolean isRecording(){return false;}
 public final boolean prepareVideo(int w, int h, int b, int f, int i, int r){return true;} public final boolean prepareAudio(int s, boolean st, int b){return true;}
 public final void startStream(String u){} public final boolean stopStream(){return true;}
 public final void startRecord(String p, com.pedro.library.base.recording.RecordController.RecordTracks t, com.pedro.library.base.recording.RecordController.Listener l){}
 public final void startRecord(String p, com.pedro.library.base.recording.RecordController.Listener l){}
 public final boolean stopRecord(){return true;} public final void setVideoBitrateOnFly(int b){} public final void setFpsListener(com.pedro.library.util.FpsListener.Callback c){}
 public final com.pedro.library.view.GlStreamInterface getGlInterface(){return null;} public final void release(){}
 public abstract com.pedro.library.util.streamclient.StreamBaseClient getStreamClient(); }
package com.pedro.library.util; public final class QueueAwareBitrateAdapter { public interface Listener { void onBitrateAdapted(int b); }
 public QueueAwareBitrateAdapter(int max, Listener l){} public QueueAwareBitrateAdapter(int max, int min, Listener l){}
 public final void onStreamingStats(com.pedro.common.StreamingStatsReport r){} public final void reset(){} }
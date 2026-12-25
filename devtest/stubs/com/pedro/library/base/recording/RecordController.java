package com.pedro.library.base.recording; public interface RecordController {
 enum Status { STARTED, STOPPED, RECORDING, PAUSED, RESUMED } enum RecordTracks { ALL, VIDEO, AUDIO }
 interface Listener extends com.pedro.common.BitrateChecker { void onStatusChange(Status s); default void onError(Exception e){} } }
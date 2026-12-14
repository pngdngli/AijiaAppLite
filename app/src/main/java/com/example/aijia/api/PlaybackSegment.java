package com.example.aijia.api;

/** 云回放可用时段（unix 秒） */
public class PlaybackSegment {
    public final long startSec;
    public final long endSec;
    public PlaybackSegment(long startSec, long endSec) {
        this.startSec = startSec;
        this.endSec = endSec;
    }
}

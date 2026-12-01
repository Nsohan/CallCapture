package com.nhs.callcapture.shell;

import android.media.AudioManager;
import android.telephony.TelephonyManager;

/**
 * Shared call & recording state model for CallWatch and LoopbackServer.
 */
public final class CallStates {

    public enum CallState {
        IDLE,
        RINGING,
        ACTIVE_CELLULAR,
        ACTIVE_VOIP
    }

    public static final class RecordingInfo {
        public final String id;
        public final String mode;
        public final String pkg;
        public final String format;
        public final long sizeBytes;
        public final long durationMs;
        public final long createdAtMs;
        public final int peak;

        public RecordingInfo(
                String id,
                String mode,
                String pkg,
                String format,
                long sizeBytes,
                long durationMs,
                long createdAtMs,
                int peak
        ) {
            this.id = id;
            this.mode = mode;
            this.pkg = pkg == null ? "" : pkg;
            this.format = format;
            this.sizeBytes = sizeBytes;
            this.durationMs = durationMs;
            this.createdAtMs = createdAtMs;
            this.peak = peak;
        }
    }

    public volatile CallState callState = CallState.IDLE;
    public volatile int telephonyState = TelephonyManager.CALL_STATE_IDLE;
    public volatile int audioMode = AudioManager.MODE_NORMAL;
    public volatile Boolean managedCall = null;
    public volatile String activeVoipPackage = "";

    public volatile boolean autoEnabled = false;
    public volatile boolean recording = false;
    public volatile String activeRecordingId = "";
    public volatile String activeRecordingMode = "";
    public volatile String activeRecordingPkg = "";
    public volatile String activeRecordingFormat = "m4a";
    public volatile String activeRecordingPath = "";
    public volatile long activeRecordingStartMs = 0L;

    public static boolean isStillActiveForFalseIdle(int audioMode, Boolean managedCall) {
        return FakeContext.isAnyCallMode(audioMode) || Boolean.TRUE.equals(managedCall);
    }

    public static String formatTelephonyState(int state) {
        switch (state) {
            case TelephonyManager.CALL_STATE_RINGING:
                return "RINGING";
            case TelephonyManager.CALL_STATE_OFFHOOK:
                return "OFFHOOK";
            default:
                return "IDLE";
        }
    }
}

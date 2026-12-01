package com.nhs.callcapture.shell;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.telecom.TelecomManager;

import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures cellular phone calls via AudioSource.VOICE_CALL:
 * - Zero-delay start (opens VOICE_CALL immediately without blocking on getMode()).
 * - Async mode monitor with 500 ms settle, supporting modes 2/4/5 (voice path) and 3/6 (mixer).
 * - Checks TelecomManager.isInManagedCall() to distinguish self-managed app calls (e.g. Meet).
 * - Two-way handover between VOICE_CALL and VoipCapture mixer.
 * - JemRec RestartPolicy backoff (250/500/750 ms, then 10 s) on AudioRecord failures.
 */
public final class PhoneCapture {

    private static final int SAMPLE_RATE = AudioEncoder.SAMPLE_RATE;
    private static final int FRAMES_PER_CHUNK = 960; // 20 ms
    private static final long SETTLE_MS = 500L;

    private volatile AudioManager audioManager;
    private volatile TelecomManager telecomManager;
    private final AudioEncoder encoder;
    private final RestartPolicy restartPolicy = new RestartPolicy();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile boolean wantMixer = false;
    private volatile AudioRecord voiceRecord;
    private int channels = 2;
    private volatile VoipCapture activeVoipFallback;

    private ScheduledExecutorService modeExecutor;
    private AudioManager.OnModeChangedListener modeListener;
    private ScheduledFuture<?> pendingDecision;

    public PhoneCapture(AudioManager audioManager, TelecomManager telecomManager, AudioEncoder encoder) {
        this.audioManager = audioManager;
        this.telecomManager = telecomManager;
        this.encoder = encoder;
    }

    public static void testVoiceCallCompatibility() throws Exception {
        int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int channelMask = AudioFormat.CHANNEL_IN_STEREO;
        if (minBuf <= 0) {
            minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            channelMask = AudioFormat.CHANNEL_IN_MONO;
        }
        AudioRecord rec = FakeContext.createAudioRecord(
                MediaRecorder.AudioSource.VOICE_CALL,
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, SAMPLE_RATE / 10 * 4),
                false
        );
        rec.release();
    }

    public void run() {
        running.set(true);
        startModeMonitor();

        short[] stereoBuf = new short[FRAMES_PER_CHUNK * 2];

        while (running.get()) {
            if (wantMixer) {
                closeVoiceRecord();
                runMixerSegment();
                continue;
            }

            if (voiceRecord == null) {
                try {
                    openVoiceRecord();
                } catch (Throwable t) {
                    System.err.println("[PhoneCapture] VOICE_CALL open failed: " + t.getMessage());
                    closeVoiceRecord();
                    audioManager = Platform.rebindAudio();
                    telecomManager = Platform.rebindTelecom();
                    long delay = restartPolicy.nextDelayMs();
                    if (!RestartPolicy.sleepInterruptibly(delay, running)) {
                        break;
                    }
                    continue;
                }
            }

            short[] readBuf = new short[FRAMES_PER_CHUNK * channels];
            while (running.get() && !wantMixer) {
                AudioRecord rec = voiceRecord;
                if (rec == null) {
                    break;
                }
                int n = rec.read(readBuf, 0, readBuf.length);
                if (!running.get() || wantMixer) {
                    break;
                }
                if (n < 0) {
                    System.err.println("[PhoneCapture] VOICE_CALL read error " + n + "; restarting AudioRecord");
                    closeVoiceRecord();
                    audioManager = Platform.rebindAudio();
                    long delay = restartPolicy.nextDelayMs();
                    RestartPolicy.sleepInterruptibly(delay, running);
                    break;
                }
                if (n > 0) {
                    if (channels == 1) {
                        for (int i = 0; i < n; i++) {
                            short s = readBuf[i];
                            stereoBuf[i * 2] = s;
                            stereoBuf[i * 2 + 1] = s;
                        }
                        encoder.writePcm(stereoBuf, n * 2);
                    } else {
                        encoder.writePcm(readBuf, n);
                    }
                }
            }
        }
        stopModeMonitor();
        closeVoiceRecord();
    }

    private void runMixerSegment() {
        VoipCapture voip = new VoipCapture(audioManager, encoder, Collections.emptySet(), true);
        activeVoipFallback = voip;
        try {
            voip.start();
            voip.runLoop();
        } catch (Throwable t) {
            System.err.println("[PhoneCapture] Mixer capture failed (" + t.getMessage() + "); falling back to VOICE_CALL");
            wantMixer = false;
            long delay = restartPolicy.nextDelayMs();
            RestartPolicy.sleepInterruptibly(delay, running);
        } finally {
            voip.stop();
            activeVoipFallback = null;
        }
    }

    private void startModeMonitor() {
        modeExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "callcapture-mode-watch");
            t.setDaemon(true);
            return t;
        });

        try {
            AudioManager.OnModeChangedListener listener = this::onModeChanged;
            audioManager.addOnModeChangedListener(modeExecutor, listener);
            modeListener = listener;
        } catch (Throwable t) {
            System.err.println("[PhoneCapture] No mode callback (" + t.getMessage() + "); using polling");
            modeExecutor.scheduleWithFixedDelay(() -> {
                if (running.get()) {
                    evaluateMode(audioManager.getMode());
                }
            }, 250L, 500L, TimeUnit.MILLISECONDS);
        }

        modeExecutor.execute(() -> {
            if (running.get()) {
                evaluateMode(audioManager.getMode());
            }
        });
    }

    private void onModeChanged(int mode) {
        if (!running.get() || modeExecutor == null) {
            return;
        }
        if (pendingDecision != null) {
            pendingDecision.cancel(false);
        }
        pendingDecision = modeExecutor.schedule(() -> {
            if (running.get()) {
                evaluateMode(audioManager.getMode());
            }
        }, SETTLE_MS, TimeUnit.MILLISECONDS);
    }

    private void evaluateMode(int mode) {
        if (FakeContext.isCommunicationMode(mode)) {
            Boolean managed = FakeContext.isInManagedCall(telecomManager);
            if (!wantMixer) {
                System.out.println("[PhoneCapture] Mode=" + mode + " managed=" + managed + "; switching to mixer capture");
                wantMixer = true;
            }
        } else if (FakeContext.isVoicePathMode(mode)) {
            if (wantMixer) {
                System.out.println("[PhoneCapture] Mode=" + mode + "; switching back to VOICE_CALL");
                wantMixer = false;
                VoipCapture voip = activeVoipFallback;
                if (voip != null) {
                    voip.stop();
                }
            }
        }
    }

    private void stopModeMonitor() {
        if (modeListener != null) {
            try {
                audioManager.removeOnModeChangedListener(modeListener);
            } catch (Throwable ignored) {
            }
            modeListener = null;
        }
        if (pendingDecision != null) {
            pendingDecision.cancel(false);
            pendingDecision = null;
        }
        if (modeExecutor != null) {
            modeExecutor.shutdownNow();
            modeExecutor = null;
        }
    }

    private void openVoiceRecord() throws Exception {
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf > 0) {
                AudioRecord rec = FakeContext.createAudioRecord(
                        MediaRecorder.AudioSource.VOICE_CALL,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minBuf, SAMPLE_RATE / 10 * 4),
                        false
                );
                rec.startRecording();
                voiceRecord = rec;
                channels = 2;
                return;
            }
        } catch (Throwable t) {
            System.err.println("[PhoneCapture] Stereo VOICE_CALL failed (" + t.getMessage() + "), trying mono");
        }

        int minMono = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = FakeContext.createAudioRecord(
                MediaRecorder.AudioSource.VOICE_CALL,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minMono, SAMPLE_RATE / 10 * 2),
                false
        );
        rec.startRecording();
        voiceRecord = rec;
        channels = 1;
    }

    private void closeVoiceRecord() {
        AudioRecord rec = voiceRecord;
        voiceRecord = null;
        if (rec != null) {
            try {
                rec.stop();
            } catch (Throwable ignored) {
            }
            try {
                rec.release();
            } catch (Throwable ignored) {
            }
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        stopModeMonitor();
        closeVoiceRecord();
        VoipCapture voip = activeVoipFallback;
        if (voip != null) {
            voip.stop();
        }
    }
}

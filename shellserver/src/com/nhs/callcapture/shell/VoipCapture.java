package com.nhs.callcapture.shell;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures VoIP calls (WhatsApp, FB Messenger, Telegram, Meet, Wi-Fi Calling on mixer):
 * - Far side via AudioPolicy/AudioMix (USAGE_VOICE_COMMUNICATION, ROUTE_FLAG_LOOP_BACK_RENDER)
 * - Near side via non-privacy-sensitive Microphone AudioRecord
 * Includes JemRec-style mic-silence guard, ring-over preservation, mode 6 support,
 * and AudioRecord/Policy restart recovery on audioserver failures.
 */
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
public final class VoipCapture {

    private static final int SAMPLE_RATE = AudioEncoder.SAMPLE_RATE;
    private static final int FRAMES_PER_CHUNK = 960; // 20 ms at 48 kHz
    private static final int MAX_AHEAD_FRAMES = SAMPLE_RATE / 5; // 200 ms sync cap
    private static final int GUARD_INTERVAL_READS = 50; // ~1 second

    private volatile AudioManager audioManager;
    private final AudioEncoder encoder;
    private final Set<String> targetPackages;
    private final boolean phoneModeFallback;
    private final boolean autoStop;
    private final RestartPolicy restartPolicy = new RestartPolicy();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Policy policy;
    private AudioRecord farRecord;
    private volatile AudioRecord nearRecord;
    private Pump farPump;
    private volatile Pump nearPump;
    private volatile boolean micDroppedByGuard = false;
    private volatile boolean micReopenedOnce = false;

    public VoipCapture(AudioManager audioManager, AudioEncoder encoder, Set<String> targetPackages, boolean phoneModeFallback) {
        this(audioManager, encoder, targetPackages, phoneModeFallback, false);
    }

    public VoipCapture(AudioManager audioManager, AudioEncoder encoder, Set<String> targetPackages, boolean phoneModeFallback, boolean autoStop) {
        this.audioManager = audioManager;
        this.encoder = encoder;
        this.targetPackages = targetPackages;
        this.phoneModeFallback = phoneModeFallback;
        this.autoStop = autoStop;
    }

    public static void testPolicyCompatibility() throws Exception {
        Policy p = Policy.register();
        try {
            AudioRecord sink = p.createSink();
            sink.release();
        } finally {
            p.unregister();
        }
    }

    public static Set<Integer> getActiveVoipUids(AudioManager am) {
        Set<Integer> playing = new HashSet<>();
        for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations()) {
            if (p.getAudioAttributes().getUsage() == AudioAttributes.USAGE_VOICE_COMMUNICATION) {
                Integer uid = uidOf(p);
                if (uid != null) {
                    playing.add(uid);
                }
            }
        }
        Set<Integer> active = new HashSet<>();
        int myUid = Process.myUid();
        for (AudioRecordingConfiguration r : am.getActiveRecordingConfigurations()) {
            Integer uid = uidOf(r);
            if (uid != null && uid != myUid && playing.contains(uid)) {
                active.add(uid);
            }
        }
        return active;
    }

    public static Set<String> getActiveVoipPackages(AudioManager am) {
        Set<String> pkgs = new LinkedHashSet<>();
        for (int uid : getActiveVoipUids(am)) {
            String[] names = FakeContext.get().getPackageManager().getPackagesForUid(uid);
            if (names != null) {
                for (String n : names) {
                    if (n != null && !n.isEmpty()) {
                        pkgs.add(n);
                    }
                }
            }
        }
        return pkgs;
    }

    public static boolean isVoipCallActive(AudioManager am, Set<String> targetPackages) {
        if (!FakeContext.isCommunicationMode(am.getMode())) {
            return false;
        }
        Set<Integer> uids = getActiveVoipUids(am);
        if (uids.isEmpty()) {
            return false;
        }
        if (targetPackages == null || targetPackages.isEmpty()) {
            return true;
        }
        for (int uid : uids) {
            String[] pkgs = FakeContext.get().getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String pkg : pkgs) {
                    if (targetPackages.contains(pkg)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static String describeActiveVoip(AudioManager am) {
        StringBuilder sb = new StringBuilder();
        sb.append("mode=").append(am.getMode());
        Set<Integer> uids = getActiveVoipUids(am);
        sb.append(" activeVoipUids=[");
        boolean first = true;
        for (int uid : uids) {
            if (!first) sb.append(", ");
            first = false;
            String[] pkgs = FakeContext.get().getPackageManager().getPackagesForUid(uid);
            sb.append(uid).append(":").append(pkgs == null ? "?" : String.join(",", pkgs));
        }
        sb.append("]");
        return sb.toString();
    }

    public void start() throws Exception {
        running.set(true);
        openStreams();
    }

    private void openStreams() throws Exception {
        policy = Policy.register();
        farRecord = policy.createSink();
        farRecord.startRecording();
        farPump = new Pump("far", farRecord, 2);
        farPump.start();

        if (!micDroppedByGuard) {
            openMicStream();
        }
    }

    private void openMicStream() {
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, SAMPLE_RATE / 10 * 2);
            AudioRecord mic = FakeContext.createAudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                    false
            );
            mic.startRecording();
            nearRecord = mic;
            nearPump = new Pump("near", mic, 1);
            nearPump.start();
        } catch (Throwable t) {
            System.err.println("[VoipCapture] Warning: mic capture unavailable, recording far side only: " + t.getMessage());
        }
    }

    private void closeStreams() {
        closeMic();
        if (farPump != null) {
            farPump.close();
            farPump = null;
        }
        farRecord = null;
        if (policy != null) {
            policy.unregister();
            policy = null;
        }
    }

    private boolean restartStreams() {
        closeStreams();
        while (running.get()) {
            long delay = restartPolicy.nextDelayMs();
            System.err.println("[VoipCapture] Restarting mixer/mic capture in " + delay + " ms");
            if (!RestartPolicy.sleepInterruptibly(delay, running)) {
                return false;
            }
            try {
                audioManager = Platform.rebindAudio();
                openStreams();
                System.out.println("[VoipCapture] Mixer capture restored");
                return true;
            } catch (Throwable t) {
                System.err.println("[VoipCapture] Restart failed: " + t.getMessage());
                closeStreams();
            }
        }
        return false;
    }

    public void runLoop() {
        short[] nearBuf = new short[FRAMES_PER_CHUNK];
        short[] farBuf = new short[FRAMES_PER_CHUNK * 2];
        short[] stereoOut = new short[FRAMES_PER_CHUNK * 2];

        long startNs = System.nanoTime();
        long framesOut = 0;
        long reads = 0;
        long inactiveSince = 0;

        while (running.get()) {
            Pump np = nearPump;
            boolean gotMic = nearRecord != null && np != null && np.take(nearBuf, FRAMES_PER_CHUNK, true);
            if (!running.get()) {
                break;
            }
            if (!gotMic) {
                Arrays.fill(nearBuf, (short) 0);
                long dueNs = startNs + ((framesOut + FRAMES_PER_CHUNK) * 1_000_000_000L) / SAMPLE_RATE;
                long waitMs = (dueNs - System.nanoTime()) / 1_000_000L;
                if (waitMs > 0) {
                    SystemClock.sleep(waitMs);
                }
            }

            if (farPump == null || farPump.failed != 0) {
                int code = (farPump == null) ? -1 : farPump.failed;
                System.err.println("[VoipCapture] Far AudioRecord failed with code " + code);
                if (!restartStreams()) {
                    break;
                }
                startNs = System.nanoTime();
                framesOut = 0;
                continue;
            }

            if (np != null && np.failed != 0 && nearRecord != null) {
                System.err.println("[VoipCapture] Mic AudioRecord failed (" + np.failed + ")");
                closeMic();
                if (!micDroppedByGuard && !micReopenedOnce) {
                    micReopenedOnce = true;
                    openMicStream();
                }
            }

            farPump.dropBeyond(MAX_AHEAD_FRAMES * 2);
            farPump.take(farBuf, FRAMES_PER_CHUNK * 2, false);

            // Mix: Left = You (near), Right = Remote Caller (downmixed stereo far)
            for (int i = 0; i < FRAMES_PER_CHUNK; i++) {
                short left = nearBuf[i];
                int farSum = farBuf[i * 2] + farBuf[i * 2 + 1];
                short right = (short) (farSum / 2);
                stereoOut[i * 2] = left;
                stereoOut[i * 2 + 1] = right;
            }

            encoder.writePcm(stereoOut, FRAMES_PER_CHUNK * 2);
            framesOut += FRAMES_PER_CHUNK;

            if (++reads % GUARD_INTERVAL_READS == 0) {
                checkMicSilencedGuard();
            }
            if (autoStop && reads % 25 == 0) {
                int mode = audioManager.getMode();
                boolean active = FakeContext.isCommunicationMode(mode)
                        || mode == AudioManager.MODE_RINGTONE
                        || !getActiveVoipUids(audioManager).isEmpty();
                if (active) {
                    inactiveSince = 0;
                } else {
                    long now = SystemClock.elapsedRealtime();
                    if (inactiveSince == 0) {
                        inactiveSince = now;
                    } else if (now - inactiveSince >= 2000L) {
                        System.out.println("[VoipCapture] VoIP call inactive for 2s; auto-stopping");
                        stop();
                        break;
                    }
                }
            }
        }
    }

    private void checkMicSilencedGuard() {
        if (nearRecord == null) {
            return;
        }
        try {
            int myUid = Process.myUid();
            List<AudioRecordingConfiguration> configs = audioManager.getActiveRecordingConfigurations();
            for (AudioRecordingConfiguration cfg : configs) {
                Integer uid = uidOf(cfg);
                if (uid == null || uid == myUid || !cfg.isClientSilenced()) {
                    continue;
                }
                boolean isTarget = false;
                if (phoneModeFallback && uid < Process.FIRST_APPLICATION_UID) {
                    isTarget = true;
                } else if (targetPackages == null || targetPackages.isEmpty()) {
                    if (uid >= Process.FIRST_APPLICATION_UID) {
                        isTarget = true;
                    }
                } else {
                    String[] pkgs = FakeContext.get().getPackageManager().getPackagesForUid(uid);
                    if (pkgs != null) {
                        for (String p : pkgs) {
                            if (targetPackages.contains(p)) {
                                isTarget = true;
                                break;
                            }
                        }
                    }
                }
                if (isTarget) {
                    System.err.println("[VoipCapture] Call app mic silenced (uid " + uid + "); dropping our mic permanently for this call");
                    micDroppedByGuard = true;
                    closeMic();
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void closeMic() {
        nearRecord = null;
        Pump np = nearPump;
        nearPump = null;
        if (np != null) {
            np.close();
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        closeStreams();
    }

    private static Integer uidOf(Object config) {
        try {
            return (Integer) config.getClass().getMethod("getClientUid").invoke(config);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class Policy {
        private final Object policy;
        private final Object mix;
        private final Class<?> policyClass;
        private final Class<?> mixClass;

        private Policy(Object policy, Object mix, Class<?> policyClass, Class<?> mixClass) {
            this.policy = policy;
            this.mix = mix;
            this.policyClass = policyClass;
            this.mixClass = mixClass;
        }

        static Policy register() throws Exception {
            Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
            Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
            Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();

            if (Build.VERSION.SDK_INT >= 33) {
                ruleBuilderClass.getMethod("setTargetMixRole", int.class)
                        .invoke(ruleBuilder, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null));
            }
            AudioAttributes voiceAttr = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .build();
            ruleBuilderClass.getMethod("addMixRule", int.class, Object.class)
                    .invoke(ruleBuilder, ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null), voiceAttr);
            ruleBuilderClass.getMethod("voiceCommunicationCaptureAllowed", boolean.class)
                    .invoke(ruleBuilder, true);
            Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
            mixBuilderClass.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, format);
            mixBuilderClass.getMethod("setRouteFlags", int.class)
                    .invoke(mixBuilder, mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null));
            Object mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);

            Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
            Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Object policyBuilder = policyBuilderClass.getConstructor(Context.class).newInstance(FakeContext.get());
            policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
            Object policy = policyBuilderClass.getMethod("build").invoke(policyBuilder);

            Method register = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", policyClass);
            register.setAccessible(true);
            int res = (int) register.invoke(null, policy);
            if (res != 0) {
                throw new IllegalStateException("registerAudioPolicyStatic failed with code " + res);
            }
            return new Policy(policy, mix, policyClass, mixClass);
        }

        AudioRecord createSink() throws Exception {
            return (AudioRecord) policyClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix);
        }

        void unregister() {
            try {
                Method m = AudioManager.class.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policyClass);
                m.setAccessible(true);
                m.invoke(null, policy);
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class Pump implements Runnable {
        private final AudioRecord record;
        private final Thread thread;
        private final short[] ring;
        private int head = 0;
        private int size = 0;
        private volatile boolean active = true;
        volatile int failed = 0;

        Pump(String name, AudioRecord record, int channels) {
            this.record = record;
            this.ring = new short[SAMPLE_RATE * channels * 2];
            this.thread = new Thread(this, "callcapture-pump-" + name);
            this.thread.setDaemon(true);
        }

        void start() {
            thread.start();
        }

        void halt() {
            active = false;
            synchronized (this) {
                notifyAll();
            }
        }

        void close() {
            halt();
            try {
                record.stop();
            } catch (Throwable ignored) {
            }
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (!thread.isAlive()) {
                try {
                    record.release();
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void run() {
            short[] tmp = new short[(SAMPLE_RATE / 50) * 2];
            while (active) {
                int n = record.read(tmp, 0, tmp.length);
                if (n < 0) {
                    if (active) {
                        failed = n;
                    }
                    break;
                }
                if (n > 0) {
                    put(tmp, n);
                }
            }
            halt();
        }

        private synchronized void put(short[] src, int n) {
            for (int i = 0; i < n; i++) {
                if (size == ring.length) {
                    head = (head + 1) % ring.length;
                    size--;
                }
                ring[(head + size) % ring.length] = src[i];
                size++;
            }
            notifyAll();
        }

        synchronized boolean take(short[] dst, int n, boolean wait) {
            if (wait) {
                while (size < n && active) {
                    try {
                        wait(100);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                if (size < n) {
                    return false;
                }
            }
            int got = Math.min(n, size);
            for (int i = 0; i < got; i++) {
                dst[i] = ring[head];
                head = (head + 1) % ring.length;
            }
            size -= got;
            for (int i = got; i < n; i++) {
                dst[i] = 0;
            }
            return true;
        }

        synchronized void dropBeyond(int maxSamples) {
            if (size > maxSamples) {
                int drop = size - maxSamples;
                head = (head + drop) % ring.length;
                size = maxSamples;
            }
        }
    }
}

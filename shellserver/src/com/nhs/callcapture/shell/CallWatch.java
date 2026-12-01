package com.nhs.callcapture.shell;

import android.media.AudioManager;
import android.os.Process;
import android.os.SystemClock;
import android.telecom.TelecomManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Daemon-side call watcher and recording orchestrator:
 * - Pins TelephonyCallback in a static field so ART GC never collects it.
 * - Watches AudioManager mode + active VoIP UIDs for VoIP calls.
 * - Guards against false Telephony IDLE using AudioManager mode + TelecomManager.isInManagedCall().
 * - Wakes the app's CallMonitorService via `am start-foreground-service` with a per-launch token.
 * - Stages finished recordings + metadata in workDir for LIST / FETCH / DELETE over LoopbackServer.
 */
public final class CallWatch {

    private static final long FALSE_IDLE_CONFIRM_MS = 2000L;
    private static final long VOIP_END_CONFIRM_MS = 2000L;

    // Pinned statically so ART GC never collects the TelephonyCallback while registered.
    private static volatile TelephonyCallback pinnedTelephonyCallback;

    private final File workDir;
    private final CallStates states = new CallStates();
    private final Object recLock = new Object();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicInteger seq = new AtomicInteger(1);

    private volatile AudioManager audioManager;
    private volatile TelecomManager telecomManager;
    private volatile TelephonyManager telephonyManager;

    private ScheduledExecutorService watchExecutor;
    private AudioManager.OnModeChangedListener modeListener;
    private volatile boolean telephonyCallbackActive = false;

    // Configurable via CONFIG command or CLI flags
    private volatile boolean autoEnabled = false;
    private volatile AudioEncoder.Format format = AudioEncoder.Format.M4A;
    private volatile boolean dropSilent = true;
    private volatile Set<String> enabledVoipPackages = Collections.emptySet();
    private volatile String appComponent = "com.nhs.callcapture/.capture.CallMonitorService";
    private volatile String launchToken = "";

    // Active capture session
    private Thread captureThread;
    private PhoneCapture activePhoneCapture;
    private VoipCapture activeVoipCapture;
    private AudioEncoder activeEncoder;
    private boolean activeManual = false;
    private long telephonyIdleSinceMs = 0L;
    private long voipIdleSinceMs = 0L;

    public CallWatch(File workDir) {
        this.workDir = workDir;
        if (!workDir.exists()) {
            workDir.mkdirs();
        }
        this.audioManager = FakeContext.get().getAudioManager();
        this.telecomManager = FakeContext.get().getTelecomManager();
        this.telephonyManager = FakeContext.get().getTelephonyManager();
        Platform.bindTelephonyService();
    }

    public CallStates getStates() {
        refreshInstantState();
        return states;
    }

    public AudioManager getAudioManager() {
        return audioManager;
    }

    public TelecomManager getTelecomManager() {
        return telecomManager;
    }

    public synchronized void configure(
            Boolean autoEnabled,
            AudioEncoder.Format format,
            Boolean dropSilent,
            Set<String> voipPackages,
            String appComponent,
            String launchToken
    ) {
        if (autoEnabled != null) {
            this.autoEnabled = autoEnabled;
            this.states.autoEnabled = autoEnabled;
        }
        if (format != null) {
            this.format = format;
        }
        if (dropSilent != null) {
            this.dropSilent = dropSilent;
        }
        if (voipPackages != null) {
            this.enabledVoipPackages = Collections.unmodifiableSet(new LinkedHashSet<>(voipPackages));
        }
        if (appComponent != null) {
            this.appComponent = appComponent.trim();
        }
        if (launchToken != null) {
            this.launchToken = launchToken.trim();
        }
    }

    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        watchExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "callcapture-watch");
            t.setDaemon(true);
            return t;
        });

        registerTelephonyWatcher();
        registerAudioModeWatcher();

        // Periodic evaluation handles false-IDLE confirmation, VoIP pickup/end, and fallback polling
        watchExecutor.scheduleWithFixedDelay(this::tickSafely, 400L, 500L, TimeUnit.MILLISECONDS);
        System.out.println("[CallWatch] Started (telephonyCallback=" + telephonyCallbackActive
                + ", workDir=" + workDir.getAbsolutePath() + ")");
    }

    public void stop() {
        if (!started.compareAndSet(true, false)) {
            return;
        }
        unregisterTelephonyWatcher();
        unregisterAudioModeWatcher();
        if (watchExecutor != null) {
            watchExecutor.shutdownNow();
            watchExecutor = null;
        }
        stopActiveRecording("daemon_stop");
    }

    private void registerTelephonyWatcher() {
        try {
            TelephonyManager tm = telephonyManager;
            if (tm == null) {
                tm = Platform.rebindTelephony();
                telephonyManager = tm;
            }
            if (tm == null) {
                System.err.println("[CallWatch] TelephonyManager unavailable; using polling fallback");
                return;
            }
            PinnedCallStateCallback cb = new PinnedCallStateCallback(this);
            pinnedTelephonyCallback = cb;
            tm.registerTelephonyCallback(watchExecutor, cb);
            telephonyCallbackActive = true;
        } catch (Throwable t) {
            telephonyCallbackActive = false;
            System.err.println("[CallWatch] registerTelephonyCallback failed (" + t.getMessage() + "); using polling fallback");
        }
    }

    private void unregisterTelephonyWatcher() {
        TelephonyCallback cb = pinnedTelephonyCallback;
        if (cb != null && telephonyManager != null) {
            try {
                telephonyManager.unregisterTelephonyCallback(cb);
            } catch (Throwable ignored) {
            }
        }
        pinnedTelephonyCallback = null;
        telephonyCallbackActive = false;
    }

    private void registerAudioModeWatcher() {
        try {
            AudioManager.OnModeChangedListener listener = mode -> {
                if (started.get() && watchExecutor != null) {
                    watchExecutor.execute(this::tickSafely);
                }
            };
            audioManager.addOnModeChangedListener(watchExecutor, listener);
            modeListener = listener;
        } catch (Throwable t) {
            System.err.println("[CallWatch] addOnModeChangedListener unavailable: " + t.getMessage());
        }
    }

    private void unregisterAudioModeWatcher() {
        if (modeListener != null && audioManager != null) {
            try {
                audioManager.removeOnModeChangedListener(modeListener);
            } catch (Throwable ignored) {
            }
            modeListener = null;
        }
    }

    private void onTelephonyCallStateChanged(int state) {
        states.telephonyState = state;
        if (watchExecutor != null && started.get()) {
            watchExecutor.execute(this::tickSafely);
        }
    }

    private void tickSafely() {
        try {
            evaluate();
        } catch (Throwable t) {
            System.err.println("[CallWatch] Evaluation error: " + t.getMessage());
        }
    }

    private void refreshInstantState() {
        try {
            int telState = telephonyCallbackActive
                    ? states.telephonyState
                    : Platform.queryTelephonyCallState(telephonyManager);
            states.telephonyState = telState;

            int amMode = audioManager != null ? audioManager.getMode() : AudioManager.MODE_NORMAL;
            states.audioMode = amMode;

            Boolean managed = FakeContext.isInManagedCall(telecomManager);
            states.managedCall = managed;

            String voipPkg = "";
            if (FakeContext.isCommunicationMode(amMode) && audioManager != null) {
                Set<String> activePkgs = VoipCapture.getActiveVoipPackages(audioManager);
                if (!activePkgs.isEmpty()) {
                    voipPkg = activePkgs.iterator().next();
                }
            }
            states.activeVoipPackage = voipPkg;

            if (telState == TelephonyManager.CALL_STATE_RINGING) {
                states.callState = CallStates.CallState.RINGING;
            } else if (telState == TelephonyManager.CALL_STATE_OFFHOOK || Boolean.TRUE.equals(managed)) {
                states.callState = CallStates.CallState.ACTIVE_CELLULAR;
            } else if (!voipPkg.isEmpty()) {
                states.callState = CallStates.CallState.ACTIVE_VOIP;
            } else {
                states.callState = CallStates.CallState.IDLE;
            }
        } catch (Throwable ignored) {
        }
    }

    private void evaluate() {
        if (!started.get()) {
            return;
        }
        refreshInstantState();

        int telState = states.telephonyState;
        int amMode = states.audioMode;
        Boolean managed = states.managedCall;

        if (!autoEnabled) {
            return;
        }

        synchronized (recLock) {
            if (!states.recording) {
                // 1. Check cellular call start
                if (telState == TelephonyManager.CALL_STATE_OFFHOOK) {
                    if (!Boolean.FALSE.equals(managed)) {
                        telephonyIdleSinceMs = 0L;
                        startRecordingInternal("voice_call", "com.android.phone", false);
                        return;
                    }
                }
                // 2. Check VoIP call start
                if (FakeContext.isCommunicationMode(amMode) && !Boolean.TRUE.equals(managed)) {
                    String matchedPkg = findMatchingEnabledVoipPackage();
                    if (matchedPkg != null) {
                        voipIdleSinceMs = 0L;
                        startRecordingInternal("voip", matchedPkg, false);
                    }
                }
                return;
            }

            if (activeManual) {
                return;
            }

            // Active auto-recording: check stop conditions with false-IDLE guard
            if ("voice_call".equals(states.activeRecordingMode)) {
                if (telState == TelephonyManager.CALL_STATE_IDLE) {
                    if (CallStates.isStillActiveForFalseIdle(amMode, managed)) {
                        telephonyIdleSinceMs = 0L;
                    } else {
                        long now = SystemClock.elapsedRealtime();
                        if (telephonyIdleSinceMs == 0L) {
                            telephonyIdleSinceMs = now;
                        } else if (now - telephonyIdleSinceMs >= FALSE_IDLE_CONFIRM_MS) {
                            System.out.println("[CallWatch] Confirmed cellular call IDLE for 2s; stopping recording");
                            stopRecordingLocked("call_ended");
                        }
                    }
                } else {
                    telephonyIdleSinceMs = 0L;
                }
            } else if ("voip".equals(states.activeRecordingMode)) {
                boolean voipActive = FakeContext.isCommunicationMode(amMode)
                        || amMode == AudioManager.MODE_RINGTONE
                        || (audioManager != null && !VoipCapture.getActiveVoipUids(audioManager).isEmpty());
                if (voipActive) {
                    voipIdleSinceMs = 0L;
                } else {
                    long now = SystemClock.elapsedRealtime();
                    if (voipIdleSinceMs == 0L) {
                        voipIdleSinceMs = now;
                    } else if (now - voipIdleSinceMs >= VOIP_END_CONFIRM_MS) {
                        System.out.println("[CallWatch] Confirmed VoIP call inactive for 2s; stopping recording");
                        stopRecordingLocked("voip_ended");
                    }
                }
            }
        }
    }

    private String findMatchingEnabledVoipPackage() {
        if (audioManager == null) {
            return null;
        }
        Set<String> active = VoipCapture.getActiveVoipPackages(audioManager);
        if (active.isEmpty()) {
            return null;
        }
        Set<String> allowed = enabledVoipPackages;
        if (allowed == null || allowed.isEmpty()) {
            return active.iterator().next();
        }
        for (String pkg : active) {
            if (allowed.contains(pkg)) {
                return pkg;
            }
        }
        return null;
    }

    public String startManualRecording(String requestedMode, String pkg) throws IOException {
        synchronized (recLock) {
            if (states.recording) {
                throw new IllegalStateException("already_recording:" + states.activeRecordingId);
            }
            refreshInstantState();
            String mode = requestedMode;
            if ("auto".equals(mode)) {
                mode = FakeContext.isCommunicationMode(states.audioMode) ? "voip" : "voice_call";
            }
            if (!"voice_call".equals(mode) && !"voip".equals(mode)) {
                throw new IllegalArgumentException("unsupported_mode:" + requestedMode);
            }
            String resolvedPkg = (pkg != null && !pkg.trim().isEmpty())
                    ? pkg.trim()
                    : ("voice_call".equals(mode) ? "com.android.phone" : states.activeVoipPackage);
            return startRecordingInternal(mode, resolvedPkg, true);
        }
    }

    private String startRecordingInternal(String mode, String pkg, boolean manual) {
        String id = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date())
                + "_" + String.format(Locale.US, "%03d", seq.getAndIncrement());
        AudioEncoder.Format fmt = this.format;
        File outFile = new File(workDir, id + "." + fmt.ext);

        try {
            AudioEncoder encoder = new AudioEncoder(outFile, dropSilent, fmt);
            activeEncoder = encoder;
            activeManual = manual;
            states.recording = true;
            states.activeRecordingId = id;
            states.activeRecordingMode = mode;
            states.activeRecordingPkg = pkg == null ? "" : pkg;
            states.activeRecordingFormat = fmt.ext;
            states.activeRecordingPath = outFile.getAbsolutePath();
            states.activeRecordingStartMs = System.currentTimeMillis();

            if ("voice_call".equals(mode)) {
                PhoneCapture pc = new PhoneCapture(audioManager, telecomManager, encoder);
                activePhoneCapture = pc;
                captureThread = new Thread(() -> runCaptureSession(id, encoder, pc, null), "callcapture-rec-" + id);
            } else {
                Set<String> pkgSet = (pkg != null && !pkg.isEmpty())
                        ? Collections.singleton(pkg)
                        : enabledVoipPackages;
                VoipCapture vc = new VoipCapture(audioManager, encoder, pkgSet, false, false);
                activeVoipCapture = vc;
                captureThread = new Thread(() -> runCaptureSession(id, encoder, null, vc), "callcapture-rec-" + id);
            }
            captureThread.setDaemon(true);
            captureThread.start();

            System.out.println("[CallWatch] Recording started id=" + id + " mode=" + mode + " pkg=" + pkg + " manual=" + manual);
            wakeAppService("com.nhs.callcapture.ACTION_CALL_STARTED", id, mode, pkg, 0L, 0L);
            return id;
        } catch (Throwable t) {
            System.err.println("[CallWatch] Failed to start recording: " + t.getMessage());
            resetRecordingStateLocked();
            throw new IllegalStateException("start_failed:" + t.getMessage(), t);
        }
    }

    private void runCaptureSession(String id, AudioEncoder encoder, PhoneCapture pc, VoipCapture vc) {
        try {
            if (pc != null) {
                pc.run();
            } else if (vc != null) {
                vc.start();
                vc.runLoop();
            }
        } catch (Throwable t) {
            System.err.println("[CallWatch] Capture session error (" + id + "): " + t.getMessage());
        } finally {
            synchronized (recLock) {
                if (id.equals(states.activeRecordingId)) {
                    finalizeRecordingLocked(encoder, "session_exit");
                }
            }
        }
    }

    public CallStates.RecordingInfo stopActiveRecording(String reason) {
        Thread threadToJoin;
        String stoppedId;
        synchronized (recLock) {
            if (!states.recording) {
                return null;
            }
            stoppedId = states.activeRecordingId;
            threadToJoin = captureThread;
            if (activePhoneCapture != null) activePhoneCapture.stop();
            if (activeVoipCapture != null) activeVoipCapture.stop();
        }
        if (threadToJoin != null && threadToJoin != Thread.currentThread()) {
            try {
                threadToJoin.join(3000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (recLock) {
            if (stoppedId.equals(states.activeRecordingId)) {
                finalizeRecordingLocked(activeEncoder, reason);
            }
            return readMetaForId(stoppedId);
        }
    }

    private void stopRecordingLocked(String reason) {
        if (activePhoneCapture != null) activePhoneCapture.stop();
        if (activeVoipCapture != null) activeVoipCapture.stop();
        finalizeRecordingLocked(activeEncoder, reason);
    }

    private void finalizeRecordingLocked(AudioEncoder encoder, String reason) {
        String id = states.activeRecordingId;
        String mode = states.activeRecordingMode;
        String pkg = states.activeRecordingPkg;
        long createdAtMs = states.activeRecordingStartMs;

        if (encoder != null) {
            encoder.close();
            if (!encoder.wasDropped() && encoder.getOutFile().exists()) {
                long size = encoder.getOutFile().length();
                long durMs = encoder.getDurationMs();
                int peak = encoder.getMaxSampleAbs();
                writeMeta(id, mode, pkg, encoder.getFormat().ext, size, durMs, createdAtMs, peak);
                System.out.println("[CallWatch] Recording saved id=" + id + " reason=" + reason
                        + " duration=" + (durMs / 1000L) + "s size=" + size + " peak=" + peak);
                wakeAppService("com.nhs.callcapture.ACTION_RECORDING_READY", id, mode, pkg, durMs / 1000L, size);
            } else {
                System.out.println("[CallWatch] Recording dropped id=" + id + " reason=" + reason);
            }
        }
        resetRecordingStateLocked();
    }

    private void resetRecordingStateLocked() {
        activePhoneCapture = null;
        activeVoipCapture = null;
        activeEncoder = null;
        captureThread = null;
        activeManual = false;
        telephonyIdleSinceMs = 0L;
        voipIdleSinceMs = 0L;
        states.recording = false;
        states.activeRecordingId = "";
        states.activeRecordingMode = "";
        states.activeRecordingPkg = "";
        states.activeRecordingPath = "";
        states.activeRecordingStartMs = 0L;
    }

    private void wakeAppService(String action, String id, String mode, String pkg, long durationSec, long sizeBytes) {
        String comp = this.appComponent;
        if (comp == null || comp.isEmpty()) {
            return;
        }
        Map<String, String> extras = new LinkedHashMap<>();
        extras.put("recording_id", id == null ? "" : id);
        extras.put("mode", mode == null ? "" : mode);
        extras.put("pkg", pkg == null ? "" : pkg);
        if (durationSec > 0) {
            extras.put("duration_sec", String.valueOf(durationSec));
        }
        if (sizeBytes > 0) {
            extras.put("size_bytes", String.valueOf(sizeBytes));
        }
        watchExecutor.execute(() -> Platform.startAppForegroundService(comp, action, launchToken, extras));
    }

    private void writeMeta(String id, String mode, String pkg, String formatExt, long sizeBytes, long durationMs, long createdAtMs, int peak) {
        Properties props = new Properties();
        props.setProperty("id", id);
        props.setProperty("mode", mode == null ? "" : mode);
        props.setProperty("pkg", pkg == null ? "" : pkg);
        props.setProperty("format", formatExt);
        props.setProperty("sizeBytes", String.valueOf(sizeBytes));
        props.setProperty("durationMs", String.valueOf(durationMs));
        props.setProperty("createdAtMs", String.valueOf(createdAtMs));
        props.setProperty("peak", String.valueOf(peak));
        File metaFile = new File(workDir, id + ".meta");
        try (FileOutputStream fos = new FileOutputStream(metaFile)) {
            props.store(fos, "CallCapture staging metadata");
        } catch (IOException e) {
            System.err.println("[CallWatch] Failed writing meta for " + id + ": " + e.getMessage());
        }
    }

    public List<CallStates.RecordingInfo> listRecordings() {
        File[] files = workDir.listFiles((dir, name) -> name.endsWith(".meta"));
        if (files == null || files.length == 0) {
            return Collections.emptyList();
        }
        String currentActive = states.activeRecordingId;
        List<CallStates.RecordingInfo> list = new ArrayList<>();
        for (File metaFile : files) {
            String name = metaFile.getName();
            String id = name.substring(0, name.length() - ".meta".length());
            if (id.equals(currentActive)) {
                continue;
            }
            CallStates.RecordingInfo info = readMetaFile(id, metaFile);
            if (info != null) {
                File audio = new File(workDir, id + "." + info.format);
                if (audio.exists()) {
                    list.add(new CallStates.RecordingInfo(
                            info.id, info.mode, info.pkg, info.format,
                            audio.length(), info.durationMs, info.createdAtMs, info.peak
                    ));
                }
            }
        }
        list.sort(Comparator.comparingLong((CallStates.RecordingInfo r) -> r.createdAtMs).reversed());
        return list;
    }

    private CallStates.RecordingInfo readMetaForId(String id) {
        if (!isSafeId(id)) {
            return null;
        }
        File metaFile = new File(workDir, id + ".meta");
        if (!metaFile.exists()) {
            return null;
        }
        return readMetaFile(id, metaFile);
    }

    private CallStates.RecordingInfo readMetaFile(String id, File metaFile) {
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(metaFile)) {
            props.load(fis);
            String mode = props.getProperty("mode", "");
            String pkg = props.getProperty("pkg", "");
            String fmt = props.getProperty("format", "m4a");
            long size = Long.parseLong(props.getProperty("sizeBytes", "0"));
            long dur = Long.parseLong(props.getProperty("durationMs", "0"));
            long created = Long.parseLong(props.getProperty("createdAtMs", "0"));
            int peak = Integer.parseInt(props.getProperty("peak", "0"));
            return new CallStates.RecordingInfo(id, mode, pkg, fmt, size, dur, created, peak);
        } catch (Throwable t) {
            return null;
        }
    }

    public File getRecordingFile(String id) {
        if (!isSafeId(id) || id.equals(states.activeRecordingId)) {
            return null;
        }
        CallStates.RecordingInfo info = readMetaForId(id);
        if (info != null) {
            File f = new File(workDir, id + "." + info.format);
            if (f.exists() && f.isFile()) {
                return f;
            }
        }
        for (AudioEncoder.Format fmt : AudioEncoder.Format.values()) {
            File f = new File(workDir, id + "." + fmt.ext);
            if (f.exists() && f.isFile()) {
                return f;
            }
        }
        return null;
    }

    public boolean deleteRecording(String id) {
        if (!isSafeId(id) || id.equals(states.activeRecordingId)) {
            return false;
        }
        boolean deletedAny = false;
        File meta = new File(workDir, id + ".meta");
        if (meta.exists() && meta.delete()) {
            deletedAny = true;
        }
        for (AudioEncoder.Format fmt : AudioEncoder.Format.values()) {
            File f = new File(workDir, id + "." + fmt.ext);
            if (f.exists() && f.delete()) {
                deletedAny = true;
            }
        }
        return deletedAny;
    }

    public static boolean isSafeId(String id) {
        if (id == null || id.isEmpty() || id.length() > 80) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public String buildPingLine() {
        refreshInstantState();
        String voiceOk = checkVoiceDiag();
        String policyOk = checkPolicyDiag();
        String micOk = checkMicDiag();
        String activeVoip = audioManager != null ? VoipCapture.describeActiveVoip(audioManager) : "unavailable";

        return "OK"
                + " version=1"
                + " uid=" + Process.myUid()
                + " pid=" + Process.myPid()
                + " state=" + states.callState.name()
                + " tel=" + CallStates.formatTelephonyState(states.telephonyState)
                + " telCallback=" + telephonyCallbackActive
                + " audioMode=" + states.audioMode
                + " managed=" + states.managedCall
                + " autoEnabled=" + autoEnabled
                + " recording=" + states.recording
                + " activeId=" + (states.activeRecordingId.isEmpty() ? "none" : states.activeRecordingId)
                + " voiceCall=" + voiceOk
                + " audioPolicy=" + policyOk
                + " mic=" + micOk
                + " activeVoip=" + Commands.percentEncode(activeVoip);
    }

    private static String checkVoiceDiag() {
        try {
            PhoneCapture.testVoiceCallCompatibility();
            return "ok";
        } catch (Throwable t) {
            return Commands.percentEncode("err:" + t.getMessage());
        }
    }

    private static String checkPolicyDiag() {
        try {
            VoipCapture.testPolicyCompatibility();
            return "ok";
        } catch (Throwable t) {
            return Commands.percentEncode("err:" + t.getMessage());
        }
    }

    private static String checkMicDiag() {
        try {
            int minBuf = android.media.AudioRecord.getMinBufferSize(
                    AudioEncoder.SAMPLE_RATE,
                    android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
            android.media.AudioRecord mic = FakeContext.createAudioRecord(
                    android.media.MediaRecorder.AudioSource.MIC,
                    AudioEncoder.SAMPLE_RATE,
                    android.media.AudioFormat.CHANNEL_IN_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, AudioEncoder.SAMPLE_RATE / 10 * 2),
                    false);
            mic.release();
            return "ok";
        } catch (Throwable t) {
            return Commands.percentEncode("err:" + t.getMessage());
        }
    }

    private static final class PinnedCallStateCallback extends TelephonyCallback implements TelephonyCallback.CallStateListener {
        private final CallWatch owner;

        PinnedCallStateCallback(CallWatch owner) {
            this.owner = owner;
        }

        @Override
        public void onCallStateChanged(int state) {
            owner.onTelephonyCallStateChanged(state);
        }
    }
}

package com.nhs.callcapture.shell;

import android.media.AudioManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.telecom.TelecomManager;

import java.io.File;
import java.io.FileWriter;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Headless audio capture & call-watch daemon executed via app_process:
 *   app_process /data/local/tmp com.nhs.callcapture.shell.Main --mode <daemon|check|voice_call|voip|auto|stop> ...
 */
public final class Main {

    public static void main(String[] args) {
        FakeContext ctx = FakeContext.init();
        AudioManager am = ctx.getAudioManager();
        TelecomManager tm = ctx.getTelecomManager();

        String mode = "check";
        String outPath = null;
        String pidFile = null;
        String stopFile = "/data/local/tmp/callcapture.stop";
        String lockDir = null;
        String workDir = "/data/local/tmp/callcapture/staging";
        String portFile = null;
        String formatArg = "m4a";
        String appComponent = "com.nhs.callcapture/.capture.CallMonitorService";
        String launchToken = "";
        int port = LoopbackServer.DEFAULT_PORT;
        boolean strictPort = false;
        Set<String> packages = new LinkedHashSet<>();
        int waitPickupSec = 0;
        boolean autoStop = false;
        boolean dropSilent = false;
        boolean confirmEnd = false;
        boolean managedOnly = false;
        boolean autoWatch = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--mode":
                    if (i + 1 < args.length) mode = args[++i];
                    break;
                case "--out":
                    if (i + 1 < args.length) outPath = args[++i];
                    break;
                case "--format":
                    if (i + 1 < args.length) formatArg = args[++i];
                    break;
                case "--pidfile":
                    if (i + 1 < args.length) pidFile = args[++i];
                    break;
                case "--stopfile":
                    if (i + 1 < args.length) stopFile = args[++i];
                    break;
                case "--lockdir":
                    if (i + 1 < args.length) lockDir = args[++i];
                    break;
                case "--workdir":
                    if (i + 1 < args.length) workDir = args[++i];
                    break;
                case "--port":
                    if (i + 1 < args.length) port = Integer.parseInt(args[++i]);
                    break;
                case "--strict-port":
                    strictPort = true;
                    break;
                case "--portfile":
                    if (i + 1 < args.length) portFile = args[++i];
                    break;
                case "--app-component":
                    if (i + 1 < args.length) appComponent = args[++i];
                    break;
                case "--launch-token":
                    if (i + 1 < args.length) launchToken = args[++i];
                    break;
                case "--auto-watch":
                    autoWatch = true;
                    break;
                case "--pkg":
                    if (i + 1 < args.length) {
                        for (String p : args[++i].split(",")) {
                            String trimmed = p.trim();
                            if (!trimmed.isEmpty()) packages.add(trimmed);
                        }
                    }
                    break;
                case "--wait-pickup":
                    if (i + 1 < args.length) waitPickupSec = Integer.parseInt(args[++i]);
                    break;
                case "--auto-stop":
                    autoStop = true;
                    break;
                case "--drop-silent":
                    dropSilent = true;
                    break;
                case "--confirm-end":
                    confirmEnd = true;
                    break;
                case "--managed-only":
                    managedOnly = true;
                    break;
                case "--help":
                    printUsage();
                    return;
            }
        }

        if ("check".equals(mode)) {
            int rc = runDiagnostics(am, tm);
            System.exit(rc);
            return;
        }

        if ("daemon".equals(mode)) {
            runDaemon(
                    port,
                    strictPort,
                    portFile != null ? new File(portFile) : null,
                    pidFile,
                    new File(workDir),
                    autoWatch,
                    AudioEncoder.Format.parse(formatArg),
                    dropSilent,
                    packages,
                    appComponent,
                    launchToken
            );
            return;
        }

        if ("stop".equals(mode)) {
            stopRunning(stopFile, pidFile);
            return;
        }

        if (outPath == null || outPath.trim().isEmpty()) {
            System.err.println("Error: --out <path.m4a> is required for mode " + mode);
            System.exit(2);
            return;
        }

        deleteFile(stopFile);
        if (pidFile != null) {
            writePidFile(pidFile);
        }

        final String finalPidFile = pidFile;
        final String finalStopFile = stopFile;
        final String finalLockDir = lockDir;
        final boolean finalConfirmEnd = confirmEnd;
        final AtomicBoolean stopping = new AtomicBoolean(false);
        final PhoneCapture[] phoneRef = new PhoneCapture[1];
        final VoipCapture[] voipRef = new VoipCapture[1];
        final AudioEncoder[] encRef = new AudioEncoder[1];

        Runnable triggerStop = () -> {
            if (stopping.compareAndSet(false, true)) {
                if (phoneRef[0] != null) phoneRef[0].stop();
                if (voipRef[0] != null) voipRef[0].stop();
            }
        };

        Thread stopWatcher = new Thread(() -> {
            File sf = new File(finalStopFile);
            boolean confirmingEnd = false;
            long idleSince = 0;

            while (!stopping.get()) {
                if (sf.exists()) {
                    if (finalConfirmEnd && !confirmingEnd) {
                        sf.delete();
                        boolean callUp = isCallStillActive(am, tm);
                        if (!callUp) {
                            System.out.println("[Main] Stop signal detected (" + finalStopFile + ")");
                            triggerStop.run();
                            break;
                        }
                        System.out.println("[Main] Stop signal received while call active (Audio/Telecom); guarding against false IDLE");
                        confirmingEnd = true;
                        idleSince = 0;
                    } else {
                        System.out.println("[Main] Stop signal detected (" + finalStopFile + ")");
                        triggerStop.run();
                        break;
                    }
                } else if (confirmingEnd) {
                    if (isCallStillActive(am, tm)) {
                        idleSince = 0;
                    } else {
                        long now = SystemClock.elapsedRealtime();
                        if (idleSince == 0) {
                            idleSince = now;
                        } else if (now - idleSince >= 2000L) {
                            System.out.println("[Main] Confirmed call ended (Audio/Telecom idle 2s); stopping");
                            triggerStop.run();
                            break;
                        }
                    }
                }
                SystemClock.sleep(confirmingEnd ? 250 : 100);
            }
        }, "callcapture-stop-watch");
        stopWatcher.setDaemon(true);
        stopWatcher.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            triggerStop.run();
            if (encRef[0] != null) encRef[0].close();
            cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
        }, "callcapture-shutdown"));

        try {
            if ("voice_call".equals(mode) && managedOnly) {
                Boolean managed = FakeContext.isInManagedCall(tm);
                if (Boolean.FALSE.equals(managed)) {
                    System.out.println("[Main] Telecom reports self-managed/non-cellular call (isInManagedCall=false); skipping voice_call");
                    cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
                    System.exit(0);
                    return;
                }
            }

            if ("voip".equals(mode) && waitPickupSec > 0) {
                boolean ready = waitForVoipPickup(am, packages, waitPickupSec, stopping);
                if (!ready) {
                    System.out.println("[Main] Call was not answered within " + waitPickupSec + "s; exiting cleanly");
                    cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
                    System.exit(0);
                    return;
                }
            }

            if ("auto".equals(mode)) {
                int amMode = am.getMode();
                mode = FakeContext.isCommunicationMode(amMode) ? "voip" : "voice_call";
            }

            AudioEncoder.Format encFormat = AudioEncoder.Format.parse(formatArg);
            File outFile = new File(outPath);
            AudioEncoder encoder = new AudioEncoder(outFile, dropSilent, encFormat);
            encRef[0] = encoder;

            System.out.println("[Main] Starting mode=" + mode + " format=" + encFormat + " uid=" + Process.myUid()
                    + " pkg=" + ctx.getOpPackageName() + " out=" + outFile.getAbsolutePath());

            if ("voice_call".equals(mode)) {
                PhoneCapture pc = new PhoneCapture(am, tm, encoder);
                phoneRef[0] = pc;
                if (!stopping.get()) pc.run();
            } else if ("voip".equals(mode)) {
                VoipCapture vc = new VoipCapture(am, encoder, packages, false, autoStop);
                voipRef[0] = vc;
                if (!stopping.get()) {
                    vc.start();
                    vc.runLoop();
                }
            } else {
                System.err.println("Unknown mode: " + mode);
                encoder.close();
                cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
                System.exit(2);
                return;
            }

            encoder.close();
            cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
            System.out.println("[Main] Finished cleanly, duration=" + encoder.getDurationSeconds()
                    + "s peak=" + encoder.getMaxSampleAbs());
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            if (encRef[0] != null) encRef[0].close();
            cleanupRunFiles(finalPidFile, finalStopFile, finalLockDir);
            System.exit(1);
        }
    }

    private static void runDaemon(
            int port,
            boolean strictPort,
            File portFile,
            String pidFile,
            File workDir,
            boolean autoWatch,
            AudioEncoder.Format format,
            boolean dropSilent,
            Set<String> packages,
            String appComponent,
            String launchToken
    ) {
        String token = System.getenv("CALLCAPTURE_TOKEN");
        if (token == null || token.trim().isEmpty()) {
            System.err.println("[Main] CALLCAPTURE_TOKEN environment variable is required for daemon mode");
            System.exit(2);
            return;
        }
        if (pidFile != null) {
            writePidFile(pidFile);
        }

        CallWatch watch = new CallWatch(workDir);
        watch.configure(autoWatch, format, dropSilent, packages, appComponent, launchToken);
        LoopbackServer server = new LoopbackServer(port, strictPort, token, watch, portFile);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            watch.stop();
            server.stop();
            if (pidFile != null) deleteFile(pidFile);
        }, "callcapture-daemon-shutdown"));

        try {
            server.start();
            watch.start();
            server.acceptLoop();
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            watch.stop();
            server.stop();
            if (pidFile != null) deleteFile(pidFile);
            System.exit(1);
        }
        if (pidFile != null) deleteFile(pidFile);
        System.exit(0);
    }

    private static boolean isCallStillActive(AudioManager am, TelecomManager tm) {
        int mode = am.getMode();
        if (FakeContext.isAnyCallMode(mode)) {
            return true;
        }
        return Boolean.TRUE.equals(FakeContext.isInManagedCall(tm));
    }

    private static void stopRunning(String stopFile, String pidFile) {
        try {
            File sf = new File(stopFile);
            if (sf.getParentFile() != null && !sf.getParentFile().exists()) {
                sf.getParentFile().mkdirs();
            }
            new FileWriter(sf, false).close();
            if (pidFile != null) {
                File pf = new File(pidFile);
                long deadline = SystemClock.elapsedRealtime() + 3000L;
                while (pf.exists() && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(50);
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.err);
        }
    }

    private static boolean waitForVoipPickup(AudioManager am, Set<String> packages, int timeoutSec, AtomicBoolean stopping) {
        long deadline = SystemClock.elapsedRealtime() + timeoutSec * 1000L;
        while (!stopping.get() && SystemClock.elapsedRealtime() < deadline) {
            if (VoipCapture.isVoipCallActive(am, packages)) {
                return true;
            }
            SystemClock.sleep(250);
        }
        return false;
    }

    private static int runDiagnostics(AudioManager am, TelecomManager tm) {
        boolean allOk = true;
        System.out.println("callcapture-daemon diagnostics");
        System.out.println("  android.sdk=" + Build.VERSION.SDK_INT + " release=" + Build.VERSION.RELEASE);
        System.out.println("  uid=" + Process.myUid() + " pid=" + Process.myPid()
                + " opPackage=" + FakeContext.get().getOpPackageName());
        System.out.println("  audioState=" + VoipCapture.describeActiveVoip(am)
                + " telecomManaged=" + FakeContext.isInManagedCall(tm)
                + " phoneBinder=" + Platform.isServiceAlive("phone"));

        try {
            PhoneCapture.testVoiceCallCompatibility();
            System.out.println("  [OK] VOICE_CALL AudioRecord initialized");
        } catch (Throwable t) {
            allOk = false;
            System.out.println("  [FAIL] VOICE_CALL AudioRecord: " + t);
        }

        try {
            VoipCapture.testPolicyCompatibility();
            System.out.println("  [OK] AudioPolicy (USAGE_VOICE_COMMUNICATION loopback) registered & sink created");
        } catch (Throwable t) {
            allOk = false;
            System.out.println("  [FAIL] AudioPolicy (USAGE_VOICE_COMMUNICATION): " + t);
        }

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
            System.out.println("  [OK] MIC AudioRecord initialized");
        } catch (Throwable t) {
            allOk = false;
            System.out.println("  [FAIL] MIC AudioRecord: " + t);
        }

        return allOk ? 0 : 1;
    }

    private static void writePidFile(String path) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileWriter fw = new FileWriter(f, false)) {
                fw.write(String.valueOf(Process.myPid()));
            }
        } catch (Throwable t) {
            System.err.println("[Main] Could not write pidfile: " + t.getMessage());
        }
    }

    private static void cleanupRunFiles(String pidFile, String stopFile, String lockDir) {
        if (pidFile != null) deleteFile(pidFile);
        deleteFile(stopFile);
        if (lockDir != null) deleteFile(lockDir);
    }

    private static void deleteFile(String path) {
        try {
            new File(path).delete();
        } catch (Throwable ignored) {
        }
    }

    private static void printUsage() {
        System.out.println("Usage: app_process /data/local/tmp com.nhs.callcapture.shell.Main [options]");
        System.out.println("  --mode daemon|check|voice_call|voip|auto|stop");
        System.out.println("  --port <port>                     (daemon loopback port, default: 47832)");
        System.out.println("  --strict-port                     (fail if --port is busy)");
        System.out.println("  --portfile <path>                 (write bound loopback port)");
        System.out.println("  --workdir <path>                  (staging dir for daemon recordings)");
        System.out.println("  --auto-watch                      (enable auto call recording on startup)");
        System.out.println("  --app-component <pkg/cls>         (service component to wake via am)");
        System.out.println("  --launch-token <token>            (per-launch token passed to service)");
        System.out.println("  --out <path>                      (CLI single-shot output file)");
        System.out.println("  --format m4a|aac|ogg|opus|wav     (default: m4a)");
        System.out.println("  --managed-only                    (skip voice_call if Telecom isInManagedCall=false)");
        System.out.println("  --lockdir <path>                  (lock directory removed on exit)");
        System.out.println("  --pkg <comma,separated,packages>  (optional VoIP package filter)");
        System.out.println("  --wait-pickup <seconds>           (wait for VoIP call pickup before recording)");
        System.out.println("  --auto-stop                       (auto-stop VoIP recording 2s after call ends)");
        System.out.println("  --drop-silent                     (delete pure-silence recordings on close)");
        System.out.println("  --confirm-end                     (guard against false IDLE while Audio/Telecom active)");
        System.out.println("  --pidfile <path>");
        System.out.println("  --stopfile <path>");
    }
}

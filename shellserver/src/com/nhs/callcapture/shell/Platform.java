package com.nhs.callcapture.shell;

import android.annotation.SuppressLint;
import android.media.AudioManager;
import android.os.IBinder;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Binder/system-service bridge for app_process:
 * - Binds/rebinds Telephony, Audio, and Telecom services when system/mediaservers restart.
 * - Wakes the app's CallMonitorService via `am start-foreground-service` with a per-launch token.
 */
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
public final class Platform {

    private static volatile Object cachedTelephonyInterface;

    private Platform() {
    }

    public static IBinder getServiceBinder(String serviceName) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getDeclaredMethod("getService", String.class);
            getService.setAccessible(true);
            return (IBinder) getService.invoke(null, serviceName);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isServiceAlive(String serviceName) {
        IBinder binder = getServiceBinder(serviceName);
        return binder != null && binder.pingBinder();
    }

    public static synchronized Object bindTelephonyService() {
        ensureTelephonyFrameworkInitialized();
        try {
            IBinder binder = getServiceBinder("phone");
            if (binder == null) {
                return null;
            }
            Class<?> stub = Class.forName("com.android.internal.telephony.ITelephony$Stub");
            Method asInterface = stub.getDeclaredMethod("asInterface", IBinder.class);
            asInterface.setAccessible(true);
            cachedTelephonyInterface = asInterface.invoke(null, binder);
            return cachedTelephonyInterface;
        } catch (Throwable t) {
            System.err.println("[Platform] bindTelephonyService failed: " + t.getMessage());
            return null;
        }
    }

    private static void ensureTelephonyFrameworkInitialized() {
        try {
            Class<?> tfi = Class.forName("android.telephony.TelephonyFrameworkInitializer");
            Method getter = tfi.getDeclaredMethod("getTelephonyServiceManager");
            getter.setAccessible(true);
            if (getter.invoke(null) != null) {
                return;
            }
            Class<?> tsmClass = Class.forName("android.os.TelephonyServiceManager");
            Object tsm = tsmClass.getDeclaredConstructor().newInstance();
            Method setter = tfi.getDeclaredMethod("setTelephonyServiceManager", tsmClass);
            setter.setAccessible(true);
            setter.invoke(null, tsm);
            System.out.println("[Platform] Initialized TelephonyServiceManager in app_process");
        } catch (Throwable t) {
            System.err.println("[Platform] TelephonyFrameworkInitializer skipped: " + t.getMessage());
        }
    }

    public static Object getBoundTelephonyService() {
        Object cur = cachedTelephonyInterface;
        if (cur != null) {
            return cur;
        }
        return bindTelephonyService();
    }

    public static TelephonyManager rebindTelephony() {
        cachedTelephonyInterface = null;
        clearStaticField(TelephonyManager.class, "sServiceHandleCache");
        clearStaticField(TelephonyManager.class, "sRegistry");
        clearStaticField(TelephonyManager.class, "sIPhoneSubInfo");
        clearStaticField(TelephonyManager.class, "sISub");
        clearStaticField(TelephonyManager.class, "sServiceCache");
        bindTelephonyService();
        return FakeContext.get().getTelephonyManager();
    }

    public static AudioManager rebindAudio() {
        clearStaticField(AudioManager.class, "sService");
        return FakeContext.get().getAudioManager();
    }

    public static TelecomManager rebindTelecom() {
        clearStaticField(TelecomManager.class, "sTelecomService");
        TelecomManager tm = FakeContext.get().getTelecomManager();
        if (tm != null) {
            FakeContext.setFieldIfExists(tm, "mTelecomServiceOverride", null);
        }
        return tm;
    }

    /**
     * Queries call state directly via bound ITelephony binder as a backup if TelephonyManager fails.
     */
    public static int queryTelephonyCallState(TelephonyManager tm) {
        if (tm != null) {
            try {
                return tm.getCallState();
            } catch (Throwable ignored) {
            }
        }
        Object svc = getBoundTelephonyService();
        if (svc != null) {
            try {
                Method m = svc.getClass().getMethod("getCallStateForSlot", int.class);
                return (int) m.invoke(svc, 0);
            } catch (Throwable ignored) {
            }
            try {
                Method m = svc.getClass().getMethod("getCallState");
                return (int) m.invoke(svc);
            } catch (Throwable ignored) {
            }
        }
        return TelephonyManager.CALL_STATE_IDLE;
    }

    /**
     * Wakes the app's CallMonitorService using `am start-foreground-service` so the app
     * does not need a permanent 24/7 foreground notification.
     */
    public static boolean startAppForegroundService(
            String componentName,
            String action,
            String launchToken,
            Map<String, String> extras
    ) {
        if (componentName == null || componentName.trim().isEmpty()) {
            return false;
        }
        List<String> cmd = new ArrayList<>();
        cmd.add("am");
        cmd.add("start-foreground-service");
        cmd.add("--user");
        cmd.add("0");
        cmd.add("-n");
        cmd.add(componentName.trim());
        if (action != null && !action.isEmpty()) {
            cmd.add("-a");
            cmd.add(action);
        }
        if (launchToken != null && !launchToken.isEmpty()) {
            cmd.add("--es");
            cmd.add("token");
            cmd.add(launchToken);
        }
        if (extras != null) {
            for (Map.Entry<String, String> e : extras.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    cmd.add("--es");
                    cmd.add(e.getKey());
                    cmd.add(e.getValue());
                }
            }
        }
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            boolean finished = p.waitFor(5, TimeUnit.SECONDS);
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (out.length() > 0) out.append(' ');
                    out.append(line);
                }
            }
            if (!finished) {
                p.destroyForcibly();
                System.err.println("[Platform] am start-foreground-service timed out");
                return false;
            }
            int exit = p.exitValue();
            if (exit != 0 || out.toString().contains("Error")) {
                System.err.println("[Platform] am start-foreground-service failed (" + exit + "): " + out);
                return false;
            }
            return true;
        } catch (Throwable t) {
            System.err.println("[Platform] startAppForegroundService error: " + t.getMessage());
            return false;
        }
    }

    private static void clearStaticField(Class<?> clazz, String fieldName) {
        try {
            Field f = clazz.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object val = f.get(null);
            if (val instanceof Map) {
                ((Map<?, ?>) val).clear();
            } else {
                f.set(null, null);
            }
        } catch (Throwable ignored) {
        }
    }
}

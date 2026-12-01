package com.nhs.callcapture.shell;

import android.annotation.SuppressLint;
import android.app.Application;
import android.app.Instrumentation;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Initializes ActivityThread and provides a Context whose package/UID attribution
 * matches the running shell/root process inside app_process.
 */
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
public final class FakeContext extends ContextWrapper {

    private static Class<?> ACTIVITY_THREAD_CLASS;
    private static Object ACTIVITY_THREAD;
    private static volatile FakeContext instance;

    private final String packageName;
    private final int uid;

    private FakeContext(Context base, int uid, String packageName) {
        super(base);
        this.uid = uid;
        this.packageName = packageName;
    }

    public static synchronized FakeContext init() {
        if (instance != null) {
            return instance;
        }
        try {
            Class<?> vmRuntimeClass = Class.forName("dalvik.system.VMRuntime");
            Object vmRuntime = vmRuntimeClass.getDeclaredMethod("getRuntime").invoke(null);
            vmRuntimeClass.getDeclaredMethod("setHiddenApiExemptions", String[].class)
                    .invoke(vmRuntime, (Object) new String[]{"L"});
        } catch (Throwable ignored) {
        }
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }
        if (ACTIVITY_THREAD == null) {
            try {
                ACTIVITY_THREAD_CLASS = Class.forName("android.app.ActivityThread");
                Constructor<?> ctor = ACTIVITY_THREAD_CLASS.getDeclaredConstructor();
                ctor.setAccessible(true);
                ACTIVITY_THREAD = ctor.newInstance();

                Field sCurrent = ACTIVITY_THREAD_CLASS.getDeclaredField("sCurrentActivityThread");
                sCurrent.setAccessible(true);
                sCurrent.set(null, ACTIVITY_THREAD);

                Field mSystemThread = ACTIVITY_THREAD_CLASS.getDeclaredField("mSystemThread");
                mSystemThread.setAccessible(true);
                mSystemThread.setBoolean(ACTIVITY_THREAD, true);
            } catch (Exception e) {
                throw new AssertionError("Failed to initialize ActivityThread", e);
            }
        }
        fillConfigurationController();
        int myUid = Process.myUid();
        String pkg = (myUid == Process.SHELL_UID) ? "com.android.shell" : "android";
        fillAppInfo(pkg);

        Context sysCtx = getSystemContext();
        instance = new FakeContext(sysCtx, myUid, pkg);
        fillAppContext(instance);
        return instance;
    }

    public static FakeContext get() {
        if (instance == null) {
            return init();
        }
        return instance;
    }

    private static void fillConfigurationController() {
        try {
            Class<?> ccClass = Class.forName("android.app.ConfigurationController");
            Constructor<?> ccCtor = ccClass.getDeclaredConstructor(ACTIVITY_THREAD_CLASS);
            ccCtor.setAccessible(true);
            Object cc = ccCtor.newInstance(ACTIVITY_THREAD);

            Field mCc = ACTIVITY_THREAD_CLASS.getDeclaredField("mConfigurationController");
            mCc.setAccessible(true);
            mCc.set(ACTIVITY_THREAD, cc);
        } catch (Throwable ignored) {
        }
    }

    private static void fillAppInfo(String pkg) {
        try {
            Class<?> bindClass = Class.forName("android.app.ActivityThread$AppBindData");
            Constructor<?> bindCtor = bindClass.getDeclaredConstructor();
            bindCtor.setAccessible(true);
            Object bindData = bindCtor.newInstance();

            android.content.pm.ApplicationInfo appInfo = new android.content.pm.ApplicationInfo();
            appInfo.packageName = pkg;

            Field appInfoField = bindClass.getDeclaredField("appInfo");
            appInfoField.setAccessible(true);
            appInfoField.set(bindData, appInfo);

            Field mBound = ACTIVITY_THREAD_CLASS.getDeclaredField("mBoundApplication");
            mBound.setAccessible(true);
            mBound.set(ACTIVITY_THREAD, bindData);
        } catch (Throwable ignored) {
        }
    }

    private static Context getSystemContext() {
        try {
            Method m = ACTIVITY_THREAD_CLASS.getDeclaredMethod("getSystemContext");
            m.setAccessible(true);
            return (Context) m.invoke(ACTIVITY_THREAD);
        } catch (Exception e) {
            throw new AssertionError("Failed to getSystemContext()", e);
        }
    }

    private static void fillAppContext(Context ctx) {
        try {
            Application app = Instrumentation.newApplication(Application.class, ctx);
            Field f = ACTIVITY_THREAD_CLASS.getDeclaredField("mInitialApplication");
            f.setAccessible(true);
            f.set(ACTIVITY_THREAD, app);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public String getPackageName() {
        return packageName;
    }

    @Override
    public String getOpPackageName() {
        return packageName;
    }

    @Override
    public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(uid)
                .setPackageName(packageName)
                .build();
    }

    @Override
    public int getDeviceId() {
        return 0;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }

    @Override
    public Context createPackageContext(String packageName, int flags) {
        return this;
    }

    public AudioManager getAudioManager() {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            for (String fieldName : new String[]{"mOriginalContext", "mApplicationContext"}) {
                setFieldIfExists(am, fieldName, this);
            }
        }
        return am;
    }

    public TelecomManager getTelecomManager() {
        TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
        if (tm != null) {
            setFieldIfExists(tm, "mContext", this);
        }
        return tm;
    }

    public TelephonyManager getTelephonyManager() {
        TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (tm != null) {
            setFieldIfExists(tm, "mContext", this);
        }
        return tm;
    }

    public ConnectivityManager getConnectivityManager() {
        return (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public static int getPackageUid(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return -1;
        }
        try {
            PackageManager pm = get().getPackageManager();
            if (pm != null) {
                return pm.getPackageUid(pkg, 0);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /**
     * Returns whether Telecom currently holds a managed cellular call, or null if unavailable.
     */
    public static Boolean isInManagedCall(TelecomManager tm) {
        if (tm == null) {
            return null;
        }
        try {
            return (Boolean) TelecomManager.class.getMethod("isInManagedCall").invoke(tm);
        } catch (Throwable t) {
            return null;
        }
    }

    /** AudioManager modes routed via modem voice path (IN_CALL, CALL_SCREENING, CALL_REDIRECT). */
    public static boolean isVoicePathMode(int mode) {
        return mode == 2 || mode == 4 || mode == 5;
    }

    /** AudioManager modes routed via mixer (IN_COMMUNICATION, COMMUNICATION_REDIRECT). */
    public static boolean isCommunicationMode(int mode) {
        return mode == 3 || mode == 6;
    }

    public static boolean isAnyCallMode(int mode) {
        return isVoicePathMode(mode) || isCommunicationMode(mode);
    }

    /**
     * Creates an AudioRecord bound to FakeContext's AttributionSource/opPackageName,
     * bypassing standard AudioRecord.Builder issues inside app_process.
     */
    public static AudioRecord createAudioRecord(
            int audioSource,
            int sampleRate,
            int channelMask,
            int encoding,
            int bufferSizeBytes,
            boolean privacySensitive
    ) throws Exception {
        AudioAttributes.Builder attrBuilder = new AudioAttributes.Builder();
        Method setInternal = AudioAttributes.Builder.class.getMethod("setInternalCapturePreset", int.class);
        setInternal.invoke(attrBuilder, audioSource);
        if (!privacySensitive && Build.VERSION.SDK_INT >= 30) {
            try {
                AudioAttributes.Builder.class.getMethod("setAllowedCapturePolicy", int.class);
            } catch (Throwable ignored) {
            }
        }
        AudioAttributes attributes = attrBuilder.build();

        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build();

        try {
            AudioRecord.Builder builder = new AudioRecord.Builder()
                    .setAudioSource(audioSource)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSizeBytes);
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setContext(get());
            }
            if (Build.VERSION.SDK_INT >= 30 && audioSource != MediaRecorder.AudioSource.VOICE_CALL) {
                builder.setPrivacySensitive(privacySensitive);
            }
            AudioRecord record = builder.build();
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                return record;
            }
            record.release();
        } catch (Throwable t) {
            System.err.println("[FakeContext] AudioRecord.Builder failed for source=" + audioSource + ": " + t);
        }

        return createAudioRecordReflective(attributes, sampleRate, channelMask, encoding, bufferSizeBytes);
    }

    private static AudioRecord createAudioRecordReflective(
            AudioAttributes attributes,
            int sampleRate,
            int channelMask,
            int encoding,
            int bufferSizeBytes
    ) throws Exception {
        Constructor<AudioRecord> ctor = AudioRecord.class.getDeclaredConstructor(long.class);
        ctor.setAccessible(true);
        AudioRecord audioRecord = ctor.newInstance(0L);

        Field recBuffField = AudioRecord.class.getDeclaredField("mRecordingState");
        recBuffField.setAccessible(true);
        recBuffField.set(audioRecord, AudioRecord.RECORDSTATE_STOPPED);

        Field looperField = AudioRecord.class.getDeclaredField("mInitializationLooper");
        looperField.setAccessible(true);
        looperField.set(audioRecord, Looper.getMainLooper());

        Field attrField = AudioRecord.class.getDeclaredField("mAudioAttributes");
        attrField.setAccessible(true);
        attrField.set(audioRecord, attributes);

        int channelCount = Integer.bitCount(channelMask);
        setFieldIfExists(audioRecord, "mChannelCount", channelCount);
        setFieldIfExists(audioRecord, "mChannelMask", channelMask);
        setFieldIfExists(audioRecord, "mAudioFormat", encoding);

        int[] sampleRateArray = new int[]{sampleRate};
        int[] session = new int[]{0};

        AttributionSource attributionSource = get().getAttributionSource();
        Method asScopedParcelState = AttributionSource.class.getDeclaredMethod("asScopedParcelState");
        asScopedParcelState.setAccessible(true);

        int initResult;
        try (AutoCloseable state = (AutoCloseable) asScopedParcelState.invoke(attributionSource)) {
            Parcel parcel = (Parcel) state.getClass().getDeclaredMethod("getParcel").invoke(state);
            if (Build.VERSION.SDK_INT < 34) {
                Method nativeSetup = AudioRecord.class.getDeclaredMethod(
                        "native_setup", Object.class, Object.class, int[].class,
                        int.class, int.class, int.class, int.class, int[].class,
                        Parcel.class, long.class, int.class);
                nativeSetup.setAccessible(true);
                initResult = (int) nativeSetup.invoke(
                        audioRecord, new WeakReference<>(audioRecord), attributes,
                        sampleRateArray, channelMask, 0, encoding, bufferSizeBytes,
                        session, parcel, 0L, 0);
            } else {
                Method nativeSetup = AudioRecord.class.getDeclaredMethod(
                        "native_setup", Object.class, Object.class, int[].class,
                        int.class, int.class, int.class, int.class, int[].class,
                        Parcel.class, long.class, int.class, int.class);
                nativeSetup.setAccessible(true);
                initResult = (int) nativeSetup.invoke(
                        audioRecord, new WeakReference<>(audioRecord), attributes,
                        sampleRateArray, channelMask, 0, encoding, bufferSizeBytes,
                        session, parcel, 0L, 0, 0);
            }
        }

        if (initResult != AudioRecord.SUCCESS) {
            throw new IllegalStateException("AudioRecord native_setup failed with code " + initResult);
        }

        setFieldIfExists(audioRecord, "mSampleRate", sampleRateArray[0]);
        setFieldIfExists(audioRecord, "mSessionId", session[0]);
        setFieldIfExists(audioRecord, "mState", AudioRecord.STATE_INITIALIZED);

        return audioRecord;
    }

    static void setFieldIfExists(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }
}

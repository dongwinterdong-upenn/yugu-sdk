// SPDX-License-Identifier: Apache-2.0
package com.shengzhiai.yugu.stcompat.internal;

import android.content.Context;
import android.os.SystemClock;

import com.shengzhiai.yugu.stcompat.YuguRecorderListener;
import com.stkouyu.SkEgnManager;
import com.stkouyu.listener.OnInitEngineListener;
import com.stkouyu.listener.OnPlayerListener;
import com.stkouyu.listener.OnRecordBufferListener;
import com.stkouyu.listener.OnRecordListener;
import com.stkouyu.listener.OnRecorderListener;
import com.stkouyu.setting.EngineSetting;
import com.stkouyu.setting.RecordSetting;
import com.stkouyu.util.AiUtil;
import com.stkouyu.util.DeviceUtils;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Engine behind {@code SkEgnManager} (DESIGN 6): cloud only, every listener callback on the main
 * thread. By default one evaluation at a time:
 *
 * <pre>
 * IDLE -startRecord-> RECORDING -pauseRecord-> PAUSED -restartRecord-> RECORDING
 * RECORDING|PAUSED -stopRecord, VAD end, duration, 300 s-> STOP (evaluating, then result delivered)
 * existsAudioTrans: IDLE|STOP -> STOP (evaluating)
 * any -cancel-> IDLE (no further callbacks)       any -recycle-> IDLE, not initialised
 * </pre>
 *
 * A new session may start once the previous result was delivered; until then the engine is busy
 * (onStartRecordFail("engine is busy") or errId 60008).
 *
 * <p>Pipelined evaluation (SDK 2.3.0, {@code YuguCompat.setMaxPendingEvaluations(n)}, n read at each
 * start): a session whose recording ended stays in {@link #pending} until its final result is
 * delivered, and a new session starts unless a session is recording or paused or more than n
 * sessions are pending. With n = 0 that is exactly the rule above. Every session keeps its own
 * tokenId, listeners, file, realtime round and requests; results arrive in completion order. The
 * status follows the recording session: a pipelined session goes from STOP back to IDLE once its
 * stop is handled (capture ended, file complete), and a pipelined existsAudioTrans leaves it IDLE.
 * cancel and recycle end the recording session and every pending one without further callbacks.
 */
public final class CompatEngine {
    /** At most 2 extra submissions for autoRetry. */
    static final int MAX_AUTO_RETRY = 2;
    /** PCM bytes of the 300 s duration limit (16 kHz mono 16 bit): recordings and stream sessions stop here. */
    static final long MAX_PCM_BYTES = (long) CompatConfig.MAX_AUDIO_SECONDS * Wav.BYTES_PER_SECOND;
    /** onRecording is reported at most every 100 ms of audio unless the VAD status changes. */
    static final int REPORT_BYTES = Wav.BYTES_PER_SECOND / 10;
    /** Recordings and stream sessions are WAV files written by the engine. */
    static final AudioFiles.Kind RECORDING_KIND = new AudioFiles.Kind("audio/wav", "wav", false);

    private static final Object INSTANCE_LOCK = new Object();
    private static volatile CompatEngine instance;

    /** Snapshot of the engine configuration taken at init. */
    static final class Config {
        final String appKey;
        final String secretKey;
        final String userId;
        final String baseUrl;
        final int connectTimeoutSec;
        final int serverTimeoutSec;
        final boolean vadEnabled;

        Config(String appKey, String secretKey, String userId, String baseUrl, int connectTimeoutSec,
               int serverTimeoutSec, boolean vadEnabled) {
            this.appKey = appKey;
            this.secretKey = secretKey;
            this.userId = userId;
            this.baseUrl = baseUrl;
            this.connectTimeoutSec = connectTimeoutSec;
            this.serverTimeoutSec = serverTimeoutSec;
            this.vadEnabled = vadEnabled;
        }
    }

    /** One recording or file evaluation. */
    static final class Session {
        final String tokenId;
        final RecordSetting setting;
        final Config config;
        final String coreType;
        final LinkedHashMap<String, String> fields;
        final boolean stream;
        final boolean fileMode;
        // settings snapshot: apps often reuse one RecordSetting for the next question
        final String refText;
        final String audioType;
        final boolean autoRetry;
        final List<String> errIds;
        final boolean needParams;
        final Integer serverTimeoutSec;
        final Integer duration;
        final Integer durationInterval;
        /**
         * RecordSetting.realtime_feedback is 1 on a recording or stream session: onScore also gets
         * the eof 0 intermediate results (DESIGN 14.3).
         */
        final boolean realtime;
        /**
         * A recording or stream session streams over the compat WebSocket while recording: always
         * since 2.1.1, only with realtime_feedback after {@code YuguCompat.setStreamUpload(false)}.
         */
        final boolean streaming;
        /** The log level was INFO or DEBUG at the start: requests carry timing=1 (SDK 2.1.1). */
        final boolean timing;
        /**
         * Started with {@code YuguCompat.setMaxPendingEvaluations(n)}, n &gt; 0 (SDK 2.3.0): the status
         * goes back to IDLE once the stop is handled, while the evaluation goes on.
         */
        final boolean pipelined;
        final EvalTiming phases;
        final CancelToken token = new CancelToken();
        final WavStreamStripper stripper = new WavStreamStripper();
        /** Realtime round, set before the session is published; null when the session does not stream. */
        RealtimeRound round;
        volatile OnRecorderListener recorderListener;
        volatile OnRecordListener recordListener;
        volatile boolean cancelled;
        /** Set on the main thread right before the final callback; later intermediate results are dropped. */
        volatile boolean finalDelivered;
        /** The final callback is queued; guarded by the engine lock. */
        boolean finalPosted;
        /** Guarded by the engine lock. */
        boolean evaluating;
        File file;
        Wav.Writer writer;
        Capture capture;
        EnergyVad vad;
        boolean reportRecording;
        boolean vadAutoStop;
        boolean mutedMusic;
        Integer readTimeoutOverrideMs;
        long pcmBytes;
        boolean writerClosed;
        int lastReportedStatus = -1;
        long lastReportedBytes;
        boolean endRequested;
        /** Main thread only. */
        long startUptime;
        long pausedSince;
        long pausedTotal;
        boolean paused;
        long durationMs;
        long intervalMs;
        Runnable tickTask;

        Session(String tokenId, RecordSetting setting, Config config, OnRecorderListener rl, OnRecordListener l,
                boolean stream, boolean fileMode, boolean pipelined) {
            this.tokenId = tokenId;
            this.pipelined = pipelined;
            this.setting = setting;
            this.config = config;
            this.coreType = setting.getCoreType() == null ? "" : setting.getCoreType().trim();
            this.fields = FormMapper.fields(setting);
            this.stream = stream;
            this.fileMode = fileMode;
            this.refText = setting.getRefText();
            this.audioType = setting.getAudioType();
            this.autoRetry = setting.isAutoRetry();
            List<String> ids = setting.getErrIds();
            this.errIds = ids == null ? new ArrayList<String>() : new ArrayList<String>(ids);
            this.needParams = setting.isNeedRequestParamsInResult();
            this.serverTimeoutSec = setting.getServerTimeout();
            this.duration = setting.getDuration();
            this.durationInterval = setting.getDurationInterval();
            this.realtime = !fileMode && Integer.valueOf(1).equals(setting.getRealtime_feedback());
            this.streaming = !fileMode && (realtime || CompatConfig.streamUpload());
            this.timing = ServerTiming.wanted();
            this.phases = new EvalTiming(tokenId);
            this.recorderListener = rl;
            this.recordListener = l;
        }
    }

    private final Object lock = new Object();
    /** Serialises the start-up of a session with stop, pause, restart and cancel from other threads. */
    private final Object startLock = new Object();
    private volatile Context context;
    private final Player player = new Player();
    /**
     * Guards the audio focus of muteMusic (SDK 2.3.0): pipelined sessions overlap, so the focus is
     * abandoned only when the last session holding it restores the music.
     */
    private final Object musicLock = new Object();
    /** Sessions holding the audio focus, guarded by musicLock. */
    private int musicHolders;

    // guarded by lock
    private Config config;
    private boolean initialized;
    private SkEgnManager.engine_status status = SkEgnManager.engine_status.IDLE;
    private Session current;
    /**
     * Sessions whose recording ended, and file evaluations, without a delivered final result, oldest
     * first; cancelled sessions are removed (SDK 2.3.0). Without pipelining it holds at most current.
     */
    private final ArrayList<Session> pending = new ArrayList<Session>();
    private String lastRecordPath;
    private OnRecorderListener defaultRecorderListener;
    private OnPlayerListener playerListener;
    private OnRecordBufferListener bufferListener;
    private OnInitEngineListener initListener;
    private int initGeneration;
    private AudioInput preparedInput;
    private ExecutorService executor;

    private CompatEngine(Context context) {
        this.context = context;
    }

    /** Process-wide engine; a non-null context replaces the stored application context. */
    public static CompatEngine get(Context context) {
        CompatEngine e = instance;
        if (e == null) {
            synchronized (INSTANCE_LOCK) {
                e = instance;
                if (e == null) {
                    e = new CompatEngine(appContext(context));
                    instance = e;
                }
            }
        }
        if (context != null) {
            e.context = appContext(context);
        }
        return e;
    }

    private static Context appContext(Context c) {
        if (c == null) {
            return null;
        }
        Context app = c.getApplicationContext();
        return app != null ? app : c;
    }

    public Context context() {
        return context;
    }

    /** Platform base from the EngineSetting of the initialised engine, null when none. */
    public static String currentBaseUrl() {
        CompatEngine e = instance;
        if (e == null) {
            return null;
        }
        synchronized (e.lock) {
            return e.config == null ? null : e.config.baseUrl;
        }
    }

    /** Credentials and timeouts of the initialised engine, for TtsClient and ReportClient (SDK 2.2.0). */
    public static final class Account {
        public final String appKey;
        public final String secretKey;
        /** Platform base from EngineSetting.setServerAddress; YuguCompat.setBaseUrl still wins over it. */
        public final String baseUrl;
        /** EngineSetting.setConnectTimeout in seconds, 0 or less for the default. */
        public final int connectTimeoutSec;
        /** EngineSetting.setServerTimeout in seconds, 0 or less for the default. */
        public final int serverTimeoutSec;

        Account(Config c) {
            this.appKey = c.appKey;
            this.secretKey = c.secretKey;
            this.baseUrl = c.baseUrl;
            this.connectTimeoutSec = c.connectTimeoutSec;
            this.serverTimeoutSec = c.serverTimeoutSec;
        }
    }

    /** The account of the engine initialised through SkEgnManager, null when none is initialised. */
    public static Account currentAccount() {
        CompatEngine e = instance;
        if (e == null) {
            return null;
        }
        synchronized (e.lock) {
            return e.initialized && e.config != null ? new Account(e.config) : null;
        }
    }

    // ================================================================ init

    /**
     * Validates the inputs and posts onStartInitEngine then onInitEngineSuccess or
     * onInitEngineFailed(reason) to the listener of the EngineSetting. No network I/O.
     */
    public boolean init(String appKey, String secretKey, String userId, EngineSetting setting, String requestedType) {
        EngineSetting es = setting != null ? setting : EngineSetting.getInstance(context);
        final int gen;
        final OnInitEngineListener listener = es.getOnInitEngineListener();
        synchronized (lock) {
            initListener = listener;
            gen = initGeneration;
        }
        postInit(gen, listener, 0, null);
        String type = requestedType != null ? requestedType : es.getEngineType();
        if (type != null && !"cloud".equals(type)) {
            YLog.w("engine type " + type + " is not available in the compat layer; running on cloud");
        }
        applyLogSettings(es);
        String reason = null;
        String base = null;
        if (Codec.isBlank(appKey)) {
            reason = "appKey is empty";
        } else if (Codec.isBlank(secretKey)) {
            reason = "secretKey is empty";
        } else {
            try {
                base = ServerAddress.resolve(es.getServerAddress());
            } catch (IllegalArgumentException e) {
                reason = e.getMessage();
            }
        }
        if (reason != null) {
            synchronized (lock) {
                initialized = false;
                config = null;
            }
            YLog.e("init failed: " + reason);
            postInit(gen, listener, 2, reason);
            return false;
        }
        String uid = userId != null ? userId : es.getUserId();
        Config c = new Config(appKey.trim(), secretKey.trim(), uid, base, es.getConnectTimeout(), es.getServerTimeout(),
                es.isVADEnabled());
        synchronized (lock) {
            config = c;
            initialized = true;
        }
        YLog.i("engine ready: appKey=" + YLog.maskKey(c.appKey) + " base=" + ServerAddress.effectiveBase(base)
                + " version=" + CompatConfig.SDK_VERSION);
        postInit(gen, listener, 1, null);
        return true;
    }

    private void applyLogSettings(EngineSetting es) {
        applyLogOptions(es, context, false);
        if (es.getEnableUploadLog()) {
            YLog.warnOnce("uploadLog", "log upload is not available in the compat layer; logs stay on the device");
        }
    }

    /**
     * Log options of an EngineSetting: with SDKLogEnabled, logLevel 0, 1, 2 and 3 (and above) give
     * ERROR, WARN, INFO and DEBUG unless {@code YuguCompat.setLogLevel} pinned a level;
     * enableSaveLogCatToFile writes the log to {@code <externalFilesDir>/log/stkouyu_sdk.log}.
     * initEngine applies them, and since 2.1.1 so does every change of these options, also after
     * initEngine; switching SDKLogEnabled off then restores WARN.
     *
     * @param optionChanged called by an EngineSetting setter rather than by initEngine
     */
    public static void applyLogOptions(EngineSetting es, Context context, boolean optionChanged) {
        if (es.isSDKLogEnabled()) {
            int l = es.getLogLevel();
            YLog.setLevelFromSettings(l <= 0 ? YLog.ERROR : l == 1 ? YLog.WARN : l == 2 ? YLog.INFO : YLog.DEBUG);
        } else if (optionChanged) {
            YLog.clearLevelFromSettings();
        }
        if (es.getEnableSaveLogCatToFile()) {
            LogFileSink.ensure(new File(new File(AiUtil.externalFilesDir(context), "log"), "stkouyu_sdk.log"));
        }
    }

    /** Posts one init callback; clearInitListener and recycle drop the pending ones. */
    private void postInit(final int gen, final OnInitEngineListener l, final int kind, final String reason) {
        if (l == null) {
            return;
        }
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                synchronized (lock) {
                    if (gen != initGeneration) {
                        return;
                    }
                }
                if (kind == 0) {
                    l.onStartInitEngine();
                } else if (kind == 1) {
                    l.onInitEngineSuccess();
                } else {
                    l.onInitEngineFailed(reason);
                }
            }
        });
    }

    public boolean isInitialized() {
        synchronized (lock) {
            return initialized;
        }
    }

    // ================================================================ recording

    /**
     * Starts a recording (microphone) or a stream session (setIsStream(true), audio from feed).
     *
     * @throws IllegalArgumentException for an unsupported coreType with
     *         {@code YuguCompat.setThrowOnUnsupportedCoreType(true)}, before any other check
     */
    public void startRecord(RecordSetting setting, OnRecorderListener rl, OnRecordListener l) {
        RecordSetting s = setting != null ? setting : new RecordSetting();
        FormMapper.throwIfUnsupported("startRecord", s);
        synchronized (startLock) {
            startRecordLocked(s, rl, l);
        }
    }

    private void startRecordLocked(RecordSetting s, OnRecorderListener rl, OnRecordListener l) {
        final Session session;
        final int max;
        final int pendingAtStart;
        synchronized (lock) {
            if (rl == null && l == null) {
                rl = defaultRecorderListener;
            }
            if (!initialized || config == null) {
                postEarlyError("startRecord", rl, l, CompatErrIds.ENGINE_NOT_INITIALIZED,
                        CompatErrIds.message(CompatErrIds.ENGINE_NOT_INITIALIZED), null);
                return;
            }
            max = CompatConfig.maxPendingEvaluations();
            if (busyLocked(max)) {
                YLog.w("startRecord rejected: engine is busy (" + status + busyDetailLocked(max) + ")");
                if (rl != null) {
                    postStartFail(rl, "engine is busy");
                } else {
                    postEarlyError("startRecord", null, l, CompatErrIds.ENGINE_BUSY,
                            CompatErrIds.message(CompatErrIds.ENGINE_BUSY), config.appKey);
                }
                return;
            }
            int invalid = FormMapper.validate(s);
            if (invalid != 0) {
                postEarlyError("startRecord", rl, l, invalid, FormMapper.rejection(s, invalid), config.appKey);
                return;
            }
            session = new Session(Codec.newTokenId(), s, config, rl, l, s.getIsStream(), false, max > 0);
            pendingAtStart = pending.size();
            boolean vadOn = config.vadEnabled || s.isVADEnabled();
            session.vad = new EnergyVad(s.getSeek(), s.getRef_length());
            session.reportRecording = vadOn || s.isNeedSoundIntensity();
            session.vadAutoStop = vadOn && !s.isForceRecord();
            if (session.streaming) {
                // before the session is published, so every PCM byte also reaches the round
                session.round = new RealtimeRound(roundConfig(session),
                        session.realtime ? progressListener(session) : null, session.token);
                session.phases.streaming();
            }
            current = session;
            status = SkEgnManager.engine_status.RECORDING;
        }
        try {
            File f = recordFile(s, session.tokenId);
            session.file = session.pipelined ? ownRecordFile(f, session.tokenId) : f;
            session.writer = new Wav.Writer(session.file, Wav.SAMPLE_RATE, Wav.CHANNELS);
        } catch (IOException e) {
            abortStart(session, CompatErrIds.AUDIO_FILE_MISSING, "cannot create record file: " + e.getMessage());
            return;
        }
        if (!session.stream) {
            AudioInput in;
            try {
                in = takePreparedInput(s.getAudioSource());
                if (in == null) {
                    in = CompatConfig.audioInputFactory().open(context, s.getAudioSource());
                }
                session.capture = new Capture(in, captureSink(session), "yugu-stcompat-capture");
                session.capture.startDevice();
            } catch (AudioInput.AudioInputException e) {
                YLog.w("microphone unavailable: " + e.getMessage());
                abortStart(session, CompatErrIds.MICROPHONE_UNAVAILABLE,
                        "microphone unavailable or permission denied: " + e.getMessage());
                return;
            } catch (RuntimeException e) {
                // the audio system of some devices throws other exceptions; the app gets the same callback
                YLog.w("microphone unavailable", e);
                abortStart(session, CompatErrIds.MICROPHONE_UNAVAILABLE,
                        "microphone unavailable or permission denied: " + e);
                return;
            }
        }
        if (s.isMuteMusic()) {
            muteMusic(session);
        }
        synchronized (lock) {
            lastRecordPath = session.file.getAbsolutePath();
        }
        YLog.i("recording started tokenId=" + session.tokenId + " coreType=" + session.coreType
                + (session.stream ? " (stream)" : "") + (session.realtime ? " (realtime_feedback)" : "")
                + (session.streaming ? " (streaming upload)" : " (upload after stop)"));
        if (session.pipelined) {
            logPipelinedStart(session, pendingAtStart, max);
        }
        if (session.round != null) {
            session.round.start();
        }
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                if (session.cancelled) {
                    return;
                }
                session.startUptime = SystemClock.uptimeMillis();
                OnRecorderListener r = session.recorderListener;
                OnRecordListener rec = session.recordListener;
                if (r != null) {
                    r.onStart();
                } else if (rec != null) {
                    rec.onRecordStart();
                }
                startTicks(session);
            }
        });
        // onStart is queued before the first onRecording or onRecordBuffer of the capture thread
        if (session.capture != null) {
            session.capture.startThread();
        }
    }

    private void abortStart(Session session, int errId, String reason) {
        synchronized (lock) {
            if (current == session) {
                current = null;
                status = SkEgnManager.engine_status.IDLE;
            }
        }
        session.cancelled = true;
        if (session.round != null) {
            session.round.cancel();
        }
        closeWriter(session);
        if (session.file != null && session.file.length() <= Wav.HEADER_SIZE) {
            //noinspection ResultOfMethodCallIgnored
            session.file.delete();
        }
        YLog.w("start failed (errId " + errId + "): " + reason);
        OnRecorderListener rl = session.recorderListener;
        if (rl != null) {
            postStartFail(rl, reason);
        } else {
            postFinal(null, session.recordListener, session.tokenId,
                    Envelope.error(session.tokenId, errId, reason, session.config.appKey), errId, reason);
        }
    }

    private Capture.Sink captureSink(final Session s) {
        return new Capture.Sink() {
            @Override
            public void onPcm(byte[] data, int length) {
                handlePcm(s, data, 0, length);
            }

            @Override
            public void onCaptureError(final String reason) {
                MainThread.post(new Runnable() {
                    @Override
                    public void run() {
                        failRecording(s, CompatErrIds.MICROPHONE_UNAVAILABLE, reason);
                    }
                });
            }
        };
    }

    /** Appends PCM to the session file and drives VAD, intensity, buffer callbacks and auto stop. */
    void handlePcm(final Session s, byte[] data, int off, int len) {
        if (s.cancelled || len <= 0) {
            return;
        }
        int n;
        boolean limit;
        synchronized (s) {
            if (s.writerClosed) {
                return;
            }
            long room = MAX_PCM_BYTES - s.pcmBytes;
            n = (int) Math.max(0, Math.min(len, room));
            if (n > 0) {
                try {
                    s.writer.write(data, off, n);
                } catch (IOException e) {
                    final String reason = "cannot write record file: " + e.getMessage();
                    MainThread.post(new Runnable() {
                        @Override
                        public void run() {
                            failRecording(s, CompatErrIds.AUDIO_FILE_MISSING, reason);
                        }
                    });
                    return;
                }
                s.pcmBytes += n;
                if (s.round != null) {
                    // same bytes in the same order as the file, which the REST fallback uploads
                    s.round.audio(data, off, n);
                }
            }
            limit = s.pcmBytes >= MAX_PCM_BYTES;
        }
        int vadStatus = n > 0 ? s.vad.process(data, off, n) : s.vad.status();
        if (s.reportRecording && n > 0) {
            boolean report;
            synchronized (s) {
                report = vadStatus != s.lastReportedStatus || s.pcmBytes - s.lastReportedBytes >= REPORT_BYTES;
                if (report) {
                    s.lastReportedStatus = vadStatus;
                    s.lastReportedBytes = s.pcmBytes;
                }
            }
            if (report) {
                final int st = vadStatus;
                final int intensity = s.vad.takePeakIntensity();
                MainThread.post(new Runnable() {
                    @Override
                    public void run() {
                        if (s.cancelled) {
                            return;
                        }
                        OnRecorderListener r = s.recorderListener;
                        OnRecordListener rec = s.recordListener;
                        if (r != null) {
                            r.onRecording(st, intensity);
                        } else if (rec != null) {
                            rec.onRecording(st, intensity);
                        }
                    }
                });
            }
        }
        final OnRecordBufferListener bl;
        synchronized (lock) {
            bl = bufferListener;
        }
        if (bl != null && n > 0) {
            final byte[] copy = new byte[n];
            System.arraycopy(data, off, copy, 0, n);
            MainThread.post(new Runnable() {
                @Override
                public void run() {
                    if (!s.cancelled) {
                        bl.onRecordBuffer(copy, copy.length);
                    }
                }
            });
        }
        String why = null;
        synchronized (s) {
            if (!s.endRequested && ((vadStatus == 2 && s.vadAutoStop) || limit)) {
                s.endRequested = true;
                why = limit ? "300 s limit" : "VAD end of speech";
            }
        }
        if (why != null) {
            final String reason = why;
            MainThread.post(new Runnable() {
                @Override
                public void run() {
                    autoStop(s, reason);
                }
            });
        }
    }

    private void autoStop(Session s, String why) {
        synchronized (lock) {
            if (current != s || s.cancelled || (status != SkEgnManager.engine_status.RECORDING
                    && status != SkEgnManager.engine_status.PAUSED)) {
                return;
            }
        }
        YLog.i("recording stopped automatically: " + why);
        stopRecord();
    }

    /** Recording broke after it started: stop and deliver an error JSON. */
    private void failRecording(final Session s, final int errId, final String reason) {
        synchronized (lock) {
            if (current != s || s.cancelled || (status != SkEgnManager.engine_status.RECORDING
                    && status != SkEgnManager.engine_status.PAUSED)) {
                return;
            }
            status = SkEgnManager.engine_status.STOP;
            markPendingLocked(s);
        }
        s.phases.stop();
        stopTicks(s);
        if (s.capture != null) {
            s.capture.stop();
        }
        if (s.round != null) {
            s.round.cancel();
        }
        YLog.e("recording failed (errId " + errId + "): " + reason);
        execute(s, new Runnable() {
            @Override
            public void run() {
                if (s.capture != null) {
                    s.capture.await(3000);
                }
                closeWriter(s);
                restoreMusic(s);
                stopHandled(s);
                deliverFailure(s, errId, reason);
            }
        });
    }

    /** Appends caller audio in stream mode (setIsStream(true)). */
    public void feed(byte[] data, int len) {
        if (data == null || len <= 0) {
            return;
        }
        int n = Math.min(len, data.length);
        Session s;
        synchronized (lock) {
            s = current;
            if (s == null || s.cancelled || !s.stream || status != SkEgnManager.engine_status.RECORDING) {
                if (s != null && s.stream && status == SkEgnManager.engine_status.PAUSED) {
                    YLog.d("feed dropped while paused");
                } else {
                    YLog.warnOnce("feedIgnored", "feed ignored: no stream session is recording"
                            + " (use RecordSetting.setIsStream(true) and startRecord first)");
                }
                return;
            }
        }
        byte[] pcm;
        synchronized (s.stripper) {
            pcm = s.stripper.feed(data, n);
        }
        handlePcm(s, pcm, 0, pcm.length);
    }

    /** Stops capture, posts onRecordEnd, then evaluates and posts the result. */
    public void stopRecord() {
        synchronized (startLock) {
            stopRecordLocked();
        }
    }

    private void stopRecordLocked() {
        final Session s;
        synchronized (lock) {
            s = current;
            if (s == null || s.cancelled || s.fileMode || (status != SkEgnManager.engine_status.RECORDING
                    && status != SkEgnManager.engine_status.PAUSED)) {
                YLog.d("stopRecord ignored in state " + status);
                return;
            }
            status = SkEgnManager.engine_status.STOP;
            markPendingLocked(s);
        }
        s.phases.stop();
        stopTicks(s);
        if (s.capture != null) {
            s.capture.stop();
        }
        execute(s, new Runnable() {
            @Override
            public void run() {
                finishRecording(s);
            }
        });
    }

    private void finishRecording(final Session s) {
        if (s.capture != null && !s.capture.await(3000)) {
            YLog.w("capture thread did not stop within 3 s");
        }
        if (s.stream) {
            byte[] rest;
            synchronized (s.stripper) {
                rest = s.stripper.flush();
            }
            if (rest.length > 0) {
                handlePcm(s, rest, 0, rest.length);
            }
        }
        closeWriter(s);
        restoreMusic(s);
        if (s.cancelled) {
            return;
        }
        s.phases.audioPcm(s.pcmBytes);
        YLog.i("recording ended tokenId=" + s.tokenId + " pcmBytes=" + s.pcmBytes);
        // a pipelined session is IDLE again before its onRecordEnd, so the app can start the next item there
        stopHandled(s);
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                OnRecorderListener r = s.recorderListener;
                if (!s.cancelled && r != null) {
                    r.onRecordEnd();
                }
            }
        });
        if (s.round != null) {
            evaluateRealtime(s);
        } else {
            evaluate(s, s.file, RECORDING_KIND);
        }
    }

    private void closeWriter(Session s) {
        synchronized (s) {
            if (s.writerClosed) {
                return;
            }
            s.writerClosed = true;
        }
        if (s.writer != null) {
            try {
                s.writer.close();
            } catch (IOException e) {
                YLog.w("cannot finish record file: " + e.getMessage());
            }
        }
    }

    /** RecordSetting.muteMusic: requests the transient audio focus for the session. */
    private void muteMusic(Session s) {
        synchronized (musicLock) {
            s.mutedMusic = DeviceUtils.muteAudioFocus(context, true);
            if (s.mutedMusic) {
                musicHolders++;
            }
        }
    }

    /**
     * Gives the audio focus back when the last session holding it ends: a pipelined session ends
     * while the next recording may already hold the focus again (SDK 2.3.0). Without pipelining one
     * session holds it at a time, so this is the request and abandon pair of 2.2.0.
     */
    private void restoreMusic(Session s) {
        synchronized (musicLock) {
            if (!s.mutedMusic) {
                return;
            }
            s.mutedMusic = false;
            musicHolders = Math.max(0, musicHolders - 1);
            if (musicHolders == 0) {
                DeviceUtils.muteAudioFocus(context, false);
            }
        }
    }

    // ================================================================ file evaluation

    /**
     * Evaluates {@code setting.getAudioPath()} (DESIGN 6, existsAudioTrans).
     *
     * @throws IllegalArgumentException for an unsupported coreType with
     *         {@code YuguCompat.setThrowOnUnsupportedCoreType(true)}, before any other check
     */
    public void existsAudioTrans(RecordSetting setting, OnRecorderListener rl, OnRecordListener l, Integer bufSize,
                                 Integer timeout) {
        RecordSetting s = setting != null ? setting : new RecordSetting();
        FormMapper.throwIfUnsupported("existsAudioTrans", s);
        final Session session;
        final int max;
        final int pendingAtStart;
        synchronized (lock) {
            if (!initialized || config == null) {
                postEarlyError("existsAudioTrans", rl, l, CompatErrIds.ENGINE_NOT_INITIALIZED,
                        CompatErrIds.message(CompatErrIds.ENGINE_NOT_INITIALIZED), null);
                return;
            }
            max = CompatConfig.maxPendingEvaluations();
            if (busyLocked(max)) {
                postEarlyError("existsAudioTrans", rl, l, CompatErrIds.ENGINE_BUSY,
                        CompatErrIds.message(CompatErrIds.ENGINE_BUSY), config.appKey);
                return;
            }
            int invalid = FormMapper.validate(s);
            if (invalid != 0) {
                postEarlyError("existsAudioTrans", rl, l, invalid, FormMapper.rejection(s, invalid), config.appKey);
                return;
            }
            session = new Session(Codec.newTokenId(), s, config, rl, l, false, true, max > 0);
            pendingAtStart = pending.size();
            current = session;
            // a pipelined file evaluation counts as pending at once; the status follows recordings only
            status = session.pipelined ? SkEgnManager.engine_status.IDLE : SkEgnManager.engine_status.STOP;
            markPendingLocked(session);
            if (s.getAudioPath() != null) {
                lastRecordPath = s.getAudioPath();
            }
        }
        if (session.pipelined) {
            logPipelinedStart(session, pendingAtStart, max);
        }
        // no recording to stop: the timing log counts from this call
        session.phases.stop();
        if (timeout != null && timeout > 0) {
            session.readTimeoutOverrideMs = timeout <= 1000 ? timeout * 1000 : timeout;
        }
        if (bufSize != null) {
            YLog.d("existsAudioTrans bufSize " + bufSize + " has no effect on REST upload");
        }
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                if (session.cancelled) {
                    return;
                }
                OnRecorderListener r = session.recorderListener;
                OnRecordListener rec = session.recordListener;
                if (r != null) {
                    r.onStart();
                    r.onRecordEnd();
                } else if (rec != null) {
                    rec.onRecordStart();
                }
            }
        });
        execute(session, new Runnable() {
            @Override
            public void run() {
                evaluateFile(session);
            }
        });
    }

    private void evaluateFile(Session s) {
        String path = s.setting.getAudioPath();
        File f = path == null || path.trim().isEmpty() ? null : new File(path.trim());
        if (f == null || !f.isFile() || !f.canRead()) {
            deliverError(s, CompatErrIds.AUDIO_FILE_MISSING, CompatErrIds.message(CompatErrIds.AUDIO_FILE_MISSING)
                    + ": " + path);
            return;
        }
        AudioFiles.Kind kind;
        try {
            kind = AudioFiles.kind(f, s.setting.getAudioType());
        } catch (IOException e) {
            deliverError(s, CompatErrIds.AUDIO_FILE_MISSING, "cannot read " + path + ": " + e.getMessage());
            return;
        }
        File upload = f;
        File temp = null;
        if (kind.rawPcm) {
            int rate = s.setting.getSampleRate() > 0 ? s.setting.getSampleRate() : Wav.SAMPLE_RATE;
            int ch = s.setting.getChannel() > 0 ? s.setting.getChannel() : Wav.CHANNELS;
            try {
                temp = File.createTempFile("yugu-" + s.tokenId, ".wav", cacheDir());
                Wav.wrapPcm(f, temp, rate, ch);
                upload = temp;
            } catch (IOException e) {
                deliverError(s, CompatErrIds.AUDIO_FILE_MISSING, "cannot prepare PCM file: " + e.getMessage());
                return;
            }
        }
        s.phases.audioFile(upload.length(), wavSeconds(upload, kind));
        try {
            evaluate(s, upload, kind);
        } finally {
            if (temp != null) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    /** Duration of a WAV upload for the timing log, -1 for other formats or an unreadable header. */
    private static double wavSeconds(File f, AudioFiles.Kind kind) {
        if (!"audio/wav".equals(kind.contentType)) {
            return -1;
        }
        try {
            Wav.Info info = Wav.parse(f);
            return info == null ? -1 : info.durationSeconds();
        } catch (IOException e) {
            return -1;
        }
    }

    private File cacheDir() {
        Context c = context;
        File d = c != null ? c.getCacheDir() : null;
        return d != null ? d : new File(System.getProperty("java.io.tmpdir", "."));
    }

    // ================================================================ evaluation

    private void evaluate(Session s, File audio, AudioFiles.Kind kind) {
        if (s.cancelled) {
            return;
        }
        int pre = AudioFiles.precheck(audio, "audio/wav".equals(kind.contentType));
        if (pre != 0) {
            deliverError(s, pre, CompatErrIds.message(pre));
            return;
        }
        CompatClient.Request req = request(s, audio, kind);
        CompatClient client = CompatClient.fromConfig();
        int round = 0;
        while (true) {
            try {
                CompatClient.Result r = client.execute(req, s.token);
                deliverResult(s, r.body, "attempts=" + r.attempts, r.replayed);
                return;
            } catch (CompatError e) {
                if (s.cancelled) {
                    return;
                }
                if (e.isCancelled()) {
                    deliverInterrupted(s);
                    return;
                }
                int errId = ErrorMapper.errId(e);
                if (s.autoRetry && round < MAX_AUTO_RETRY && matches(s.errIds, errId)) {
                    round++;
                    long delay = CompatConfig.retryPolicy().delayMs(round, CompatConfig.random().nextDouble(), -1);
                    YLog.w("autoRetry " + round + "/" + MAX_AUTO_RETRY + " for errId " + errId + " in " + delay
                            + " ms, same tokenId " + s.tokenId);
                    if (CompatConfig.sleeper().sleep(s.token, delay)) {
                        continue;
                    }
                    if (s.cancelled) {
                        return;
                    }
                    // the wait was interrupted: the app gets the failure that would have been retried
                }
                deliverError(s, errId, ErrorMapper.message(e, errId));
                return;
            }
        }
    }

    /**
     * Final envelope of a platform body: the REST answer and the final frame of the realtime
     * channel are the same body and go through exactly this code (DESIGN 6.2 and 14.3). The
     * platform's timing object goes to the timing log and never into the app's JSON.
     */
    private void deliverResult(Session s, String body, String attempts, boolean replayed) {
        ServerTiming.Split split = ServerTiming.split(body);
        s.phases.serverBody(split.timing);
        s.phases.replayed(replayed);
        String params = null;
        if (s.needParams) {
            params = Envelope.params(s.config.appKey, s.config.userId, System.currentTimeMillis(),
                    s.audioType, Wav.SAMPLE_RATE, Wav.CHANNELS, s.coreType, s.tokenId, s.fields);
        }
        String json;
        try {
            json = Envelope.success(s.tokenId, s.config.appKey, s.config.userId, s.refText,
                    split.body, params, System.currentTimeMillis());
        } catch (IllegalArgumentException e) {
            deliverError(s, ErrorTable.PROTOCOL_ERROR, "invalid platform response: " + e.getMessage());
            return;
        }
        // the timing line names the record the app receives (SDK 2.2.0)
        s.phases.recordId(Envelope.recordIdOf(split.body));
        s.phases.parsed();
        YLog.i("result tokenId=" + s.tokenId + " " + attempts + (replayed ? " replayed" : ""));
        deliverFinal(s, json, 0, null);
    }

    /**
     * End of a realtime_feedback round (DESIGN 14.3): the local pre-check as for REST, then end on
     * the realtime channel and its final frame. A channel that failed before end is finished over
     * REST with the same tokenId; autoRetry re-submits on the realtime channel, because after end
     * the platform may have registered the key for the realtime request.
     */
    private void evaluateRealtime(Session s) {
        RealtimeRound round = s.round;
        try {
            if (s.cancelled) {
                return;
            }
            int pre = AudioFiles.precheck(s.file, true);
            if (pre != 0) {
                // no end: nothing is evaluated or billed
                round.cancel();
                deliverError(s, pre, CompatErrIds.message(pre));
                return;
            }
            RealtimeRound.Outcome o = round.finish();
            int resubmits = 0;
            while (o.kind == RealtimeRound.Outcome.ERROR && !s.cancelled) {
                int errId = ErrorMapper.errId(o.error);
                if (!(s.autoRetry && resubmits < MAX_AUTO_RETRY && matches(s.errIds, errId))) {
                    deliverError(s, errId, ErrorMapper.message(o.error, errId));
                    return;
                }
                resubmits++;
                long delay = CompatConfig.retryPolicy().delayMs(resubmits, CompatConfig.random().nextDouble(), -1);
                YLog.w("autoRetry " + resubmits + "/" + MAX_AUTO_RETRY + " for errId " + errId + " in " + delay
                        + " ms, same tokenId " + s.tokenId);
                if (!CompatConfig.sleeper().sleep(s.token, delay)) {
                    if (!s.cancelled) {
                        // interrupted: the app gets the failure that would have been retried
                        deliverError(s, errId, ErrorMapper.message(o.error, errId));
                    }
                    return;
                }
                o = round.resubmit();
            }
            if (s.cancelled) {
                return;
            }
            if (o.kind == RealtimeRound.Outcome.CANCELLED) {
                deliverInterrupted(s);
                return;
            }
            if (o.kind == RealtimeRound.Outcome.RESULT) {
                deliverResult(s, o.body, "connections=" + o.connections, o.replayed);
            } else if (o.kind == RealtimeRound.Outcome.FALLBACK) {
                s.phases.fallback(o.reason);
                evaluate(s, s.file, RECORDING_KIND);
            }
        } finally {
            round.cancel();
        }
    }

    private RealtimeRound.Config roundConfig(Session s) {
        RealtimeRound.Config c = new RealtimeRound.Config();
        c.baseUrl = ServerAddress.effectiveBase(s.config.baseUrl);
        c.coreType = s.coreType;
        c.appKey = s.config.appKey;
        c.secretKey = s.config.secretKey;
        c.tokenId = s.tokenId;
        c.fields = s.fields;
        c.connectTimeoutMs = connectTimeoutMs(s);
        c.readTimeoutMs = readTimeoutMs(s);
        c.totalTimeoutMs = CompatConfig.totalTimeoutMs();
        c.realtimeFeedback = s.realtime;
        c.timing = s.timing;
        c.phases = s.phases;
        return c;
    }

    /**
     * Intermediate results go to OnRecorderListener.onScore with eof 0; OnRecordListener has no
     * callback for them and gets the final result only.
     */
    private RealtimeRound.Listener progressListener(final Session s) {
        return new RealtimeRound.Listener() {
            @Override
            public void onProgress(String resultJson, String recordId) {
                final String json = Envelope.progress(s.tokenId, recordId, s.config.appKey, s.config.userId, s.refText,
                        resultJson, System.currentTimeMillis());
                MainThread.post(new Runnable() {
                    @Override
                    public void run() {
                        if (s.cancelled || s.finalDelivered) {
                            return;
                        }
                        OnRecorderListener r = s.recorderListener;
                        if (r != null) {
                            r.onScore(json);
                        }
                    }
                });
            }
        };
    }

    static boolean matches(List<String> errIds, int errId) {
        if (errIds == null) {
            return false;
        }
        String id = String.valueOf(errId);
        for (String e : errIds) {
            if (e != null && id.equals(e.trim())) {
                return true;
            }
        }
        return false;
    }

    private CompatClient.Request request(Session s, File audio, AudioFiles.Kind kind) {
        CompatClient.Request req = new CompatClient.Request();
        req.baseUrl = ServerAddress.effectiveBase(s.config.baseUrl);
        req.coreType = s.coreType;
        req.appKey = s.config.appKey;
        req.secretKey = s.config.secretKey;
        req.idempotencyKey = s.tokenId;
        // timing=1 goes to the platform only; params in the result keep the fields of 2.1.0
        req.fields = ServerTiming.requestFields(s.fields, s.timing);
        req.phases = s.phases;
        req.audioFile = audio;
        req.audioFilename = s.tokenId + "." + kind.extension;
        req.audioContentType = kind.contentType;
        req.policy = CompatConfig.retryPolicy();
        req.totalTimeoutMs = CompatConfig.totalTimeoutMs();
        req.connectTimeoutMs = connectTimeoutMs(s);
        req.readTimeoutMs = readTimeoutMs(s);
        return req;
    }

    /** YuguCompat.setTimeouts, then EngineSetting.setConnectTimeout, default 10 s. */
    private static int connectTimeoutMs(Session s) {
        int connect = CompatConfig.connectTimeoutMs();
        return connect > 0 ? connect
                : (s.config.connectTimeoutSec > 0 ? s.config.connectTimeoutSec * 1000 : CompatConfig.DEFAULT_CONNECT_TIMEOUT_MS);
    }

    /**
     * existsAudioTrans timeout, then RecordSetting.setServerTimeout, YuguCompat.setTimeouts,
     * EngineSetting.setServerTimeout, default 120 s. Also the read timeout of the realtime channel.
     */
    private static int readTimeoutMs(Session s) {
        Integer perRecord = s.serverTimeoutSec;
        int read = CompatConfig.readTimeoutMs();
        if (s.readTimeoutOverrideMs != null) {
            return s.readTimeoutOverrideMs;
        } else if (perRecord != null && perRecord > 0) {
            return perRecord * 1000;
        } else if (read > 0) {
            return read;
        }
        return s.config.serverTimeoutSec > 0 ? s.config.serverTimeoutSec * 1000 : CompatConfig.DEFAULT_READ_TIMEOUT_MS;
    }

    /**
     * Runs the evaluation work of a session on a worker thread. An exception nobody expects ends the
     * session with an error like any other failure, so the app always gets its final callback.
     */
    private void execute(final Session s, final Runnable work) {
        executor().execute(new Runnable() {
            @Override
            public void run() {
                try {
                    work.run();
                } catch (Throwable t) {
                    evaluationBroke(s, t);
                }
            }
        });
    }

    private void evaluationBroke(Session s, Throwable t) {
        YLog.e("unexpected error in the evaluation tokenId=" + s.tokenId, t);
        synchronized (lock) {
            if (s.cancelled || s.finalPosted) {
                return;
            }
        }
        if (s.round != null) {
            s.round.cancel();
        }
        closeWriter(s);
        restoreMusic(s);
        stopHandled(s);
        deliverError(s, ErrorTable.PROTOCOL_ERROR, CompatErrIds.unexpected(t));
    }

    /** The worker thread was interrupted while the session waited; nobody cancelled the session. */
    private void deliverInterrupted(Session s) {
        deliverError(s, ErrorTable.CANCELLED, CompatErrIds.INTERRUPTED);
    }

    private void deliverError(Session s, int errId, String message) {
        YLog.w("evaluation failed tokenId=" + s.tokenId + " errId=" + errId + ": " + message);
        s.phases.error(errId);
        deliverFailure(s, errId, message);
    }

    private void deliverFailure(Session s, int errId, String message) {
        deliverFinal(s, Envelope.error(s.tokenId, errId, message, s.config.appKey), errId, message);
    }

    /**
     * Posts the final JSON, once per session; the session stops being busy (and pending) right before
     * the callback runs, and the timing summary is logged right before it too.
     *
     * @param errId 0 for a result, otherwise the number in the error JSON
     * @param error the text in the error JSON, null for a result
     */
    private void deliverFinal(final Session s, final String json, final int errId, final String error) {
        synchronized (lock) {
            if (s.finalPosted) {
                return;
            }
            s.finalPosted = true;
        }
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                synchronized (lock) {
                    if (s.cancelled) {
                        return;
                    }
                    s.evaluating = false;
                    pending.remove(s);
                }
                s.finalDelivered = true;
                s.phases.delivered();
                s.phases.log();
                callFinal(s.recorderListener, s.recordListener, s.tokenId, json, errId, error);
            }
        });
    }

    /**
     * The final callback of an evaluation, on the main thread. A failure (errId not 0) goes to
     * {@link YuguRecorderListener#onScoreFail} when the app passed such a listener (SDK 2.4.0) and,
     * as before, as the error JSON to onScore or onRecordEnd otherwise. When no listener is left to
     * call, one WARN line says so: the lines before it name a result or failure the app never sees.
     */
    private static void callFinal(OnRecorderListener r, OnRecordListener rec, String tokenId, String json, int errId,
                                  String error) {
        if (errId != 0 && r instanceof YuguRecorderListener) {
            ((YuguRecorderListener) r).onScoreFail(errId, error, json);
        } else if (r != null) {
            r.onScore(json);
        } else if (rec != null) {
            rec.onRecordEnd(json);
        } else {
            YLog.w("no listener for the final callback of tokenId=" + tokenId
                    + (errId != 0 ? " (errId " + errId + ")" : "")
                    + ": none was passed, or clearActivityListener was called before the callback");
        }
    }

    /**
     * Error JSON of a start that never became a session, with one WARN line; for 60003 both name the
     * coreType ({@link CompatErrIds#unsupportedCoreType}).
     */
    private void postEarlyError(String entry, OnRecorderListener rl, OnRecordListener l, int errId, String message,
                                String appKey) {
        String tokenId = Codec.newTokenId();
        String json = Envelope.error(tokenId, errId, message, appKey);
        YLog.w(entry + " rejected (errId " + errId + "): " + message);
        postFinal(rl, l, tokenId, json, errId, message);
    }

    /** {@link #callFinal} of a start that never became, or no longer is, a session. */
    private static void postFinal(final OnRecorderListener rl, final OnRecordListener l, final String tokenId,
                                  final String json, final int errId, final String error) {
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                callFinal(rl, l, tokenId, json, errId, error);
            }
        });
    }

    private static void postStartFail(final OnRecorderListener rl, final String reason) {
        MainThread.post(new Runnable() {
            @Override
            public void run() {
                rl.onStartRecordFail(reason);
            }
        });
    }

    /**
     * Whether a new start is refused as busy; {@code max} is the pipelined evaluation switch read at
     * this start. 0: the rule of 2.2.0, busy while the current session records, is paused or waits
     * for its result (pending can only hold current then; a session left from a pipelined time still
     * counts). n &gt; 0 (SDK 2.3.0): busy while a session records or is paused, or while more than n
     * sessions wait for their result, so a new recording may run beside up to n pending ones.
     */
    private boolean busyLocked(int max) {
        if (max <= 0) {
            return busyLocked() || !pending.isEmpty();
        }
        Session s = current;
        boolean recording = s != null && !s.cancelled && (status == SkEgnManager.engine_status.RECORDING
                || status == SkEgnManager.engine_status.PAUSED);
        return recording || pending.size() > max;
    }

    private boolean busyLocked() {
        Session s = current;
        if (s == null || s.cancelled) {
            return false;
        }
        return status == SkEgnManager.engine_status.RECORDING || status == SkEgnManager.engine_status.PAUSED
                || s.evaluating;
    }

    /** Pending count and switch for the busy log line of a pipelined start, "" without pipelining. */
    private String busyDetailLocked(int max) {
        return max > 0 ? ", pending=" + pending.size() + " maxPendingEvaluations=" + max : "";
    }

    /** The session stopped recording (or is a file evaluation): it waits for its result. */
    private void markPendingLocked(Session s) {
        s.evaluating = true;
        if (!pending.contains(s)) {
            pending.add(s);
        }
    }

    /**
     * A pipelined session's stop is handled (capture ended, file complete): the status is IDLE again
     * unless a newer session started meanwhile. Sessions without pipelining stay in STOP as before.
     */
    private void stopHandled(Session s) {
        if (!s.pipelined) {
            return;
        }
        synchronized (lock) {
            if (current == s && !s.cancelled && status == SkEgnManager.engine_status.STOP) {
                status = SkEgnManager.engine_status.IDLE;
            }
        }
    }

    private static void logPipelinedStart(Session s, int pendingAtStart, int max) {
        YLog.i("pipelined evaluation tokenId=" + s.tokenId + " pending=" + pendingAtStart + " maxPendingEvaluations=" + max
                + (s.fileMode ? " (existsAudioTrans)" : ""));
    }

    // ================================================================ ticks (main thread)

    private void startTicks(final Session s) {
        Integer d = s.duration;
        if (d == null || d <= 0) {
            return;
        }
        Integer iv = s.durationInterval;
        s.durationMs = d;
        s.intervalMs = iv != null && iv > 0 ? iv : 100;
        scheduleTick(s);
    }

    private void scheduleTick(final Session s) {
        if (s.durationMs <= 0) {
            return;
        }
        MainThread.remove(s.tickTask);
        s.tickTask = new Runnable() {
            @Override
            public void run() {
                tick(s);
            }
        };
        long elapsed = elapsed(s);
        long nextBoundary = (elapsed / s.intervalMs + 1) * s.intervalMs;
        long delay = Math.max(1, Math.min(nextBoundary, s.durationMs) - elapsed);
        MainThread.postDelayed(s.tickTask, delay);
    }

    private void stopTicks(final Session s) {
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                MainThread.remove(s.tickTask);
                s.tickTask = null;
            }
        });
    }

    private long elapsed(Session s) {
        long now = s.paused ? s.pausedSince : SystemClock.uptimeMillis();
        return Math.max(0, now - s.startUptime - s.pausedTotal);
    }

    private void tick(Session s) {
        synchronized (lock) {
            if (current != s || s.cancelled || status != SkEgnManager.engine_status.RECORDING) {
                return;
            }
        }
        long remaining = Math.max(0, s.durationMs - elapsed(s));
        double percent = s.durationMs > 0 ? remaining * 100.0 / s.durationMs : 0;
        OnRecorderListener r = s.recorderListener;
        if (r != null) {
            r.onTick(remaining, percent);
        }
        if (remaining <= 0) {
            YLog.i("recording reached duration " + s.durationMs + " ms");
            stopRecord();
        } else {
            scheduleTick(s);
        }
    }

    // ================================================================ pause, cancel, recycle

    public void pauseRecord() {
        synchronized (startLock) {
            pauseRecordLocked();
        }
    }

    private void pauseRecordLocked() {
        final Session s;
        synchronized (lock) {
            s = current;
            if (s == null || s.cancelled || status != SkEgnManager.engine_status.RECORDING) {
                YLog.d("pauseRecord ignored in state " + status);
                return;
            }
            status = SkEgnManager.engine_status.PAUSED;
        }
        if (s.capture != null) {
            s.capture.pause();
        }
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                s.paused = true;
                s.pausedSince = SystemClock.uptimeMillis();
                MainThread.remove(s.tickTask);
                s.tickTask = null;
                OnRecorderListener r = s.recorderListener;
                if (!s.cancelled && r != null) {
                    r.onPause();
                }
            }
        });
    }

    public void restartRecord() {
        synchronized (startLock) {
            restartRecordLocked();
        }
    }

    private void restartRecordLocked() {
        final Session s;
        synchronized (lock) {
            s = current;
            if (s == null || s.cancelled || status != SkEgnManager.engine_status.PAUSED) {
                YLog.d("restartRecord ignored in state " + status);
                return;
            }
            status = SkEgnManager.engine_status.RECORDING;
        }
        if (s.capture != null && !s.capture.resume()) {
            MainThread.post(new Runnable() {
                @Override
                public void run() {
                    failRecording(s, CompatErrIds.MICROPHONE_UNAVAILABLE, "microphone could not be restarted");
                }
            });
            return;
        }
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                if (s.paused) {
                    s.pausedTotal += SystemClock.uptimeMillis() - s.pausedSince;
                    s.paused = false;
                }
                if (!s.cancelled) {
                    scheduleTick(s);
                }
            }
        });
    }

    /**
     * Stops and discards the current session and, with pipelined evaluation, every session waiting
     * for its result; no further callbacks from any of them. Idempotent.
     */
    public void cancel() {
        synchronized (startLock) {
            cancelLocked();
        }
    }

    private void cancelLocked() {
        List<Session> cancelled = new ArrayList<Session>();
        synchronized (lock) {
            Session s = current;
            current = null;
            status = SkEgnManager.engine_status.IDLE;
            if (s != null && !s.cancelled) {
                s.cancelled = true;
                cancelled.add(s);
            }
            for (Session p : pending) {
                if (!p.cancelled) {
                    p.cancelled = true;
                    cancelled.add(p);
                }
            }
            pending.clear();
        }
        for (Session s : cancelled) {
            discard(s);
        }
    }

    /** Ends a cancelled session: the round and any request in flight, ticks, capture, file, audio focus. */
    private void discard(final Session s) {
        YLog.i("session cancelled tokenId=" + s.tokenId);
        s.token.cancel();
        stopTicks(s);
        if (s.capture != null) {
            s.capture.stop();
        }
        Runnable cleanup = new Runnable() {
            @Override
            public void run() {
                if (s.capture != null) {
                    s.capture.await(3000);
                }
                closeWriter(s);
                restoreMusic(s);
            }
        };
        ExecutorService ex = executorIfRunning();
        if (ex != null) {
            ex.execute(cleanup);
        } else {
            new Thread(cleanup, "yugu-stcompat-cancel").start();
        }
    }

    /** Releases recorder, player, executor and listeners. Idempotent. */
    public void recycle() {
        cancel();
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                player.stop(false);
            }
        });
        releaseMicInternal(true);
        ExecutorService ex;
        synchronized (lock) {
            initialized = false;
            config = null;
            defaultRecorderListener = null;
            playerListener = null;
            bufferListener = null;
            initListener = null;
            initGeneration++;
            status = SkEgnManager.engine_status.IDLE;
            ex = executor;
            executor = null;
        }
        if (ex != null) {
            ex.shutdown();
        }
    }

    public void clearActivityListener() {
        synchronized (lock) {
            defaultRecorderListener = null;
            playerListener = null;
            bufferListener = null;
            if (current != null) {
                current.recorderListener = null;
                current.recordListener = null;
            }
            // pipelined sessions waiting for their result hold listeners too
            for (Session p : pending) {
                p.recorderListener = null;
                p.recordListener = null;
            }
        }
    }

    public void clearInitListener() {
        synchronized (lock) {
            initListener = null;
            initGeneration++;
        }
    }

    public void setRecorderListener(OnRecorderListener l) {
        synchronized (lock) {
            defaultRecorderListener = l;
            if (current != null && current.recordListener == null) {
                current.recorderListener = l;
            }
        }
    }

    public void setPlayerListener(OnPlayerListener l) {
        synchronized (lock) {
            playerListener = l;
        }
    }

    public void setBufferListener(OnRecordBufferListener l) {
        synchronized (lock) {
            bufferListener = l;
        }
    }

    // ================================================================ microphone

    /** Opens the microphone ahead of the next recording. */
    public boolean activeMic() {
        synchronized (lock) {
            if (preparedInput != null) {
                return true;
            }
            if (current != null && current.capture != null && (status == SkEgnManager.engine_status.RECORDING
                    || status == SkEgnManager.engine_status.PAUSED)) {
                return true;
            }
        }
        AudioInput in;
        try {
            in = CompatConfig.audioInputFactory().open(context, null);
        } catch (AudioInput.AudioInputException e) {
            YLog.w("activeMic failed: " + e.getMessage());
            return false;
        }
        synchronized (lock) {
            if (preparedInput == null) {
                preparedInput = in;
                return true;
            }
        }
        in.release();
        return true;
    }

    /** Releases a microphone opened by activeMic; false while a recording uses it. */
    public boolean releaseMic() {
        return releaseMicInternal(false);
    }

    private boolean releaseMicInternal(boolean force) {
        AudioInput in;
        synchronized (lock) {
            if (!force && current != null && current.capture != null && !current.cancelled
                    && (status == SkEgnManager.engine_status.RECORDING || status == SkEgnManager.engine_status.PAUSED)) {
                return false;
            }
            in = preparedInput;
            preparedInput = null;
        }
        if (in != null) {
            in.release();
        }
        return true;
    }

    private AudioInput takePreparedInput(Integer audioSource) {
        synchronized (lock) {
            if (audioSource != null && audioSource != android.media.MediaRecorder.AudioSource.MIC) {
                return null;
            }
            AudioInput in = preparedInput;
            preparedInput = null;
            return in;
        }
    }

    // ================================================================ playback

    public void playback() {
        String path;
        synchronized (lock) {
            path = lastRecordPath;
        }
        playWithPath(path);
    }

    public void playWithPath(final String path) {
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                player.play(path, new Player.Events() {
                    @Override
                    public void onStart() {
                        OnPlayerListener l = playerListener();
                        if (l != null) {
                            l.onPlayStart();
                        }
                    }

                    @Override
                    public void onFail(String reason) {
                        YLog.w("playback failed: " + reason);
                        OnPlayerListener l = playerListener();
                        if (l != null) {
                            l.onPlayStartFail(reason);
                        }
                    }

                    @Override
                    public void onEnd() {
                        OnPlayerListener l = playerListener();
                        if (l != null) {
                            l.onPlayEnd();
                        }
                    }
                });
            }
        });
    }

    public void stopPlay() {
        MainThread.run(new Runnable() {
            @Override
            public void run() {
                player.stop(true);
            }
        });
    }

    private OnPlayerListener playerListener() {
        synchronized (lock) {
            return playerListener;
        }
    }

    // ================================================================ state

    public SkEgnManager.engine_status status() {
        synchronized (lock) {
            return status;
        }
    }

    public String lastRecordPath() {
        synchronized (lock) {
            return lastRecordPath;
        }
    }

    /** Current tokenId, for tests and logs. */
    public String currentTokenId() {
        synchronized (lock) {
            return current == null ? null : current.tokenId;
        }
    }

    /**
     * Sessions whose recording ended, and file evaluations, that have not delivered their final
     * result (SDK 2.3.0); the count drops right before the final callback runs.
     */
    public int pendingEvaluations() {
        synchronized (lock) {
            return pending.size();
        }
    }

    /** {@link #pendingEvaluations()} of the process-wide engine, 0 when none was created. */
    public static int pendingCount() {
        CompatEngine e = instance;
        return e == null ? 0 : e.pendingEvaluations();
    }

    private ExecutorService executor() {
        synchronized (lock) {
            if (executor == null) {
                executor = Executors.newCachedThreadPool(new ThreadFactory() {
                    private final AtomicInteger n = new AtomicInteger();

                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "yugu-stcompat-" + n.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return executor;
        }
    }

    private ExecutorService executorIfRunning() {
        synchronized (lock) {
            return executor;
        }
    }

    // ================================================================ files

    /** recordFilePath/recordName, or {@code <externalFilesDir>/record/<tokenId>.wav}. */
    File recordFile(RecordSetting s, String tokenId) {
        String dir = s.getRecordFilePath();
        String name = s.getRecordName();
        if (!Codec.isBlank(dir) && Codec.isBlank(name) && hasAudioExtension(dir)) {
            return new File(dir.trim());
        }
        File d = !Codec.isBlank(dir) ? new File(dir.trim()) : new File(AiUtil.externalFilesDir(context), "record");
        String n = !Codec.isBlank(name) ? name.trim() : tokenId + ".wav";
        return new File(d, n);
    }

    /**
     * The record file of a pipelined recording (SDK 2.3.0): a fixed recordName or recordFilePath, fine
     * one at a time, would truncate the file of a session still waiting for its result, which its
     * pre-check, a REST upload or the fallback after a broken channel read. Then this recording goes
     * to {@code <name>-<tokenId><extension>} in the same directory instead, with one WARN line;
     * getLastRecordPath returns the file used.
     */
    private File ownRecordFile(File f, String tokenId) {
        File want = f.getAbsoluteFile();
        synchronized (lock) {
            boolean taken = false;
            for (Session p : pending) {
                if (p.file != null && p.file.getAbsoluteFile().equals(want)) {
                    taken = true;
                    break;
                }
            }
            if (!taken) {
                return f;
            }
        }
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String own = dot > 0 ? name.substring(0, dot) + "-" + tokenId + name.substring(dot) : name + "-" + tokenId;
        YLog.w("record file " + name + " still belongs to an evaluation waiting for its result; tokenId " + tokenId
                + " records to " + own);
        return new File(want.getParentFile(), own);
    }

    private static boolean hasAudioExtension(String path) {
        String p = path.trim().toLowerCase(Locale.ROOT);
        return p.endsWith(".wav") || p.endsWith(".mp3") || p.endsWith(".pcm");
    }

    /** Test hook: drops the process-wide instance after recycling it. */
    public static void resetForTests() {
        CompatEngine e;
        synchronized (INSTANCE_LOCK) {
            e = instance;
            instance = null;
        }
        if (e != null) {
            e.recycle();
        }
    }
}

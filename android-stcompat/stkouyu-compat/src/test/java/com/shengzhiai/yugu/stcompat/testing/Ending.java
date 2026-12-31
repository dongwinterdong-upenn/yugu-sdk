package com.shengzhiai.yugu.stcompat.testing;

import com.shengzhiai.yugu.stcompat.internal.CompatConfig;
import com.shengzhiai.yugu.stcompat.internal.CompatEngine;
import com.stkouyu.CoreType;
import com.stkouyu.SkEgnManager;
import com.stkouyu.YuguCompat;
import com.stkouyu.listener.OnRecordListener;
import com.stkouyu.listener.OnRecorderListener;
import com.stkouyu.setting.RecordSetting;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Every way an evaluation of SkEgnManager can end: the results, each kind of failure and the refused
 * starts. {@link #play} runs one of them the same way for any listener, so two listeners, or two
 * versions of the SDK, can be compared.
 */
public enum Ending {
    RESULT(0) {
        @Override
        void run(Stage s) {
            s.read(s.item());
        }
    },
    RESULT_AFTER_PROGRESS(0) {
        @Override
        void run(Stage s) {
            s.platform.progress = Stage.PROGRESS;
            RecordSetting item = s.item();
            item.setRealtime_feedback(1);
            s.read(item);
        }
    },
    RESULT_AFTER_TWO_FAILURES(0) {
        @Override
        void run(Stage s) {
            s.platform.answer(Stage.BUSY, Stage.BUSY);
            s.read(s.item());
        }
    },
    RESULT_OF_A_FILE(0) {
        @Override
        void run(Stage s) {
            RecordSetting item = s.item();
            item.setAudioPath(Fixtures.file("spec/fixtures/audio/zh_short.wav").getAbsolutePath());
            s.file(item);
        }
    },
    REALTIME_50200_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            s.platform.answer(Stage.BUSY, Stage.BUSY, Stage.BUSY);
            s.read(s.item());
        }
    },
    PROGRESS_THEN_50200_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            s.platform.progress = Stage.PROGRESS;
            s.platform.answer(Stage.BUSY, Stage.BUSY, Stage.BUSY);
            RecordSetting item = s.item();
            item.setRealtime_feedback(1);
            s.read(item);
        }
    },
    AUTO_RETRY_USED_UP(20009) {
        @Override
        void run(Stage s) {
            for (int i = 0; i < 9; i++) {
                s.platform.answer(Stage.BUSY);
            }
            RecordSetting item = s.item();
            item.setAutoRetry(true);
            s.read(item);
        }
    },
    CONNECTION_LOST_THREE_TIMES_AFTER_END(20009) {
        @Override
        void run(Stage s) {
            s.platform.answer("drop", "drop", "drop");
            s.read(s.item());
        }
    },
    QUOTA_USED_UP(40902) {
        @Override
        void run(Stage s) {
            s.platform.answer("{\"event\":\"error\",\"code\":40902,\"message\":\"套餐额度和账户余额均不足\"}");
            s.read(s.item());
        }
    },
    ERROR_FRAME_WITHOUT_CODE(50000) {
        @Override
        void run(Stage s) {
            s.platform.answer("{\"event\":\"error\",\"message\":\"NullPointerException\"}");
            s.read(s.item());
        }
    },
    CLOSED_BY_THE_PLATFORM(90005) {
        @Override
        void run(Stage s) {
            s.platform.answer("close:1008");
            s.read(s.item());
        }
    },
    FALLBACK_UPLOAD_503_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            CompatConfig.setWsConnector(FakeWs.REFUSING);
            s.uploadFails(503, 50200, "上游评测服务暂不可用", 3);
            s.read(s.item());
        }
    },
    UPLOAD_502_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            YuguCompat.setStreamUpload(false);
            s.uploadFails(502, 0, "bad gateway", 3);
            s.read(s.item());
        }
    },
    UPLOAD_CONNECTION_FAILS_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            YuguCompat.setStreamUpload(false);
            for (int i = 0; i < 3; i++) {
                s.transport.fail(new java.net.UnknownHostException("open.shengzhiai.com"));
            }
            s.read(s.item());
        }
    },
    UPLOAD_SIGNATURE_REFUSED(2003) {
        @Override
        void run(Stage s) {
            YuguCompat.setStreamUpload(false);
            s.uploadFails(401, 2003, "签名验证失败", 1);
            s.read(s.item());
        }
    },
    UPLOAD_ANSWER_WITHOUT_RESULT(90005) {
        @Override
        void run(Stage s) {
            YuguCompat.setStreamUpload(false);
            s.transport.respond(200, "{\"recordId\":\"eval_x\"}");
            s.read(s.item());
        }
    },
    FILE_UPLOAD_500_THREE_TIMES(20009) {
        @Override
        void run(Stage s) {
            s.uploadFails(500, 50000, "服务器内部错误", 3);
            RecordSetting item = s.item();
            item.setAudioPath(Fixtures.file("spec/fixtures/audio/zh_short.wav").getAbsolutePath());
            s.file(item);
        }
    },
    FILE_MISSING(60001) {
        @Override
        void run(Stage s) {
            RecordSetting item = s.item();
            item.setAudioPath(new File(s.dir, "missing.wav").getAbsolutePath());
            s.file(item);
        }
    },
    FILE_WITHOUT_PATH(60001) {
        @Override
        void run(Stage s) {
            s.file(s.item());
        }
    },
    NO_AUDIO(60002) {
        @Override
        void run(Stage s) {
            s.start(s.item());
            s.stop();
        }
    },
    TOO_SHORT(60005) {
        @Override
        void run(Stage s) {
            s.start(s.item());
            s.feed(Arrays.copyOf(Stage.PCM, 16000));
            s.stop();
        }
    },
    TOO_SHORT_WITHOUT_STREAMING(60005) {
        @Override
        void run(Stage s) {
            YuguCompat.setStreamUpload(false);
            s.start(s.item());
            s.feed(Arrays.copyOf(Stage.PCM, 16000));
            s.stop();
        }
    },
    MICROPHONE_BREAKS_WHILE_RECORDING(60004) {
        @Override
        void run(Stage s) {
            CompatConfig.setAudioInputFactory(new FakeAudio(Fixtures.tone(200, 5000)).readErrorAfterData(-3));
            RecordSetting item = s.item();
            item.setIsStream(false);
            s.start(item);
        }
    },
    MICROPHONE_GONE_AFTER_A_PAUSE(60004) {
        @Override
        void run(Stage s) {
            CompatConfig.setAudioInputFactory(new FakeAudio(Stage.PCM).failStart(2, null));
            RecordSetting item = s.item();
            item.setIsStream(false);
            s.start(item);
            Main.settle(40);
            s.manager.pauseRecord();
            s.manager.restartRecord();
        }
    },
    RECORD_FILE_BREAKS_WHILE_RECORDING(60001) {
        @Override
        void run(Stage s) {
            s.start(s.item());
            s.feed(Arrays.copyOf(Stage.PCM, 32000));
            s.breakRecordFile();
            s.manager.feed(Arrays.copyOf(Stage.PCM, 3200));
        }
    },
    NOT_INITIALISED(60007) {
        @Override
        void run(Stage s) {
            s.manager.recycle();
            s.start(s.item());
        }
    },
    NOT_INITIALISED_FILE(60007) {
        @Override
        void run(Stage s) {
            s.manager.recycle();
            s.file(s.item());
        }
    },
    UNSUPPORTED_CORE_TYPE(60003) {
        @Override
        void run(Stage s) {
            s.start(new RecordSetting("open.eval", "x"));
        }
    },
    UNSUPPORTED_CORE_TYPE_FILE(60003) {
        @Override
        void run(Stage s) {
            s.file(new RecordSetting("asr.rec", "x"));
        }
    },
    EMPTY_REF_TEXT(60006) {
        @Override
        void run(Stage s) {
            s.start(new RecordSetting(CoreType.CN_SENT_EVAL, ""));
        }
    },
    BUSY_FILE(60008) {
        @Override
        void run(Stage s) {
            s.manager.startRecord(s.item(), new Events().recorder);
            Main.idle();
            s.file(s.item());
        }
    },
    /** Refused starts: onStartRecordFail, or the error JSON for an OnRecordListener. */
    BUSY(Stage.REFUSED) {
        @Override
        void run(Stage s) {
            s.manager.startRecord(s.item(), new Events().recorder);
            Main.idle();
            s.start(s.item());
        }
    },
    MICROPHONE_DENIED(Stage.REFUSED) {
        @Override
        void run(Stage s) {
            CompatConfig.setAudioInputFactory(new FakeAudio(null).failOpen());
            RecordSetting item = s.item();
            item.setIsStream(false);
            s.start(item);
        }
    },
    RECORD_FILE_NOT_CREATED(Stage.REFUSED) {
        @Override
        void run(Stage s) {
            RecordSetting item = s.item();
            item.setRecordFilePath(new File(s.plainFile(), "records").getPath());
            s.start(item);
        }
    };

    /** errId of the error JSON, 0 for a result, {@link Stage#REFUSED} for a refused start. */
    public final int errId;

    Ending(int errId) {
        this.errId = errId;
    }

    abstract void run(Stage s);

    /**
     * Plays this ending on fresh singletons ({@link CompatTestBase#setUpCompat}) and returns once the
     * final callback came and nothing followed it.
     *
     * @param recorder gets the callbacks, or null to use {@code record}
     * @param ended    whether the final callback came
     */
    public void play(CompatTestBase test, OnRecorderListener recorder, OnRecordListener record, BooleanSupplier ended) {
        run(new Stage(test, recorder, record));
        Main.await("final callback of " + this, 10000, ended);
        Main.settle(40);
    }

    /** The manager, the scripted platform and the REST transport of one ending. */
    public static final class Stage {
        /** {@link Ending#errId} of the endings that reach an OnRecorderListener as onStartRecordFail. */
        public static final int REFUSED = -1;
        /** 1.92 s of 16 kHz mono PCM16. */
        public static final byte[] PCM = Fixtures.pcm("spec/fixtures/audio/zh_short.wav");
        /** The error frame an app got when the scoring service was restarting (2026-12-31). */
        public static final String BUSY = "{\"event\":\"error\",\"code\":50200,\"message\":\"评分服务暂不可用，未生成报告\"}";
        static final String PROGRESS = ScriptedPlatform.progressFrame(ScriptedPlatform.chineseUnits("今天天气很好"), 0, 2, -1, 32000);

        public final SkEgnManager manager;
        public final Platform platform = new Platform();
        public final FakeTransport transport;
        final File dir;
        private final OnRecorderListener recorder;
        private final OnRecordListener record;

        public Stage(CompatTestBase test, OnRecorderListener recorder, OnRecordListener record) {
            this.recorder = recorder;
            this.record = record;
            CompatConfig.setWsConnector(new FakeWs().script(platform));
            transport = test.transport;
            dir = test.app.getCacheDir();
            manager = test.initManager(null);
        }

        /** A short sentence whose audio comes from feed. */
        public RecordSetting item() {
            RecordSetting s = new RecordSetting(CoreType.CN_SENT_EVAL, "今天天气很好");
            s.setIsStream(true);
            return s;
        }

        public void start(RecordSetting s) {
            if (recorder != null) {
                manager.startRecord(s, recorder);
            } else {
                manager.startRecord(s, record);
            }
        }

        public void file(RecordSetting s) {
            if (recorder != null) {
                manager.existsAudioTrans(s, recorder);
            } else {
                manager.existsAudioTrans(s, record);
            }
        }

        /** Feeds PCM and waits until an open channel has all of it. */
        public void feed(byte[] pcm) {
            final long all = platform.bytes.get() + pcm.length;
            for (int i = 0; i < pcm.length; i += 3200) {
                manager.feed(Arrays.copyOfRange(pcm, i, Math.min(pcm.length, i + 3200)));
            }
            if (YuguCompat.isStreamUpload() && CompatConfig.wsConnector() instanceof FakeWs) {
                Main.await("audio on the channel", 10000, () -> platform.bytes.get() == all);
            }
        }

        public void stop() {
            // a refused channel has fallen back (and logged so) before the stop
            Main.settle(CompatConfig.wsConnector() instanceof FakeWs ? 20 : 60);
            manager.stopRecord();
        }

        /** One item read aloud: start, the fixture audio, stop. */
        public void read(RecordSetting s) {
            start(s);
            feed(PCM);
            stop();
        }

        /** A file where a directory is asked for. */
        File plainFile() {
            try {
                File f = new File(dir, "plain-file");
                f.delete();
                if (!f.createNewFile()) {
                    throw new IllegalStateException("cannot create " + f);
                }
                return f;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Closes the record file under the running recording, as when its storage goes away. */
        void breakRecordFile() {
            try {
                Object session = field(CompatEngine.get(null), "current");
                ((Closeable) field(field(session, "writer"), "raf")).close();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** A private field of the engine, for what no app can do to it. */
        public static Object field(Object of, String name) {
            try {
                Field f = of.getClass().getDeclaredField(name);
                f.setAccessible(true);
                return f.get(of);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        void uploadFails(int status, int code, String message, int times) {
            for (int i = 0; i < times; i++) {
                transport.respond(status, code == 0 ? "<html>" + message + "</html>" : FakeTransport.error(code, message));
            }
        }
    }

    /** Realtime channel that takes the audio and answers every end with the next queued answer, then with the result. */
    public static final class Platform implements FakeWs.Script {
        private final Deque<String> answers = new ArrayDeque<>();
        private final Set<FakeWs.Conn> greeted = Collections.synchronizedSet(
                Collections.newSetFromMap(new IdentityHashMap<FakeWs.Conn, Boolean>()));
        /** Audio bytes on the first connection of each session (replays are not counted). */
        public final AtomicLong bytes = new AtomicLong();
        public final AtomicInteger ends = new AtomicInteger();
        /** Sent once on the first audio of a connection when set. */
        volatile String progress;
        /** When set, the answer to end number {@link #heldEnd} waits for this latch. */
        public volatile CountDownLatch hold;
        public volatile int heldEnd;

        /** Queues answers: a frame, "drop", "close:CODE" or "silent". */
        public synchronized Platform answer(String... a) {
            answers.addAll(Arrays.asList(a));
            return this;
        }

        private synchronized String next() {
            return answers.poll();
        }

        @Override
        public void onText(FakeWs.Conn c, String text) {
            if (!FakeWs.END.equals(text)) {
                c.serverText(ScriptedPlatform.STARTED);
                return;
            }
            int n = ends.incrementAndGet();
            String a = next();
            CountDownLatch h = hold;
            if (h != null && n == heldEnd) {
                try {
                    h.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (a == null) {
                c.serverText(Fixtures.text("spec/fixtures/platform/compat_sent.eval.cn.json").trim());
            } else if ("drop".equals(a)) {
                c.serverFail(new EOFException("connection reset after end"));
            } else if (a.startsWith("close:")) {
                c.serverClose(Integer.parseInt(a.substring(6)), "bye");
            } else if (!"silent".equals(a)) {
                c.serverText(a);
            }
        }

        @Override
        public void onBinary(FakeWs.Conn c, byte[] data) {
            String p = progress;
            if (greeted.add(c) && p != null) {
                c.serverText(p);
            }
            if (ends.get() == 0) {
                bytes.addAndGet(data.length);
            }
        }
    }
}

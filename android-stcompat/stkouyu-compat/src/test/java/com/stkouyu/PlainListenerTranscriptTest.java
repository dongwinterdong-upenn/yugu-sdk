package com.stkouyu;

import com.shengzhiai.yugu.stcompat.internal.YLog;
import com.shengzhiai.yugu.stcompat.testing.CompatTestBase;
import com.shengzhiai.yugu.stcompat.testing.Ending;
import com.shengzhiai.yugu.stcompat.testing.FakeTransport;
import com.shengzhiai.yugu.stcompat.testing.Fixtures;
import com.shengzhiai.yugu.stcompat.testing.Main;
import com.shengzhiai.yugu.stcompat.testing.Transcript;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * An app that keeps its OnRecorderListener, OnRecordListener or skegn_callback sees exactly what SDK
 * 2.3.0 gave it: every callback with its arguments and every WARN and ERROR log line of each
 * {@link Ending}, compared with the transcript recorded on 2.3.0 (commit 7f7f0fa) in
 * {@code src/test/resources/transcripts/callbacks-2.3.0.txt}. This class and the two helpers it uses
 * compile against 2.3.0; run it there with YUGU_WRITE_TRANSCRIPT=FILE to record again.
 */
@RunWith(RobolectricTestRunner.class)
public class PlainListenerTranscriptTest extends CompatTestBase {
    static final String GOLDEN = "android-stcompat/stkouyu-compat/src/test/resources/transcripts/callbacks-2.3.0.txt";

    @Test
    public void callbacksAndLogsAreThoseOf230() throws Exception {
        StringBuilder all = new StringBuilder();
        for (Ending e : Ending.values()) {
            Transcript recorder = fresh();
            e.play(this, recorder.recorder, null, () -> recorder.finals() > 0);
            append(all, e + " with OnRecorderListener", recorder);
            Transcript record = fresh();
            e.play(this, null, record.record, () -> record.finals() > 0);
            append(all, e + " with OnRecordListener", record);
        }
        for (Skegn s : Skegn.values()) {
            Transcript t = fresh();
            s.play(this, t);
            append(all, "SkEgn " + s, t);
        }
        String write = System.getenv("YUGU_WRITE_TRANSCRIPT");
        if (write != null) {
            Files.write(new File(write).toPath(), all.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        List<String> expected = Arrays.asList(Fixtures.text(GOLDEN).split("\n"));
        List<String> actual = Arrays.asList(all.toString().split("\n"));
        for (int i = 0; i < Math.min(expected.size(), actual.size()); i++) {
            assertEquals("line " + (i + 1) + " of the transcript, after " + heading(expected, i), expected.get(i), actual.get(i));
        }
        assertEquals("lines", expected.size(), actual.size());
    }

    private Transcript fresh() {
        tearDownCompat();
        setUpCompat();
        Transcript t = new Transcript();
        YLog.setSink(t);
        return t;
    }

    private static void append(StringBuilder all, String heading, Transcript t) {
        assertEquals("one final callback: " + heading + " " + t.calls(), 1, t.finals());
        assertTrue("callbacks off the main thread: " + heading + " " + t.offMain, t.offMain.isEmpty());
        all.append("== ").append(heading).append('\n');
        for (String c : t.calls()) {
            all.append(c).append('\n');
        }
        for (String l : t.lines()) {
            all.append("log ").append(l).append('\n');
        }
    }

    private static String heading(List<String> lines, int at) {
        for (int i = at; i >= 0; i--) {
            if (lines.get(i).startsWith("== ")) {
                return lines.get(i);
            }
        }
        return "the start";
    }

    /** Endings of the low-level API; its only callback takes results and failures alike. */
    enum Skegn {
        RESULT("sent.eval.cn", 0, Ending.Stage.PCM.length),
        REALTIME_50200_THREE_TIMES("sent.eval.cn", 1, Ending.Stage.PCM.length),
        UPLOAD_503_THREE_TIMES("sent.eval.cn", 0, Ending.Stage.PCM.length),
        TOO_SHORT("sent.eval.cn", 0, 16000),
        NO_AUDIO("sent.eval.cn", 0, 0),
        UNSUPPORTED_CORE_TYPE("open.eval", 0, 0);

        private final String coreType;
        private final int realtime;
        private final int audioBytes;

        Skegn(String coreType, int realtime, int audioBytes) {
            this.coreType = coreType;
            this.realtime = realtime;
            this.audioBytes = audioBytes;
        }

        void play(PlainListenerTranscriptTest test, Transcript t) {
            Ending.Stage stage = new Ending.Stage(test, null, null);
            if (this == REALTIME_50200_THREE_TIMES) {
                stage.platform.answer(Ending.Stage.BUSY, Ending.Stage.BUSY, Ending.Stage.BUSY);
            } else if (this == UPLOAD_503_THREE_TIMES) {
                for (int i = 0; i < 3; i++) {
                    stage.transport.respond(503, FakeTransport.error(50200, "上游评测服务暂不可用"));
                }
            }
            long engine = SkEgn.skegn_new("{\"appKey\":\"test-app-key\",\"secretKey\":\"test-secret\"}", test.app);
            byte[] id = new byte[64];
            assertEquals(0, SkEgn.skegn_start(engine, "{\"app\":{\"userId\":\"u9\"},\"audio\":{\"audioType\":\"wav\","
                    + "\"sampleRate\":16000,\"channel\":1,\"sampleBytes\":2},\"request\":{\"coreType\":\"" + coreType
                    + "\",\"refText\":\"今天天气很好\",\"realtime_feedback\":" + realtime + "}}", id, t.skegn, test.app));
            if (this != UNSUPPORTED_CORE_TYPE) {
                if (audioBytes > 0) {
                    byte[] pcm = Arrays.copyOf(Ending.Stage.PCM, audioBytes);
                    assertEquals(0, SkEgn.skegn_feed(engine, pcm, pcm.length));
                }
                assertEquals(0, SkEgn.skegn_stop(engine));
            }
            Main.await("skegn_callback of " + this, 10000, () -> t.finals() > 0);
            Main.settle(40);
            SkEgn.skegn_delete(engine);
        }
    }
}

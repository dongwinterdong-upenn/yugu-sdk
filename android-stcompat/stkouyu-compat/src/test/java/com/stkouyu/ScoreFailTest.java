package com.stkouyu;

import android.os.Looper;

import com.shengzhiai.yugu.stcompat.YuguRecorderListener;
import com.shengzhiai.yugu.stcompat.internal.CancelToken;
import com.shengzhiai.yugu.stcompat.internal.CompatConfig;
import com.shengzhiai.yugu.stcompat.internal.CompatEngine;
import com.shengzhiai.yugu.stcompat.internal.HttpTransport;
import com.shengzhiai.yugu.stcompat.internal.UrlConnectionTransport;
import com.shengzhiai.yugu.stcompat.internal.WsClient;
import com.shengzhiai.yugu.stcompat.internal.YLog;
import com.shengzhiai.yugu.stcompat.testing.CompatTestBase;
import com.shengzhiai.yugu.stcompat.testing.Ending;
import com.shengzhiai.yugu.stcompat.testing.Events;
import com.shengzhiai.yugu.stcompat.testing.FakeAudio;
import com.shengzhiai.yugu.stcompat.testing.FakeTransport;
import com.shengzhiai.yugu.stcompat.testing.FakeWs;
import com.shengzhiai.yugu.stcompat.testing.Fixtures;
import com.shengzhiai.yugu.stcompat.testing.Main;
import com.shengzhiai.yugu.stcompat.testing.TestWsServer;
import com.shengzhiai.yugu.stcompat.testing.Transcript;
import com.stkouyu.listener.OnRecordListener;
import com.stkouyu.listener.OnRecorderListener;
import com.stkouyu.setting.RecordSetting;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

/**
 * SDK 2.4.0, failed evaluations: a {@link YuguRecorderListener} gets each of them once through
 * onScoreFail and is otherwise called like any OnRecorderListener; the failure an app logged on
 * 2026-12-31 replayed; every failure has a callback, also when a thread of the SDK breaks.
 */
@RunWith(RobolectricTestRunner.class)
public class ScoreFailTest extends CompatTestBase {
    private static final String BUSY = Ending.Stage.BUSY;
    /** error of three failed attempts on the realtime channel, as the app logged it. */
    private static final String REPORTED = "网络或服务端临时故障，可重评，autoRetry 默认重评此码: code=50200 评分服务暂不可用，未生成报告 (attempts 3)";

    /** The callbacks of {@code t} with failures apart, as an app writes it. */
    private static YuguRecorderListener split(final Transcript t) {
        final OnRecorderListener plain = t.recorder;
        return new YuguRecorderListener() {
            @Override
            public void onStart() {
                plain.onStart();
            }

            @Override
            public void onStartRecordFail(String reason) {
                plain.onStartRecordFail(reason);
            }

            @Override
            public void onPause() {
                plain.onPause();
            }

            @Override
            public void onTick(long millisUntilFinished, double percentUntilFinished) {
                plain.onTick(millisUntilFinished, percentUntilFinished);
            }

            @Override
            public void onRecordEnd() {
                plain.onRecordEnd();
            }

            @Override
            public void onRecording(int vadStatus, int soundIntensity) {
                plain.onRecording(vadStatus, soundIntensity);
            }

            @Override
            public void onScore(String json) {
                plain.onScore(json);
            }

            @Override
            public void onScoreFail(int errId, String error, String json) {
                t.call(fail(errId, error, json), true);
            }
        };
    }

    private static String fail(int errId, String error, String json) {
        return "onScoreFail(" + errId + ", " + error + ", " + json + ")";
    }

    /** The error JSON of 2.3.0, tokenId replaced. */
    private static String errorJson(int errId, String error, boolean initialised) {
        return "{\"tokenId\":\"<tokenId>\",\"errId\":" + errId + ",\"error\":\"" + error + "\",\"eof\":1,\"applicationId\":\""
                + (initialised ? "test-app-key" : "") + "\"}";
    }

    private static String fail(int errId, String error) {
        return fail(errId, error, errorJson(errId, error, true));
    }

    private Transcript fresh() {
        tearDownCompat();
        setUpCompat();
        Transcript t = new Transcript();
        YLog.setSink(t);
        return t;
    }

    private static String last(List<String> l) {
        return l.isEmpty() ? null : l.get(l.size() - 1);
    }

    private static void awaitFinals(final Transcript t, final int n) {
        Main.await("final callback", 10000, () -> t.finals() >= n);
        Main.settle(40);
        assertEquals("final callbacks: " + t.calls(), n, t.finals());
        assertTrue("callbacks off the main thread: " + t.offMain, t.offMain.isEmpty());
    }

    /** The engine takes the next item: nothing is left busy by the failure before it. */
    private static void assertNextItemWorks(Ending.Stage stage) {
        Events next = new Events();
        FakeWs ws = new FakeWs();
        CompatConfig.setWsConnector(ws.script(new Ending.Platform()));
        stage.manager.startRecord(stage.item(), next.recorder);
        Main.idle();
        assertEquals("the next start is refused: " + next.startFail, Collections.singletonList("onStart"), next.log);
        assertEquals(1, next.count("onStart"));
        if (YuguCompat.isStreamUpload()) {
            // its thread connects in its own time; after the cancel it could take the connector of the next test
            Main.await("connection of the next item", 10000, () -> ws.count() == 1);
        }
        stage.manager.cancel();
    }

    /** What the listener of {@code kind} gets for a failure: 0 onScoreFail, 1 onScore, 2 onRecordEnd. */
    private static String failure(int kind, int errId, String error, boolean initialised) {
        String json = errorJson(errId, error, initialised);
        return kind == 0 ? fail(errId, error, json) : (kind == 1 ? "onScore(" : "onRecordEnd(") + json + ")";
    }

    private Ending.Stage stage(int kind, Transcript t) {
        return new Ending.Stage(this, kind == 0 ? split(t) : kind == 1 ? t.recorder : null, t.record);
    }

    // ================================================================ the callback

    /** Every ending, once with a plain listener and once with the new one: only the failure moves. */
    @Test
    public void failuresGoToOnScoreFailOnceAndNothingElseChanges() throws Exception {
        for (Ending e : Ending.values()) {
            Transcript plain = fresh();
            e.play(this, plain.recorder, null, () -> plain.finals() > 0);
            Transcript apart = fresh();
            e.play(this, split(apart), null, () -> apart.finals() > 0);

            List<String> expected = new ArrayList<>(plain.calls());
            if (e.errId > 0) {
                String json = last(expected);
                assertTrue(e + ": " + json, json.startsWith("onScore({"));
                json = json.substring("onScore(".length(), json.length() - 1);
                JSONObject o = new JSONObject(json);
                assertEquals(e.toString(), e.errId, o.getInt("errId"));
                assertEquals(e.toString(), 1, o.getInt("eof"));
                expected.set(expected.size() - 1, fail(e.errId, o.getString("error"), json));
            }
            assertEquals(e.toString(), expected, apart.calls());
            assertEquals("log lines of " + e, plain.lines(), apart.lines());
            assertEquals("final callbacks of " + e, 1, apart.finals());
            assertTrue("off the main thread: " + e + " " + apart.offMain, apart.offMain.isEmpty());
        }
    }

    /** What an app does with the arguments, spelled out for the failures it meets most. */
    @Test
    public void errIdErrorAndJsonOfTheCommonFailures() {
        Object[][] cases = {
                {Ending.REALTIME_50200_THREE_TIMES, 20009, REPORTED},
                {Ending.UPLOAD_502_THREE_TIMES, 20009, "网络或服务端临时故障，可重评，autoRetry 默认重评此码: HTTP 502 HTTP 502 (attempts 3)"},
                {Ending.TOO_SHORT, 60005, "音频短于 1 秒"},
                {Ending.QUOTA_USED_UP, 40902, "套餐额度和账户余额均不足"},
                {Ending.UNSUPPORTED_CORE_TYPE, 60003, "不支持的评测内核：open.eval"},
                {Ending.EMPTY_REF_TEXT, 60006, "refText 为空"},
        };
        for (Object[] c : cases) {
            Transcript t = fresh();
            ((Ending) c[0]).play(this, split(t), null, () -> t.finals() > 0);
            assertEquals(fail((Integer) c[1], (String) c[2]), last(t.calls()));
        }
        Transcript t = fresh();
        Ending.NOT_INITIALISED.play(this, split(t), null, () -> t.finals() > 0);
        assertEquals(Collections.singletonList(fail(60007, "引擎未初始化", errorJson(60007, "引擎未初始化", false))), t.calls());
    }

    /**
     * The log of 2026-12-31: a microphone recording on the realtime channel whose three attempts end
     * with 50200. The final callback is the first thing the main thread runs after the line
     * "evaluation failed", for each kind of listener, with the text of that line.
     */
    @Test
    public void theLoggedFailureReachesTheAppOnTheNextMainThreadTurn() {
        for (int kind = 0; kind < 3; kind++) {
            final Transcript t = fresh();
            final Ending.Stage stage = new Ending.Stage(this, kind == 0 ? split(t) : t.recorder, null);
            final CountDownLatch thirdAnswer = new CountDownLatch(1);
            stage.platform.answer(BUSY, BUSY, BUSY);
            stage.platform.heldEnd = 3;
            stage.platform.hold = thirdAnswer;
            CompatConfig.setAudioInputFactory(new FakeAudio(Ending.Stage.PCM));
            RecordSetting item = new RecordSetting(CoreType.CN_SENT_EVAL, "今天天气很好");
            if (kind == 2) {
                stage.manager.startRecord(item, t.record);
            } else {
                stage.start(item);
            }
            Main.await("audio on the channel", 10000, () -> stage.platform.bytes.get() >= Ending.Stage.PCM.length);
            stage.manager.stopRecord();
            Main.await("third end", 10000, () -> stage.platform.ends.get() == 3);
            Main.settle(20);
            List<String> before = t.calls();
            assertEquals(kind == 2 ? Collections.singletonList("onRecordStart()") : Arrays.asList("onStart()", "onRecordEnd()"),
                    before);
            assertTrue("nothing else is queued", shadowOf(Looper.getMainLooper()).isIdle());

            thirdAnswer.countDown();
            awaitLineWithoutTheMainThread(t, "W evaluation failed");
            List<String> lines = t.lines();
            assertEquals(lines.toString(), 3, lines.size());
            for (int i = 1; i <= 2; i++) {
                assertTrue(lines.get(i - 1), lines.get(i - 1).matches("W realtime connection failed after end \\(code=50200 "
                        + "评分服务暂不可用，未生成报告\\); reconnect " + i + "/2 in \\d+ ms with the same tokenId <tokenId>"));
            }
            assertEquals("W evaluation failed tokenId=<tokenId> errId=20009: " + REPORTED, lines.get(2));
            assertEquals("the callback is not made on the evaluation thread", before, t.calls());

            shadowOf(Looper.getMainLooper()).runOneTask();
            String json = errorJson(20009, REPORTED, true);
            String[] expected = {fail(20009, REPORTED, json), "onScore(" + json + ")", "onRecordEnd(" + json + ")"};
            assertEquals("one main thread turn after the log line", expected[kind], last(t.calls()));
            assertEquals(before.size() + 1, t.calls().size());
            awaitFinals(t, 1);
        }
    }

    /** The callback follows its log line by one turn of the main thread; real time, not idled here. */
    private static void awaitLineWithoutTheMainThread(Transcript t, String prefix) {
        long end = System.currentTimeMillis() + 10000;
        while (true) {
            for (String l : t.rawLines()) {
                if (l.startsWith(prefix)) {
                    // the callback is posted right after the line
                    pause(50);
                    return;
                }
            }
            assertTrue("no line " + prefix + " in " + t.lines(), System.currentTimeMillis() < end);
            pause(2);
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** The app may start the next item inside onScoreFail, as it does inside onScore. */
    @Test
    public void theNextRecordingStartsFromOnScoreFail() {
        final Transcript t = fresh();
        final Events next = new Events();
        final Ending.Stage stage = new Ending.Stage(this, null, null);
        stage.platform.answer(BUSY, BUSY, BUSY);
        final YuguRecorderListener log = split(t);
        final AtomicInteger pending = new AtomicInteger(-1);
        stage.manager.startRecord(stage.item(), new ForwardingListener(log) {
            @Override
            public void onScoreFail(int errId, String error, String json) {
                super.onScoreFail(errId, error, json);
                pending.set(YuguCompat.pendingEvaluations());
                stage.manager.startRecord(stage.item(), next.recorder);
            }
        });
        stage.feed(Ending.Stage.PCM);
        stage.stop();
        awaitFinals(t, 1);
        assertEquals(0, pending.get());
        assertEquals(Collections.singletonList("onStart"), next.log);
        stage.manager.cancel();
    }

    /** Pipelined evaluation: each item's result or failure reaches the listener of its own start. */
    @Test
    public void pipelinedItemsFailAndSucceedEachWithItsOwnListener() {
        Transcript log = fresh();
        Ending.Stage stage = new Ending.Stage(this, null, null);
        YuguCompat.setMaxPendingEvaluations(3);
        CountDownLatch slow = new CountDownLatch(1);
        // item 1 fails after three attempts, the last one slow; item 2 has no quota; item 3 gets its result
        stage.platform.answer(BUSY, BUSY, BUSY, "{\"event\":\"error\",\"code\":40902,\"message\":\"套餐额度和账户余额均不足\"}");
        stage.platform.heldEnd = 3;
        stage.platform.hold = slow;
        List<Transcript> items = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Transcript t = new Transcript();
            items.add(t);
            stage.manager.startRecord(stage.item(), split(t));
            int before = stage.platform.ends.get();
            for (int k = 0; k < Ending.Stage.PCM.length && i < 3; k += 3200) {
                stage.manager.feed(Arrays.copyOfRange(Ending.Stage.PCM, k, Math.min(Ending.Stage.PCM.length, k + 3200)));
            }
            stage.manager.stopRecord();
            // item 4 has no audio: refused locally, no end
            int ends = i == 0 ? 3 : i == 3 ? before : before + 1;
            Main.await("end of item " + (i + 1), 10000, () -> stage.platform.ends.get() == ends && t.calls().size() > 1);
        }
        Main.await("items 2, 3 and 4", 10000, () -> items.get(1).finals() + items.get(2).finals() + items.get(3).finals() == 3);
        assertEquals("item 1 still waits", Arrays.asList("onStart()", "onRecordEnd()"), items.get(0).calls());
        assertEquals(1, YuguCompat.pendingEvaluations());
        slow.countDown();
        for (Transcript t : items) {
            awaitFinals(t, 1);
            assertEquals(t.calls().toString(), 3, t.calls().size());
        }
        assertEquals(fail(20009, REPORTED), last(items.get(0).calls()));
        assertEquals(fail(40902, "套餐额度和账户余额均不足"), last(items.get(1).calls()));
        assertTrue(last(items.get(2).calls()), last(items.get(2).calls()).startsWith("onScore({\"tokenId\":\"<tokenId>\",\"recordId\""));
        assertEquals(fail(60002, "音频为空"), last(items.get(3).calls()));
        assertEquals(0, YuguCompat.pendingEvaluations());
        assertEquals(3, count(log.lines(), "W evaluation failed"));
    }

    private static int count(List<String> lines, String prefix) {
        int n = 0;
        for (String l : lines) {
            if (l.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }

    /** cancel ends an evaluation without any callback, also when its failure is already on the way. */
    @Test
    public void cancelledEvaluationsHaveNoFailure() {
        final Transcript t = fresh();
        final Ending.Stage stage = new Ending.Stage(this, split(t), null);
        stage.platform.answer("silent");
        stage.read(stage.item());
        Main.await("end", 10000, () -> stage.platform.ends.get() == 1);
        stage.manager.cancel();
        Main.settle(100);
        assertEquals(Arrays.asList("onStart()", "onRecordEnd()"), t.calls());

        Transcript late = fresh();
        Ending.Stage again = new Ending.Stage(this, split(late), null);
        again.platform.answer(BUSY, BUSY, BUSY);
        again.read(again.item());
        awaitLineWithoutTheMainThread(late, "W evaluation failed");
        again.manager.cancel();
        Main.settle(100);
        assertEquals(0, late.finals());
    }

    /** Whatever else would end the same evaluation a second time, the app hears of the first end only. */
    @Test
    public void aSecondEndOfTheSameEvaluationIsNotCalledBack() throws Exception {
        for (int kind = 0; kind < 3; kind++) {
            Transcript t = fresh();
            Ending.Stage stage = stage(kind, t);
            stage.platform.answer("silent");
            stage.read(stage.item());
            Main.await("end", 10000, () -> stage.platform.ends.get() == 1);
            CompatEngine engine = CompatEngine.get(null);
            Object session = Ending.Stage.field(engine, "current");
            Method end = CompatEngine.class.getDeclaredMethod("deliverFailure", session.getClass(), int.class, String.class);
            end.setAccessible(true);
            end.invoke(engine, session, 20009, "the first");
            end.invoke(engine, session, 90005, "the second");
            awaitFinals(t, 1);
            assertEquals(failure(kind, 20009, "the first", true), last(t.calls()));
            end.invoke(engine, session, 90005, "after the callback");
            awaitFinals(t, 1);
            stage.manager.cancel();
        }
    }

    /** A refused start returns first and calls back afterwards, on the main thread whatever thread it was called on. */
    @Test
    public void refusedStartsCallBackAfterTheyReturnedOnTheMainThread() throws Exception {
        String[] error = {"引擎未初始化", "不支持的评测内核：open.eval", "refText 为空"};
        int[] errId = {60007, 60003, 60006};
        for (int i = 0; i < 12 * errId.length; i++) {
            int why = i / 12;
            int kind = i % 3;
            boolean file = i / 3 % 2 == 1;
            boolean background = i / 6 % 2 == 1;
            String what = errId[why] + " kind " + kind + (file ? " file" : " recording") + (background ? " background" : " main");
            Transcript t = fresh();
            Ending.Stage stage = stage(kind, t);
            if (why == 0) {
                stage.manager.recycle();
                Main.idle();
            }
            RecordSetting item = why == 1 ? new RecordSetting("open.eval", "x")
                    : why == 2 ? new RecordSetting(CoreType.CN_SENT_EVAL, "") : stage.item();
            Runnable start = () -> {
                if (file) {
                    stage.file(item);
                } else {
                    stage.start(item);
                }
            };
            if (background) {
                Thread caller = new Thread(start, "caller");
                caller.start();
                caller.join();
            } else {
                start.run();
            }
            assertTrue("called back before the start returned: " + what + " " + t.calls(), t.calls().isEmpty());
            assertFalse("nothing is queued on the main thread: " + what, shadowOf(Looper.getMainLooper()).isIdle());
            awaitFinals(t, 1);
            assertEquals(what, Collections.singletonList(failure(kind, errId[why], error[why], why > 0)), t.calls());
        }
    }

    // ================================================================ a network that takes no more data

    /** 200 seconds, 6.4 MB: more than the system buffers for a connection, so that writing blocks. */
    private static final byte[] LONG = Fixtures.tone(200000, 5000);

    /**
     * Takes one connection, reads the beginning of the request, then neither reads on nor answers nor
     * closes. Further connections are refused: the desktop JDK sends a request once more on a new
     * connection when writing fails, and that request would count as a second one.
     */
    private static final class StalledServer implements AutoCloseable {
        private final ServerSocket socket = new ServerSocket();
        private final List<Socket> taken = Collections.synchronizedList(new ArrayList<Socket>());

        StalledServer() throws IOException {
            socket.setReceiveBufferSize(4096);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            Thread t = new Thread(() -> {
                try {
                    Socket s = socket.accept();
                    taken.add(s);
                    socket.close();
                    s.getInputStream().read(new byte[1024]);
                } catch (IOException e) {
                    // closed at the end of the test
                }
            }, "stalled-server");
            t.setDaemon(true);
            t.start();
        }

        String url() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        int requests() {
            return taken.size();
        }

        @Override
        public void close() throws IOException {
            socket.close();
            synchronized (taken) {
                for (Socket s : taken) {
                    s.close();
                }
            }
        }
    }

    /** The final callback comes at the total timeout and not before; the read timeout is far away. */
    private static void assertFailsAtTheTotalTimeout(String what, Transcript t, long from, int totalMs) {
        Main.await("final callback, " + what, 15000, () -> t.finals() > 0);
        long ms = (System.nanoTime() - from) / 1000000L;
        assertTrue(what + " after " + ms + " ms", ms >= totalMs - 50 && ms < totalMs + 5000);
        Main.settle(100);
        assertEquals(what + ": " + t.calls(), 1, t.finals());
        assertTrue("off the main thread: " + t.offMain, t.offMain.isEmpty());
    }

    /**
     * The network stops taking data in the middle of an upload while the connection stays open: the
     * failure comes at the total timeout, for a file, for a recording uploaded after the stop and for one
     * whose realtime channel was refused. Writing alone would block for a quarter of an hour.
     */
    @Test
    public void anUploadThatStallsFailsAtTheTotalTimeout() throws Exception {
        int total = 1000;
        String error = "网络或服务端临时故障，可重评，autoRetry 默认重评此码: TIMEOUT timeout: the request did not end within "
                + "the total timeout of " + total + " ms (attempts 1)";
        for (String way : new String[] {"file", "upload after stop", "fallback"}) {
            for (int kind = 0; kind < 3; kind++) {
                String what = way + " kind " + kind;
                Transcript t = fresh();
                Ending.Stage stage = stage(kind, t);
                try (StalledServer server = new StalledServer()) {
                    YuguCompat.setBaseUrl(server.url());
                    YuguCompat.setTimeouts(5000, 60000, total);
                    CompatConfig.setTransport(new UrlConnectionTransport());
                    CompatConfig.setWsConnector(FakeWs.REFUSING);
                    YuguCompat.setStreamUpload(!"upload after stop".equals(way));
                    RecordSetting item = stage.item();
                    long from;
                    if ("file".equals(way)) {
                        item.setAudioPath(Fixtures.wavFile(app.getCacheDir(), "long.wav", LONG).getPath());
                        from = System.nanoTime();
                        stage.file(item);
                    } else {
                        stage.start(item);
                        stage.feed(LONG);
                        Main.settle(60);
                        from = System.nanoTime();
                        stage.manager.stopRecord();
                    }
                    assertFailsAtTheTotalTimeout(what, t, from, total);
                    assertEquals(what, failure(kind, 20009, error, true), last(t.calls()));
                    assertEquals(what, 1, server.requests());
                    YuguCompat.setBaseUrl(null);
                    assertNextItemWorks(stage);
                }
            }
        }
    }

    /** The connection breaks after end and the new one takes only part of the replayed audio. */
    @Test
    public void aReplayThatStallsFailsAtTheTotalTimeout() throws Exception {
        int total = 2000;
        for (int kind = 0; kind < 3; kind++) {
            Transcript t = fresh();
            Ending.Stage stage = stage(kind, t);
            try (TestWsServer server = new TestWsServer()) {
                YuguCompat.setBaseUrl("http://127.0.0.1:" + server.port());
                YuguCompat.setTimeouts(5000, 60000, total);
                CompatConfig.setWsConnector(WsClient.CONNECTOR);
                CountDownLatch ended = new CountDownLatch(1);
                Thread platform = new Thread(() -> {
                    try {
                        TestWsServer.Peer first = server.next().handshake();
                        server.smallBuffers();
                        TestWsServer.Frame f = first.readFrame();
                        while (!FakeWs.END.equals(f.text())) {
                            f = first.readFrame();
                        }
                        ended.countDown();
                        first.close();
                        server.next().handshake();
                    } catch (IOException | InterruptedException e) {
                        // the test fails without the callback it waits for
                    }
                }, "platform");
                platform.setDaemon(true);
                platform.start();
                stage.start(stage.item());
                for (int i = 0; i < LONG.length; i += 32000) {
                    stage.manager.feed(Arrays.copyOfRange(LONG, i, i + 32000));
                }
                Main.idle();
                long from = System.nanoTime();
                stage.manager.stopRecord();
                Main.await("end", 10000, () -> ended.getCount() == 0);
                assertFailsAtTheTotalTimeout("replay kind " + kind, t, from, total);
                String text = last(t.calls());
                assertTrue(text, text.startsWith(new String[] {"onScoreFail(20009, ", "onScore({", "onRecordEnd({"}[kind]));
                assertTrue(text, text.contains("\"errId\":20009"));
                YuguCompat.setBaseUrl(null);
                assertNextItemWorks(stage);
            }
        }
    }

    // ================================================================ no listener

    /** clearActivityListener before the result: no callback, as documented, and one line that says why. */
    @Test
    public void aFinalCallbackWithoutListenerLeavesOneLogLine() {
        String why = ": none was passed, or clearActivityListener was called before the callback";
        Transcript t = fresh();
        Ending.Stage stage = new Ending.Stage(this, split(t), null);
        stage.platform.answer(BUSY, BUSY, BUSY);
        stage.start(stage.item());
        stage.feed(Ending.Stage.PCM);
        Main.idle();
        stage.manager.stopRecord();
        stage.manager.clearActivityListener();
        Main.await("log line", 10000, () -> count(t.lines(), "W no listener") == 1);
        assertEquals(Collections.singletonList("onStart()"), t.calls());
        assertEquals("W no listener for the final callback of tokenId=<tokenId> (errId 20009)" + why, last(t.lines()));
        assertNextItemWorks(stage);

        Transcript result = fresh();
        Ending.Stage two = new Ending.Stage(this, null, null);
        two.read(two.item());
        Main.await("log line", 10000, () -> !result.lines().isEmpty());
        assertEquals(Collections.singletonList("W no listener for the final callback of tokenId=<tokenId>" + why), result.lines());

        Transcript refused = fresh();
        new Ending.Stage(this, null, null).manager.startRecord(new RecordSetting("open.eval", "x"), (OnRecordListener) null);
        Main.idle();
        assertEquals(Arrays.asList("W startRecord rejected (errId 60003): 不支持的评测内核：open.eval",
                "W no listener for the final callback of tokenId=<tokenId> (errId 60003)" + why), refused.lines());
    }

    // ================================================================ no failure without a callback

    private static HttpTransport breaking(final Throwable t) {
        return new HttpTransport() {
            @Override
            public Response execute(Request request, CancelToken token) {
                if (t instanceof Error) {
                    throw (Error) t;
                }
                throw (RuntimeException) t;
            }
        };
    }

    /** An exception nobody expects while uploading ends the evaluation with 90005 for every listener. */
    @Test
    public void anUnexpectedExceptionInTheEvaluationIsAFailure() {
        String error = "处理评测时发生意外错误: java.lang.SecurityException: Permission denied (missing INTERNET permission?)";
        String json = errorJson(90005, error, true);
        String[] expected = {fail(90005, error, json), "onScore(" + json + ")", "onRecordEnd(" + json + ")"};
        for (int kind = 0; kind < 6; kind++) {
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, kind % 3 == 0 ? split(t) : kind % 3 == 1 ? t.recorder : null, t.record);
            CompatConfig.setTransport(breaking(new SecurityException("Permission denied (missing INTERNET permission?)")));
            if (kind < 3) {
                YuguCompat.setStreamUpload(false);
                stage.read(stage.item());
            } else {
                RecordSetting file = stage.item();
                file.setAudioPath(com.shengzhiai.yugu.stcompat.testing.Fixtures.file("spec/fixtures/audio/zh_short.wav")
                        .getAbsolutePath());
                if (kind == 5) {
                    stage.manager.existsAudioTrans(file, t.record);
                } else {
                    stage.manager.existsAudioTrans(file, kind == 3 ? split(t) : t.recorder);
                }
            }
            awaitFinals(t, 1);
            assertEquals(expected[kind % 3], last(t.calls()));
            assertEquals(Arrays.asList("E unexpected error in the evaluation tokenId=<tokenId> <java.lang.SecurityException: "
                    + "Permission denied (missing INTERNET permission?)>", "W evaluation failed tokenId=<tokenId> errId=90005: "
                    + error), t.lines());
            assertNextItemWorks(stage);
        }
        Transcript t = fresh();
        Ending.Stage stage = new Ending.Stage(this, split(t), null);
        YuguCompat.setStreamUpload(false);
        CompatConfig.setTransport(breaking(new OutOfMemoryError("no room")));
        stage.read(stage.item());
        awaitFinals(t, 1);
        assertEquals(fail(90005, "处理评测时发生意外错误: java.lang.OutOfMemoryError: no room"), last(t.calls()));
    }

    /** The streaming thread breaks while connecting: the evaluation goes on over the upload. */
    @Test
    public void aStreamingThreadThatBreaksBeforeEndFallsBackToTheUpload() {
        Transcript t = fresh();
        Ending.Stage stage = new Ending.Stage(this, split(t), null);
        CompatConfig.setWsConnector((url, headers, connectMs, readMs, listener) -> {
            throw new IllegalStateException("no network stack");
        });
        stage.read(stage.item());
        awaitFinals(t, 1);
        assertTrue(last(t.calls()), last(t.calls()).startsWith("onScore({\"tokenId\":\"<tokenId>\",\"recordId\""));
        assertEquals(1, transport.count());
        assertEquals(Arrays.asList("E realtime channel thread failed; tokenId <tokenId> <java.lang.IllegalStateException: no network "
                        + "stack>", "W realtime channel failed before end (realtime channel: java.lang.IllegalStateException: no "
                        + "network stack); tokenId <tokenId> is evaluated over REST instead"), t.lines());
    }

    /** The streaming thread breaks at end: a new connection gets the result; when that breaks too, a failure. */
    @Test
    public void aStreamingThreadThatBreaksAtEndReconnects() {
        for (int broken = 1; broken <= 2; broken++) {
            final int n = broken;
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, split(t), null);
            FakeWs ws = new FakeWs();
            ws.script(new FakeWs.Script() {
                @Override
                public void onText(FakeWs.Conn c, String text) {
                    if (FakeWs.END.equals(text) && stage.platform.ends.get() < n) {
                        stage.platform.ends.incrementAndGet();
                        throw new IllegalStateException("socket gone");
                    }
                    stage.platform.onText(c, text);
                }

                @Override
                public void onBinary(FakeWs.Conn c, byte[] data) {
                    stage.platform.onBinary(c, data);
                }
            });
            CompatConfig.setWsConnector(ws);
            stage.read(stage.item());
            awaitFinals(t, 1);
            assertEquals("connections", 2, ws.count());
            if (broken == 1) {
                assertTrue(last(t.calls()), last(t.calls()).startsWith("onScore({\"tokenId\":\"<tokenId>\",\"recordId\""));
            } else {
                assertEquals(fail(90005, "处理评测时发生意外错误: java.lang.IllegalStateException: socket gone"), last(t.calls()));
            }
            assertNextItemWorks(stage);
        }
    }

    /** A back-off that an interrupt ends, with nobody cancelling: the app is told, with 90003 or the last failure. */
    @Test
    public void anInterruptedRetryIsAFailure() {
        String interrupted = fail(90003, "评测线程被中断，没有得到结果");
        for (boolean streaming : new boolean[] {true, false}) {
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, split(t), null);
            YuguCompat.setStreamUpload(streaming);
            CompatConfig.setSleeper((token, ms) -> false);
            stage.platform.answer(BUSY);
            stage.transport.respond(503, FakeTransport.error(50200, "上游评测服务暂不可用"));
            stage.read(stage.item());
            awaitFinals(t, 1);
            assertEquals(interrupted, last(t.calls()));
            CompatConfig.setSleeper((token, ms) -> true);
            assertNextItemWorks(stage);
        }
        // autoRetry: the wait between two submissions is interrupted, the failure that caused it arrives
        for (boolean streaming : new boolean[] {true, false}) {
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, split(t), null);
            YuguCompat.setStreamUpload(streaming);
            AtomicInteger waits = new AtomicInteger();
            CompatConfig.setSleeper((token, ms) -> waits.incrementAndGet() <= 2);
            stage.platform.answer(BUSY, BUSY, BUSY);
            for (int i = 0; i < 3; i++) {
                stage.transport.respond(503, FakeTransport.error(50200, "上游评测服务暂不可用"));
            }
            RecordSetting item = stage.item();
            item.setAutoRetry(true);
            stage.read(item);
            awaitFinals(t, 1);
            assertEquals(3, waits.get());
            assertEquals(fail(20009, streaming ? REPORTED
                    : "网络或服务端临时故障，可重评，autoRetry 默认重评此码: HTTP 503 code=50200 上游评测服务暂不可用 (attempts 3)"), last(t.calls()));
        }
    }

    /** The evaluation thread is interrupted while it waits for the result. */
    @Test
    public void anInterruptedWaitForTheResultIsAFailure() {
        Transcript t = fresh();
        Ending.Stage stage = new Ending.Stage(this, split(t), null);
        stage.platform.answer("silent");
        stage.read(stage.item());
        Main.await("end", 10000, () -> stage.platform.ends.get() == 1);
        Main.settle(50);
        assertEquals(0, t.finals());
        assertTrue(interrupt("yugu-stcompat-\\d+") > 0);
        awaitFinals(t, 1);
        assertEquals(fail(90003, "评测线程被中断，没有得到结果"), last(t.calls()));
        assertNextItemWorks(stage);
    }

    private static int interrupt(String threadName) {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().matches(threadName)) {
                t.interrupt();
                n++;
            }
        }
        return n;
    }

    /** Some devices throw other exceptions than expected when the microphone opens or starts. */
    @Test
    public void aMicrophoneThatThrowsIsAFailedStart() {
        for (boolean opens : new boolean[] {false, true}) {
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, split(t), null);
            FakeAudio mic = new FakeAudio(null).failStart(1, new UnsupportedOperationException("Cannot create AudioRecord"));
            CompatConfig.setAudioInputFactory((context, source) -> {
                if (!opens) {
                    throw new UnsupportedOperationException("Cannot create AudioRecord");
                }
                return mic.open(context, source);
            });
            stage.start(new RecordSetting(CoreType.CN_SENT_EVAL, "今天天气很好"));
            awaitFinals(t, 1);
            assertEquals(Collections.singletonList("onStartRecordFail(microphone unavailable or permission denied: "
                    + "java.lang.UnsupportedOperationException: Cannot create AudioRecord)"), t.calls());
            assertEquals("a microphone that opened is released", mic.opened.get(), mic.released.get());
            assertEquals(opens ? 1 : 0, mic.opened.get());
            assertEquals(SkEgnManager.engine_status.IDLE, stage.manager.getEngineStatus());
            assertNextItemWorks(stage);
        }
    }

    /** The microphone does not start again after a pause: a failure, whatever the system throws, and the device is free. */
    @Test
    public void aMicrophoneThatDoesNotRestartIsAFailure() {
        for (RuntimeException e : new RuntimeException[] {null, new SecurityException("microphone access was revoked")}) {
            for (int kind = 0; kind < 3; kind++) {
                Transcript t = fresh();
                Ending.Stage stage = stage(kind, t);
                FakeAudio mic = new FakeAudio(Ending.Stage.PCM).failStart(2, e);
                CompatConfig.setAudioInputFactory(mic);
                stage.start(new RecordSetting(CoreType.CN_SENT_EVAL, "今天天气很好"));
                Main.settle(40);
                stage.manager.pauseRecord();
                stage.manager.restartRecord();
                awaitFinals(t, 1);
                String failure = failure(kind, 60004, "microphone could not be restarted", true);
                assertEquals(kind == 2 ? Arrays.asList("onRecordStart()", failure) : Arrays.asList("onStart()", "onPause()", failure),
                        t.calls());
                assertEquals(1, mic.started.get());
                assertEquals("released once", 1, mic.released.get());
                assertTrue(t.lines().toString(), last(t.lines()).startsWith("E recording failed (errId 60004)"));
                assertNextItemWorks(stage);
            }
        }
    }

    /** The low-level API: the same failures reach skegn_callback, a cancelled session none. */
    @Test
    public void skegnEvaluationsThatBreakReachTheCallback() {
        String interrupted = errorJson(90003, "评测线程被中断，没有得到结果", true);
        String[] expected = {errorJson(90005, "处理评测时发生意外错误: java.lang.IllegalStateException: broken", true), interrupted,
                interrupted, null};
        for (int i = 0; i < expected.length; i++) {
            Transcript t = fresh();
            Ending.Stage stage = new Ending.Stage(this, null, null);
            if (i == 0) {
                CompatConfig.setTransport(breaking(new IllegalStateException("broken")));
            } else if (i == 1) {
                CompatConfig.setSleeper((token, ms) -> false);
                stage.transport.respond(503, FakeTransport.error(50200, "上游评测服务暂不可用"));
            } else {
                stage.platform.answer("silent");
            }
            long engine = SkEgn.skegn_new("{\"appKey\":\"test-app-key\",\"secretKey\":\"test-secret\"}", app);
            assertEquals(0, SkEgn.skegn_start(engine, "{\"audio\":{\"audioType\":\"wav\",\"sampleRate\":16000,\"channel\":1,"
                    + "\"sampleBytes\":2},\"request\":{\"coreType\":\"sent.eval.cn\",\"refText\":\"今天天气很好\","
                    + "\"realtime_feedback\":" + (i < 2 ? 0 : 1) + "}}", new byte[64], t.skegn, app));
            assertEquals(0, SkEgn.skegn_feed(engine, Ending.Stage.PCM, Ending.Stage.PCM.length));
            assertEquals(0, SkEgn.skegn_stop(engine));
            if (i >= 2) {
                Main.await("end", 10000, () -> stage.platform.ends.get() == 1);
                Main.settle(50);
                if (i == 2) {
                    assertEquals(1, interrupt("yugu-stcompat-skegn"));
                } else {
                    assertEquals(0, SkEgn.skegn_cancel(engine));
                }
            }
            if (expected[i] == null) {
                Main.settle(200);
                assertTrue(t.calls().toString(), t.calls().isEmpty());
            } else {
                awaitFinals(t, 1);
                assertEquals(Collections.singletonList("skegn_callback(" + SkEgn.SKEGN_MESSAGE_TYPE_JSON + ", " + expected[i] + ")"),
                        t.calls());
            }
            SkEgn.skegn_delete(engine);
        }
    }

    /** A listener class of the app that extends the new type, as apps with a common base class do. */
    private static class ForwardingListener extends YuguRecorderListener {
        private final YuguRecorderListener to;

        ForwardingListener(YuguRecorderListener to) {
            this.to = to;
        }

        @Override
        public void onStart() {
            to.onStart();
        }

        @Override
        public void onStartRecordFail(String reason) {
            to.onStartRecordFail(reason);
        }

        @Override
        public void onPause() {
            to.onPause();
        }

        @Override
        public void onTick(long millisUntilFinished, double percentUntilFinished) {
            to.onTick(millisUntilFinished, percentUntilFinished);
        }

        @Override
        public void onRecordEnd() {
            to.onRecordEnd();
        }

        @Override
        public void onRecording(int vadStatus, int soundIntensity) {
            to.onRecording(vadStatus, soundIntensity);
        }

        @Override
        public void onScore(String json) {
            to.onScore(json);
        }

        @Override
        public void onScoreFail(int errId, String error, String json) {
            to.onScoreFail(errId, error, json);
        }
    }
}

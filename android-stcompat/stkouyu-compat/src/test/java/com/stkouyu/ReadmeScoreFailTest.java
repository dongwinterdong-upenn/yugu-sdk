package com.stkouyu;

import android.content.Context;
import android.util.Log;

import com.shengzhiai.yugu.stcompat.YuguRecorderListener;
import com.shengzhiai.yugu.stcompat.internal.CompatConfig;
import com.shengzhiai.yugu.stcompat.testing.CompatTestBase;
import com.shengzhiai.yugu.stcompat.testing.Ending;
import com.shengzhiai.yugu.stcompat.testing.FakeAudio;
import com.shengzhiai.yugu.stcompat.testing.FakeWs;
import com.shengzhiai.yugu.stcompat.testing.Fixtures;
import com.shengzhiai.yugu.stcompat.testing.Main;
import com.stkouyu.listener.OnInitEngineListener;
import com.stkouyu.listener.OnRecordListener;
import com.stkouyu.setting.EngineSetting;
import com.stkouyu.setting.RecordSetting;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The code README.md prints for failed evaluations, the sections 生命周期示例 and 评测失败的回调, as an
 * app would paste it: compiled here word for word, and run.
 */
@RunWith(RobolectricTestRunner.class)
public class ReadmeScoreFailTest extends CompatTestBase {
    private static final String BUSY = Ending.Stage.BUSY;
    private final String appKey = "test-app-key";
    private final String secretKey = "test-secret";
    private final String userId = "user-1";
    private final List<String> shown = new ArrayList<>();

    private void showResult(String json) {
        shown.add("result " + new Object() {
            double overall() {
                try {
                    return new JSONObject(json).getJSONObject("result").getDouble("overall");
                } catch (JSONException e) {
                    throw new AssertionError(e);
                }
            }
        }.overall());
    }

    private void showMessage(String message) {
        shown.add(message);
    }

    // ---------------------------------------------------------------- README.md, 生命周期示例

    SkEgnManager manager;

    // 进入评测页面时调用一次
    void openEngine(Context context) {
        manager = SkEgnManager.getInstance(context);
        EngineSetting setting = EngineSetting.getInstance(context);
        setting.setOnInitEngineListener(new OnInitEngineListener() {
            @Override public void onStartInitEngine() { }
            @Override public void onInitEngineSuccess() { /* 可以开始评测 */ }
            @Override public void onInitEngineFailed(String reason) { /* appKey 为空，地址不合法等 */ }
        });
        manager.initEngine(appKey, secretKey, userId, setting);
    }

    // 每道题开始时调用
    void startItem(String refText) {
        RecordSetting rs = new RecordSetting(CoreType.CN_SENT_EVAL, refText);
        rs.setDuration(15000);
        manager.startRecord(rs, new YuguRecorderListener() {
            @Override public void onStart() { }
            @Override public void onStartRecordFail(String reason) {
                Log.w("reading", "没有开始录音 " + reason);
                showMessage("录音没有开始，请检查录音权限后再试");
            }
            @Override public void onPause() { }
            @Override public void onTick(long millisUntilFinished, double percentUntilFinished) { }
            @Override public void onRecording(int vadStatus, int soundIntensity) { }
            @Override public void onRecordEnd() { /* 录音结束，等待结果 */ }
            @Override public void onScore(String json) {
                showResult(json); // 评测结果，见“结果 JSON”一节
            }
            @Override public void onScoreFail(int errId, String error, String json) {
                Log.w("reading", "评测失败 " + errId + " " + error);
                showMessage(messageOf(errId)); // 见“评测失败的回调”一节
            }
        });
    }

    // 学生读完时调用，之后等待 onScore 或 onScoreFail
    void stopItem() {
        manager.stopRecord();
    }

    // 离开评测页面时调用，可以重复调用
    void closeEngine() {
        manager.clearActivityListener();
        manager.recycle();
    }

    // ---------------------------------------------------------------- README.md, 评测失败的回调

    static String messageOf(int errId) {
        switch (errId) {
            case 20009:
                return "网络或服务暂时不可用，请稍后再试";
            case 60002:
            case 60005:
                return "录音太短，请重新录音";
            case 60004:
                return "无法使用麦克风，请检查录音权限后再试";
            case 40902: // 额度用完或套餐到期，error 写明原因，只写进日志
                return "暂时无法评测，请联系老师";
            default:
                return "评测失败，请再试一次，错误码 " + errId;
        }
    }

    private final OnRecordListener recordListener = new OnRecordListener() {
        @Override
        public void onRecordStart() {
        }

        @Override
        public void onRecording(int vadStatus, int soundIntensity) {
        }

        @Override public void onRecordEnd(String json) {
            JSONObject o;
            try {
                o = new JSONObject(json);
            } catch (JSONException e) {
                return;
            }
            int errId = o.optInt("errId");
            if (errId != 0) {
                Log.w("reading", "评测失败 " + errId + " " + o.optString("error"));
                showMessage(messageOf(errId));
            } else {
                showResult(json);
            }
        }
    };

    // ---------------------------------------------------------------- the tests

    @Test
    public void theCodeAboveIsTheCodeOfTheReadme() {
        String readme = Fixtures.text("android-stcompat/README.md");
        String here = Fixtures.text("android-stcompat/stkouyu-compat/src/test/java/com/stkouyu/ReadmeScoreFailTest.java")
                .replaceAll("\\s+", " ");
        int blocks = 0;
        for (String heading : new String[] {"生命周期示例", "评测失败的回调"}) {
            int from = readme.indexOf("\n## " + heading + "\n");
            assertTrue(heading, from >= 0);
            String section = readme.substring(from, readme.indexOf("\n## ", from + 4));
            Matcher m = Pattern.compile("```java\\n(.*?)```", Pattern.DOTALL).matcher(section);
            while (m.find()) {
                blocks++;
                assertTrue("not the code compiled here:\n" + m.group(1), here.contains(m.group(1).trim().replaceAll("\\s+", " ")));
            }
        }
        assertEquals(3, blocks);
    }

    /** Item 1 gets its result, item 2 fails three times, item 3 is too short, item 4 has no quota left, item 5 no microphone. */
    @Test
    public void thePageShowsAResultOrAMessageForEveryItem() {
        Ending.Platform platform = new Ending.Platform();
        CompatConfig.setWsConnector(new FakeWs().script(platform));
        openEngine(app);
        String quota = "账号套餐已于 2026 年 12 月 16 日到期，请续费或更换套餐后再试";
        String[][] answers = {{}, {BUSY, BUSY, BUSY}, {}, {"{\"event\":\"error\",\"code\":40902,\"message\":\"" + quota + "\"}"}, {}};
        String[] expected = {"result 94.6", "网络或服务暂时不可用，请稍后再试", "录音太短，请重新录音", "暂时无法评测，请联系老师",
                "录音没有开始，请检查录音权限后再试"};
        for (int i = 0; i < answers.length; i++) {
            platform.answer(answers[i]);
            byte[] pcm = i == 2 ? Arrays.copyOf(Ending.Stage.PCM, 8000) : Ending.Stage.PCM;
            FakeAudio mic = new FakeAudio(pcm).endWithNothing();
            CompatConfig.setAudioInputFactory(i == 4 ? mic.failOpen() : mic);
            // audio after the first end is not counted, wait by time from the second item on
            startItem("今天天气很好");
            Main.settle(100);
            stopItem();
            int n = i + 1;
            Main.await("item " + n, 10000, () -> shown.size() == n);
            assertEquals(expected[i], shown.get(i));
        }
        closeEngine();
        closeEngine();
        Main.settle(50);
        assertEquals(Arrays.asList(expected), shown);
        // the log of the app: one line per failure with the reason, without the appKey
        List<String> logged = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogsForTag("reading")) {
            logged.add(item.msg);
            assertFalse(item.msg, item.msg.contains(appKey));
        }
        assertEquals(logged.toString(), 4, logged.size());
        assertTrue(logged.get(0), logged.get(0).startsWith("评测失败 20009 "));
        assertTrue(logged.get(1), logged.get(1).startsWith("评测失败 60005 "));
        assertTrue(logged.get(2), logged.get(2).startsWith("评测失败 40902 ") && logged.get(2).contains(quota));
        assertTrue(logged.get(3), logged.get(3).startsWith("没有开始录音 microphone unavailable"));
    }

    /** The README warns about it: listeners cleared right after stopRecord get neither result nor failure. */
    @Test
    public void closingRightAfterStopLeavesThePageWaiting() {
        Ending.Platform platform = new Ending.Platform();
        platform.answer(BUSY, BUSY, BUSY);
        CompatConfig.setWsConnector(new FakeWs().script(platform));
        CompatConfig.setAudioInputFactory(new FakeAudio(Ending.Stage.PCM).endWithNothing());
        openEngine(app);
        startItem("今天天气很好");
        Main.await("audio on the channel", 10000, () -> platform.bytes.get() >= Ending.Stage.PCM.length);
        stopItem();
        manager.clearActivityListener();
        Main.await("three attempts", 10000, () -> platform.ends.get() == 3);
        Main.settle(100);
        assertEquals(new ArrayList<String>(), shown);
        assertEquals("the failure is not waited for any more", SkEgnManager.engine_status.STOP, manager.getEngineStatus());
    }

    @Test
    public void onRecordEndTellsFailuresFromResults() {
        Ending.Platform platform = new Ending.Platform();
        CompatConfig.setWsConnector(new FakeWs().script(platform));
        openEngine(app);
        platform.answer(BUSY, BUSY, BUSY);
        for (int i = 1; i <= 2; i++) {
            CompatConfig.setAudioInputFactory(new FakeAudio(Ending.Stage.PCM).endWithNothing());
            manager.startRecord(new RecordSetting(CoreType.CN_SENT_EVAL, "今天天气很好"), recordListener);
            Main.settle(100);
            manager.stopRecord();
            int n = i;
            Main.await("item " + n, 10000, () -> shown.size() == n);
        }
        assertEquals(Arrays.asList("网络或服务暂时不可用，请稍后再试", "result 94.6"), shown);
    }
}

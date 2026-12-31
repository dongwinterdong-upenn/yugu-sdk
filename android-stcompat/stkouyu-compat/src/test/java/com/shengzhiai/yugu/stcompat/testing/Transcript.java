package com.shengzhiai.yugu.stcompat.testing;

import com.shengzhiai.yugu.stcompat.internal.YLog;
import com.stkouyu.SkEgn;
import com.stkouyu.listener.OnRecordListener;
import com.stkouyu.listener.OnRecorderListener;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Everything an app sees of an evaluation as text that is the same on every run: each callback with
 * its arguments in order, and each WARN and ERROR log line of the SDK. tokenIds, times and
 * directories are replaced; text longer than 600 characters is cut and closed with its length and
 * SHA-256, so a single changed byte of a result still shows.
 */
public final class Transcript implements YLog.Sink {
    private static final int LONG = 600;

    private final List<String> calls = Collections.synchronizedList(new ArrayList<String>());
    private final List<String> lines = Collections.synchronizedList(new ArrayList<String>());
    /** Callbacks that did not run on the main thread. */
    public final List<String> offMain = Collections.synchronizedList(new ArrayList<String>());
    private volatile int finals;

    /** Adds one callback; {@code last} marks the final one of an evaluation. */
    public void call(String text, boolean last) {
        if (!Main.onMain()) {
            offMain.add(text);
        }
        calls.add(text);
        if (last) {
            finals++;
        }
    }

    /** Final callbacks so far: onScore with eof 1, onRecordEnd(json), onStartRecordFail and the like. */
    public int finals() {
        return finals;
    }

    @Override
    public void log(int level, String tag, String message, Throwable error) {
        if (level <= YLog.WARN) {
            lines.add((level == YLog.WARN ? "W " : "E ") + message + (error == null ? "" : " <" + error + ">"));
        }
    }

    public List<String> calls() {
        return normalised(calls);
    }

    public List<String> lines() {
        return normalised(lines);
    }

    /** Log lines as they were written. */
    public List<String> rawLines() {
        synchronized (lines) {
            return new ArrayList<>(lines);
        }
    }

    public final OnRecorderListener recorder = new OnRecorderListener() {
        @Override
        public void onStart() {
            call("onStart()", false);
        }

        @Override
        public void onStartRecordFail(String reason) {
            call("onStartRecordFail(" + reason + ")", true);
        }

        @Override
        public void onPause() {
            call("onPause()", false);
        }

        @Override
        public void onTick(long millisUntilFinished, double percentUntilFinished) {
            call("onTick", false);
        }

        @Override
        public void onRecordEnd() {
            call("onRecordEnd()", false);
        }

        @Override
        public void onRecording(int vadStatus, int soundIntensity) {
            call("onRecording", false);
        }

        @Override
        public void onScore(String json) {
            call("onScore(" + json + ")", Events.isFinal(json));
        }
    };

    public final OnRecordListener record = new OnRecordListener() {
        @Override
        public void onRecordStart() {
            call("onRecordStart()", false);
        }

        @Override
        public void onRecording(int vadStatus, int soundIntensity) {
            call("onRecording", false);
        }

        @Override
        public void onRecordEnd(String json) {
            call("onRecordEnd(" + json + ")", true);
        }
    };

    public final SkEgn.skegn_callback skegn = new SkEgn.skegn_callback() {
        @Override
        public int run(byte[] id, int type, byte[] data, int size) {
            String json = new String(data, 0, size, StandardCharsets.UTF_8);
            call("skegn_callback(" + type + ", " + json + ")", Events.isFinal(json));
            return 0;
        }
    };

    private static List<String> normalised(List<String> raw) {
        List<String> out = new ArrayList<>();
        synchronized (raw) {
            for (String s : raw) {
                out.add(normalise(s));
            }
        }
        return out;
    }

    /** The text without what differs between two runs, long texts cut. */
    public static String normalise(String s) {
        String t = s.replaceAll("\\b[0-9a-f]{32}\\b", "<tokenId>")
                .replaceAll("\"dtLastResponse\":\"[^\"]*\"", "\"dtLastResponse\":\"<time>\"")
                .replaceAll("/[^ \"]*/(cache|files)/", "<$1>/");
        if (t.length() <= LONG) {
            return t;
        }
        return t.substring(0, LONG) + "… <" + t.length() + " characters, SHA-256 " + sha256(t) + ">";
    }

    private static String sha256(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package com.shengzhiai.yugu.stcompat;

import com.stkouyu.listener.OnRecorderListener;

/**
 * {@link OnRecorderListener} with a callback of its own for failed evaluations (SDK 2.4.0). Pass it
 * wherever an {@code OnRecorderListener} goes, {@code SkEgnManager.startRecord},
 * {@code existsAudioTrans} and {@code setOnRecorderListener}:
 *
 * <pre>
 * manager.startRecord(setting, new YuguRecorderListener() {
 *     &#64;Override public void onScore(String json) { showResult(json); }
 *     &#64;Override public void onScoreFail(int errId, String error, String json) { showRetry(errId); }
 *     // the other callbacks as in OnRecorderListener
 * });
 * </pre>
 *
 * With this listener {@link #onScore(String)} carries results only: the final result with
 * {@code "eof":1}, and with realtime_feedback the intermediate ones with {@code "eof":0} before it.
 * Every evaluation that was not cancelled ends with exactly one of {@code onScore} with
 * {@code "eof":1}, {@link #onScoreFail} and {@code onStartRecordFail}. A plain
 * {@code OnRecorderListener} keeps getting the error JSON through {@code onScore}.
 */
public abstract class YuguRecorderListener extends OnRecorderListener {
    /**
     * The evaluation failed: called once on the main thread, in place of {@link #onScore(String)}.
     * Temporary network and server failures arrive here after the automatic retries are used up.
     * {@code SkEgnManager} is idle again (unless a newer session is running), so the next
     * {@code startRecord} may be called from here.
     *
     * @param errId error number, see the errId table of the README: 20009 network or service
     *              temporarily unavailable, 60005 recording shorter than 1 second, 40902 quota used up
     * @param error description for logs and support, with technical details or what the platform says
     *              about the account; choose the text shown to the user by {@code errId}
     * @param json  the error JSON {@code {"tokenId","errId","error","eof":1,"applicationId"}}, the
     *              same text a plain {@code OnRecorderListener} gets through {@code onScore}.
     *              {@code applicationId} is the full appKey: log {@code errId} and {@code error} instead
     */
    public abstract void onScoreFail(int errId, String error, String json);
}

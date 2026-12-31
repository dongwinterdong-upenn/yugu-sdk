# 声通安卓平替接入说明

`com.shengzhiai.yugu:stkouyu-compat:2.4.0` 是声通 `17kouyu_1.0.0.jar` 的平替 AAR。`com.stkouyu` 包中的公共类，接口，方法，字段与常量都与声通 jar 一致，评测在优谷雅言云平台完成。接入方替换依赖，删除 `.so` 文件之后，原有代码不改动即可编译运行，需要更换的只有 appKey 与 secretKey，服务地址可选。

各端平替层的概览与切换步骤见仓库根目录 [SHENGTONG-MIGRATION.md](../SHENGTONG-MIGRATION.md)，版本兼容矩阵见 [COMPATIBILITY.md](../COMPATIBILITY.md)。

## 适用范围

| 项目 | 说明 |
|---|---|
| 对应的声通版本 | `17kouyu_1.0.0.jar`，`Build.VERSION` 为 `1.0.62` |
| 平替层版本 | `2.4.0`，`getSDKVersion()` 返回 `yugu-stkouyu-compat/2.4.0 (api 1.0.62)` |
| 系统要求 | Android 5.0 及更高版本，`minSdk 21` |
| 字节码版本 | Java 8 |
| 运行时依赖 | 无，网络请求用 `HttpURLConnection`，边录边传与朗读进度用 AAR 内置的 WebSocket 客户端，录音用 `AudioRecord`，JSON 用系统自带的 `org.json` |
| 评测方式 | 云端评测，离线引擎与双引擎的调用都转到云端 |
| 许可 | Apache-2.0，见同目录 `LICENSE` 与 `NOTICE` |

## 依赖替换

### 原有配置

接入声通时，`stkouyu_evaluation` 模块的 `build.gradle` 一般含有这两处：

```groovy
android {
    sourceSets {
        main {
            jniLibs.srcDirs = ['libs']
        }
    }
}

dependencies {
    api files('libs/17kouyu_1.0.0.jar')
}
```

### 平替配置

在 `settings.gradle` 中加入优谷雅言 Maven 仓库：

```groovy
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url 'https://open.shengzhiai.com/maven/' }
    }
}
```

工程仍在根目录 `build.gradle` 的 `allprojects.repositories` 中声明仓库时，把同一行 `maven { url 'https://open.shengzhiai.com/maven/' }` 加在那里。

模块依赖改为：

```groovy
dependencies {
    api 'com.shengzhiai.yugu:stkouyu-compat:2.4.0'
}
```

不使用远程仓库时，把 `stkouyu-compat-2.4.0.aar` 放进 `libs` 目录，依赖写成 `api files('libs/stkouyu-compat-2.4.0.aar')`。AAR 没有传递依赖，单个文件即可使用。依赖方式保持 `api`，依赖 `stkouyu_evaluation` 的其他模块照常访问 `com.stkouyu` 中的类。

### 需要删除的文件与配置

- `libs/17kouyu_1.0.0.jar`
- 各 ABI 目录中的 `libskegn.so` 与 `libmp3lamest.so`
- 只为声通设置的 `jniLibs.srcDirs`，`ndk.abiFilters` 与 `packagingOptions` 条目

混淆规则中针对 `com.stkouyu` 的 `-keep` 可以保留，AAR 自带同样的规则。AAR 的清单文件声明了 `INTERNET` 与 `RECORD_AUDIO` 两项权限，与声通 SDK 的要求相同，录音权限仍需在运行时申请。

## 代码改动

业务代码不用改。初始化时传入优谷雅言开放平台签发的 appKey 与 secretKey，联调期间使用沙箱密钥。沙箱与生产使用同一个地址，区别只在密钥与额度，见 [SANDBOX.md](../SANDBOX.md)：

```java
SkEgnManager manager = SkEgnManager.getInstance(context);
EngineSetting setting = EngineSetting.getInstance(context);
setting.setOnInitEngineListener(initListener);
manager.initEngine("优谷雅言 appKey", "优谷雅言 secretKey", userId, setting);
```

服务地址可选，`EngineSetting.setServerAddress` 的取值按下表处理：

| 取值 | 实际使用的平台地址 |
|---|---|
| 未设置，空串，`AppConfig.CLOUD_SERVER_ADDRESS` 或其他 `stkouyu.com` 地址 | `https://open.shengzhiai.com` |
| 其他 `http://` 或 `https://` 地址 | 原样使用 |
| 其他 `ws://` 或 `wss://` 地址 | 协议头换成 `http://` 或 `https://` 后使用 |
| 不带协议头的其他地址 | 初始化失败，`onInitEngineFailed` 给出原因 |

## 生命周期示例

```java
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
```

`YuguRecorderListener` 在 `com.shengzhiai.yugu.stcompat` 包中，`2.4.0` 起提供，原来使用 `OnRecorderListener` 的代码不用改，见“评测失败的回调”一节。

`clearActivityListener()` 与 `recycle()` 只在离开页面时调用。在 `stopRecord()` 之后马上调用时，等待中的结果与失败都不再回调，界面会停在等待状态。

`recycle()` 释放录音器，播放器，工作线程与全部监听器引用，重复调用不报错。`recycle()` 之后再次评测需要重新 `initEngine`。`cancel()` 与拼写有误的同名方法 `cancle()` 停止当前评测，丢弃音频，之后不再有回调。

## 评测失败的回调

`2.4.0` 起，评测失败可以走单独的回调。`com.shengzhiai.yugu.stcompat.YuguRecorderListener` 继承 `OnRecorderListener`，另有一个方法 `onScoreFail(int errId, String error, String json)`。开始评测时用 `YuguRecorderListener` 代替 `OnRecorderListener`，失败就只到 `onScoreFail`，`onScore` 只收结果，其余回调不变。`startRecord`，`existsAudioTrans` 与 `setOnRecorderListener` 都可以传入，写法见“生命周期示例”一节。

| 参数 | 说明 |
|---|---|
| `errId` | 错误编号，全部取值见“errId 表”一节 |
| `error` | 错误说明，含技术细节，也可能是套餐到期一类的平台说明，用于日志与排查，不直接显示给用户 |
| `json` | 完整的错误 JSON，格式见“错误 JSON”一节。其中 `applicationId` 是完整的 appKey，写日志时只记 `errId` 与 `error` |

给用户看的提示语按 `errId` 选择：

```java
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
```

errId 为 40902 时，请把 `error` 同时上报到应用自己的服务端，只写在手机日志里，运营人员看不到套餐已经到期。

- 次数：每次评测最后只有一次回调。成功为 `eof` 等于 1 的 `onScore`，失败为 `onScoreFail`。`startRecord` 遇到引擎正忙，麦克风不可用或录音文件无法创建时为 `onStartRecordFail`，引擎未初始化，内核不受支持或 refText 为空时为 `onScoreFail`，见“回调与线程”一节的表。主动取消的评测没有回调。
- 时间：录音太短，引擎未初始化等情况在本地就能判断，马上回调。网络或服务暂时不可用时先自动重试 2 次，仍然失败才回调。一直收不到应答时，每次请求最多等 120 秒，可以用 `setServerTimeout` 调短，一次提交含重试最多 300 秒，上传途中网络断流时也是如此。实时评测停止录音时还有音频没有发完而网络断流的，先等满一次读取超时，再改为整段上传，最长约 420 秒。各项时限见“重试与幂等”一节。
- 线程：在主线程回调。回调时引擎已经空闲，可以在 `onScoreFail` 中直接开始下一次评测。打开连续评测后，下一题正在录音时除外。
- 继续使用 `OnRecorderListener` 时，失败照旧以错误 JSON 回调 `onScore`，错误 JSON 有 `errId`，结果 JSON 没有。
- 使用 `OnRecordListener` 时，失败照旧以错误 JSON 回调 `onRecordEnd(json)`，按 `errId` 判断：

```java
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
```

## 支持的评测内核

| coreType | 常量 | 说明 |
|---|---|---|
| `word.eval` | `CoreType.EN_WORD_EVAL` | 英文单词 |
| `word.eval.pro` | `CoreType.WORD_EVAL_PRO` | 英文单词，自适应年龄段 |
| `sent.eval` | `CoreType.EN_SENT_EVAL` | 英文句子 |
| `sent.eval.pro` | `CoreType.SENT_EVAL_PRO` | 英文句子，自适应年龄段 |
| `para.eval` | `CoreType.EN_PARA_EVAL` | 英文段落 |
| `word.eval.cn` | `CoreType.CN_WORD_EVAL` | 中文字词 |
| `sent.eval.cn` | `CoreType.CN_SENT_EVAL` | 中文句子 |
| `para.eval.cn` | `CoreType.CN_PARA_EVAL` | 中文段落 |
| `alpha.eval` | 没有常量，直接传字符串 | 英文字母 |
| `pinyin` | 没有常量，直接传字符串 | 拼音，需要同时设置 `refPinyin` |
| `open.eval.cn` | 没有常量，直接传字符串 | 中文开放题，见下方中文开放题一节，`2.1.2` 起支持 |

`choice.rec`，`open.eval`，`asr.rec`，`asr.eval`，`align.eval` 与法语，日语，韩语内核不受支持，平替层不发起网络请求，直接回调 errId 为 60003 的错误 JSON，`error` 写明是哪个内核，例如 `不支持的评测内核：open.eval`，同时记录一条 WARN 日志。`YuguCompat.setThrowOnUnsupportedCoreType(true)` 之后改为抛出异常，见下方不支持的内核一节。

### 中文开放题

`2.1.2` 起支持 `open.eval.cn`。声通 SDK 没有这个内核的常量，`coreType` 直接传字符串 `"open.eval.cn"`。平台按原生开放题评分，看内容，语言运用与表达三项，语言固定为中文。

| RecordSetting | 用法 |
|---|---|
| `refText` | 必填，与声通相同，填一条或多条参考答案，多条用竖线隔开，写法见下方示例。也可以填题目或任务提示，由评分模型判断是哪一种。是参考答案时，作答与任意一条意思一致就算答对，不要求逐字相同，作答简短不扣分。`refPinyin` 不能代替 `refText` |
| `qType` | `QType.QTYPE_LOOK_PIC_TO_SPEAK` 即 5 按看图说话评，`QType.QTYPE_SITUATIONAL` 即 6 按情景问答评，其他取值或不设置时按自由表达评。兼容接口不收图片，看图说话按自由表达的细则评分 |
| `keypoints`，`keywords` | 采分点，写成 JSON 数组或用竖线隔开，两项合计最多 20 个。评分时参考，也用来提高这些词的识别率。参考答案不用来提高识别率 |
| `negative_keypoints`，`keypoints_weight`，`mode` | 照常发送，开放题评分不使用 |

```java
RecordSetting rs = new RecordSetting("open.eval.cn", "我是学生|我不是学生");
rs.setqType(QType.QTYPE_SITUATIONAL);
manager.startRecord(rs, listener);
```

结果 JSON 的 `result` 含原生开放题的全部字段：`overall` 总分，`content` 内容，`languageUse` 语言运用，`delivery` 表达，`transcript` 识别文本，`feedback` 点评，含义见仓库根目录 [RESULTS.md](../RESULTS.md) 的开放题一节。`openTaskAudit.refKind` 为 `answers` 时评分模型把 `refText` 当参考答案，为 `question` 时当题目。另有与声通相同的扁平字段 `pronunciation`，`fluency`，`integrity`，`coherence` 与 `speed`，`speed` 为每分钟字数。结果里没有逐字的 `words` 与 `sentences`。录音同样边录边传，`realtime_feedback` 设为 1 时中间结果只有已收音频的字节数 `bytes`，没有朗读进度。

### 不支持的内核

不受支持的内核在本地即被拒绝，不发起网络请求，不打开麦克风，不计费。每次拒绝记录一条 WARN 日志，写明调用的方法，内核与 errId 60003：

```text
startRecord rejected (errId 60003): 不支持的评测内核：open.eval
```

默认按回调返回错误 JSON，`error` 写明是哪个内核，`coreType` 为空或未设置时写 `未指定`，其余字段与 `2.1.2` 相同：

```json
{"tokenId":"3f0b6a1c9d2e4f5a8b7c6d5e4f3a2b1c","errId":60003,"error":"不支持的评测内核：open.eval","eof":1,"applicationId":"your-app-key"}
```

- `startRecord` 与 `existsAudioTrans`：经 `onScore` 或 `onRecordEnd(json)` 回调，传入 `YuguRecorderListener` 时经 `onScoreFail` 回调。
- `SkEgn.skegn_start`：返回 0，随即在主线程经 `skegn_callback` 回调这一错误 JSON，不必等到 `skegn_stop`。这次评测之后调用 `skegn_feed` 与 `skegn_stop` 都返回 -1，`skegn_get_last_error()` 分别为 21 与 24，与 iOS 平替层一致。

开发阶段需要立即暴露这类问题时，打开抛异常开关：

```java
YuguCompat.setThrowOnUnsupportedCoreType(true);
try {
    manager.startRecord(new RecordSetting("open.eval", refText), listener);
} catch (IllegalArgumentException e) {
    // e.getMessage() 为 "不支持的评测内核：open.eval"
}
```

- 开关打开后，`startRecord` 与 `existsAudioTrans` 的各个重载以及 `SkEgn.skegn_start` 遇到不支持的内核时同步抛出 `IllegalArgumentException`，消息与错误 JSON 的 `error` 相同，不再回调，同样记录一条 WARN 日志。
- 这项检查先于其他检查，引擎未初始化或正忙时同样抛出，正在进行的评测不受影响。`skegn_start` 先检查引擎句柄，回调，`id` 与参数 JSON，再检查内核。
- 开关只作用于不支持的内核，refText 为空，引擎未初始化，引擎正忙等其他错误照常回调。默认关闭，`YuguCompat.reset()` 恢复关闭。

## 参数映射

RecordSetting 的字段按下表转成平台表单字段。值为空的字段不发送，也不参与签名。

| RecordSetting | 表单字段 | 说明 |
|---|---|---|
| `coreType` | 请求路径 `/{coreType}` | 取值见上一节 |
| `refText` | `refText` | 中文内核设置了 `refPinyin` 时可以为空，`open.eval.cn` 除外 |
| `refPinyin` | `refPinyin` | |
| `agegroup` | `agegroup` | 设为 1，2，3 时发送，含义与声通相同 |
| `scale`，`scaleD` | `scale` | |
| `precision` | `precision` | 大于 0 时发送 |
| `slack` | `slack` | 不为 0 时发送 |
| `needWordScoreInParagraph` | `paragraph_need_word_score=1` | `para.eval` 与 `para.eval.cn` 总是发送，其他内核设置为 true 时发送 |
| `needPhonemeOutputInWord` | `phoneme_output=1` | |
| `needAttachAudioUrlInResult` | `attachAudioUrl=1` | 结果 JSON 带平台返回的录音下载地址 `audioUrl`，地址保留 7 天 |
| `dict_type`，`dict_dialect`，`customized_lexicon`，`customized_pron` | 同名 | 原样传递 |
| `readtypeDiagnosis` | `readtype_diagnosis` | 设为 1 时结果的 `words` 另含增读与重复读，默认只含参考文本里的字词 |
| `output_rawtext`，`punctuate`，`itn`，`detect_nonscorable`，`vad_detction` | 同名 | 原样传递，评测引擎可能忽略 |
| `keywords`，`keypoints`，`keypoints_weight`，`negative_keypoints`，`negativeReftext`，`mode`，`qType` | 同名 | 原样传递。`open.eval.cn` 用到 `qType`，`keypoints` 与 `keywords`，见中文开放题一节，其他内核的评测引擎可能忽略 |
| `newParams` | 每个 `CustomParam` 对应一个字段 | 键值原样传递，与前面的字段同名时覆盖前者 |
| `request` | `request` | 原始 JSON 字符串，平台合并其中的标量字段 |
| `realtime_feedback` | 不进表单，设为 1 时实时评测通道的参数帧带 `"realtime_feedback": true` | 录音过程中 `onScore` 先收到 `eof` 为 0 的中间结果，见“朗读进度”一节。其他取值时录音同样边录边传，只回调最终结果，见“边录边传”一节 |

只在本地起作用的字段：`duration`，`durationInterval`，`seek`，`ref_length`，`VADEnabled`，`needSoundIntensity`，`forceRecord`，`muteMusic`，`autoRetry`，`errIds`，`serverTimeout`，`isStream`，`audioPath`，`recordFilePath`，`recordName`，`audioSource`，`audioType`，`sampleRate`，`channel`，`needRequestParamsInResult`。

保留但不起作用的字段：`refAudio`，`compress`，`protocol`，`chunkSize`，`max_ogg_delay`，`customized_sig`，`customized_sig_url`，`blendPhonemeEnable`，`coreProvideType`。

## 回调与线程

全部回调都在主线程执行。`OnRecorderListener` 的回调顺序：

1. `onStart`：录音开始
2. `onRecording(vad_status, sound_intensity)`：开启 VAD 或 `needSoundIntensity` 时约每 100 毫秒一次，VAD 状态变化时立即回调。状态 0 为未开始说话，1 为说话中，2 为说话结束，音强取 0 到 100
3. `onTick(millisUntilFinished, percentUntilFinished)`：设置 `duration` 后每隔 `durationInterval` 毫秒一次，默认 100 毫秒。第二个参数为剩余时长占总时长的百分比，从 100 降到 0
4. `onRecordEnd`：录音结束，开始评测。录音中途出错时没有这个回调，直接回调失败，界面要在失败回调里结束录音状态
5. `onScore(json)`：结果 JSON 或错误 JSON，`eof` 为 1，每次评测只回调一次。传入 `YuguRecorderListener` 时，评测失败改为回调 `onScoreFail`，不再回调 `onScore`，见“评测失败的回调”一节。`realtime_feedback` 设为 1 时另有 `eof` 为 0 的中间结果，都在这一次之前，见“朗读进度”一节

`OnRecordListener` 有 `onRecordStart`，`onRecording` 与 `onRecordEnd(json)` 三个回调，结果 JSON 与错误 JSON 都经 `onRecordEnd(json)` 返回，没有中间结果的回调。`setOnRecordBufferListener` 设置的监听器在主线程收到每段录音 PCM 的副本。

开始阶段的失败按下表回调：

| 情形 | `OnRecorderListener` | `OnRecordListener` |
|---|---|---|
| `startRecord` 时引擎正忙 | `onStartRecordFail("engine is busy")` | `onRecordEnd(json)`，errId 60008 |
| `existsAudioTrans` 时引擎正忙 | `onScore`，errId 60008 | `onRecordEnd(json)`，errId 60008 |
| 麦克风不可用或没有录音权限 | `onStartRecordFail`，参数为原因 | `onRecordEnd(json)`，errId 60004 |
| 录音文件无法创建 | `onStartRecordFail`，参数为原因 | `onRecordEnd(json)`，errId 60001 |
| 引擎未初始化 | `onScore`，errId 60007 | `onRecordEnd(json)`，errId 60007 |
| 不支持的评测内核 | `onScore`，errId 60003。开关打开时抛出异常，见“不支持的内核”一节 | `onRecordEnd(json)`，errId 60003。开关打开时抛出异常 |
| refText 为空 | `onScore`，errId 60006 | `onRecordEnd(json)`，errId 60006 |

传入 `YuguRecorderListener` 时，表中经 `onScore` 回调的情形改为 `onScoreFail`，`onStartRecordFail` 不变。

`getEngineStatus()` 返回的状态：

| 状态 | 含义 | 进入时机 |
|---|---|---|
| `IDLE` | 空闲 | 初始化之后，`cancel`，`recycle` |
| `RECORDING` | 录音中 | `startRecord`，`restartRecord` |
| `PAUSED` | 已暂停 | `pauseRecord`，之后会回调 `onPause` |
| `STOP` | 录音结束，等待结果或已返回结果 | `stopRecord`，VAD 判定说话结束，到达 `duration`，录音达到 300 秒，`existsAudioTrans` |

上一次评测的结果返回之前引擎处于忙碌状态，新的 `startRecord` 与 `existsAudioTrans` 会被拒绝。结果回调执行时引擎已经空闲，可以在 `onScore` 中直接开始下一题。开启 VAD 时，说话结束后静音达到 `seek` 乘以 10 毫秒，默认 600 毫秒，录音自动停止。`forceRecord` 为 true 时 VAD 只报告状态，不停止录音。

`2.3.0` 起可以用 `YuguCompat.setMaxPendingEvaluations` 打开连续评测，上一题停止录音之后即可开始下一题，状态在处理完停止之后回到 `IDLE`，忙碌规则与状态的变化见“连续评测”一节。不打开时忙碌规则与状态都与 `2.2.0` 相同。

### 朗读进度

`RecordSetting.setRealtime_feedback(1)` 时，录音开始后平替层经平台的兼容实时评测通道边录边传，学生朗读过程中 `OnRecorderListener.onScore` 收到 `eof` 为 0 的中间结果，给出已经读到参考文本的哪个位置。停止录音后照常回调一次 `eof` 为 1 的最终结果，内容与整段上传时相同。中间结果的结构沿用声通 `realtime_feedback`，`result.words` 为这一次新读到的字或词：

```json
{
  "tokenId": "3f0b6a1c9d2e4f5a8b7c6d5e4f3a2b1c",
  "recordId": "",
  "applicationId": "your-app-key",
  "userId": "user-1",
  "refText": "我是中国人，我是中国人。我们都是中国人。中华民族是一家人。",
  "eof": 0,
  "dtLastResponse": "2026-10-12 08:00:02:516",
  "result": {
    "kernel_version": "1.0.0",
    "resource_version": "1.0.0",
    "words": [
      {
        "charType": 0,
        "scores": { "pronunciation": 100, "skipped": 0, "tone": 100, "overall": 100, "overall_pron": 100 },
        "word": "中",
        "word_parts": [ { "beginIndex": 0, "charType": 0, "endIndex": 0, "part": "中" } ]
      }
    ],
    "bytes": 64000,
    "readUnits": 3,
    "matchedUnits": 3,
    "totalUnits": 25,
    "progress": [
      { "word": "我", "read": true, "matched": true },
      { "word": "是", "read": true, "matched": true },
      { "word": "中", "read": true, "matched": true },
      { "word": "国", "read": false, "matched": false }
    ]
  }
}
```

示例中的 `progress` 只列出前 4 项，实际列出参考文本的全部 25 个字。

| 字段 | 说明 |
|---|---|
| `eof` | 0 表示中间结果 |
| `recordId` | 空串，评测记录编号在最终结果中给出 |
| `result.words` | 这一次新读到的字或词，按参考文本顺序，每项结构同最终结果的 `words`。各项分数只表示识别结果与参考文本是否一致：一致时为 100，`skipped` 为 0，不一致时为 0，`skipped` 为 1，英文的 `tone` 为 0。回调之后不再更新，发音与声调的得分以最终结果为准 |
| `result.progress` | 参考文本全部单位的朗读状态，中文按字，英文按词，标点与空白不计。`read` 为 true 表示朗读位置已越过这个单位，`matched` 为 true 表示识别结果与这个单位一致。`read` 为 true 而 `matched` 为 false 可能是读错，漏读或识别误差，以最终结果为准 |
| `result.readUnits` | 已读的单位数，即当前朗读位置 |
| `result.matchedUnits`，`result.totalUnits` | 已对上的单位数与单位总数 |
| `result.bytes` | 平台已收到的音频字节数 |
| `result.kernel_version`，`result.resource_version` | 与最终结果相同 |

- 只在有新读到的字或词时回调，`words` 不会为空，把各次的 `words` 依次拼起来就是已读的部分。界面跟随朗读位置时，可以累加 `words` 的个数，也可以直接取 `readUnits`。
- 进度一般比朗读晚 1 到 2 秒，随网络情况变化。停止录音后平台对句末再识别一次，最后几个字的中间结果在 `onRecordEnd` 之后，最终结果之前到达。最终结果之后不再有中间结果。
- 中间结果只回调给 `OnRecorderListener.onScore`，`OnRecordListener` 只收到 `onRecordEnd(json)` 的最终结果。
- 录音与 `setIsStream(true)` 的外部音频都支持，音频须为 16000 Hz 单声道 16 位 PCM，平替层的录音符合这一要求。`existsAudioTrans` 照常整段上传，没有中间结果。参考文本为空或平台当时无法跟踪进度时没有中间结果，最终结果不受影响。
- 网络：录音开始时连接同一平台地址的实时评测通道，`https://open.shengzhiai.com` 对应 `wss://open.shengzhiai.com/{coreType}`，端口 443，设备所在网络需要放行 WebSocket。握手与 REST 请求使用同一对 appKey 与 secretKey 签名。
- 退回整段上传：通道在结束帧发出之前连不上或断开时，平替层关闭通道，记录一条 WARN 日志，停止录音后照常经兼容接口上传整段录音，`tokenId` 不变，之后没有新的中间结果。平台在评测开始时才登记幂等键，退回上传不会重复评测，也不会重复计费。
- 断线重连：结束帧发出之后断开时，平替层用同一个 `tokenId` 重新连接，重发参数帧，全部音频与结束帧，最多 2 次。平台对同一个 `tokenId` 重放首次结果，只计费一次。重连后平台从第一个字重新计算进度，已经回调过的字不再回调。仍然失败时回调 errId 为 20009 的错误 JSON，开启 `autoRetry` 时在实时评测通道上重新提交。
- `cancel()` 与 `cancle()` 立即关闭通道，之后没有回调，平台不评测，`recycle()` 同样关闭通道。
- `SkEgn`：`request` 带 `"realtime_feedback": 1`，`audio` 为 16000 Hz 单声道 16 位的 wav 或 pcm 时同样边写边传，中间结果经 `skegn_callback` 回调，结构相同。

### 朗读进度示例

按 `result.progress` 给参考文本着色，未读为灰色，已读已对上为绿色，已读未对上为红色。中文参考文本中的字与 `progress` 逐一对应，标点不在 `progress` 中：

```java
RecordSetting rs = new RecordSetting(CoreType.CN_SENT_EVAL, refText);
rs.setRealtime_feedback(1);
manager.startRecord(rs, new OnRecorderListener() {
    @Override public void onScore(String json) {
        JSONObject o;
        try {
            o = new JSONObject(json);
        } catch (JSONException e) {
            return;
        }
        if (o.optInt("eof", 1) != 0) {
            showResult(o); // 最终结果或错误 JSON
            return;
        }
        JSONArray progress = o.optJSONObject("result").optJSONArray("progress");
        SpannableString text = new SpannableString(refText);
        int unit = 0;
        for (int i = 0; i < refText.length() && unit < progress.length(); i++) {
            if (!Character.isLetterOrDigit(refText.charAt(i))) {
                continue;
            }
            JSONObject u = progress.optJSONObject(unit++);
            int color = !u.optBoolean("read") ? Color.GRAY : u.optBoolean("matched") ? 0xFF1B8A3A : Color.RED;
            text.setSpan(new ForegroundColorSpan(color), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        refTextView.setText(text);
    }
    @Override public void onStart() { }
    @Override public void onStartRecordFail(String reason) { }
    @Override public void onPause() { }
    @Override public void onTick(long millisUntilFinished, double percentUntilFinished) { }
    @Override public void onRecordEnd() { }
    @Override public void onRecording(int vadStatus, int soundIntensity) { }
});
```

英文参考文本按词对应，`progress` 中的词已去掉首尾标点。

## 边录边传

`2.1.1` 起，录音与 `setIsStream(true)` 的外部音频默认经平台的兼容实时评测通道边录边传，与声通 SDK 的做法一致，与 `realtime_feedback` 的取值无关。停止录音时只剩尚未发出的少量音频与结束帧，评测结果随后经同一通道返回，不再等整段录音上传。

- 中间结果：只有 `realtime_feedback` 设为 1 时参数帧才带 `"realtime_feedback": true`，平台才下发朗读进度。其他取值时 `onScore` 只收到一次最终结果，结果 JSON 与整段上传时相同。
- 录音文件：照常写入，`getLastRecordPath()` 与 `playback()` 不受影响。上传的音频仍为 16000 Hz 单声道 16 位 PCM，每帧最多 32000 字节，不做编码。
- 网络：录音开始时连接平台地址对应的 wss 地址，路径为 `/{coreType}`，端口 443，握手与 REST 请求使用同一对 appKey 与 secretKey 签名，设备所在网络需要放行 WebSocket。
- 退回整段上传：通道连不上或在结束帧发出之前断开时，平替层关闭通道，记录一条写明原因的 WARN 日志，停止录音后照常经兼容接口上传整段录音，`tokenId` 不变，不重复计费。结束帧发出之后断开时用同一个 `tokenId` 重连，规则见“朗读进度”一节。
- 关闭：调用 `YuguCompat.setStreamUpload(false)` 之后开始的录音改回停止录音后整段上传，与 `2.1.0` 相同，`realtime_feedback` 设为 1 时仍然边录边传。`YuguCompat.reset()` 恢复边录边传。
- 其他接口：`existsAudioTrans` 照常上传整个文件。`SkEgn` 只在 `request` 带 `realtime_feedback` 1 时边写边传，其他情况在 `skegn_stop` 之后上传，与 `2.1.0` 相同。

### 结果压缩

- 实时评测通道：握手时请求 WebSocket 压缩扩展 permessage-deflate，平台同意后下发的消息经过压缩，平替层解压后再回调。JSON 结果压缩后一般只有原来的十分之一左右。平台未同意时照常不压缩传输。解压后的大小同样受 8 MB 上限约束，超过上限的消息在解压过程中即被拒绝。
- 兼容接口：请求带 `Accept-Encoding: gzip`，平台返回 gzip 压缩的结果，由平替层解压，日志因此能同时给出网络上的字节数与解压后的字节数。

## 连续评测

`2.3.0` 起可以打开连续评测，用于一组题连着读，例如八个句子。默认关闭，与声通 SDK 相同，一次只评测一题，上一题的结果返回之前 `startRecord` 收到 `onStartRecordFail("engine is busy")` 或 errId 60008，学生要等每一题出分才能读下一题。打开之后，上一题停止录音即可开始下一题，前面各题在后台继续评测，结果按评测完成的先后返回。

```java
YuguCompat.setMaxPendingEvaluations(8); // 最多 8 题同时等待结果，0 为关闭
```

- 开关：`setMaxPendingEvaluations(n)` 的 n 为等待结果的评测个数上限，取值 0 到 16，小于 0 按 0 处理，大于 16 按 16 处理。每次 `startRecord` 与 `existsAudioTrans` 开始时读取这一设置，设置改动时记录一条 INFO 日志。`getMaxPendingEvaluations()` 返回当前设置，`YuguCompat.reset()` 恢复为 0。
- 忙碌规则：n 大于 0 时，有录音正在进行或已暂停，或者等待结果的评测已多于 n 个，新的 `startRecord` 与 `existsAudioTrans` 才被拒绝，回调与关闭时相同。其余情况立即开始，所以录音进行时最多有 n 个评测在等待结果。`existsAudioTrans` 开始之后即算作一个等待结果的评测。`startRecord` 的各个重载都按这一规则，`setIsStream(true)` 的外部音频与 `STRecorder` 录好之后用 `existsAudioTrans` 评测的文件同样适用。
- 各题独立：每一题有各自的 `tokenId`，监听器，录音文件与网络连接。重试，退回整段上传，超时与 `autoRetry` 都按题进行，与关闭时相同。
- 录音文件：不设置 `recordName` 时文件名为 `<tokenId>.wav`，各题自然不同。各题使用同一个 `recordName` 或 `recordFilePath` 时，上一题还在等待结果，这一题改写到同一目录中文件名后加 `-<tokenId>` 的文件，例如 `answer-<tokenId>.wav`，同时记录一条 WARN 日志，`getLastRecordPath()` 返回实际使用的文件，上一题的录音不被覆盖。文件评测在回调最终结果之前读取 `audioPath` 指定的文件，这段时间不要改写或删除这个文件，`STRecorder` 录下一题时换一个文件名。
- 回调：每一题的回调与关闭时相同，都发给这一题开始时传入的监听器，在主线程执行。最终结果按评测完成的先后到达，不一定是开始的先后。朗读进度的中间结果只发给各自的监听器，与关闭时一样，停止录音之后到最终结果之前仍可能到达。
- 对应题目：为每一题创建各自的监听器，结果即对应这一题。同一个监听器服务多道题时，按结果 JSON 的 `tokenId` 区分各次评测，`refText` 为这一题的参考文本。`recordId` 为平台评测记录编号，用于查询报告与对照日志。
- 状态：`getEngineStatus()` 只反映正在录音的一题。停止录音后先为 `STOP`，平替层处理完停止，即录音线程结束，录音文件写完之后，在回调 `onRecordEnd` 之前回到 `IDLE`，这一题的评测仍在继续。打开连续评测时 `existsAudioTrans` 不改变状态。
- 进度：`YuguCompat.pendingEvaluations()` 返回已经停止录音或开始文件评测，还没有回调最终结果的评测个数，这一题的最终结果回调执行之前减一，可以用来显示一组题的评测进度。
- 取消与释放：`cancel()` 与 `cancle()` 停止正在录音的一题，同时取消全部等待结果的评测，之后这些题都不再有回调，等待个数回到 0，随后可以开始新的一题。正在录音的一题不发结束帧，平台不评测。已经停止录音的各题已交给平台，平台可能照常评测与计费，结果不再回调。`recycle()` 同样取消全部评测，释放全部资源。`clearActivityListener()` 同时去掉等待结果的各题的监听器，这些题的结果不再回调，到达后照常空出名额。
- 日志：级别为 INFO 时，每一题开始时输出一行 `pipelined evaluation tokenId=... pending=2 maxPendingEvaluations=8`，`pending` 为开始时等待结果的评测个数，每一题照常输出一行 `timing`。因忙碌被拒绝时的 WARN 日志另外给出等待个数与上限。日志不记录密钥，签名，音频与结果内容。
- 关闭：`setMaxPendingEvaluations(0)` 之后新开始的评测恢复一次一题，还在等待结果的评测照常返回结果，全部返回之前新的评测被拒绝。

在 `onRecordEnd` 中开始下一题，每一题使用各自的监听器：

```java
YuguCompat.setMaxPendingEvaluations(8);

void startItem(final int index) {
    RecordSetting rs = new RecordSetting(CoreType.CN_SENT_EVAL, sentences[index]);
    manager.startRecord(rs, new OnRecorderListener() {
        @Override public void onRecordEnd() {
            // 这一题停止录音，评测在后台继续，接着开始下一题
            if (index + 1 < sentences.length) {
                startItem(index + 1);
            }
        }
        @Override public void onScore(String json) {
            // 这一题的最终结果，按评测完成的先后到达
            results[index] = json;
            showWaiting(YuguCompat.pendingEvaluations()); // 还在等待结果的题数
        }
        @Override public void onStartRecordFail(String reason) {
            // 录音正在进行，或等待结果的评测多于上限
        }
        @Override public void onStart() { }
        @Override public void onPause() { }
        @Override public void onTick(long millisUntilFinished, double percentUntilFinished) { }
        @Override public void onRecording(int vadStatus, int soundIntensity) { }
    });
}
```

学生读完一题时调用 `manager.stopRecord()`，开启 VAD 或设置 `duration` 时也可以由平替层自动停止，随后回调 `onRecordEnd`，下一题即开始录音。

## 结果 JSON

```json
{
  "tokenId": "3f0b6a1c9d2e4f5a8b7c6d5e4f3a2b1c",
  "recordId": "eval_7954d149c40a",
  "applicationId": "your-app-key",
  "userId": "user-1",
  "refText": "今天天气很好",
  "eof": 1,
  "dtLastResponse": "2026-10-08 12:00:00:123",
  "result": {
    "overall": 94.6,
    "pronunciation": 100,
    "fluency": 96,
    "integrity": 100,
    "tone": 83,
    "words": [
      {
        "word": "今",
        "scores": { "overall": 78, "pronunciation": 78, "tone": 100 },
        "phonemes": [ { "phoneme": "J", "pronunciation": 78 }, { "phoneme": "IN", "pronunciation": 78 } ]
      }
    ],
    "warning": []
  }
}
```

| 字段 | 说明 |
|---|---|
| `tokenId` | 32 位小写十六进制，同时作为请求的 `Idempotency-Key` |
| `recordId` | 平台评测记录编号 |
| `applicationId` | appKey |
| `userId` | `initEngine` 传入的 userId |
| `refText` | 参考文本 |
| `eof` | 结果 JSON 与错误 JSON 为 1，朗读进度的中间结果为 0 |
| `dtLastResponse` | 收到结果时的本地时间，格式 `yyyy-MM-dd HH:mm:ss:SSS` |
| `result` | 平台兼容接口返回的 `result`。除段落逐字条目中补充的 `overall` 与 `pronunciation` 外，逐字节保留 |
| `params` | 设置 `setNeedRequestParamsInResult(true)` 时出现，含 `app`，`audio` 与 `request` |
| `audioUrl` | 设置 `setNeedAttachAudioUrlInResult(true)` 时出现，为平台返回的录音下载地址，平替层原样放入，地址保留 7 天。未设置时没有这个字段 |

`result` 中的常用字段：

| 字段 | 说明 |
|---|---|
| `result.overall` | 总分 |
| `result.pronunciation`，`result.fluency`，`result.integrity`，`result.rhythm` | 发音，流利度，完整度，韵律 |
| `result.tone` | 声调，中文内核 |
| `result.words[].scores.overall` | 字词得分 |
| `result.words[].phonemes[].pronunciation` | 音素得分 |
| `result.sentences[]` | 句子得分，段落内核。参考文本只有一句时同样有一个句子 |
| `result.sentences[].details[].overall` | 段落内核的逐字得分，平替层从 `scores.overall` 复制，与声通的取法一致 |
| `result.sentences[].details[].scores.overall` | 段落内核的逐字得分，平台给出的位置 |
| `result.warning` | 音频质量警告，码表见仓库根目录 [ERRORS.md](../ERRORS.md) |

## 错误 JSON

评测失败时，`onScoreFail` 的第三个参数，`OnRecorderListener` 的 `onScore` 与 `OnRecordListener` 的 `onRecordEnd(json)` 收到的都是这一格式：

```json
{"tokenId":"3f0b6a1c9d2e4f5a8b7c6d5e4f3a2b1c","errId":20009,"error":"网络或服务端临时故障，可重评，autoRetry 默认重评此码: HTTP 503 code=50200 上游评测服务暂不可用 (attempts 3)","eof":1,"applicationId":"your-app-key"}
```

## errId 表

| errId | 含义 | 处理建议 |
|---|---|---|
| 20009 | 网络或服务端临时故障，重试已用尽 | 提示稍后再试，或开启 `autoRetry` |
| 60001 | 音频文件不存在或不可读，录音文件无法创建或写入 | 检查 `audioPath`，录音目录与剩余存储空间 |
| 60002 | 音频为空 | 重新录音 |
| 60003 | 不支持的评测内核，`error` 写明内核，例如 `不支持的评测内核：open.eval` | 换用支持的内核，见“不支持的内核”一节 |
| 60004 | 麦克风不可用或没有录音权限 | 申请录音权限，或关闭占用麦克风的应用 |
| 60005 | 音频短于 1 秒 | 重新录音 |
| 60006 | refText 为空 | 传入参考文本 |
| 60007 | 引擎未初始化 | 先调用 `initEngine` |
| 60008 | 引擎正忙，上一次评测未结束 | 等待结果，或调用 `cancel` |
| 60009 | 音频大于 50 MB，或 WAV 与 PCM 音频长于 300 秒 | 缩短音频 |
| 90003 | 等待结果的线程被中断，没有得到结果 | 重新评测 |
| 90005 | 平台响应无法解析，或评测过程中发生意外错误，`error` 给出原因 | 检查网络代理，联系技术支持 |
| 90011 | TLS 证书校验失败 | 检查系统时间与网络代理 |
| 平台业务码 | 例如 40001 参数校验失败，40100 未认证，40300 无权限，2003 签名验证失败，2010 appKey 不存在，40902 额度不足，42903 沙箱当日调用次数达到上限 | 完整码表见仓库根目录 [ERRORS.md](../ERRORS.md) |

响应体中的业务码按服务端错误码表解释，1004 与 1005 在错误响应中表示用户禁用与用户锁定，出现在 `result.warning` 中的同号码为音频质量警告，不作为错误处理。响应没有业务码时按 HTTP 状态归类：可重试的状态给 20009，400，405，413，415，422 给 40001，401 给 40100，403 给 40300，404 给 40400，409 给 40900，501 给 50010，其他 4xx 给 40001，其他 5xx 给 50000，其余状态给 90005。

## 重试与幂等

- 每次评测生成一个 `tokenId`，这次评测的全部请求都用这个 `tokenId` 作为 `Idempotency-Key`。网络重试与 `autoRetry` 重新提交复用同一个值，平台对同一个值只计费一次。
- 连接失败，读取超时，HTTP 408，425，429，500，502，503，504 以及码表标为可重试的业务码自动重试 2 次，间隔约 200 毫秒与 400 毫秒，各有 30 % 的随机浮动。响应带 `Retry-After` 时按其等待，最长 30 秒。每次重试都写一条 WARN 日志。
- 参数错误，鉴权失败等不可重试的错误不重试，直接回调。可重试的错误在重试用尽之后才回调失败，见“评测失败的回调”一节。
- 一次提交含重试的总时长上限为 300 秒，可以用 `YuguCompat.setTimeouts` 调整。到时还没有结束的请求立即断开，按超时处理，不再重试，上传途中网络断流时同样在这时回调失败。实时通道在音频发完之前断开时改为整段上传，整段上传的 300 秒重新计时。网络断流时要先等满读取超时的 120 秒才判定断开，停止录音时还有音频没有发完的，从停止录音到回调失败最长约 420 秒。`autoRetry` 的每次重新提交另计。
- `RecordSetting.setAutoRetry(true)` 时，错误 JSON 的 errId 若在 `errIds` 中，默认值为 `["20009"]`，同一段音频用同一个 `tokenId` 重新提交，最多再提交 2 次。
- 连接超时取 `EngineSetting.setConnectTimeout`，默认 10 秒。读取超时依次取 `RecordSetting.setServerTimeout` 与 `EngineSetting.setServerTimeout`，默认 120 秒。实时评测通道使用同样的连接超时与读取超时。
- 边录边传时，实时评测通道同样以 `tokenId` 为幂等键。结束帧发出之前断开时退回整段上传，之后断开时在通道上重连，规则见“朗读进度”一节。

## 平替层配置

`com.stkouyu.YuguCompat` 是平替层在 `com.stkouyu` 包中额外提供的类，为声通编写的代码不用调用这个类。

| 方法 | 作用 |
|---|---|
| `setBaseUrl(String)` | 指定平台地址，例如测试环境或私有部署，优先于 `EngineSetting.setServerAddress`，`TtsClient` 与 `ReportClient` 未指定地址时同样使用 |
| `setLogLevel(int)` | 日志级别 `LOG_OFF` 到 `LOG_DEBUG`，默认 `LOG_WARN`，优先于 `EngineSetting` 的日志设置 |
| `setRetryPolicy(int, long, double, long, double)` | 重试次数，初始间隔，倍数，最大间隔，浮动比例 |
| `setTimeouts(int, int, long)` | 连接超时，读取超时，总时长，单位为毫秒 |
| `setStreamUpload(boolean)` | 录音与外部音频是否边录边传，默认 true，见“边录边传”一节 |
| `isStreamUpload()` | 当前是否边录边传 |
| `setThrowOnUnsupportedCoreType(boolean)` | 不支持的内核改为抛出 `IllegalArgumentException`，默认 false，见“不支持的内核”一节 |
| `isThrowOnUnsupportedCoreType()` | 当前是否抛出异常 |
| `setMaxPendingEvaluations(int)` | 连续评测，等待结果的评测个数上限，取值 0 到 16，默认 0 为一次一题，见“连续评测”一节 |
| `getMaxPendingEvaluations()` | 当前上限 |
| `pendingEvaluations()` | 已经停止录音或开始文件评测，还没有回调最终结果的评测个数 |
| `getVersion()` | 版本字符串 |
| `reset()` | 恢复默认值 |

日志不记录 secretKey，签名与音频内容，appKey 只记录前 4 位。`EngineSetting.setSDKLogEnabled(true)` 时 `setLogLevel` 的 0 到 3 对应 error，warn，info，debug。`setEnableSaveLogCatToFile(true)` 把日志写入 `<externalFilesDir>/log/stkouyu_sdk.log`。打开方法与每次评测的分段耗时见“日志与分段耗时”一节。

### 日志与分段耗时

默认日志级别为 WARN，评测顺利时不输出日志。按声通的写法打开 SDK 日志，把级别设为 2，对应 INFO，每次评测在回调结果之前输出一行 `timing`：

```java
EngineSetting setting = EngineSetting.getInstance(context);
setting.setSDKLogEnabled(true);
setting.setLogLevel(2);                  // 0 error，1 warn，2 info，3 debug
setting.setEnableSaveLogCatToFile(true); // 同时写入日志文件
manager.initEngine(appKey, secretKey, userId, setting);
```

- 生效时间：`initEngine` 时生效，`2.1.1` 起在 `initEngine` 之后设置也立即生效。`setSDKLogEnabled(false)` 恢复 WARN。`YuguCompat.setLogLevel` 优先于这些设置。
- 输出位置：logcat，标签为 `YuguStCompat`。`setEnableSaveLogCatToFile(true)` 时同时写入 `<externalFilesDir>/log/stkouyu_sdk.log`，一般即 `/sdcard/Android/data/<应用包名>/files/log/stkouyu_sdk.log`，可以用 `adb pull` 取出。打开日志文件时文件已超过 2 MB 则从头写。`LogCat.initLogCat(context, dir)` 可以改写到指定目录。
- 日志内容：不含 secretKey，签名与音频，appKey 只记录前 4 位，`tokenId` 用于对应评测。

一行 `timing` 的示例：

```text
timing tokenId=3f0b6a1c9d2e4f5a8b7c6d5e4f3a2b1c recordId=eval_7954d149c40a mode=ws audio=4.48s afterStop=1650ms upload=60ms wait=1420ms download=150ms parse=15ms deliver=5ms handshake=210ms queued=3200B final=41210B wire=6120B deflate server.total=1380ms server.engine=1205ms server.platform=175ms
```

| 字段 | 含义 |
|---|---|
| `recordId` | 结果的评测记录编号，`2.2.0` 起输出，用来与平台按记录保存的分段耗时对应。以错误 JSON 结束时记为 `-` |
| `mode` | `ws` 为边录边传，`rest` 为停止录音后整段上传或文件评测，`ws>rest` 为通道在结束帧之前失败，已退回整段上传，行末的 `fallback` 给出原因 |
| `audio` | 音频时长 |
| `afterStop` | 从停止录音到结果回调开始执行，即接入方感受到的等待时间。停止录音包括调用 `stopRecord`，VAD 判定说话结束，到达 `duration` 与录音达到 300 秒，`existsAudioTrans` 与 `skegn_stop` 从调用时算起 |
| `upload` | 从停止录音到最后一个字节发出，边录边传时为结束帧，整段上传时为最后一次请求的请求体 |
| `wait` | 从发完到收到结果的第一个字节，主要是平台评测的时间 |
| `download` | 从结果的第一个字节到最后一个字节，含解压 |
| `parse` | 生成结果 JSON |
| `deliver` | 切换到主线程 |
| `handshake` | 实时评测通道的连接与握手，发生在录音开始时 |
| `queued` | 停止录音时尚未发出的音频字节数 |
| `final`，`body` | 结果的字节数，按解压后计 |
| `wire` | 结果在网络上的字节数，其后的 `deflate` 或 `gzip` 表示经过压缩 |
| `attempts`，`sent` | 整段上传的尝试次数与最后一次请求的字节数 |
| `connections` | 结束帧之后断线重连时的连接数 |
| `server.total` | 平台从收到结束帧或整个请求到结果备好的时间 |
| `server.engine`，`server.platform` | `server.total` 中评测引擎的时间与平台其余处理的时间 |
| `replayed` | 平台按同一个 `tokenId` 重放了首次结果 |
| `errId` | 以错误 JSON 结束时的 errId |

- 查找慢的环节：`upload` 长说明上行慢，边录边传时可以对照 `queued`。`wait` 明显大于 `server.total` 时，差值主要是网络往返与平台接收前的排队。`download` 长说明下行慢，可以对照 `wire` 与压缩标记。
- 值未知时记为 `-`，平台没有给出耗时时不输出 `server` 开头的字段。
- 级别为 DEBUG，即 `setLogLevel(3)` 时，另外按发生顺序输出 `stage` 行，记录每一步距评测开始的毫秒数。平台给出评测引擎各环节的耗时时再输出一行 `engineStages`，环节名称由引擎决定，可能变化。
- 级别为 INFO 或 DEBUG 时，请求带 `timing=1`，平台在结果中附带分段耗时，平替层读取后从结果中删除，回调给应用的 JSON 与 `2.1.0` 相同。级别低于 INFO 时不发送这一字段。
- 平台侧的记录：报告查询返回的 `data.timing` 是同一 `recordId` 的平台分段耗时，另有 `channel` 给出 `rest` 或 `ws`，保留 7 天，查询方法见“报告查询”一节。

## 外部音频与文件评测

- 外部音频：`setIsStream(true)` 后调用 `startRecord`，平替层不打开麦克风，用 `feed(byte[])` 写入 16000 Hz 单声道 16 位 PCM，写入的音频默认边写入边发送，`stopRecord` 后完成评测。开头带 WAV 文件头时自动跳过文件头。`realtime_feedback` 设为 1 时同样有朗读进度。
- 文件评测：`existsAudioTrans` 评测 `RecordSetting.setAudioPath` 指定的文件。平替层按文件内容识别 WAV，MP3，OGG，AMR，AAC，M4A，FLAC，然后带上对应的 `Content-Type` 上传，不带文件头的 PCM 先补上 WAV 文件头。其他格式原样上传，能否评测以平台为准。参数 `bufSize` 不起作用，参数 `timeout` 不大于 1000 时按秒计，大于 1000 时按毫秒计。
- 录音文件保存为 `recordFilePath` 目录中的 `recordName`，未设置时保存为 `<externalFilesDir>/record/<tokenId>.wav`，`getLastRecordPath()` 返回该路径，`playback()` 播放该文件。录音内容一律为 WAV，显式设置的 `recordName` 以 `.mp3` 结尾时沿用该文件名。
- 上传前的本地检查：文件不存在或不可读给 60001，音频为空给 60002，WAV 与 PCM 短于 1 秒给 60005，大于 50 MB 或 WAV 与 PCM 长于 300 秒给 60009。50 MB 是平台整段上传接口的上限。录音与外部音频达到 300 秒时自动停止，随后照常评测。
- `activeMic()` 预先打开麦克风，`releaseMic()` 释放预先打开的麦克风，录音进行中返回 false。

## 语音合成与报告

`2.2.0` 起，`com.shengzhiai.yugu.stcompat` 包中的 `TtsClient` 与 `ReportClient` 调用平台的语音合成与报告查询，声通 SDK 没有对应的接口。两者默认使用评测引擎的 appKey 与 secretKey，签名方式，网络请求，超时与重试规则与评测相同，`YuguCompat.setBaseUrl`，`setTimeouts` 与 `setRetryPolicy` 同样生效。

| 创建方法 | 说明 |
|---|---|
| `TtsClient.create()`，`ReportClient.create()` | 取 `initEngine` 传入的 appKey 与 secretKey，`EngineSetting` 的服务地址与超时。引擎未初始化时抛出 `IllegalStateException`，消息为 `引擎未初始化` |
| `create(appKey, secretKey)` | 指定密钥，平台地址取 `YuguCompat.setBaseUrl` 的设置，未设置时为 `https://open.shengzhiai.com` |
| `create(appKey, secretKey, baseUrl)` | 指定密钥与平台地址 |

- 线程：同步方法 `tts` 与 `getReport` 等待网络返回，在主线程调用时抛出 `IllegalStateException`，需要放在工作线程。异步方法 `ttsAsync` 与 `getReportAsync` 在 SDK 的工作线程执行，结果在主线程回调 `onSuccess` 或 `onFailure`，每次调用只回调其中一个。
- 参数错误：`text` 或 `recordId` 为空等参数错误立即抛出 `IllegalArgumentException`，异步方法同样如此。
- 调用失败：同步方法抛出非受检异常 `YuguApiException`，异步方法回调 `onFailure`。`getCode()` 的取法与错误 JSON 的 errId 相同，网络或服务端临时故障在重试用尽后为 20009，其余为平台错误码，例如 40001 评测记录不存在，2003 签名验证失败，2010 appKey 不存在。`getHttpStatus()` 为最后一次响应的 HTTP 状态，没有收到响应时为 0。
- 日志：每次调用输出一行 INFO 日志，给出接口，报告查询的 `recordId`，结果状态，尝试次数与耗时毫秒数，例如 `report recordId=eval_7954d149c40a status=final lookups=3 attempts=3 ms=2034`。日志不记录 secretKey，签名，合成文本与报告内容。

### 语音合成

```java
TtsClient tts = TtsClient.create();
TtsRequest request = new TtsRequest("床前明月光，疑是地上霜。")
        .setLanguage("zh-CN")
        .setVoice("xiaoyan")
        .setGenre("classical_poem");
tts.ttsAsync(request, null, new TtsClient.Callback() {
    @Override public void onSuccess(TtsResult result) {
        player.play(result.getAbsoluteUrl());
    }
    @Override public void onFailure(YuguApiException e) {
        showError(e.getCode(), e.getMessage());
    }
});
```

`TtsRequest` 的字段对应 `POST /api/v1/tts/generate` 的请求体。只有 `text` 必填，未设置的字段不发送，由平台取默认值。

| TtsRequest | 说明 |
|---|---|
| `text` | 合成文本，必填，最长 1000 字 |
| `language` | `zh-CN`，`en-US` 或 `en-GB` |
| `voice` | 中文 `xiaoyan` 女声或 `xiaofeng` 男声，英文 `female` 或 `male` |
| `format` | `mp3` 默认，`wav`，`ogg` |
| `speed`，`pitch`，`volume` | 语速，音调，音量，取值 0 到 100，默认 50 |
| `sampleRate` | 采样率，取值 8000 到 48000，引擎做不到时平台在响应的 `warnings` 中说明 |
| `emotion` | 情感预设 `neutral`，`warm` 或 `energetic`，同时设置时优先于 `style` |
| `style` | 自然语言写的风格要求，最长 200 字 |
| `pinyin` | 中文文本的读音，数字调拼音与汉字逐个对应，用空格隔开，例如 `chuang2 qian2` |
| `genre` | 中文文体，`classical_poem` 为古诗词，`prose` 为散文与课文，不设置时由平台判定 |

- 结果：`getAudioUrl()` 为平台返回的原值，`getAbsoluteUrl()` 为可以直接播放的地址，以 `/audio/` 开头的地址按平台地址拼成 `https://open.shengzhiai.com/tts/audio/...`。另有 `getDuration()` 时长的原文，单位为秒，`getDurationSeconds()` 时长数值，`getFormat()` 音频格式，`getRawJson()` 完整的响应 JSON。
- 幂等：每次调用自动生成一个幂等键，重试复用同一个键，平台只合成一次，只计费一次。需要按业务单号去重时用 `new TtsOptions().setIdempotencyKey("...")` 指定，同一个键与同样的请求再次调用时平台返回首次结果，`isReplayed()` 为 true。

### 报告查询

用评测结果的 `recordId` 查询网站上展示的 AI 报告：整体点评，各维度点评与建议，带置信度的技能观察与逐条改进建议。兼容接口评测的记录归属于 appKey 的所有者，用同一对 appKey 与 secretKey 即可查询。

```java
ReportClient reports = ReportClient.create();
ReportOptions options = new ReportOptions().setWaitForFinalMs(15000);
reports.getReportAsync(recordId, options, new ReportClient.Callback() {
    @Override public void onSuccess(ReportResult report) {
        showReport(report.getSummary(), report.getSuggestions(), report.isFinal());
    }
    @Override public void onFailure(YuguApiException e) {
        showError(e.getCode(), e.getMessage());
    }
});
```

`reportStatus` 的取值：

| 取值 | 含义 |
|---|---|
| `final` | AI 终稿 |
| `pending` | 即时稿，AI 终稿正在生成 |
| `instant` | 即时稿，不会有 AI 终稿 |
| `none` | 没有报告 |

- 等待终稿：`waitForFinalMs` 默认为 0，只查询一次。大于 0 时，结果为 `pending` 就每隔 1000 毫秒再查一次，直到不是 `pending` 或用完这段时间，返回最后一次的结果。仍为 `pending` 是正常结果，不是错误。`isFinal()` 只在 `final` 时为 true，`isPending()` 只在 `pending` 时为 true。中文与英文的 AI 终稿一般在评测返回后约 4 秒生成。等待途中某次查询失败时返回此前最后一次的结果，同时记录一条 WARN 日志。
- 结果：`getRecordId()`，`getReportStatus()`，`isFinal()`，`getSummary()` 整体点评，`getSuggestions()` 改进建议，`getOverall()` 即 `score.overall` 总分，`getReport()` 与 `getScore()` 为 `report` 与 `score` 对象，`getTiming()` 为分段耗时，`getDataJson()` 为响应中 `data` 的原文。
- `report` 对象：`dimensions` 为各维度点评，`dimensionSuggestions` 为各维度建议，`skillInsights` 为技能观察，每项含 `aspect`，`observation`，`quote` 与 `confidence`。
- 中文开放题 `open.eval.cn` 的点评在 `score.feedback` 中，`reportStatus` 总是 `final`。
- `timing`：兼容接口评测的记录才有，与评测结果的 `timing` 对象相同，另有 `channel` 给出 `rest` 或 `ws`，保留 7 天，与分段耗时日志中同一 `recordId` 的 `timing` 行对应。
- 记录不存在或不属于这个 appKey 时抛出 `YuguApiException`，`getCode()` 为 40001，消息为“评测记录不存在”。

## 与声通 SDK 的行为差异

| 项目 | 声通 SDK | 平替层 |
|---|---|---|
| 评测位置 | 端侧引擎，支持离线 | 只在云端，`ENGINE_NATIVE` 与 `ENGINE_MULTI` 记录一条 WARN 日志后按云端运行，`getCurrentEngineType()` 返回 `cloud` |
| MP3 录音 | 内置 Lame 编码器 | 不带 MP3 编码器，录音一律为 WAV。默认文件名为 `<tokenId>.wav`，显式设置的 `recordName` 以 `.mp3` 结尾时沿用该文件名，文件内容仍为 WAV。`SimpleLame` 的方法保留，返回 -1 |
| 音频地址 | `attachAudioUrl` 开启时结果带音频下载地址 | 同样返回，`setNeedAttachAudioUrlInResult(true)` 时结果 JSON 带平台返回的 `audioUrl`，地址保留 7 天，到期删除。录音同时保存在本地，`getLastRecordPath()` 返回路径 |
| 实时反馈 | `realtime_feedback` 开启时有中间结果 | 同样有中间结果，`onScore` 收到 `eof` 为 0 的 JSON，`result.words` 为新读到的字或词，结构同声通，分数只表示是否与参考文本一致。另有 `result.progress` 逐字给出朗读状态。需要访问平台的 wss 地址，连不上时退回整段上传，只有最终结果。`OnRecordListener` 没有中间结果 |
| 上传方式 | 录音过程中上传 | 默认同样边录边传，需要访问平台的 wss 地址，连不上时停止录音后整段上传。`YuguCompat.setStreamUpload(false)` 改为停止录音后整段上传 |
| 连续评测 | 一次评测一题，上一题的结果返回之前引擎正忙 | 默认相同。`YuguCompat.setMaxPendingEvaluations(n)` 之后，上一题停止录音即可开始下一题，最多 n 题同时等待结果，见“连续评测”一节 |
| 评测失败 | 错误 JSON 经 `onScore` 或 `onRecordEnd(json)` 返回 | 默认相同。传入 `YuguRecorderListener` 时改为回调 `onScoreFail`，见“评测失败的回调”一节 |
| 授权文件 | 需要 provision 文件 | 不需要，`updateProvision` 返回 true，`inquireProvision` 回调 `{"provision":"cloud","message":"cloud mode, no provision file needed"}` |
| VAD | 引擎内置 | 本地能量 VAD，状态取值相同 |
| 日志上传 | `LogCat` 定时上传 | 只写本地文件，`pushLog` 与 `pushLogManually` 不上传 |
| `SkEgn` | JNI 调用本地库 | 同名接口的 Java 实现，引擎句柄为编号，结果经 `skegn_callback` 在主线程回调，错误号沿用 `skegn_errno.h` |
| 录音格式 | 支持多种采样率 | 固定 16000 Hz，单声道，16 位 |
| `STRecorder` | 声通录音器 | 同名接口，PCM 经 `Callback` 在录音线程回调，其他事件以 `SkEgnManager.CODE_*` 消息发往 `setHandler` 设置的 Handler |
| 构造参数 | 按声通定义的顺序 | `RecordSetting(String, String)` 与快捷 `startRecord` 按取值识别 coreType 与 refText，两种顺序都能用 |
| `agegroup` 默认值 | 声通默认值 | 默认 0，表示不发送该字段 |
| 字节码版本 | Java 7 | Java 8，Android Gradle 插件 3.0 及更高版本均可使用 |

## 接口一致性核对工具

`tools/api-diff/run.sh` 核对平替 AAR 与接入方手中的声通 jar 接口是否一致，接入方可以用自己的 jar 运行：

```bash
tools/api-diff/run.sh path/to/17kouyu_1.0.0.jar stkouyu-compat-2.4.0.aar --report-dir api-diff-report
```

核对分两步。第一步用 japicmp `0.23.1` 检查公共与受保护元素的二进制兼容与源码兼容，japicmp 在首次运行时从 Maven Central 下载，校验 SHA-1 与 SHA-256 后存入 `tools/api-diff/lib`。随后严格检查 japicmp 的报告，注解与修饰符的变化也算差异，只容许类文件版本从 Java 7 升到 Java 8。第二步用 javap 逐条比对类声明，成员签名，泛型签名，异常声明与常量值，`native` 修饰符除外。发现缺失或改变的元素时退出码为 1，报告写入 `--report-dir` 指定的目录。

运行条件为 JDK 11 或更高版本，bash，首次运行还需要 curl 或 wget。环境变量 `JAPICMP_JAR` 可以指定已下载的 japicmp，`ANDROID_JAR` 可以指定 `android.jar`。

`2.4.0` 与声通 `1.0.0` jar 的核对结果：39 个公共类，480 个公共与受保护成员，缺失 0 个，改变 0 个，多出的公共类只有 `com.stkouyu.YuguCompat`，连续评测的三个方法也在这个类中。`TtsClient`，`ReportClient` 与 `YuguRecorderListener` 等新增的类在 `com.shengzhiai.yugu.stcompat` 包中，不在声通 jar 的包内，不影响核对。

## 构建与测试

```bash
cd android-stcompat
./gradlew :stkouyu-compat:testDebugUnitTest :stkouyu-compat:coverageSummary
./gradlew :stkouyu-compat:assembleRelease :compat-demo:assembleDebug
api-compat-test/run.sh
../ci/android-stcompat.sh
```

单元测试与 Robolectric 测试覆盖参数映射，结果与错误 JSON，errId 映射，WAV 读写，VAD，状态机，autoRetry，生命周期，回调线程与 `SkEgn` 接口，以及朗读进度的中间结果，实时评测通道的退回与重连，WebSocket 客户端的握手，掩码，分片，心跳，关闭与帧大小上限。`2.1.1` 增加的测试覆盖边录边传的默认与关闭，permessage-deflate 的协商，压缩消息的解压与解压后的大小上限，gzip 结果的解压，`timing=1` 的发送条件与从结果中删除，分段耗时日志的内容与日志中没有密钥。压缩测试使用测试内的 WebSocket 服务端，分别在保留与不保留压缩上下文时压缩消息。`2.2.0` 增加的测试覆盖不支持内核的错误文字，各个入口的 WARN 日志，`skegn_start` 立即回调与之后 `skegn_feed` 和 `skegn_stop` 的返回值，抛异常开关在各个入口的行为，`TtsClient` 与 `ReportClient` 的请求，签名，重试，错误码，线程与日志，在平台模拟服务上的语音合成，报告查询与等待终稿，以及分段耗时日志中的 `recordId`。`2.3.0` 增加的测试覆盖连续评测：关闭时与 `2.2.0` 相同的拒绝，三题连着录音，结果按完成的先后发给各自的监听器，中间结果不串题，上限，取消，释放与去掉监听器，等待结果的一题退回整段上传，固定的 `recordName` 不覆盖等待结果的录音，文件评测与 `STRecorder` 录好的文件，状态，等待个数，音频焦点与日志，以及报告查询遇到 `partial` 时继续等待。这些测试使用测试内的实时评测通道与 HTTP 传输，由测试决定每个结果何时返回，另有两项在平台模拟服务上用真实的 WebSocket 与 HTTP 连接同时评测多题。`2.4.0` 增加的测试覆盖评测失败的回调：传入 `OnRecorderListener` 与 `OnRecordListener` 时，各种结束方式的回调与日志同 `2.3.0` 逐字相同，传入 `YuguRecorderListener` 时失败只回调一次 `onScoreFail`，覆盖实时评测通道三次失败，整段上传失败，录音过短，引擎未初始化，不支持的内核，连续评测时各题各自回调，回调线程与时刻，评测过程中发生意外错误或线程被中断时同样有回调，以及上传途中网络断流时到总时限即回调。集成测试启动仓库中 `tools/mock-server` 的平台模拟服务，需要 Node 20 与 `tools/mock-server/node_modules`。`api-compat-test` 中的代码按声通接口编写，分别对声通 jar 与平替 AAR 用 javac 编译，两次都要通过。声通 jar 不随仓库分发，路径由环境变量 `ST_ORIGINAL_JAR` 指定，文件不存在时跳过这一项，同时给出提示。

沙箱集成测试 `SandboxIntegrationTest` 按声通接入方的写法调用真实平台，覆盖句子评测，段落逐字得分，未知 appKey 的鉴权错误，录音下载地址，朗读进度，边录边传时最终结果的压缩与平台耗时，以及整段上传时的 `Server-Timing`，每次运行最多 9 次平台调用，实时评测连接也计入。朗读进度一项按实时速度送入 `spec/fixtures/audio/zh_progress.wav`。设置环境变量 `YUGU_SANDBOX_APPKEY` 与 `YUGU_SANDBOX_SECRET` 后运行，`YUGU_SANDBOX_BASE` 默认为 `https://open.shengzhiai.com`，平台地址经 `EngineSetting.setServerAddress` 设置。未设置密钥时这些测试跳过，`./gradlew test` 照常通过。

示例应用 `compat-demo` 只使用 `com.stkouyu` 接口，appKey 与 secretKey 由 Gradle 属性传入：

```bash
./gradlew :compat-demo:assembleDebug -PyuguAppKey=your-app-key -PyuguSecretKey=your-secret-key
```

## 常见问题

### 运行时报 UnsatisfiedLinkError

平替层不加载任何本地库。出现 `UnsatisfiedLinkError` 说明工程里仍有声通 jar 或其他引用 `libskegn.so` 的代码，检查 `libs` 目录与依赖声明。

### 编译时报类重复

声通 jar 与平替 AAR 同时在依赖中时会出现 `Duplicate class com.stkouyu...`，删除声通 jar 即可。

### 开始录音立即失败

`onStartRecordFail` 的参数给出原因。常见原因是没有在运行时申请 `RECORD_AUDIO` 权限，或其他应用占用了麦克风。上一次评测的结果尚未返回时会收到 `engine is busy`。打开连续评测后，收到 `engine is busy` 说明录音仍在进行，或者等待结果的评测已多于上限，见“连续评测”一节。

### 评测失败后界面没有反馈

评测失败时日志有一行说明原因，随后回调开始评测时传入的监听器：

| 日志中的文字 | 情形 |
|---|---|
| `evaluation failed` | 评测没有得到结果，例如网络或服务暂时不可用，录音太短 |
| `startRecord rejected`，`existsAudioTrans rejected` | 开始被拒绝，例如引擎未初始化，引擎正忙，内核不受支持 |
| `start failed` | 麦克风不可用，没有录音权限，或录音文件无法创建 |
| `recording failed` | 录音中途出错 |

界面没有变化时检查这几项：

- `onScore` 中只处理了评测结果。失败时收到的是错误 JSON，没有 `result`。改用 `YuguRecorderListener`，或者先判断 `errId`，写法见“评测失败的回调”一节。
- 日志中有 `no listener for the final callback` 一行。回调时监听器已经清除，常见原因是在 `stopRecord()` 之后马上调用了 `clearActivityListener()`，也可能是开始评测时没有传监听器。
- 调用过 `cancel()` 或 `recycle()`。取消的评测不再回调。

### 评测返回 2003 或 2010

2003 表示签名验证失败，2010 表示 appKey 不存在。检查传给 `initEngine` 的是优谷雅言开放平台签发的 appKey 与 secretKey，同时检查设备时间，时间偏差超过 5 分钟时签名会被拒绝。

### 结果字段名

`result` 来自平台兼容接口。总分，字词得分与音素得分的位置与声通结果相同，见“结果 JSON”一节。段落内核的逐字得分在 `result.sentences[].details[]` 中，平台给出的位置是 `scores.overall`。为兼容按声通写的解析代码，平替层在缺少 `overall` 的条目上补充 `overall`，取值复制自 `scores.overall`，`scores` 中有 `pronunciation` 而条目缺少时同时补充 `pronunciation`。已有字段不改不删，`result` 的其余内容与平台返回的文本一致。段落内核总是请求逐字得分，不设置 `setNeedWordScoreInParagraph(true)` 也有 `details`。平台还会返回带下划线前缀的字段与 `compositeReport` 等扩展字段，解析时忽略即可。

### 弱网与重复计费

可重试的错误由平替层自动重试，所有重试使用同一个 `tokenId` 作为幂等键，平台只计费一次。业务层不需要自行重试，需要更多次数时开启 `autoRetry`。

### 离线评测

平替层只做云端评测，没有网络时返回 errId 20009。需要离线能力的场景请继续使用声通端侧引擎。

### 收不到朗读进度

先确认已设置 `setRealtime_feedback(1)`，回调使用的是 `OnRecorderListener`。日志中有 `realtime channel failed before end` 一行时，实时评测通道没有连上或中途断开，评测已退回整段上传，常见原因是网络拦截了 WebSocket，需要放行平台地址的 wss 连接，端口 443。外部音频须为 16000 Hz 单声道 16 位 PCM，参考文本为空时没有朗读进度。以上情况最终结果都照常返回。

### 评测结果返回慢

按“日志与分段耗时”一节打开 INFO 日志，从 `timing` 行判断慢在上传，平台评测还是下载。录音的 `mode` 为 `rest` 时，说明调用过 `YuguCompat.setStreamUpload(false)`，录音在停止后才整段上传。`mode` 为 `ws>rest` 时，实时评测通道没有连上或中途断开，同时有一行 `realtime channel failed before end` 的 WARN 日志给出原因，需要放行平台地址的 wss 连接。

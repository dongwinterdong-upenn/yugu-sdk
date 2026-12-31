// Copyright 2026 优谷雅言 open.shengzhiai.com
// SPDX-License-Identifier: Apache-2.0
//
// XCTest for macOS (swift test) and an iOS Simulator (xcodebuild test), both run by
// ci/ios-stcompat-macos.sh. Not executed on the Linux CI.
//
// The first group only has to compile: it uses the Shengtong API from Swift exactly as an app
// written against STKouyuEngine.framework does. The Objective-C group calls the checks of the
// STKouyuEngineObjCSupport target, which is compiled with the three Objective-C import forms.
// The engine group runs against the mock platform when YUGU_MOCK_BASE_URL (http://127.0.0.1:PORT)
// and YUGU_SPEC_DIR (path of spec/) are set.

import Foundation
import STKouyuEngine
import STKouyuEngine.YuguCompat
import STKouyuEngineObjCSupport
import XCTest

#if canImport(UIKit)
import UIKit
#else
/// macOS has no UIKit: what the pages of README.md use of a view controller.
class UIViewController: NSObject {
    func viewDidLoad() {}
}
#endif

/// What the pages below show, in order.
private var shown: [String] = []

extension UIViewController {
    fileprivate func showResult(_ json: String) {
        let parsed = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any]
        shown.append((parsed?["recordId"] as? String)?.hasPrefix("eval_") == true ? "result" : json)
    }
    fileprivate func showMessage(_ message: String) { shown.append(message) }
}

// The Swift code of README.md, 生命周期示例 and 评测失败的回调, word for word, as an app would paste it.
// EvaluationEndingTests.testReadmeCodeIsTheCompiledCode compares the two.

func messageOf(_ errId: Int) -> String {
    switch errId {
    case 20009: return "网络或服务暂时不可用，请稍后再试"
    case 60002, 60005: return "录音太短，请重新录音"
    case 40902: return "暂时无法评测，请联系老师" // 额度用完或套餐到期，error 写明原因，只写进日志
    default: return "评测失败，请再试一次，错误码 \(errId)"
    }
}

class ReadingViewController: UIViewController {
    let engine = KYTestEngine.sharedInstance()!

    // 进入评测页面时调用一次
    func openEngine() {
        let config = KYStartEngineConfig()
        config.appKey = "优谷雅言 appKey"
        config.secretKey = "优谷雅言 secretKey"
        engine.initEngine(KY_CloudEngine, startEngineConfig: config) { ok, message in
            print(ok, message ?? "") // 失败的原因为 appKey 为空，地址不合法等
        }
    }

    // 每道题开始时调用
    func startItem(refText: String) {
        let test = KYTestConfig()
        test.coreType = KYTestType_Sentence_Cn
        test.refText = refText
        test.duration = 15000
        test.onScoreFailBlock = { [weak self] errId, error, json in
            print("评测失败", errId, error)
            self?.showMessage(messageOf(errId)) // 见“评测失败的回调”一节
        }
        engine.start(with: test, onStart: nil,
                     onStartFail: { [weak self] reason in
                         print("没有开始录音", reason ?? "")
                         self?.showMessage("录音没有开始，请检查录音权限后再试")
                     },
                     onPause: nil, onTick: nil, onRecording: nil,
                     onRecordEnd: {
                         // 录音结束，等待结果
                     },
                     onScoreBlock: { [weak self] json in
                         self?.showResult(json ?? "") // 评测结果，见“结果 JSON”一节
                     },
                     finish: nil)
    }

    // 学生读完时调用，之后等待 onScoreBlock 或 onScoreFailBlock
    func stopItem() {
        engine.stop()
    }

    // 离开评测页面时调用，可以重复调用
    func closeEngine() {
        engine.delete()
    }
}

class ReadingPage: UIViewController, YuguTestEngineDelegate {
    override func viewDidLoad() {
        super.viewDidLoad()
        KYTestEngine.sharedInstance()!.delegate = self
    }

    func kyTestEngineDidScore(_ str: String!) {
        showResult(str)
    }

    func kyTestEngineDidScoreFail(_ errId: Int, error: String, json: String) {
        print("评测失败", errId, error)
        showMessage(messageOf(errId))
    }
}

final class SwiftSurfaceTests: XCTestCase {
    func testConfigDefaultsAndTypes() {
        let start = KYStartEngineConfig()
        XCTAssertEqual(start.seek, 60)
        XCTAssertEqual(start.connectTimeout, 20)
        XCTAssertEqual(start.serverTimeout, 60)
        XCTAssertTrue(start.isOutputLog)
        XCTAssertTrue(start.enable)
        start.appKey = "ak"
        start.secretKey = "sk"
        start.server = KY_CloudServer_Release
        start.vadEnable = true
        start.logLevel = CGFloat(KYLOG_DEBUG)

        let config = KYTestConfig()
        config.coreType = KYTestType_Sentence
        config.coreTypeNS = "sent.eval.cn"
        config.refText = "今天天气很好"
        config.phonemeOption = KYPhonemeOption_KK
        config.ageGroup = KYAgeGroupSupportOption_Middle
        config.mode = KYModeType_Home
        config.qType = KYQType_SituationalReply
        config.compress = KYCompress_Raw
        config.scale = 100
        config.customParams = ["language": "zh-CN"]
        config.errIds = ["20009", 40001]
        XCTAssertTrue(config.phoneme_output)
        XCTAssertEqual(config.durationInterval, 100)
        XCTAssertEqual(config.audioType, "wav")
        XCTAssertEqual(KYEngineCloud, "cloud")
        XCTAssertEqual(KYEngineNative, "native")

        let temp = KYTestConfigTemp()
        temp.coreType = KYTestType_Word_Cn
        temp.coreTypeNS = "word.eval.cn"
        temp.coreProvideType = KYEngineCloud
        XCTAssertEqual(KY_CloudEngine.rawValue, 0)
        XCTAssertEqual(KY_MultiEngine.rawValue, 2)
        XCTAssertEqual(KYTestType_Wordspell.rawValue, 22)
        XCTAssertEqual(KYCompress_Speex.rawValue, 1)
        XCTAssertEqual(STKouyuEngineVersionNumber, 2.4)
    }

    func testEngineSelectorsCompile() {
        let engine = KYTestEngine.sharedInstance()!
        XCTAssertFalse(engine.getStatus())
        XCTAssertNotNil(engine.getLastRecordPath())
        XCTAssertTrue(engine.updateProvision())
        XCTAssertTrue(engine.updateProvision("ak", secretkey: "sk"))
        XCTAssertTrue(engine.updateProvision("p", appkey: "ak", secretkey: "sk"))
        XCTAssertTrue(engine.inquireProvision { _ in })
        XCTAssertTrue(engine.inquireProvision("p") { _ in })
        engine.stopPlay()
        engine.cancel()
    }

    /// Never called: every Objective-C method of KYTestEngine under the name the Swift importer
    /// gives it (the Swift name of stopEngine is stop(), the final block label of finishBlock: is
    /// finish:). A plain function rather than a closure, so that the compiler reports every
    /// statement that does not resolve.
    private static func selectorsResolve(_ engine: KYTestEngine) {
        engine.initEngine(KY_CloudEngine, startEngineConfig: KYStartEngineConfig(), finish: { _, _ in })
        _ = engine.start(with: KYTestConfig(), result: { _ in }, finish: { _, _ in })
        _ = engine.start(with: KYTestConfig(), onStart: {}, onStartFail: { _ in }, onPause: {},
                         onTick: { _, _ in }, onRecording: { _, _ in }, onRecordEnd: {},
                         onScoreBlock: { _ in }, finish: { _, _ in })
        engine.stop()
        engine.cancel()
        engine.delete()
        engine.playback()
        engine.playback {}
        engine.play(withPath: "/tmp/a.wav")
        engine.play(withPath: "/tmp/a.wav", void: {})
        engine.stopPlay()
        engine.activeAudioSession()
        _ = engine.getStatus()
        _ = engine.getLastRecordPath()
        var pcm = [UInt8](repeating: 0, count: 640)
        engine.feedAudioData(&pcm, audioLength: 640)
        _ = engine.updateProvision("p", appkey: "ak", secretkey: "sk")
        _ = engine.updateProvision("ak", secretkey: "sk")
        _ = engine.updateProvision()
        _ = engine.inquireProvision("p", inquireProvisionBlock: { _ in })
        _ = engine.inquireProvision({ _ in })
    }

    func testYuguCompatSettings() {
        XCTAssertEqual(YuguCompat.sdkVersion, "2.4.0")
        XCTAssertEqual(YuguCompat.userAgent, "yugu-ios-stcompat-sdk/2.4.0")
        XCTAssertEqual(YuguCompat.defaultBaseURL, "https://open.shengzhiai.com")
        YuguCompat.baseURL = "ftp://nope"
        XCTAssertNil(YuguCompat.baseURL)
        YuguCompat.baseURL = "http://127.0.0.1:1/"
        XCTAssertEqual(YuguCompat.baseURL, "http://127.0.0.1:1")
        XCTAssertEqual(YuguCompat.effectiveBaseURL, "http://127.0.0.1:1")
        YuguCompat.baseURL = nil
        YuguCompat.maxRetries = 9
        XCTAssertEqual(YuguCompat.maxRetries, 5)
        YuguCompat.maxRetries = 2
        YuguCompat.setLogLevel(.debug)
        YuguCompat.resetLogLevel()
        // 2.1.1: streaming while recording is the default, false is the 2.1.0 upload after stop
        XCTAssertTrue(YuguCompat.streamUpload)
        YuguCompat.streamUpload = false
        XCTAssertFalse(YuguCompat.streamUpload)
        YuguCompat.streamUpload = true
    }
}

final class ObjectiveCLayerTests: XCTestCase {
    func testConstantsAndLog() {
        XCTAssertNil(YGSTCheckConstantsAndLog())
    }

    func testDelegateAndProvision() {
        XCTAssertNil(YGSTCheckDelegateAndProvision(5))
    }

    func testSkegnLocalErrorWithoutNetwork() {
        XCTAssertNil(YGSTCheckSkegnLocalError(5))
    }

    func testSkegnAgainstMockPlatform() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        XCTAssertNil(YGSTCheckSkegnAgainstMock(base, spec, 30))
    }
}

/// realtime_feedback (2.1.0) over the compat WebSocket of the mock platform, through the Objective-C
/// API with NSURLSessionWebSocketTask: progress, fallback to REST before end, reconnect after end,
/// progress-mismatch, progress-off and cancel. The faults go to the mock's fault queue, so the
/// first handshake of the round takes them.
final class RealtimeFeedbackTests: XCTestCase {
    private func mock() throws -> (String, String) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        return (base, spec)
    }

    func testProgressThroughTheResultCallback() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeProgress(base, spec, 30))
    }

    func testRefusedHandshakeFallsBackToOneRequest() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeRefusedFallsBack(base, spec, 30))
    }

    func testConnectionKilledBeforeEndFallsBackToOneRequest() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeKilledFallsBack(base, spec, 30))
    }

    func testErrorAfterEndReconnectsAndReplays() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeReconnectAfterEnd(base, spec, 30))
    }

    func testProgressMismatch() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeProgressMismatch(base, spec, 30))
    }

    func testProgressOff() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeProgressOff(base, spec, 30))
    }

    func testCancelDeliversNothing() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeCancel(base, spec, 30))
    }
}

/// 2.1.1 stream upload against the mock platform through the Objective-C API: a stream session goes
/// over the compat WebSocket while it is fed (no progress without realtime_feedback), streamUpload
/// false restores the upload after stop, a refused handshake falls back with the same tokenId, and the
/// documented log switch (sdkLogEnable, logLevel 2) writes one timing line per evaluation.
final class StreamUploadTests: XCTestCase {
    private func mock() throws -> (String, String) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        return (base, spec)
    }

    func testStreamingIsTheDefault() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckStreamUploadDefault(base, spec, 30))
    }

    func testStreamUploadOffUploadsAfterStop() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckStreamUploadOff(base, spec, 30))
    }

    func testRefusedHandshakeFallsBackWithTheSameTokenId() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckStreamRefusedFallsBack(base, spec, 30))
    }

    func testRealtimeFeedbackStreamsWithStreamUploadOff() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckRealtimeWithStreamUploadOff(base, spec, 30))
    }

    func testLogLevelInfoWritesTheTimingLine() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckLogLevelInfoTiming(base, spec, 30))
    }
}

#if os(macOS)
/// 2.1.1 against core-tests/integration/timing_server.py, which has what the shared mock platform
/// lacks: the Server-Timing header, the timing object, gzip bodies, and permessage-deflate framed the
/// way the platform's Tomcat frames it (compressed with context takeover, fragments of 8 KB). It
/// prints what URLSessionWebSocketTask offered and how the final went over the wire. macOS only:
/// the iOS simulator cannot start the Python process.
final class TimingAndCompressionTests: XCTestCase {
    private static var server: Process?
    private static var baseURL: String?
    private static var startError = "timing_server.py did not start"

    override class func setUp() {
        super.setUp()
        let pkg = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent()
        let process = Process()
        let out = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["python3", pkg.appendingPathComponent("core-tests/integration/timing_server.py").path,
                             "--port", "0"]
        process.standardOutput = out
        process.standardError = FileHandle.nullDevice
        do {
            try process.run()
        } catch {
            startError = "python3 timing_server.py: \(error)"
            return
        }
        server = process
        var head = Data()
        while !head.contains(UInt8(ascii: "\n")) {
            let chunk = out.fileHandleForReading.availableData
            if chunk.isEmpty { break }
            head.append(chunk)
        }
        let line = Data(head.prefix(while: { $0 != UInt8(ascii: "\n") }))
        if let o = try? JSONSerialization.jsonObject(with: line) as? [String: Any], let port = o["port"] as? Int {
            baseURL = "http://127.0.0.1:\(port)"
        } else {
            startError = "timing_server.py printed no port: " + String(decoding: head, as: UTF8.self)
        }
    }

    override class func tearDown() {
        server?.terminate()
        server?.waitUntilExit()
        server = nil
        super.tearDown()
    }

    private func environment() -> (String, String)? {
        guard let base = Self.baseURL else {
            XCTFail(Self.startError)
            return nil
        }
        let here = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        let spec = ProcessInfo.processInfo.environment["YUGU_SPEC_DIR"]
            ?? here.appendingPathComponent("../../../spec").standardized.path
        return (base, spec)
    }

    func testWebSocketFinalCompressedByTheServer() {
        guard let env = environment() else { return }
        var report: NSString?
        XCTAssertNil(YGSTCheckTimingServerWebSocket(env.0, env.1, true, 60, &report))
        print("permessage-deflate: " + ((report as String?) ?? "-"))
    }

    func testWebSocketFinalWithoutCompression() {
        guard let env = environment() else { return }
        var report: NSString?
        XCTAssertNil(YGSTCheckTimingServerWebSocket(env.0, env.1, false, 60, &report))
        print("permessage-deflate: " + ((report as String?) ?? "-"))
    }

    func testRestGzipServerTimingAndMetrics() {
        guard let env = environment() else { return }
        var report: NSString?
        XCTAssertNil(YGSTCheckTimingServerRest(env.0, env.1, 60, &report))
        print("REST timing: " + ((report as String?) ?? "-"))
    }

    /// 2.3.0 reportStatus partial, which the shared mock does not answer: timing_server.py gives the
    /// statuses of a recordId in turn.
    func testReportPollsThroughPartial() {
        guard let env = environment() else { return }
        XCTAssertNil(YGSTCheckReportPartial(env.0, 30))
    }
}
#endif

/// 2.3.0 pipelined evaluation (YuguCompat.maxPendingEvaluations) through the Objective-C API against the
/// mock platform: the default refuses the next start as in 2.2.0, three evaluations in flight deliver in
/// completion order to their own blocks, the cap, cancel, a pending session falling back to one request,
/// and audioPath sessions counted as pending. The delays come from the mock's fault queue
/// (ws-delay-result, slow); every check sets the switch back to 0.
final class PipelinedEvaluationTests: XCTestCase {
    private func mock() throws -> (String, String) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        return (base, spec)
    }

    func testSwitchClampsAndLogsChanges() {
        XCTAssertNil(YGSTCheckPipelineSetting())
        XCTAssertEqual(YuguCompat.maxPendingEvaluations, 0)
    }

    /// The Swift names, and the Swift line of README.md.
    func testSwiftNames() {
        XCTAssertEqual(YuguCompat.maxPendingEvaluations, 0)
        XCTAssertEqual(YuguCompat.pendingEvaluations, 0)
        YuguCompat.maxPendingEvaluations = 3
        XCTAssertEqual(YuguCompat.maxPendingEvaluations, 3)
        YuguCompat.maxPendingEvaluations = 99
        XCTAssertEqual(YuguCompat.maxPendingEvaluations, 16)
        YuguCompat.maxPendingEvaluations = -1
        XCTAssertEqual(YuguCompat.maxPendingEvaluations, 0)
        let pending: Int = YuguCompat.pendingEvaluations
        XCTAssertEqual(pending, 0)
        YuguCompat.maxPendingEvaluations = 3
        print(YuguCompat.pendingEvaluations)
        YuguCompat.maxPendingEvaluations = 0
    }

    func testDefaultOffRefusesTheNextStart() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineDefaultOff(base, spec, 30))
    }

    func testThreeInFlightDeliverInCompletionOrder() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineThreeInFlight(base, spec, 30))
    }

    func testCapRefusesUntilAResult() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineCap(base, spec, 30))
    }

    func testCancelEndsEveryPendingSession() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineCancel(base, spec, 30))
    }

    func testPendingSessionFallsBackToOneRequest() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineFallback(base, spec, 30))
    }

    func testAudioPathSessionsCountAsPending() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckPipelineFileSessions(base, spec, 30))
    }

    override func tearDown() {
        YuguCompat.maxPendingEvaluations = 0
        super.tearDown()
    }
}

/// 2.2.0 unsupported coreType: the text, the WARN line and YuguCompat.throwOnUnsupportedCoreType. Swift
/// cannot catch Objective-C exceptions, so the Objective-C checks throw and catch them.
final class UnsupportedCoreTypeTests: XCTestCase {
    func testSwitchIsOffByDefault() {
        XCTAssertFalse(YuguCompat.throwOnUnsupportedCoreType)
    }

    func testTextAndWarnLineOfKYTestEngine() {
        XCTAssertNil(YGSTCheckUnsupportedCoreType(5))
    }

    func testSkegnAnswersAtOnce() {
        XCTAssertNil(YGSTCheckSkegnUnsupportedCoreType(5))
    }

    func testThrowOnUnsupportedCoreType() {
        XCTAssertNil(YGSTCheckThrowOnUnsupportedCoreType(5))
        XCTAssertFalse(YuguCompat.throwOnUnsupportedCoreType)
    }
}

/// 2.2.0 TtsClient and ReportClient. The first function only has to compile: every Swift name of the
/// API (NS_SWIFT_NAME in YuguCompat.h) and the Swift example of README.md.
final class YuguClientsTests: XCTestCase {
    /// Never called.
    private static func swiftNamesResolve() {
        let tts = TtsClient.fromEngine()
        let request = TtsRequest(text: "床前明月光")
        request.language = "zh-CN"
        request.voice = "xiaoyan"
        request.format = "mp3"
        request.speed = 50
        request.pitch = 50
        request.volume = 50
        request.sampleRate = 16000
        request.emotion = "warm"
        request.style = "温柔地朗读"
        request.pinyin = "chuang2 qian2 ming2 yue4 guang1"
        request.genre = "classical_poem"
        let options = TtsOptions()
        options.idempotencyKey = "order-42"
        options.timeout = 30
        tts.tts(request, options: options) { result, error in
            if let r = result {
                print(r.audioUrl ?? "", r.absoluteAudioUrl ?? "", r.duration, r.format ?? "", r.rawJSON)
            } else if let e = error as NSError? {
                print(e.domain == YuguCompatErrorDomain, e.code, e.localizedDescription, e.userInfo[YuguCompatHTTPStatusKey] ?? "-")
            }
        }
        _ = TtsClient(appKey: "ak", secretKey: "sk")
        _ = TtsClient(appKey: "ak", secretKey: "sk", baseURL: "https://open.shengzhiai.com")
        _ = TtsClient()

        let reports = ReportClient.fromEngine()
        let wait = ReportOptions()
        wait.waitForFinalMs = 15000
        wait.timeout = 10
        reports.getReport("eval_3fb45f4c8e71", options: wait) { result, error in
            guard let r = result else {
                print((error as NSError?)?.code ?? 0, error?.localizedDescription ?? "")
                return
            }
            let overall: Double? = r.overall?.doubleValue
            print(r.recordId, r.reportStatus ?? "-", r.isFinal, r.summary ?? "", r.suggestions, overall ?? 0,
                  r.report ?? [:], r.score ?? [:], r.timing ?? [:], r.dataJSON)
        }
        reports.getReport("eval_3fb45f4c8e71", options: nil) { _, _ in }
        _ = ReportClient(appKey: "ak", secretKey: "sk", baseURL: nil)
        YuguCompat.throwOnUnsupportedCoreType = false
    }

    /// Never called: the Swift example of README.md, word for word.
    private static func readmeSwiftExample() {
        let request = TtsRequest(text: "床前明月光")
        request.language = "zh-CN"
        request.voice = "xiaoyan"
        TtsClient.fromEngine().tts(request, options: nil) { result, error in
            if let r = result {
                print(r.absoluteAudioUrl ?? "", r.duration)
            } else if let e = error as NSError? {
                print(e.code, e.localizedDescription)
            }
        }

        let options = ReportOptions()
        options.waitForFinalMs = 15000
        ReportClient.fromEngine().getReport("eval_3fb45f4c8e71", options: options) { result, error in
            guard let r = result else { print(error?.localizedDescription ?? ""); return }
            print(r.reportStatus ?? "-", r.isFinal, r.summary ?? "", r.suggestions)
        }
    }

    func testDefaults() {
        XCTAssertEqual(TtsOptions().timeout, 60)
        XCTAssertNil(TtsOptions().idempotencyKey)
        XCTAssertEqual(ReportOptions().timeout, 30)
        XCTAssertEqual(ReportOptions().waitForFinalMs, 0)
        let request = TtsRequest(text: "x")
        XCTAssertEqual(request.text, "x")
        XCTAssertNil(request.speed)
        XCTAssertNil(request.language)
        XCTAssertEqual(TtsRequest().text, "")
        XCTAssertEqual(YuguCompatErrorDomain, "YuguCompatErrorDomain")
    }

    func testWithoutEngineAndBadSettings() {
        XCTAssertNil(YGSTCheckClientsWithoutEngine(15))
    }

    private func mockBase() throws -> String {
        guard let base = ProcessInfo.processInfo.environment["YUGU_MOCK_BASE_URL"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL is not set")
        }
        return base
    }

    func testTtsClientAgainstMockPlatform() throws {
        XCTAssertNil(YGSTCheckTtsClient(try mockBase(), 30))
    }

    func testReportClientAgainstMockPlatform() throws {
        XCTAssertNil(YGSTCheckReportClient(try mockBase(), 30))
    }

    /// The Swift names at run time: explicit credentials, completion on the main queue.
    func testReportFromSwift() throws {
        let base = try mockBase()
        let client = ReportClient(appKey: "mock-app-key", secretKey: "mock-secret-key", baseURL: base)
        let done = expectation(description: "report")
        let recordId = "eval_swift_" + String(UUID().uuidString.prefix(8))
        client.getReport(recordId, options: nil) { result, error in
            XCTAssertTrue(Thread.isMainThread)
            XCTAssertNil(error)
            XCTAssertEqual(result?.reportStatus, "final")
            XCTAssertEqual(result?.isFinal, true)
            XCTAssertEqual(result?.summary, "mock report")
            XCTAssertEqual(result?.overall?.doubleValue, 93.7)
            XCTAssertEqual(result?.report?["source"] as? String, "llm")
            done.fulfill()
        }
        wait(for: [done], timeout: 30)
        let failed = expectation(description: "error")
        client.getReport("nope", options: nil) { result, error in
            let e = error as NSError?
            XCTAssertNil(result)
            XCTAssertEqual(e?.domain, YuguCompatErrorDomain)
            XCTAssertEqual(e?.code, 40001)
            XCTAssertEqual(e?.userInfo[YuguCompatHTTPStatusKey] as? Int, 400)
            failed.fulfill()
        }
        wait(for: [failed], timeout: 30)
    }
}

/// How evaluations end, for every kind of result, failure and refused start, against the mock platform.
final class EvaluationEndingTests: XCTestCase {
    private func mock() throws -> (String, String) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        return (base, spec)
    }

    /// An app that knows only the blocks and the delegate of the Shengtong interface hears what 2.3.0 called.
    func testPlainCallbacksAreThoseOf230() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckEndingsWithPlainCallbacks(base, spec, 30))
    }

    /// The same endings for an app with onScoreFailBlock, with the delegate method, and with both.
    func testFailuresGoToTheFailureCallbacksOnceAndNothingElseChanges() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckEndingsWithFailureCallbacks(base, spec, 30))
    }

    func testLoggedFailureIsCalledBackAtOnce() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckLoggedFailureIsCalledBackAtOnce(base, spec, 30))
    }

    func testNextEvaluationStartsFromTheFailureCallback() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckNextStartFromTheFailure(base, spec, 30))
    }

    /// The network stalls in the middle of an upload while the connection stays open.
    func testUploadThatStallsEndsWithTheFailure() {
        XCTAssertNil(YGSTCheckStalledUpload(30))
    }

    func testFailureAmongPendingEvaluations() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckFailureAmongPending(base, spec, 30))
    }

    func testCancelledEvaluationsHaveNoFailure() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckCancelledFailureIsSilent(base, spec, 30))
    }

    func testFinalWithoutListenerLeavesOneLogLine() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckFinalWithoutListener(base, spec, 30))
    }

    func testSwiftNamesOfTheFailureCallbacks() {
        let config = KYTestConfig()
        XCTAssertNil(config.onScoreFailBlock)
        var heard: [String] = []
        let block: YuguScoreFailBlock = { (errId: Int, error: String, json: String) in heard.append("\(errId) \(error) \(json)") }
        config.onScoreFailBlock = block
        config.onScoreFailBlock?(20009, "text", "{}")
        XCTAssertEqual(heard, ["20009 text {}"])
        config.onScoreFailBlock = nil
        XCTAssertNil(config.onScoreFailBlock)
        XCTAssertTrue(ReadingPage.instancesRespond(to: #selector(YuguTestEngineDelegate.kyTestEngineDidScoreFail(_:error:json:))))
    }

    /// The pages of README.md show a result, or the text for the errId, for every item.
    func testReadmePagesInObjectiveC() throws {
        let (base, spec) = try mock()
        XCTAssertNil(YGSTCheckReadmePages(base, spec, 30))
    }

    func testReadmePagesInSwift() throws {
        let (base, spec) = try mock()
        let engine = KYTestEngine.sharedInstance()!
        let config = KYStartEngineConfig()
        config.appKey = "mock-app-key"
        config.secretKey = "mock-secret-key"
        config.server = base
        let ready = expectation(description: "init")
        engine.initEngine(KY_CloudEngine, startEngineConfig: config) { ok, _ in
            XCTAssertTrue(ok)
            ready.fulfill()
        }
        wait(for: [ready], timeout: 5)
        shown = []
        let page = ReadingPage()
        page.viewDidLoad()
        for path in [spec + "/fixtures/audio/zh_short.wav", "/nowhere.wav"] {
            let test = KYTestConfig()
            test.coreTypeNS = "sent.eval.cn"
            test.refText = "你好"
            test.audioPath = path
            let count = shown.count
            engine.start(with: test, result: nil, finish: nil)
            let end = Date(timeIntervalSinceNow: 30)
            while shown.count == count, Date() < end { RunLoop.main.run(until: Date(timeIntervalSinceNow: 0.02)) }
        }
        XCTAssertTrue(engine.delegate === page) // weak: the page is kept until here
        engine.delegate = nil
        engine.delete()
        XCTAssertEqual(shown, ["result", "评测失败，请再试一次，错误码 60001"])
        XCTAssertEqual(messageOf(20009), "网络或服务暂时不可用，请稍后再试")
        XCTAssertEqual(messageOf(60005), "录音太短，请重新录音")
        XCTAssertEqual(messageOf(40902), "暂时无法评测，请联系老师")
    }

    func testReadmeCodeIsTheCompiledCode() throws {
        let here = URL(fileURLWithPath: #filePath)
        let package = here.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        func squeezed(_ s: String) -> String { s.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ") }
        func text(_ path: String) throws -> String { try String(contentsOf: package.appendingPathComponent(path), encoding: .utf8) }
        let compiled = [
            "swift": squeezed(try String(contentsOf: here, encoding: .utf8)),
            "objc": squeezed(try text("Tests/STKouyuEngineObjCSupport/STKouyuEngineObjCSupport.m")),
        ]
        let readme = try text("README.md")
        var blocks = 0
        for heading in ["生命周期示例", "评测失败的回调"] {
            let parts = readme.components(separatedBy: "\n## \(heading)\n")
            XCTAssertEqual(parts.count, 2, heading)
            let section = parts.last!.components(separatedBy: "\n## ")[0]
            // the odd parts lie between an opening and a closing fence: the language, then the code
            for (i, part) in section.components(separatedBy: "\n```").enumerated() where i % 2 == 1 {
                var lines = part.components(separatedBy: "\n")
                let language = lines.removeFirst()
                let code = squeezed(lines.filter { !$0.hasPrefix("#import") && !$0.hasPrefix("import ") }.joined(separator: "\n"))
                XCTAssertTrue(compiled[language]?.contains(code) ?? false, "not the code compiled here:\n\(part)")
                blocks += 1
            }
        }
        XCTAssertEqual(blocks, 6)
    }
}

final class EngineBehaviourTests: XCTestCase, KYTestEngineDelegate {
    private var engine: KYTestEngine!
    private var scores: [String] = []

    override func setUp() {
        super.setUp()
        engine = KYTestEngine()
        engine.delegate = self
        scores = []
    }

    override func tearDown() {
        engine.delete()
        engine.delete() // idempotent
        YuguCompat.baseURL = nil
        super.tearDown()
    }

    func kyTestEngineDidScore(_ str: String!) {
        scores.append(str)
    }

    private func json(_ s: String?) -> [String: Any] {
        guard let s = s, let d = s.data(using: .utf8),
              let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return [:] }
        return o
    }

    private func initEngine(server: String?) {
        let cfg = KYStartEngineConfig()
        cfg.appKey = "mock-app-key"
        cfg.secretKey = "mock-secret-key"
        cfg.server = server
        let done = expectation(description: "init")
        engine.initEngine(KY_CloudEngine, startEngineConfig: cfg) { ok, _ in
            XCTAssertTrue(ok)
            done.fulfill()
        }
        wait(for: [done], timeout: 5)
    }

    func testStartWithoutInitIs60007() {
        let done = expectation(description: "result")
        let config = KYTestConfig()
        config.refText = "hello"
        let token = engine.start(with: config, result: { r in
            let j = self.json(r)
            XCTAssertEqual(j["errId"] as? Int, 60007)
            XCTAssertEqual(j["eof"] as? Int, 1)
            done.fulfill()
        }) { ok, _ in XCTAssertFalse(ok) }
        XCTAssertEqual(token?.count, 32)
        wait(for: [done], timeout: 5)
    }

    func testUnsupportedCoreTypeIs60003WithoutNetwork() {
        initEngine(server: "http://127.0.0.1:9") // nothing listens: a request would fail with 20009
        let done = expectation(description: "result")
        let config = KYTestConfig()
        config.coreType = KYTestType_Open
        config.refText = "x"
        _ = engine.start(with: config, result: { r in
            XCTAssertEqual(self.json(r)["errId"] as? Int, 60003)
            // 2.2.0: the text names the kernel that was asked for
            XCTAssertEqual(self.json(r)["error"] as? String, "不支持的评测内核：open.eval")
            done.fulfill()
        }) { _, _ in }
        wait(for: [done], timeout: 5)
    }

    func testEmptyRefTextIs60006() {
        initEngine(server: nil)
        let done = expectation(description: "result")
        let config = KYTestConfig()
        config.coreTypeNS = "sent.eval"
        _ = engine.start(with: config, result: { r in
            XCTAssertEqual(self.json(r)["errId"] as? Int, 60006)
            done.fulfill()
        }) { _, _ in }
        wait(for: [done], timeout: 5)
    }

    private func mockEnvironment() throws -> (String, String) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["YUGU_MOCK_BASE_URL"], let spec = env["YUGU_SPEC_DIR"] else {
            throw XCTSkip("YUGU_MOCK_BASE_URL and YUGU_SPEC_DIR are not set")
        }
        return (base, spec)
    }

    func testFileEvaluationAgainstMockPlatform() throws {
        let (base, spec) = try mockEnvironment()
        initEngine(server: base)
        let done = expectation(description: "result")
        let config = KYTestConfig()
        config.coreTypeNS = "sent.eval.cn"
        config.refText = "今天天气很好"
        config.audioPath = spec + "/fixtures/audio/zh_short.wav"
        config.getParam = true
        var token: String?
        token = engine.start(with: config, result: { r in
            let j = self.json(r)
            XCTAssertEqual(j["tokenId"] as? String, token)
            XCTAssertEqual(j["applicationId"] as? String, "mock-app-key")
            XCTAssertEqual(j["eof"] as? Int, 1)
            XCTAssertTrue((j["recordId"] as? String ?? "").hasPrefix("eval_"))
            XCTAssertNotNil(j["result"] as? [String: Any])
            XCTAssertNotNil(j["params"] as? [String: Any])
            done.fulfill()
        }) { ok, str in
            XCTAssertTrue(ok)
            XCTAssertEqual(str, token)
        }
        wait(for: [done], timeout: 30)
        XCTAssertEqual(scores.count, 1)
    }

    func testStreamEvaluationAgainstMockPlatform() throws {
        let (base, spec) = try mockEnvironment()
        initEngine(server: base)
        let wav = try Data(contentsOf: URL(fileURLWithPath: spec + "/fixtures/audio/zh_short.wav"))
        let done = expectation(description: "result")
        let config = KYTestConfig()
        config.coreTypeNS = "sent.eval.cn"
        config.refText = "今天天气很好"
        config.isStream = true
        _ = engine.start(with: config, result: { r in
            XCTAssertNotNil(self.json(r)["result"])
            done.fulfill()
        }) { _, _ in }
        var pcm = [UInt8](wav.subdata(in: 78 ..< wav.count)) // skip RIFF, fmt and LIST chunks of the fixture
        var offset = 0
        while offset < pcm.count {
            let n = min(640, pcm.count - offset)
            pcm.withUnsafeMutableBytes { buf in
                engine.feedAudioData(buf.baseAddress! + offset, audioLength: Int32(n))
            }
            offset += n
        }
        engine.stop()
        wait(for: [done], timeout: 30)
    }

    func testCancelDeliversNothing() throws {
        let (base, spec) = try mockEnvironment()
        initEngine(server: base)
        let config = KYTestConfig()
        config.coreTypeNS = "sent.eval.cn"
        config.refText = "今天天气很好"
        config.audioPath = spec + "/fixtures/audio/zh_short.wav"
        _ = engine.start(with: config, result: { _ in XCTFail("no result after cancelEngine") }) { _, _ in }
        engine.cancel()
        RunLoop.main.run(until: Date(timeIntervalSinceNow: 2))
        XCTAssertTrue(scores.isEmpty)
    }
}

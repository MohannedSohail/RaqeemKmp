import AVFoundation
import Foundation
import Shared

#if canImport(sherpa_onnx)
import sherpa_onnx
#endif

/**
 * SherpaOnnxSpeechEngine:
 * iOS 100% on-device audio recorder (AVAudioEngine -> 16kHz Mono PCM) +
 * NVIDIA FastConformer Arabic CTC INT8 recognizer bridge via Sherpa-ONNX.
 *
 * Xcode Setup (on macOS):
 * 1. Add Sherpa-ONNX Swift Package or `sherpa-onnx.xcframework` to `iosApp`.
 * 2. Copy `sherpa-fastconformer-ar/model.int8.onnx` and `tokens.txt` into `iosApp` bundle resources.
 */
final class SherpaOnnxSpeechEngine: NSObject, IosSpeechPlatformBridge {
    private var audioEngine: AVAudioEngine? = null
    private var recordedSamples: [Int16] = []
    private let bufferLock = NSLock()

    #if canImport(sherpa_onnx)
    private var recognizer: SherpaOnnxOfflineRecognizer? = nil
    #endif

    func isModelReady() -> Bool {
        return modelPaths() != nil
    }

    private func modelPaths() -> (model: String, tokens: String)? {
        guard let modelPath = Bundle.main.path(forResource: "model.int8", ofType: "onnx", inDirectory: "sherpa-fastconformer-ar")
                ?? Bundle.main.path(forResource: "model.int8", ofType: "onnx"),
              let tokensPath = Bundle.main.path(forResource: "tokens", ofType: "txt", inDirectory: "sherpa-fastconformer-ar")
                ?? Bundle.main.path(forResource: "tokens", ofType: "txt") else {
            return nil
        }
        return (modelPath, tokensPath)
    }

    func transcribePcm16kMono(pcm: KotlinShortArray) -> String? {
        #if canImport(sherpa_onnx)
        guard let paths = modelPaths() else { return nil }
        if recognizer == nil {
            var nemo = sherpaOnnxOfflineNemoEncDecCtcModelConfig(model: paths.model)
            var modelConfig = sherpaOnnxOfflineModelConfig(
                tokens: paths.tokens,
                numThreads: 4,
                debug: 0,
                nemoCtc: nemo
            )
            var featConfig = sherpaOnnxFeatureConfig(sampleRate: 16000, featureDim: 80)
            var config = sherpaOnnxOfflineRecognizerConfig(
                featConfig: featConfig,
                modelConfig: modelConfig,
                decodingMethod: "greedy_search"
            )
            recognizer = SherpaOnnxOfflineRecognizer(config: &config)
        }
        guard let rec = recognizer else { return nil }
        let count = Int(pcm.size)
        var floatSamples = [Float](repeating: 0, count: count)
        for i in 0..<count {
            floatSamples[i] = Float(pcm.get(index: Int32(i))) / 32768.0
        }
        let result = rec.decode(samples: floatSamples, sampleRate: 16000)
        return result.text
        #else
        return nil
        #endif
    }

    func startRecording(
        onAmplitudeChanged: @escaping (KotlinFloat) -> Void,
        onError: @escaping (String) -> Void
    ) {
        let session = AVAudioSession.sharedInstance()
        session.requestRecordPermission { [weak self] granted in
            guard let self = self else { return }
            if !granted {
                onError("PERMISSION_DENIED")
                return
            }
            do {
                try session.setCategory(.record, mode: .measurement, options: .duckOthers)
                try session.setActive(true)
                let engine = AVAudioEngine()
                let inputNode = engine.inputNode
                let inputFormat = inputNode.outputFormat(forBus: 0)
                guard let targetFormat = AVAudioFormat(
                    commonFormat: .pcmFormatInt16,
                    sampleRate: 16000,
                    channels: 1,
                    interleaved: true
                ), let converter = AVAudioConverter(from: inputFormat, to: targetFormat) else {
                    onError("AUDIO_CAPTURE")
                    return
                }

                self.bufferLock.lock()
                self.recordedSamples.removeAll()
                self.bufferLock.unlock()

                inputNode.installTap(onBus: 0, bufferSize: 1600, format: inputFormat) { buffer, _ in
                    let frameCapacity = AVAudioFrameCount(Double(buffer.frameLength) * (16000.0 / inputFormat.sampleRate)) + 16
                    guard let outBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: frameCapacity) else { return }
                    var error: NSError?
                    let inputBlock: AVAudioConverterInputBlock = { _, outStatus in
                        outStatus.pointee = .haveData
                        return buffer
                    }
                    converter.convert(to: outBuffer, error: &error, withInputFrom: inputBlock)
                    if error == nil, let channelData = outBuffer.int16ChannelData?[0] {
                        let count = Int(outBuffer.frameLength)
                        var sumSq: Double = 0
                        var chunk = [Int16](repeating: 0, count: count)
                        for i in 0..<count {
                            let s = channelData[i]
                            chunk[i] = s
                            let norm = Double(s) / 32768.0
                            sumSq += norm * norm
                        }
                        self.bufferLock.lock()
                        self.recordedSamples.append(contentsOf: chunk)
                        self.bufferLock.unlock()
                        let rms = Float(min(1.0, sqrt(sumSq / max(1.0, Double(count)))))
                        onAmplitudeChanged(KotlinFloat(float: rms))
                    }
                }
                try engine.start()
                self.audioEngine = engine
            } catch {
                onError("AUDIO_CAPTURE")
            }
        }
    }

    func stopRecording() -> KotlinShortArray? {
        audioEngine?.inputNode.removeTap(onBus: 0)
        audioEngine?.stop()
        audioEngine = nil
        try? AVAudioSession.sharedInstance().setActive(false)

        bufferLock.lock()
        let copy = recordedSamples
        recordedSamples.removeAll()
        bufferLock.unlock()

        if copy.isEmpty { return nil }
        let kArray = KotlinShortArray(size: Int32(copy.count))
        for (idx, val) in copy.enumerated() {
            kArray.set(index: Int32(idx), value: val)
        }
        return kArray
    }

    func release() {
        audioEngine?.inputNode.removeTap(onBus: 0)
        audioEngine?.stop()
        audioEngine = nil
        #if canImport(sherpa_onnx)
        recognizer = nil
        #endif
    }
}


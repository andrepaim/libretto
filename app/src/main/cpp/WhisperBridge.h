// Copied from DistillPod's app/src/main/cpp/WhisperBridge.h at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the thread count is a parameter.
#pragma once
#include <string>
#include <vector>
#include <atomic>
#include <stdexcept>
#include <functional>
class TranscriptionCancelled : public std::runtime_error {
public:
    TranscriptionCancelled() : std::runtime_error("Transcription cancelled") {}
};
// Recognises one clip of 16 kHz mono samples (at most ten minutes) with the model at [model].
// Returns a JSON array of {"startMs","endMs","text"}, times from the start of the clip.
// [language] is a whisper language code or "auto". [threads] <= 0 means min(4, cores), as DistillPod.
std::string transcribe_clip(const std::string& model, const std::vector<float>& samples, const std::string& language,
                            const std::atomic<bool>* cancelled = nullptr,
                            const std::function<void(int)>& progress = {},
                            int threads = 0);
// The thread count used when none is given: min(4, cores), at least 1.
int default_threads();

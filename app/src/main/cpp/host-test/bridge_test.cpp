// The speech bridge on the desktop. Adapted from DistillPod's native-tests/transcriber_test.cpp at
// commit 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the WAV's data chunk is
// found instead of assumed at byte 44; phrase times and a cancellation during inference are
// checked; the time taken is printed.
//
//   bridge_test                       input validation only
//   bridge_test <model.bin> <clip.wav> and a real recognition of a 16 kHz mono PCM16 clip
//                                     (third_party/whisper.cpp/samples/jfk.wav)
#include "WhisperBridge.h"
#include <chrono>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <iostream>
#include <iterator>
#include <regex>
#include <stdexcept>
#include <thread>
#define CHECK(condition) do { if (!(condition)) throw std::runtime_error("Check failed: " #condition); } while (false)

static std::vector<float> read_wav(const char* path) {
    std::ifstream f(path, std::ios::binary);
    std::vector<char> wav((std::istreambuf_iterator<char>(f)), {});
    CHECK(wav.size() > 44 && std::memcmp(wav.data(), "RIFF", 4) == 0 && std::memcmp(wav.data() + 8, "WAVE", 4) == 0);
    size_t at = 12;
    while (at + 8 <= wav.size()) {
        uint32_t size;
        std::memcpy(&size, wav.data() + at + 4, 4);
        if (std::memcmp(wav.data() + at, "data", 4) == 0) {
            std::vector<float> pcm;
            for (size_t i = at + 8; i + 1 < at + 8 + size && i + 1 < wav.size(); i += 2) {
                auto sample = static_cast<int16_t>(static_cast<unsigned char>(wav[i]) | (static_cast<unsigned char>(wav[i + 1]) << 8));
                pcm.push_back(sample / 32768.0f);
            }
            return pcm;
        }
        at += 8 + size + (size % 2);
    }
    throw std::runtime_error("no data chunk");
}

int main(int argc, char** argv) {
    std::atomic<bool> cancelled(true);
    bool cancellation_reported = false;
    try { transcribe_clip("unused", std::vector<float>(160), "en", &cancelled); }
    catch (const TranscriptionCancelled&) { cancellation_reported = true; }
    CHECK(cancellation_reported);
    bool rejected = false;
    try { transcribe_clip("/missing/model.bin", std::vector<float>(160), "en"); } catch (const std::exception&) { rejected = true; }
    CHECK(rejected);
    rejected = false;
    try { transcribe_clip("unused", {}, "en"); } catch (const std::exception&) { rejected = true; }
    CHECK(rejected);
    rejected = false;
    try { transcribe_clip("unused", std::vector<float>(160), "xx-not-a-language"); } catch (const std::invalid_argument&) { rejected = true; }
    CHECK(rejected);
    CHECK(default_threads() >= 1 && default_threads() <= 4);
    if (argc == 3) {
        const auto pcm = read_wav(argv[2]);
        std::vector<int> progress;
        const auto started = std::chrono::steady_clock::now();
        auto result = transcribe_clip(argv[1], pcm, "en", nullptr, [&](int value) {
            CHECK(value >= 0 && value <= 100);
            CHECK(progress.empty() || value > progress.back());
            progress.push_back(value);
        });
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started).count();
        CHECK(result.find("country") != std::string::npos);
        CHECK(progress.size() >= 2 && progress.back() == 100);
        // Times are within the clip and do not go backwards.
        const int64_t clip_ms = static_cast<int64_t>(pcm.size()) * 1000 / 16000;
        std::regex times("\\{\"startMs\":(\\d+),\"endMs\":(\\d+)");
        int64_t last_end = 0; int phrases = 0;
        for (auto it = std::sregex_iterator(result.begin(), result.end(), times); it != std::sregex_iterator(); ++it) {
            const int64_t start = std::stoll((*it)[1]), end = std::stoll((*it)[2]);
            CHECK(start >= last_end - 10 && end >= start && end <= clip_ms + 500);
            last_end = end; phrases++;
        }
        CHECK(phrases >= 1);
        std::cout << result << "\n";
        std::cout << "Real Whisper inference passed: " << clip_ms << " ms of audio in " << ms << " ms with "
                  << default_threads() << " threads\n";

        // A cancellation during inference stops it well before the clip is done.
        std::atomic<bool> stop(false);
        bool stopped = false;
        std::thread canceller([&] { std::this_thread::sleep_for(std::chrono::milliseconds(ms / 5 + 1)); stop.store(true); });
        const auto cancel_started = std::chrono::steady_clock::now();
        try { transcribe_clip(argv[1], pcm, "en", &stop); } catch (const TranscriptionCancelled&) { stopped = true; }
        canceller.join();
        const auto cancel_ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - cancel_started).count();
        CHECK(stopped);
        std::cout << "Cancellation during inference passed: stopped after " << cancel_ms << " ms\n";
    }
    std::cout << "Native input validation passed\n";
}

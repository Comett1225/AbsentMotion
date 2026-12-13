#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

namespace dpdfnet {

constexpr int kHop = 480;
constexpr int kDelayFrames = 5;

struct State;

class Denoiser {
public:
    static std::unique_ptr<Denoiser> Load(const char* param, std::size_t paramSize, std::vector<std::uint8_t> weights, int threads);
    std::unique_ptr<Denoiser> Fork() const;
    ~Denoiser();
    void Process(const float* input, float* output);

private:
    Denoiser() = default;
    std::unique_ptr<State> state_;
};

}

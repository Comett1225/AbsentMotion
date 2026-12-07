#include "audio_dsp.h"

#include <algorithm>
#include <cmath>

#if defined(__SSE2__) || defined(_M_X64) || (defined(_M_IX86_FP) && _M_IX86_FP >= 2)
#include <xmmintrin.h>
#define DSP_FLUSH_MXCSR 1
#elif defined(__aarch64__)
#define DSP_FLUSH_FPCR 1
#endif

namespace dsp {
namespace {

constexpr double pi = 3.14159265358979323846;
constexpr int subBlockSize = 32;

bool sanitizeBlock(float* data, int frames) noexcept {
    const int count = 2 * frames;
    bool finite = true;
    for (int i = 0; i < count; ++i) {
        const float value = data[i];
        const bool valid = std::isfinite(value);
        finite = finite & valid;
        data[i] = valid ? value : 0.0f;
    }
    return finite;
}

#if defined(DSP_FLUSH_FPCR)
std::uint64_t readFpcr() noexcept {
    std::uint64_t value;
    asm volatile("mrs %0, fpcr" : "=r"(value));
    return value;
}

void writeFpcr(std::uint64_t value) noexcept {
    asm volatile("msr fpcr, %0" : : "r"(value));
}
#endif

class ScopedFlushDenormals {
public:
    ScopedFlushDenormals() noexcept {
#if defined(DSP_FLUSH_MXCSR)
        previous_ = _mm_getcsr();
        _mm_setcsr(previous_ | 0x8040u);
#elif defined(DSP_FLUSH_FPCR)
        previous_ = readFpcr();
        writeFpcr(previous_ | (std::uint64_t{1} << 24));
#endif
    }

    ~ScopedFlushDenormals() noexcept {
#if defined(DSP_FLUSH_MXCSR)
        _mm_setcsr(previous_);
#elif defined(DSP_FLUSH_FPCR)
        writeFpcr(previous_);
#endif
    }

    ScopedFlushDenormals(const ScopedFlushDenormals&) = delete;
    ScopedFlushDenormals& operator=(const ScopedFlushDenormals&) = delete;

private:
#if defined(DSP_FLUSH_MXCSR)
    unsigned int previous_ = 0;
#elif defined(DSP_FLUSH_FPCR)
    std::uint64_t previous_ = 0;
#endif
};

double bound(double value, double low, double high, double fallback) noexcept {
    return std::isfinite(value) ? std::clamp(value, low, high) : fallback;
}

double rate(double sampleRate) noexcept {
    return bound(sampleRate, 8000.0, 192000.0, 48000.0);
}

double clean(double value) noexcept {
    return std::isfinite(value) && std::abs(value) >= 1.0e-24 ? value : 0.0;
}

float output(double value) noexcept {
    return static_cast<float>(std::clamp(clean(value), -1.0e12, 1.0e12));
}

double dbGain(double db) noexcept {
    return std::pow(10.0, db * 0.05);
}

double timePole(double milliseconds, double sampleRate) noexcept {
    return std::exp(-1.0 / (milliseconds * 0.001 * sampleRate));
}

int rampLength(double sampleRate) noexcept {
    return static_cast<int>(std::round(sampleRate * 0.015));
}

void timeControl(detail::Ramp& control, double& key, double milliseconds, double sampleRate, int samples) noexcept {
    if (milliseconds != key || samples == 0) {
        key = milliseconds;
        control.set(timePole(milliseconds, sampleRate), samples);
    }
}

}

namespace detail {

void Ramp::reset(double nextValue) noexcept {
    value = target = origin = nextValue;
    step = 0.0;
    remaining = 0;
    elapsed = 0;
}

void Ramp::set(double nextValue, int samples) noexcept {
    if (samples <= 0) {
        reset(nextValue);
    } else if (nextValue != target) {
        origin = value;
        target = nextValue;
        remaining = samples;
        elapsed = 0;
        step = (target - value) / samples;
    }
}

void Ramp::ramp(double nextValue, int samples) noexcept {
    target = nextValue;
    if (samples <= 0) {
        reset(nextValue);
        return;
    }
    origin = value;
    remaining = samples;
    elapsed = 0;
    step = (target - value) / samples;
}

void Ramp::advance(int samples) noexcept {
    if (remaining <= 0) {
        origin = value;
        step = 0.0;
        elapsed = 0;
        return;
    }
    if (samples >= remaining) {
        reset(target);
    } else {
        elapsed += samples;
        remaining -= samples;
        value = origin + step * static_cast<double>(elapsed);
    }
}

void Biquad::set(Shape shape, double sampleRate, double frequency, double gain, double q, int samples) noexcept {
    frequency = bound(frequency, 20.0, std::min(20000.0, sampleRate * 0.45), 1000.0);
    gain = bound(gain, -24.0, 24.0, 0.0);
    q = bound(q, 0.1, 20.0, 0.70710678);
    const std::array<double, 5> nextKey{{static_cast<double>(shape), sampleRate, frequency, gain, q}};
    if (configured && key == nextKey && samples != 0) return;
    key = nextKey;
    const double angle = 2.0 * pi * frequency / sampleRate;
    const double cosine = std::cos(angle);
    const double alpha = std::sin(angle) / (2.0 * q);
    const double amplitude = std::pow(10.0, gain / 40.0);
    const double beta = 2.0 * std::sqrt(amplitude) * alpha;
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a0 = 1.0, a1 = 0.0, a2 = 0.0;
    switch (shape) {
    case Shape::Peak:
        b0 = 1.0 + alpha * amplitude;
        b1 = -2.0 * cosine;
        b2 = 1.0 - alpha * amplitude;
        a0 = 1.0 + alpha / amplitude;
        a1 = b1;
        a2 = 1.0 - alpha / amplitude;
        break;
    case Shape::LowShelf:
        b0 = amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine + beta);
        b1 = 2.0 * amplitude * ((amplitude - 1.0) - (amplitude + 1.0) * cosine);
        b2 = amplitude * ((amplitude + 1.0) - (amplitude - 1.0) * cosine - beta);
        a0 = (amplitude + 1.0) + (amplitude - 1.0) * cosine + beta;
        a1 = -2.0 * ((amplitude - 1.0) + (amplitude + 1.0) * cosine);
        a2 = (amplitude + 1.0) + (amplitude - 1.0) * cosine - beta;
        break;
    case Shape::HighShelf:
        b0 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine + beta);
        b1 = -2.0 * amplitude * ((amplitude - 1.0) + (amplitude + 1.0) * cosine);
        b2 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine - beta);
        a0 = (amplitude + 1.0) - (amplitude - 1.0) * cosine + beta;
        a1 = 2.0 * ((amplitude - 1.0) - (amplitude + 1.0) * cosine);
        a2 = (amplitude + 1.0) - (amplitude - 1.0) * cosine - beta;
        break;
    case Shape::LowPass:
        b0 = b2 = (1.0 - cosine) * 0.5;
        b1 = 1.0 - cosine;
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosine;
        a2 = 1.0 - alpha;
        break;
    case Shape::HighPass:
        b0 = b2 = (1.0 + cosine) * 0.5;
        b1 = -(1.0 + cosine);
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosine;
        a2 = 1.0 - alpha;
        break;
    }
    const std::array<double, 5> values{{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0}};
    for (std::size_t i = 0; i < values.size(); ++i) coefficients[i].ramp(values[i], configured ? samples : 0);
    configured = true;
}

void Biquad::clear() noexcept {
    history = {};
}

void Biquad::beginBlock(int) noexcept {
    active_ = coefficients[0].remaining > 0;
    if (active_) {
        for (std::size_t i = 0; i < current_.size(); ++i) {
            view_[i] = coefficients[i].view();
            current_[i] = view_[i].at(0);
        }
    } else {
        for (std::size_t i = 0; i < current_.size(); ++i) current_[i] = coefficients[i].value;
    }
}

void Biquad::sample(int offset) noexcept {
    if (!active_) return;
    for (std::size_t i = 0; i < current_.size(); ++i) current_[i] = view_[i].at(offset);
}

void Biquad::advanceBlock(int samples) noexcept {
    for (auto& coefficient : coefficients) coefficient.advance(samples);
}

double Biquad::run(double input, int channel) noexcept {
    auto& h = history[static_cast<std::size_t>(channel)];
    const double result = current_[0] * input + current_[1] * h[0] + current_[2] * h[1] -
                          current_[3] * h[2] - current_[4] * h[3];
    h[1] = h[0];
    h[0] = input;
    h[3] = h[2];
    h[2] = result;
    return result;
}

void StereoBuffer::prepare(std::size_t frames) {
    data.assign(std::max<std::size_t>(frames, 2), {});
    position = 0;
}

void StereoBuffer::clear() noexcept {
    std::fill(data.begin(), data.end(), std::array<double, 2>{});
    position = 0;
}

void StereoBuffer::write(double left, double right) noexcept {
    data[position] = {{left, right}};
}

double StereoBuffer::read(double delay, int channel) const noexcept {
    double index = static_cast<double>(position) - delay;
    if (index < 0.0) index += static_cast<double>(data.size());
    if (index >= static_cast<double>(data.size())) index -= static_cast<double>(data.size());
    const auto first = static_cast<std::size_t>(index);
    const auto second = first + 1 == data.size() ? 0 : first + 1;
    const double fraction = index - static_cast<double>(first);
    return data[first][static_cast<std::size_t>(channel)] * (1.0 - fraction) +
           data[second][static_cast<std::size_t>(channel)] * fraction;
}

void StereoBuffer::advance() noexcept {
    if (++position == data.size()) position = 0;
}

void Comb::clear() noexcept {
    std::fill(data.begin(), data.end(), 0.0);
    position = 0;
    low = 0.0;
}

double Comb::run(double input, double feedback, double damping) noexcept {
    const double delayed = data[position];
    low = delayed * (1.0 - damping) + low * damping;
    data[position] = input + low * feedback;
    if (++position == data.size()) position = 0;
    return delayed;
}

void Allpass::clear() noexcept {
    std::fill(data.begin(), data.end(), 0.0);
    position = 0;
}

double Allpass::run(double input) noexcept {
    const double delayed = data[position];
    const double result = delayed - input;
    data[position] = input + delayed * 0.5;
    if (++position == data.size()) position = 0;
    return result;
}

}

void Equalizer::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    reset();
}

void Equalizer::configure(int samples) noexcept {
    filters_[0].set(detail::Shape::LowShelf, sampleRate_, bound(params.lowShelf.frequency, 20.0, 20000.0, 120.0), params.lowShelf.gainDb, params.lowShelf.q, samples);
    constexpr std::array<double, 3> defaultFrequencies{{400.0, 1500.0, 5000.0}};
    for (std::size_t i = 0; i < 3; ++i) {
        const auto& band = params.peaks[i];
        filters_[i + 1].set(detail::Shape::Peak, sampleRate_, bound(band.frequency, 20.0, 20000.0, defaultFrequencies[i]),
                            band.gainDb, bound(band.q, 0.1, 10.0, 1.0), samples);
    }
    filters_[4].set(detail::Shape::HighShelf, sampleRate_, bound(params.highShelf.frequency, 20.0, 20000.0, 10000.0), params.highShelf.gainDb, params.highShelf.q, samples);
}

void Equalizer::reset() noexcept {
    for (auto& filter : filters_) filter.clear();
    configure(0);
}

void Equalizer::process(float* data, int frames) noexcept {
    if (!data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& filter : filters_) block = std::min(block, filter.blockLimit(block));
        bool ramping = false;
        for (auto& filter : filters_) {
            filter.beginBlock(block);
            ramping = ramping || filter.ramping();
        }
        for (int i = 0; i < block; ++i) {
            if (ramping) for (auto& filter : filters_) filter.sample(i);
            for (int channel = 0; channel < 2; ++channel) {
                const int index = 2 * (offset + i) + channel;
                double value = data[index];
                for (auto& filter : filters_) value = filter.run(value, channel);
                data[index] = output(value);
            }
        }
        for (auto& filter : filters_) filter.advanceBlock(block);
        offset += block;
    }
}

void Filters::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    reset();
}

void Filters::configure(int samples) noexcept {
    const double resonance = bound(params.resonance, 0.1, 10.0, 0.70710678);
    const bool flat = params.flat && params.slope >= 24;
    const std::array<double, 2> q{{flat ? 0.54119610 : resonance, flat ? resonance * 1.84775907 : resonance}};
    const double lowHz = bound(params.lowPassHz, 20.0, 20000.0, 18000.0), highHz = bound(params.highPassHz, 20.0, 20000.0, 20.0);
    for (std::size_t i = 0; i < 2; ++i) {
        low_[i].set(detail::Shape::LowPass, sampleRate_, lowHz, 0.0, q[i], samples);
        high_[i].set(detail::Shape::HighPass, sampleRate_, highHz, 0.0, q[i], samples);
    }
    lowMix_.set(params.lowPass ? 1.0 : 0.0, samples);
    highMix_.set(params.highPass ? 1.0 : 0.0, samples);
    secondMix_.set(params.slope >= 24 ? 1.0 : 0.0, samples);
}

void Filters::reset() noexcept {
    for (auto& filter : low_) filter.clear();
    for (auto& filter : high_) filter.clear();
    configure(0);
}

void Filters::process(float* data, int frames) noexcept {
    if (!data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& filter : low_) block = std::min(block, filter.blockLimit(block));
        for (auto& filter : high_) block = std::min(block, filter.blockLimit(block));
        block = std::min(block, lowMix_.blockLimit(block));
        block = std::min(block, highMix_.blockLimit(block));
        block = std::min(block, secondMix_.blockLimit(block));
        bool ramping = false;
        for (auto& filter : low_) {
            filter.beginBlock(block);
            ramping = ramping || filter.ramping();
        }
        for (auto& filter : high_) {
            filter.beginBlock(block);
            ramping = ramping || filter.ramping();
        }
        const auto lowView = lowMix_.view(), highView = highMix_.view(), secondView = secondMix_.view();
        for (int i = 0; i < block; ++i) {
            if (ramping) {
                for (auto& filter : low_) filter.sample(i);
                for (auto& filter : high_) filter.sample(i);
            }
            const double lowMix = lowView.at(i);
            const double highMix = highView.at(i);
            const double second = secondView.at(i);
            for (int channel = 0; channel < 2; ++channel) {
                const int index = 2 * (offset + i) + channel;
                double value = data[index];
                const double high1 = high_[0].run(value, channel);
                const double high2 = high_[1].run(high1, channel);
                value += highMix * (high1 + second * (high2 - high1) - value);
                const double low1 = low_[0].run(value, channel);
                const double low2 = low_[1].run(low1, channel);
                value += lowMix * (low1 + second * (low2 - low1) - value);
                data[index] = output(value);
            }
        }
        for (auto& filter : low_) filter.advanceBlock(block);
        for (auto& filter : high_) filter.advanceBlock(block);
        lowMix_.advance(block);
        highMix_.advance(block);
        secondMix_.advance(block);
        offset += block;
    }
}

void Reverb::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    constexpr std::array<int, 8> combLengths{{1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617}};
    constexpr std::array<int, 4> allpassLengths{{556, 441, 341, 225}};
    for (std::size_t channel = 0; channel < 2; ++channel) {
        for (std::size_t i = 0; i < combLengths.size(); ++i)
            combs_[channel][i].data.assign(static_cast<std::size_t>(std::round((combLengths[i] + 23.0 * channel) * sampleRate_ / 44100.0)), 0.0);
        for (std::size_t i = 0; i < allpassLengths.size(); ++i)
            allpasses_[channel][i].data.assign(static_cast<std::size_t>(std::round((allpassLengths[i] + 23.0 * channel) * sampleRate_ / 44100.0)), 0.0);
    }
    preDelay_.prepare(static_cast<std::size_t>(std::ceil(sampleRate_ * 0.2)) + 2);
    prepared_ = true;
    reset();
}

void Reverb::configure(int samples) noexcept {
    controls_[0].set(0.7 + 0.28 * bound(params.roomSize, 0.0, 1.0, 0.5), samples);
    controls_[1].set(0.4 * bound(params.damping, 0.0, 1.0, 0.5), samples);
    controls_[2].set(bound(params.wet, 0.0, 1.0, 0.3), samples);
    controls_[3].set(bound(params.dry, 0.0, 1.0, 1.0), samples);
    controls_[4].set(bound(params.width, 0.0, 1.0, 1.0), samples);
    controls_[5].set(bound(params.preDelayMs, 0.0, 200.0, 0.0) * sampleRate_ * 0.001, samples);
}

void Reverb::reset() noexcept {
    for (auto& channel : combs_) for (auto& comb : channel) comb.clear();
    for (auto& channel : allpasses_) for (auto& allpass : channel) allpass.clear();
    preDelay_.clear();
    configure(0);
}

void Reverb::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        std::array<detail::Ramp::View, 6> view{};
        for (std::size_t i = 0; i < controls_.size(); ++i) view[i] = controls_[i].view();
        for (int i = 0; i < block; ++i) {
            const double feedback = view[0].at(i);
            const double damping = view[1].at(i);
            const double dry = view[3].at(i);
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            preDelay_.write((left + right) * 0.015, 0.0);
            const double input = preDelay_.read(view[5].at(i), 0);
            preDelay_.advance();
            std::array<double, 2> wet{};
            for (std::size_t channel = 0; channel < 2; ++channel) {
                for (auto& comb : combs_[channel]) wet[channel] += comb.run(input, feedback, damping);
                for (auto& allpass : allpasses_[channel]) wet[channel] = allpass.run(wet[channel]);
            }
            const double wetGain = view[2].at(i);
            const double width = view[4].at(i);
            const double same = wetGain * (0.5 + 0.5 * width);
            const double cross = wetGain * (0.5 - 0.5 * width);
            data[index] = output(left * dry + same * wet[0] + cross * wet[1]);
            data[index + 1] = output(right * dry + same * wet[1] + cross * wet[0]);
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

void Delay::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    buffer_.prepare(static_cast<std::size_t>(std::ceil(sampleRate_ * 2.0)) + 2);
    prepared_ = true;
    reset();
}

void Delay::configure(int samples) noexcept {
    controls_[0].set(bound(params.timeMs, 1.0, 2000.0, 250.0) * sampleRate_ * 0.001, samples);
    controls_[1].set(bound(params.feedback, 0.0, 0.95, 0.35), samples);
    controls_[2].set(bound(params.mix, 0.0, 1.0, 0.3), samples);
    controls_[3].set(params.pingPong ? 1.0 : 0.0, samples);
    const double cutoff = bound(params.lowCutHz, 0.0, 2000.0, 80.0);
    controls_[5].set(cutoff > 0.0 ? 1.0 : 0.0, samples);
    if (cutoff != cutoffKey_ || samples == 0) {
        cutoffKey_ = cutoff;
        controls_[4].set(1.0 - std::exp(-2.0 * pi * cutoff / sampleRate_), samples);
    }
}

void Delay::reset() noexcept {
    buffer_.clear();
    low_ = {};
    configure(0);
}

void Delay::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        std::array<detail::Ramp::View, 6> view{};
        for (std::size_t i = 0; i < controls_.size(); ++i) view[i] = controls_[i].view();
        for (int i = 0; i < block; ++i) {
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            const double delay = view[0].at(i);
            const double delayedL = buffer_.read(delay, 0);
            const double delayedR = buffer_.read(delay, 1);
            const double cutoff = view[4].at(i);
            low_[0] += cutoff * (delayedL - low_[0]);
            low_[1] += cutoff * (delayedR - low_[1]);
            const double lowCut = view[5].at(i);
            const double feedbackL = delayedL - lowCut * low_[0], feedbackR = delayedR - lowCut * low_[1];
            const double ping = view[3].at(i), feedback = view[1].at(i), mix = view[2].at(i);
            buffer_.write(left + ping * ((left + right) * 0.5 - left) + feedback * (feedbackL + ping * (feedbackR - feedbackL)),
                          right * (1.0 - ping) + feedback * (feedbackR + ping * (feedbackL - feedbackR)));
            buffer_.advance();
            data[index] = output(left + mix * (delayedL - left));
            data[index + 1] = output(right + mix * (delayedR - right));
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

void Compressor::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    reset();
}

void Compressor::configure(int samples) noexcept {
    controls_[0].set(bound(params.thresholdDb, -80.0, 0.0, -18.0), samples);
    controls_[1].set(bound(params.ratio, 1.0, 20.0, 4.0), samples);
    timeControl(controls_[2], timeKeys_[0], bound(params.attackMs, 0.1, 200.0, 10.0), sampleRate_, samples);
    timeControl(controls_[3], timeKeys_[1], bound(params.releaseMs, 5.0, 2000.0, 100.0), sampleRate_, samples);
    controls_[4].set(bound(params.kneeDb, 0.0, 24.0, 6.0), samples);
    controls_[5].set(bound(params.makeupDb, -24.0, 24.0, 0.0), samples);
}

void Compressor::reset() noexcept {
    envelope_ = 0.0;
    configure(0);
}

void Compressor::process(float* data, int frames) noexcept {
    if (!data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        std::array<detail::Ramp::View, 6> view{};
        for (std::size_t i = 0; i < controls_.size(); ++i) view[i] = controls_[i].view();
        for (int i = 0; i < block; ++i) {
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            const double peak = std::max(std::abs(left), std::abs(right));
            const double pole = peak > envelope_ ? view[2].at(i) : view[3].at(i);
            envelope_ = peak + pole * (envelope_ - peak);
            const double level = 20.0 * std::log10(std::max(envelope_, 1.0e-20));
            const double over = level - view[0].at(i), knee = view[4].at(i);
            const double slope = 1.0 / view[1].at(i) - 1.0;
            double reduction = 0.0;
            if (over >= knee * 0.5) reduction = slope * over;
            else if (knee > 0.0 && over > -knee * 0.5) reduction = slope * (over + knee * 0.5) * (over + knee * 0.5) / (2.0 * knee);
            const double gain = dbGain(reduction + view[5].at(i));
            data[index] = output(left * gain);
            data[index + 1] = output(right * gain);
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

void NoiseGate::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    reset();
}

void NoiseGate::configure(int samples) noexcept {
    controls_[0].set(dbGain(bound(params.thresholdDb, -100.0, 0.0, -50.0)), samples);
    timeControl(controls_[1], timeKeys_[0], bound(params.attackMs, 0.1, 200.0, 5.0), sampleRate_, samples);
    controls_[2].set(bound(params.holdMs, 0.0, 1000.0, 50.0) * sampleRate_ * 0.001, samples);
    timeControl(controls_[3], timeKeys_[1], bound(params.releaseMs, 5.0, 2000.0, 100.0), sampleRate_, samples);
    controls_[4].set(dbGain(-bound(params.rangeDb, 0.0, 100.0, 80.0)), samples);
}

void NoiseGate::reset() noexcept {
    holdRemaining_ = 0;
    configure(0);
    gain_ = controls_[4].value;
}

void NoiseGate::process(float* data, int frames) noexcept {
    if (!data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        std::array<detail::Ramp::View, 5> view{};
        for (std::size_t i = 0; i < controls_.size(); ++i) view[i] = controls_[i].view();
        for (int i = 0; i < block; ++i) {
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            const bool above = std::max(std::abs(left), std::abs(right)) >= view[0].at(i);
            if (above) holdRemaining_ = static_cast<int>(std::ceil(view[2].at(i)));
            const bool open = above || holdRemaining_ > 0;
            if (!above && holdRemaining_ > 0) --holdRemaining_;
            const double target = open ? 1.0 : view[4].at(i);
            const double pole = open ? view[1].at(i) : view[3].at(i);
            gain_ = target + pole * (gain_ - target);
            data[index] = output(left * gain_);
            data[index + 1] = output(right * gain_);
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

void PitchShifter::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    grain_ = std::max(64, 2 * static_cast<int>(std::round(sampleRate_ * 0.0175)));
    search_ = std::max(8, static_cast<int>(std::round(sampleRate_ * 0.006)));
    window_ = std::max(16, static_cast<int>(std::round(sampleRate_ * 0.008)));
    std::size_t size = 1;
    while (size < static_cast<std::size_t>(grain_ + 2 * search_ + window_ + 32)) size <<= 1;
    mask_ = size - 1;
    ring_.assign(size, {});
    mono_.assign(size, 0.0f);
    shape_.resize(static_cast<std::size_t>(grain_));
    for (int i = 0; i < grain_; ++i) shape_[static_cast<std::size_t>(i)] = static_cast<float>(0.5 - 0.5 * std::cos(2.0 * pi * i / grain_));
    prepared_ = true;
    reset();
}

void PitchShifter::configure(int samples) noexcept {
    ratio_.set(std::exp2(bound(params.semitones, -12.0, 12.0, 0.0) / 12.0), samples);
}

void PitchShifter::reset() noexcept {
    std::fill(ring_.begin(), ring_.end(), std::array<float, 2>{});
    std::fill(mono_.begin(), mono_.end(), 0.0f);
    written_ = 0;
    heads_[0] = {0.0, 0};
    heads_[1] = {-1.0e9, grain_ / 2};
    configure(0);
}

double PitchShifter::read(double position, std::size_t channel) const noexcept {
    const auto base = static_cast<std::int64_t>(std::floor(position));
    const double t = position - static_cast<double>(base);
    const auto at = [&](std::int64_t index) { return static_cast<double>(ring_[static_cast<std::size_t>(index) & mask_][channel]); };
    const double y0 = at(base - 1), y1 = at(base), y2 = at(base + 1), y3 = at(base + 2);
    return y1 + 0.5 * t * (y2 - y0 + t * (2.0 * y0 - 5.0 * y1 + 4.0 * y2 - y3 + t * (3.0 * (y1 - y2) + y3 - y0)));
}

void PitchShifter::restart(Head& head, const Head& other, double ratio) noexcept {
    constexpr int guard = 4;
    const std::int64_t nominal = written_ - guard - search_ - static_cast<std::int64_t>(std::ceil(std::max(0.0, ratio - 1.0) * grain_));
    const std::int64_t end = static_cast<std::int64_t>(std::floor(other.position));
    const auto score = [&](int shift, int stride) {
        double cross = 0.0, power = 0.0;
        const std::int64_t a = end - window_, b = nominal + shift - window_;
        for (int j = 0; j < window_; j += stride) {
            const double x = mono_[static_cast<std::size_t>(a + j) & mask_], y = mono_[static_cast<std::size_t>(b + j) & mask_];
            cross += x * y;
            power += y * y;
        }
        return cross / std::sqrt(power + 1.0e-9);
    };
    int best = 0;
    double top = score(0, 2);
    for (int shift = -search_; shift <= search_; shift += 4) {
        const double value = score(shift, 2);
        if (value > top + 1.0e-12) { top = value; best = shift; }
    }
    const int centre = best;
    top = score(centre, 1);
    for (int shift = centre - 3; shift <= centre + 3; ++shift) {
        if (shift == centre || shift < -search_ || shift > search_) continue;
        const double value = score(shift, 1);
        if (value > top + 1.0e-12) { top = value; best = shift; }
    }
    head.position = static_cast<double>(nominal + best);
}

void PitchShifter::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    const double lowest = 4.0 - static_cast<double>(mask_);
    for (int offset = 0; offset < frames;) {
        const int block = std::min({subBlockSize, frames - offset, ratio_.blockLimit(subBlockSize)});
        const auto ratioView = ratio_.view();
        for (int i = 0; i < block; ++i) {
            const double ratio = ratioView.at(i);
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            const std::size_t slot = static_cast<std::size_t>(written_) & mask_;
            ring_[slot] = {{static_cast<float>(left), static_cast<float>(right)}};
            mono_[slot] = static_cast<float>(0.5 * (left + right));
            ++written_;
            const double newest = static_cast<double>(written_) - 3.0;
            double sum[2] = {0.0, 0.0};
            for (std::size_t headIndex = 0; headIndex < 2; ++headIndex) {
                Head& head = heads_[headIndex];
                if (head.phase == 0) restart(head, heads_[1 - headIndex], ratio);
                head.position = std::clamp(head.position, static_cast<double>(written_) + lowest, newest);
                const double weight = shape_[static_cast<std::size_t>(head.phase)];
                sum[0] += weight * read(head.position, 0);
                sum[1] += weight * read(head.position, 1);
                head.position += ratio;
                if (++head.phase == grain_) head.phase = 0;
            }
            data[index] = output(sum[0]);
            data[index + 1] = output(sum[1]);
        }
        ratio_.advance(block);
        offset += block;
    }
}

void Vibrato::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    buffer_.prepare(static_cast<std::size_t>(std::ceil(sampleRate_ * 0.1)) + 4);
    prepared_ = true;
    reset();
}

void Vibrato::configure(int samples) noexcept {
    const double hz = bound(params.rateHz, 0.5, 12.0, 5.0);
    const double semitones = 2.0 * bound(params.depth, 0.0, 1.0, 0.3);
    const double step = 2.0 * pi * hz / sampleRate_;
    controls_[0].set(step, samples);
    controls_[1].set((std::pow(2.0, semitones / 12.0) - 1.0) / step, samples);
}

void Vibrato::reset() noexcept {
    buffer_.clear();
    phase_ = 0.0;
    configure(0);
}

void Vibrato::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        const auto rateView = controls_[0].view(), depthView = controls_[1].view();
        for (int i = 0; i < block; ++i) {
            const int index = 2 * (offset + i);
            const double delay = 1.0 + depthView.at(i) * (1.0 - std::cos(phase_));
            const double left = buffer_.read(delay, 0), right = buffer_.read(delay, 1);
            buffer_.write(data[index], data[index + 1]);
            buffer_.advance();
            phase_ += rateView.at(i);
            if (phase_ >= 2.0 * pi) phase_ -= 2.0 * pi;
            data[index] = output(left);
            data[index + 1] = output(right);
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

void RingModulator::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    prepared_ = true;
    reset();
}

void RingModulator::configure(int samples) noexcept {
    step_.set(2.0 * pi * bound(params.frequencyHz, 5.0, 5000.0, 100.0) / sampleRate_, samples);
}

void RingModulator::reset() noexcept {
    phase_ = 0.0;
    configure(0);
}

void RingModulator::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        const int block = std::min({subBlockSize, frames - offset, step_.blockLimit(subBlockSize)});
        const auto stepView = step_.view();
        for (int i = 0; i < block; ++i) {
            const double carrier = std::sin(phase_);
            phase_ += stepView.at(i);
            if (phase_ >= 2.0 * pi) phase_ -= 2.0 * pi;
            const int index = 2 * (offset + i);
            data[index] = output(data[index] * carrier);
            data[index + 1] = output(data[index + 1] * carrier);
        }
        step_.advance(block);
        offset += block;
    }
}

void Limiter::prepare(double sampleRate, int) {
    sampleRate_ = rate(sampleRate);
    rampSamples_ = rampLength(sampleRate_);
    buffer_.prepare(static_cast<std::size_t>(std::ceil(sampleRate_ * 0.005)) + 3);
    gains_.assign(static_cast<std::size_t>(std::ceil(sampleRate_ * 0.005)) + 3, 1.0);
    prepared_ = true;
    reset();
}

int Limiter::latencyFrames() const noexcept {
    return static_cast<int>(std::round(bound(params.lookaheadMs, 1.0, 5.0, 3.0) * sampleRate_ * 0.001));
}

void Limiter::configure(int samples) noexcept {
    controls_[0].set(latencyFrames(), samples);
    controls_[1].set(dbGain(bound(params.ceilingDb, -24.0, 0.0, -1.0)), samples);
    timeControl(controls_[2], releaseKey_, bound(params.releaseMs, 5.0, 2000.0, 100.0), sampleRate_, samples);
}

void Limiter::reset() noexcept {
    buffer_.clear();
    history_ = {};
    gain_ = 1.0;
    holdRemaining_ = 0;
    std::fill(gains_.begin(), gains_.end(), 1.0);
    gainPosition_ = 0;
    configure(0);
    boxWidth_ = static_cast<int>(controls_[0].value) + 1;
    gainSum_ = boxWidth_;
    sinceExact_ = 0;
}

void Limiter::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    [[maybe_unused]] ScopedFlushDenormals flush;
    if (!sanitizeBlock(data, frames)) reset();
    configure(rampSamples_);
    for (int offset = 0; offset < frames;) {
        int block = std::min(subBlockSize, frames - offset);
        for (auto& control : controls_) block = std::min(block, control.blockLimit(block));
        const std::array<detail::Ramp::View, 3> view{{controls_[0].view(), controls_[1].view(), controls_[2].view()}};
        for (int i = 0; i < block; ++i) {
            const int index = 2 * (offset + i);
            const double left = data[index], right = data[index + 1];
            const double latency = view[0].at(i);
            double peak = std::max(std::abs(left), std::abs(right));
            for (int channel = 0; channel < 2; ++channel) {
                auto& h = history_[static_cast<std::size_t>(channel)];
                h[0] = h[1]; h[1] = h[2]; h[2] = h[3]; h[3] = channel == 0 ? left : right;
                for (int phase = 1; phase < 4; ++phase) {
                    const double t = phase * 0.25;
                    const double interpolated = h[1] + 0.5 * t * (h[2] - h[0] + t * (2.0 * h[0] - 5.0 * h[1] + 4.0 * h[2] - h[3] + t * (3.0 * (h[1] - h[2]) + h[3] - h[0])));
                    peak = std::max(peak, std::abs(interpolated));
                }
            }
            const double ceiling = view[1].at(i);
            const double desired = peak > ceiling ? ceiling / peak : 1.0;
            if (desired <= gain_) {
                gain_ = desired;
                holdRemaining_ = static_cast<int>(std::ceil(sampleRate_ * 0.005)) + 3;
            } else if (holdRemaining_ > 0) {
                --holdRemaining_;
            } else {
                gain_ = desired + view[2].at(i) * (gain_ - desired);
            }
            const std::size_t size = gains_.size();
            gains_[gainPosition_] = gain_;
            const int width = std::min(static_cast<int>(latency), static_cast<int>(size) - 2) + 1;
            if (width != boxWidth_ || ++sinceExact_ >= width) {
                boxWidth_ = width;
                sinceExact_ = 0;
                gainSum_ = 0.0;
                for (int j = 0; j < width; ++j) gainSum_ += gains_[(gainPosition_ + size - static_cast<std::size_t>(j)) % size];
            } else {
                gainSum_ += gain_ - gains_[(gainPosition_ + size - static_cast<std::size_t>(width)) % size];
            }
            if (++gainPosition_ == size) gainPosition_ = 0;
            const double smoothed = std::min(1.0, gainSum_ / width);
            buffer_.write(left, right);
            const double delayedL = buffer_.read(latency, 0);
            const double delayedR = buffer_.read(latency, 1);
            buffer_.advance();
            const double safeCeiling = std::nextafter(static_cast<float>(ceiling), 0.0f);
            data[index] = output(std::clamp(delayedL * smoothed, -safeCeiling, safeCeiling));
            data[index + 1] = output(std::clamp(delayedR * smoothed, -safeCeiling, safeCeiling));
        }
        for (auto& control : controls_) control.advance(block);
        offset += block;
    }
}

Chain::Slot* Chain::at(std::size_t index) noexcept {
    return index < count_ ? &slots_[index] : nullptr;
}

std::size_t Chain::size() const noexcept {
    return count_;
}

void Chain::clear() noexcept {
    count_ = 0;
    prepared_ = false;
}

void Chain::prepare(double sampleRate, int maxBlock) {
    const double sampleRateValue = rate(sampleRate);
    rampSamples_ = rampLength(sampleRateValue);
    maxBlock_ = std::clamp(maxBlock, 1, 4096);
    dry_.assign(static_cast<std::size_t>(2 * maxBlock_), 0.0f);
    for (std::size_t i = 0; i < count_; ++i) slots_[i].prepareEffect(slots_[i].effect, sampleRateValue, maxBlock_);
    prepared_ = true;
    reset();
}

void Chain::reset() noexcept {
    for (std::size_t i = 0; i < count_; ++i) {
        auto& slot = slots_[i];
        slot.resetEffect(slot.effect);
        slot.amount.reset(slot.bypass ? 0.0 : bound(slot.mix, 0.0, 1.0, 1.0));
    }
}

void Chain::process(float* data, int frames) noexcept {
    if (!prepared_ || !data || frames <= 0) return;
    for (std::size_t i = 0; i < count_; ++i) {
        auto& slot = slots_[i];
        slot.amount.set(slot.bypass ? 0.0 : bound(slot.mix, 0.0, 1.0, 1.0), rampSamples_);
        for (int offset = 0; offset < frames;) {
            const int block = std::min(maxBlock_, frames - offset);
            const int length = slot.amount.blockLimit(block);
            float* current = data + 2 * offset;
            std::copy_n(current, 2 * length, dry_.data());
            slot.processEffect(slot.effect, current, length);
            const auto amountView = slot.amount.view();
            for (int frame = 0; frame < length; ++frame) {
                const double amount = amountView.at(frame);
                for (int channel = 0; channel < 2; ++channel) {
                    const int index = 2 * frame + channel;
                    current[index] = output(dry_[static_cast<std::size_t>(index)] + amount * (static_cast<double>(current[index]) - dry_[static_cast<std::size_t>(index)]));
                }
            }
            slot.amount.advance(length);
            offset += length;
        }
    }
}

}

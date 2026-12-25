#include "audiospectrum.h"

#include "scene.h"
#include "include/core/SkCanvas.h"
#include "include/core/SkPaint.h"
#include "include/core/SkPathBuilder.h"
#include "include/core/SkRRect.h"
#include "include/effects/SkGradient.h"
#include "include/effects/SkImageFilters.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <mutex>
#include <optional>
#include <unordered_map>

namespace am::audiospectrum {
namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kTau = 6.28318530717958647692f;

struct PcmAsset {
    int sampleRate = 44100;
    std::shared_ptr<const std::vector<float>> mono;
};

std::mutex& PcmLock() {
    static std::mutex lock;
    return lock;
}

std::unordered_map<std::string, PcmAsset>& PcmStore() {
    static std::unordered_map<std::string, PcmAsset> store;
    return store;
}

std::optional<PcmAsset> GetPcm(const std::string& uri) {
    if (uri.empty()) return std::nullopt;
    std::lock_guard<std::mutex> guard(PcmLock());
    auto it = PcmStore().find(uri);
    if (it == PcmStore().end() || !it->second.mono || it->second.mono->empty() || it->second.sampleRate <= 0) {
        return std::nullopt;
    }
    return it->second;
}

float ReadFloat(const LayerEffect& e, const char* name, float t, float fallback, int component = 0) {
    const Property* p = e.prop(name);
    if (!p) return fallback;
    const float v = p->anim.get(component, t, fallback);
    return std::isfinite(v) ? v : fallback;
}

SkColor4f ReadColor(const LayerEffect& e, const char* name, float t, SkColor4f fallback) {
    const Property* p = e.prop(name);
    if (!p || p->anim.empty()) return fallback;
    return {
        std::clamp(p->anim.get(1, t, fallback.fR), 0.0f, 1.0f),
        std::clamp(p->anim.get(2, t, fallback.fG), 0.0f, 1.0f),
        std::clamp(p->anim.get(3, t, fallback.fB), 0.0f, 1.0f),
        std::clamp(p->anim.get(0, t, fallback.fA), 0.0f, 1.0f),
    };
}

const std::array<float, kFftSize>& HannWindow() {
    static const std::array<float, kFftSize> win = [] {
        std::array<float, kFftSize> w{};
        for (int k = 0; k < kFftSize; k++) {
            w[(size_t)k] = 0.5f - 0.5f * std::cos(kTau * (float)k / (float)(kFftSize - 1));
        }
        return w;
    }();
    return win;
}

void ComputeSingleFftBands(const std::vector<float>& mono, int sampleRate, double mediaTimeSec,
                           float speed, float gain, int bandCount, float* outBands) {
    bandCount = std::clamp(bandCount, 1, kMaxBands);
    std::fill(outBands, outBands + bandCount, 0.0f);
    if (mono.empty() || sampleRate <= 0 || gain <= 0.0f || mediaTimeSec < 0.0) return;

    const double len = (double)mono.size();
    const double center = mediaTimeSec * (double)sampleRate;
    const int half = kFftSize / 2;
    const float sp = std::isfinite(speed) && std::fabs(speed) > 0.01f ? speed : 1.0f;
    const auto& win = HannWindow();

    std::array<float, kFftSize> re{};
    std::array<float, kFftSize> im{};
    bool anyNonZero = false;
    for (int k = 0; k < kFftSize; k++) {
        const double pos = center + (double)(k - half) * (double)sp;
        const int64_t i0 = (int64_t)std::floor(pos);
        float s = 0.0f;
        if (pos >= 0.0 && pos < len && i0 >= 0 && (size_t)i0 < mono.size()) {
            const float frac = (float)(pos - (double)i0);
            const float a = mono[(size_t)i0];
            const float b = (size_t)(i0 + 1) < mono.size() ? mono[(size_t)(i0 + 1)] : 0.0f;
            s = a * (1.0f - frac) + b * frac;
        }
        const float ws = s * win[(size_t)k];
        re[(size_t)k] = ws;
        if (ws != 0.0f) anyNonZero = true;
    }
    if (!anyNonZero) return;

    for (int k = 1, j = 0; k < kFftSize; k++) {
        int bit = kFftSize >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (k < j) std::swap(re[(size_t)k], re[(size_t)j]);
    }

    for (int size = 2; size <= kFftSize; size <<= 1) {
        const float angle = -kTau / (float)size;
        const float wr = std::cos(angle);
        const float wi = std::sin(angle);
        const int halfSize = size >> 1;
        for (int start = 0; start < kFftSize; start += size) {
            float xr = 1.0f, xi = 0.0f;
            for (int k = 0; k < halfSize; k++) {
                const int a = start + k;
                const int b = a + halfSize;
                const float tr = xr * re[(size_t)b] - xi * im[(size_t)b];
                const float ti = xr * im[(size_t)b] + xi * re[(size_t)b];
                re[(size_t)b] = re[(size_t)a] - tr;
                im[(size_t)b] = im[(size_t)a] - ti;
                re[(size_t)a] += tr;
                im[(size_t)a] += ti;
                const float nextXr = xr * wr - xi * wi;
                xi = xr * wi + xi * wr;
                xr = nextXr;
            }
        }
    }

    const int binCount = kFftSize / 2;
    std::array<float, kFftSize / 2> bins{};
    const float normal = 4.0f / (float)(kFftSize - 1);
    for (int k = 1; k < binCount; k++) {
        bins[(size_t)k] = std::hypot(re[(size_t)k], im[(size_t)k]) * normal;
    }

    const float nyquist = (float)sampleRate * 0.5f;
    const float high = std::min(16000.0f, nyquist * 0.98f);
    const float low = std::min(30.0f, high * 0.5f);
    const float ratio = high / std::max(low, 1.0f);
    const float binHz = (float)sampleRate / (float)kFftSize;
    const float vol = std::clamp(gain, 0.0f, 5.0f);

    for (int k = 0; k < bandCount; k++) {
        const float fA = low * std::pow(ratio, (float)k / (float)bandCount);
        const float fB = low * std::pow(ratio, (float)(k + 1) / (float)bandCount);
        const int lo = std::max(1, (int)std::floor(fA / binHz));
        const int hi = std::max(lo, std::min(binCount - 1, (int)std::ceil(fB / binHz)));
        float peak = 0.0f;
        for (int n = lo; n <= hi; n++) peak = std::max(peak, bins[(size_t)n]);
        outBands[k] = std::min(1.0f, std::sqrt(std::max(0.0f, peak * vol)));
    }
}

SkColor4f ShiftHue(SkColor4f c, float degrees) {
    if (std::fabs(degrees) < 0.01f) return c;
    const float r = c.fR, g = c.fG, b = c.fB;
    const float mx = std::max({r, g, b}), mn = std::min({r, g, b});
    const float l = 0.5f * (mx + mn);
    const float d = mx - mn;
    if (d < 1e-5f) return c;
    const float s = l > 0.5f ? d / (2.0f - mx - mn) : d / (mx + mn);
    float h = 0.0f;
    if (mx == r) h = (g - b) / d + (g < b ? 6.0f : 0.0f);
    else if (mx == g) h = (b - r) / d + 2.0f;
    else h = (r - g) / d + 4.0f;
    h = h / 6.0f + degrees / 360.0f;
    h -= std::floor(h);

    auto hue2rgb = [&](float p, float q, float t) {
        if (t < 0.0f) t += 1.0f;
        if (t > 1.0f) t -= 1.0f;
        if (t < 1.0f / 6.0f) return p + (q - p) * 6.0f * t;
        if (t < 0.5f) return q;
        if (t < 2.0f / 3.0f) return p + (q - p) * (2.0f / 3.0f - t) * 6.0f;
        return p;
    };
    const float q = l < 0.5f ? l * (1.0f + s) : l + s - l * s;
    const float p = 2.0f * l - q;
    return {hue2rgb(p, q, h + 1.0f / 3.0f), hue2rgb(p, q, h), hue2rgb(p, q, h - 1.0f / 3.0f), c.fA};
}

SkColor4f MixColor(SkColor4f inside, SkColor4f outside, float ratio, float hueInterpDeg, float alphaMul) {
    const float u = std::clamp(ratio, 0.0f, 1.0f);
    SkColor4f c{
        inside.fR + (outside.fR - inside.fR) * u,
        inside.fG + (outside.fG - inside.fG) * u,
        inside.fB + (outside.fB - inside.fB) * u,
        (inside.fA + (outside.fA - inside.fA) * u) * alphaMul,
    };
    return ShiftHue(c, hueInterpDeg * u);
}

struct ChosenSource {
    PcmAsset pcm;
    AudioTrack track;
    bool found = false;
};

ChosenSource SelectSource(const Scene* scene, const Layer& layer, int sourceMode, double timeMs) {
    ChosenSource out;
    if (!scene) return out;

    const auto findLoaded = [&](const AudioTrack& t) -> bool {
        auto asset = GetPcm(t.uri);
        if (!asset) return false;
        out.pcm = *asset;
        out.track = t;
        out.found = true;
        return true;
    };

    if (sourceMode == 1) {
        for (const AudioTrack& t : scene->audioTracks) {
            if (t.layerId == layer.id && findLoaded(t)) return out;
        }
        if (!layer.mediaUri.empty()) {
            AudioTrack selfTrack;
            selfTrack.layerId = layer.id;
            selfTrack.uri = layer.mediaUri;
            selfTrack.startTime = layer.startTime;
            selfTrack.endTime = layer.endTime;
            selfTrack.hidden = layer.hidden;
            findLoaded(selfTrack);
        }
        return out;
    }

    if (sourceMode == 0 && !layer.mediaUri.empty()) {
        for (const AudioTrack& t : scene->audioTracks) {
            if (t.layerId == layer.id && !t.hidden && timeMs >= t.startTime && timeMs < t.endTime && findLoaded(t)) {
                return out;
            }
        }
    }

    std::vector<const AudioTrack*> candidates;
    candidates.reserve(scene->audioTracks.size());
    for (const AudioTrack& t : scene->audioTracks) {
        if (!t.hidden) candidates.push_back(&t);
    }
    std::stable_sort(candidates.begin(), candidates.end(), [](const AudioTrack* a, const AudioTrack* b) {
        if (a->isVideo != b->isVideo) return !a->isVideo;
        return a->startTime < b->startTime;
    });

    for (const AudioTrack* t : candidates) {
        if (timeMs >= t->startTime && timeMs < t->endTime && findLoaded(*t)) return out;
    }
    for (const AudioTrack* t : candidates) {
        if (findLoaded(*t)) return out;
    }
    return out;
}

}

void SetPcm(const std::string& uri, int sampleRate, std::shared_ptr<const std::vector<float>> mono) {
    if (uri.empty()) return;
    std::lock_guard<std::mutex> guard(PcmLock());
    if (!mono || mono->empty() || sampleRate <= 0) {
        PcmStore().erase(uri);
        return;
    }
    PcmStore()[uri] = {sampleRate, std::move(mono)};
}

void ClearPcm(const std::string& uri) {
    if (uri.empty()) return;
    std::lock_guard<std::mutex> guard(PcmLock());
    PcmStore().erase(uri);
}

bool HasPcm(const std::string& uri) {
    return GetPcm(uri).has_value();
}

void ComputeBands(const std::vector<float>& mono, int sampleRate, double mediaTimeSec,
                  float speed, float gain, int bandCount, float sensitivityPercent,
                  float smoothingPercent, float* outBands) {
    bandCount = std::clamp(bandCount, 1, kMaxBands);
    ComputeSingleFftBands(mono, sampleRate, mediaTimeSec, speed, gain, bandCount, outBands);

    const float smooth = std::clamp(smoothingPercent / 100.0f, 0.0f, 0.92f);
    if (smooth > 0.01f && !mono.empty() && sampleRate > 0) {
        std::array<float, kMaxBands> tap1{}, tap2{};
        const double stepSec = 0.018 * (double)std::max(0.1f, speed);
        ComputeSingleFftBands(mono, sampleRate, mediaTimeSec - stepSec, speed, gain, bandCount, tap1.data());
        ComputeSingleFftBands(mono, sampleRate, mediaTimeSec - stepSec * 2.0, speed, gain, bandCount, tap2.data());
        const float w0 = 1.0f;
        const float w1 = smooth;
        const float w2 = smooth * smooth;
        const float invW = 1.0f / (w0 + w1 + w2);
        for (int k = 0; k < bandCount; k++) {
            outBands[k] = (outBands[k] * w0 + tap1[(size_t)k] * w1 + tap2[(size_t)k] * w2) * invW;
        }
    }

    const float sens = std::max(0.0f, sensitivityPercent / 100.0f);
    for (int k = 0; k < bandCount; k++) {
        outBands[k] = std::clamp(outBands[k] * sens, 0.0f, 3.0f);
    }
}

bool Composite(const LayerEffect& e, float t) {
    return ReadFloat(e, "composite", t, 0.0f) >= 0.5f;
}

float Reach(const LayerEffect& e, float t) {
    const float maxHeight = std::max(0.0f, ReadFloat(e, "height", t, 200.0f));
    const float thickness = std::max(0.0f, ReadFloat(e, "thickness", t, 6.0f));
    const float softness = std::clamp(ReadFloat(e, "softness", t, 20.0f), 0.0f, 100.0f);
    const float sensitivity = std::clamp(ReadFloat(e, "sensitivity", t, 100.0f), 0.0f, 1000.0f);
    const float blurSigma = softness > 1.0f ? std::clamp(thickness * (softness / 100.0f) * 0.35f, 0.25f, 48.0f) : 0.0f;
    const float scale = std::clamp(sensitivity / 100.0f, 1.0f, 3.0f);
    return maxHeight * scale + thickness + blurSigma * 3.0f + 8.0f;
}

void Draw(SkCanvas* canvas, const Scene* scene, const Layer& layer, const LayerEffect& e,
          double timeMs, float t, const SkMatrix& m, const SkRect& box, float alpha) {
    if (!canvas || !(alpha > 0.001f)) return;

    const float compW = scene && scene->width > 0 ? (float)scene->width : 1080.0f;
    const float compH = scene && scene->height > 0 ? (float)scene->height : 1080.0f;
    const SkRect area = (!box.isEmpty() && box.isFinite()) ? box : SkRect::MakeWH(compW, compH);

    const int sourceMode = std::clamp((int)std::lround(ReadFloat(e, "source", t, 0.0f)), 0, 2);
    const int bands = std::clamp((int)std::lround(ReadFloat(e, "bands", t, 32.0f)), 1, kMaxBands);
    const float sensitivity = std::clamp(ReadFloat(e, "sensitivity", t, 100.0f), 0.0f, 1000.0f);
    const float smoothing = std::clamp(ReadFloat(e, "smoothing", t, 25.0f), 0.0f, 95.0f);

    const float startX = area.left() + ReadFloat(e, "startX", t, 0.1f) * area.width();
    const float startY = area.top() + ReadFloat(e, "startY", t, 0.5f) * area.height();
    const float endX = area.left() + ReadFloat(e, "endX", t, 0.9f) * area.width();
    const float endY = area.top() + ReadFloat(e, "endY", t, 0.5f) * area.height();

    const float maxHeight = std::max(0.0f, ReadFloat(e, "height", t, 200.0f));
    const float thickness = std::max(0.0f, ReadFloat(e, "thickness", t, 6.0f));
    const float softness = std::clamp(ReadFloat(e, "softness", t, 20.0f), 0.0f, 100.0f);

    const int display = std::clamp((int)std::lround(ReadFloat(e, "display", t, 0.0f)), 0, 2);
    const int side = std::clamp((int)std::lround(ReadFloat(e, "side", t, 0.0f)), 0, 2);
    const bool polar = ReadFloat(e, "polar", t, 0.0f) >= 0.5f;

    const SkColor4f insideColor = ReadColor(e, "insideColor", t, {0.1f, 0.9f, 1.0f, 1.0f});
    const SkColor4f outsideColor = ReadColor(e, "outsideColor", t, {1.0f, 0.1f, 0.6f, 1.0f});
    const float hueInterp = ReadFloat(e, "hueInterp", t, 0.0f);

    if (maxHeight <= 0.01f || thickness <= 0.01f) return;

    std::array<float, kMaxBands> levels{};
    const ChosenSource chosen = SelectSource(scene, layer, sourceMode, timeMs);
    if (!chosen.found) {
        canvas->save();
        canvas->concat(m);
        SkPaint guide;
        guide.setAntiAlias(true);
        guide.setStyle(SkPaint::kStroke_Style);
        guide.setStrokeWidth(std::max(1.5f, std::min(thickness, 4.0f)));
        SkColor4f gc = insideColor;
        gc.fA *= alpha * 0.35f;
        guide.setColor4f(gc);
        if (!polar) {
            canvas->drawLine(startX, startY, endX, endY, guide);
        } else {
            const SkPoint c{(startX + endX) * 0.5f, (startY + endY) * 0.5f};
            const float r = std::max(1.0f, std::hypot(endX - startX, endY - startY) * 0.5f);
            canvas->drawCircle(c.fX, c.fY, r, guide);
        }
        canvas->restore();
        return;
    }
    if (chosen.pcm.mono && chosen.pcm.sampleRate > 0) {
        const AudioTrack& tr = chosen.track;
        const bool inRange = !tr.hidden && tr.gain > 0.0f && timeMs >= tr.startTime && timeMs < tr.endTime;
        if (inRange) {
            double localMs = (timeMs - tr.startTime) * (double)tr.speed + (double)tr.inTime;
            const double durMs = (double)chosen.pcm.mono->size() * 1000.0 / (double)chosen.pcm.sampleRate;
            if (tr.loop && durMs > 1.0) {
                const double startOffset = std::clamp((double)tr.inTime, 0.0, durMs - 1.0);
                const double span = std::max(1.0, durMs - startOffset);
                localMs = startOffset + std::fmod(std::fmod(localMs - startOffset, span) + span, span);
            }
            ComputeBands(*chosen.pcm.mono, chosen.pcm.sampleRate, localMs * 0.001,
                         tr.speed, tr.gain, bands, sensitivity, smoothing, levels.data());
        }
    }

    canvas->save();
    canvas->concat(m);

    const float dx = endX - startX;
    const float dy = endY - startY;
    const float rawSpan = std::hypot(dx, dy);
    const float span = std::max(1.0f, rawSpan);
    const float angleBase = std::atan2(dy, dx);

    const SkPoint center{(startX + endX) * 0.5f, (startY + endY) * 0.5f};
    const float polarRadius = std::max(1.0f, rawSpan * 0.5f);

    bool usedBlurLayer = false;
    if (softness > 1.0f) {
        const float blurSigma = std::clamp(thickness * (softness / 100.0f) * 0.35f, 0.25f, 48.0f);
        float maxLevel = 0.0f;
        for (int k = 0; k < bands; k++) {
            maxLevel = std::max(maxLevel, levels[(size_t)k]);
        }
        const float maxBarH = maxLevel * maxHeight;
        SkRect blurBounds;
        if (!polar) {
            blurBounds = SkRect::MakeLTRB(std::min(startX, endX), std::min(startY, endY),
                                          std::max(startX, endX), std::max(startY, endY))
                             .makeOutset(maxBarH + thickness + blurSigma * 3.0f + 4.0f,
                                         maxBarH + thickness + blurSigma * 3.0f + 4.0f);
        } else {
            const float outer = polarRadius + maxBarH + thickness + blurSigma * 3.0f + 4.0f;
            blurBounds = SkRect::MakeLTRB(center.fX - outer, center.fY - outer, center.fX + outer, center.fY + outer);
        }
        SkPaint blurLayer;
        blurLayer.setImageFilter(SkImageFilters::Blur(blurSigma, blurSigma, SkTileMode::kDecal, nullptr));
        canvas->saveLayer(&blurBounds, &blurLayer);
        usedBlurLayer = true;
    }

    constexpr int kStops = 5;
    std::array<SkColor4f, kStops> stopColors{};
    std::array<float, kStops> stopPos{};
    for (int i = 0; i < kStops; i++) {
        const float u = (float)i / (float)(kStops - 1);
        stopColors[(size_t)i] = MixColor(insideColor, outsideColor, u, hueInterp, alpha);
        stopPos[(size_t)i] = u;
    }

    SkPaint paint;
    paint.setAntiAlias(true);

    if (!polar) {
        const float ux = rawSpan > 1e-4f ? dx / rawSpan : 1.0f;
        const float uy = rawSpan > 1e-4f ? dy / rawSpan : 0.0f;
        const float nx = uy;
        const float ny = -ux;
        const SkPoint gStart{startX, startY};
        const SkPoint gEnd{startX + nx * (side == 1 ? -maxHeight : maxHeight),
                           startY + ny * (side == 1 ? -maxHeight : maxHeight)};
        const SkPoint gPts[2] = {gStart, gEnd};
        paint.setShader(SkShaders::LinearGradient(
            gPts, SkGradient(SkGradient::Colors(stopColors, stopPos, side == 2 ? SkTileMode::kMirror : SkTileMode::kClamp), {})));

        const float stepSize = span / (float)bands;
        const float barW = std::min(thickness, std::max(0.5f, stepSize * 0.95f));

        if (display == 0) {
            for (int k = 0; k < bands; k++) {
                const float h = levels[(size_t)k] * maxHeight;
                if (h <= 0.1f) continue;
                const float dist = ((float)k + 0.5f) * stepSize;
                const float bx = startX + ux * dist;
                const float by = startY + uy * dist;

                const float yTop = (side == 1) ? 0.0f : -h;
                const float yBot = (side == 0) ? 0.0f : h;
                canvas->save();
                canvas->translate(bx, by);
                canvas->rotate(angleBase * 180.0f / kPi);
                const float radius = barW * 0.5f;
                const SkRect r = SkRect::MakeLTRB(-radius, yTop, radius, yBot);
                canvas->drawRRect(SkRRect::MakeRectXY(r, radius, radius), paint);
                canvas->restore();
            }
        } else if (display == 1) {
            paint.setStyle(SkPaint::kStroke_Style);
            paint.setStrokeWidth(thickness);
            paint.setStrokeCap(SkPaint::kRound_Cap);
            paint.setStrokeJoin(SkPaint::kRound_Join);

            const auto strokeSide = [&](float sign) {
                SkPathBuilder pb;
                for (int k = 0; k < bands; k++) {
                    const float dist = bands == 1 ? span * 0.5f : ((float)k + 0.5f) * stepSize;
                    const float h = levels[(size_t)k] * maxHeight * sign;
                    const float px = startX + ux * dist + nx * h;
                    const float py = startY + uy * dist + ny * h;
                    if (k == 0) pb.moveTo(px, py);
                    else pb.lineTo(px, py);
                }
                if (bands == 1) {
                    const float h = levels[0] * maxHeight * sign;
                    pb.reset();
                    pb.moveTo(startX + nx * h, startY + ny * h);
                    pb.lineTo(endX + nx * h, endY + ny * h);
                }
                canvas->drawPath(pb.detach(), paint);
            };
            if (side == 0 || side == 2) strokeSide(1.0f);
            if (side == 1 || side == 2) strokeSide(-1.0f);
        } else {
            const float r = thickness * 0.5f;
            const auto drawDots = [&](float sign) {
                for (int k = 0; k < bands; k++) {
                    const float lv = levels[(size_t)k];
                    if (lv <= 0.001f) continue;
                    const float dist = ((float)k + 0.5f) * stepSize;
                    const float h = lv * maxHeight * sign;
                    canvas->drawCircle(startX + ux * dist + nx * h, startY + uy * dist + ny * h, r, paint);
                }
            };
            if (side == 0 || side == 2) drawDots(1.0f);
            if (side == 1 || side == 2) drawDots(-1.0f);
        }
    } else {
        const float outerR = polarRadius + maxHeight;
        const float innerR = std::max(0.0f, polarRadius - maxHeight);
        if (side == 0) {
            std::array<SkColor4f, kStops> rCol = stopColors;
            std::array<float, kStops> rPos{};
            const float baseFrac = std::clamp(polarRadius / std::max(outerR, 1.0f), 0.0f, 0.99f);
            for (int i = 0; i < kStops; i++) {
                rPos[(size_t)i] = baseFrac + (1.0f - baseFrac) * stopPos[(size_t)i];
            }
            paint.setShader(SkShaders::RadialGradient(center, outerR, SkGradient(SkGradient::Colors(rCol, rPos, SkTileMode::kClamp), {})));
        } else if (side == 1) {
            std::array<SkColor4f, kStops> rCol{};
            std::array<float, kStops> rPos{};
            const float lowFrac = std::clamp(innerR / std::max(polarRadius, 1.0f), 0.0f, 0.99f);
            for (int i = 0; i < kStops; i++) {
                rCol[(size_t)i] = stopColors[(size_t)(kStops - 1 - i)];
                rPos[(size_t)i] = lowFrac + (1.0f - lowFrac) * stopPos[(size_t)i];
            }
            paint.setShader(SkShaders::RadialGradient(center, polarRadius, SkGradient(SkGradient::Colors(rCol, rPos, SkTileMode::kClamp), {})));
        } else {
            constexpr int kMirrorStops = 9;
            std::array<SkColor4f, kMirrorStops> mCol{};
            std::array<float, kMirrorStops> mPos{};
            for (int i = 0; i < 5; i++) {
                const float r = innerR + (polarRadius - innerR) * ((float)i / 4.0f);
                mPos[(size_t)i] = std::clamp(r / std::max(outerR, 1.0f), 0.0f, 1.0f);
                mCol[(size_t)i] = stopColors[(size_t)(4 - i)];
            }
            for (int i = 1; i < 5; i++) {
                const float r = polarRadius + (outerR - polarRadius) * ((float)i / 4.0f);
                mPos[(size_t)(4 + i)] = std::clamp(r / std::max(outerR, 1.0f), 0.0f, 1.0f);
                mCol[(size_t)(4 + i)] = stopColors[(size_t)i];
            }
            paint.setShader(SkShaders::RadialGradient(center, outerR, SkGradient(SkGradient::Colors(mCol, mPos, SkTileMode::kClamp), {})));
        }

        const float circ = kTau * polarRadius;
        const float stepArc = circ / (float)bands;
        const float barW = std::min(thickness, std::max(0.5f, stepArc * 0.95f));

        if (display == 0) {
            for (int k = 0; k < bands; k++) {
                const float h = levels[(size_t)k] * maxHeight;
                if (h <= 0.1f) continue;
                const float a = angleBase + ((float)k + 0.5f) / (float)bands * kTau;
                const float r0 = (side == 0) ? polarRadius : std::max(0.0f, polarRadius - h);
                const float r1 = (side == 1) ? polarRadius : polarRadius + h;
                if (r1 <= r0 + 0.1f) continue;
                canvas->save();
                canvas->translate(center.fX, center.fY);
                canvas->rotate(a * 180.0f / kPi);
                const float halfW = barW * 0.5f;
                const SkRect rect = SkRect::MakeLTRB(r0, -halfW, r1, halfW);
                canvas->drawRRect(SkRRect::MakeRectXY(rect, halfW, halfW), paint);
                canvas->restore();
            }
        } else if (display == 1) {
            paint.setStyle(SkPaint::kStroke_Style);
            paint.setStrokeWidth(thickness);
            paint.setStrokeJoin(SkPaint::kRound_Join);
            paint.setStrokeCap(SkPaint::kRound_Cap);
            const auto strokeRing = [&](float sign) {
                SkPathBuilder pb;
                for (int k = 0; k < bands; k++) {
                    const float a = angleBase + ((float)k + 0.5f) / (float)bands * kTau;
                    const float r = std::max(0.0f, polarRadius + levels[(size_t)k] * maxHeight * sign);
                    const float px = center.fX + std::cos(a) * r;
                    const float py = center.fY + std::sin(a) * r;
                    if (k == 0) pb.moveTo(px, py);
                    else pb.lineTo(px, py);
                }
                pb.close();
                canvas->drawPath(pb.detach(), paint);
            };
            if (side == 0 || side == 2) strokeRing(1.0f);
            if (side == 1 || side == 2) strokeRing(-1.0f);
        } else {
            const float dotR = thickness * 0.5f;
            const auto drawRingDots = [&](float sign) {
                for (int k = 0; k < bands; k++) {
                    const float lv = levels[(size_t)k];
                    if (lv <= 0.001f) continue;
                    const float a = angleBase + ((float)k + 0.5f) / (float)bands * kTau;
                    const float r = std::max(0.0f, polarRadius + lv * maxHeight * sign);
                    canvas->drawCircle(center.fX + std::cos(a) * r, center.fY + std::sin(a) * r, dotR, paint);
                }
            };
            if (side == 0 || side == 2) drawRingDots(1.0f);
            if (side == 1 || side == 2) drawRingDots(-1.0f);
        }
    }

    if (usedBlurLayer) canvas->restore();
    canvas->restore();
}

}

#pragma once

#include "include/core/SkMatrix.h"
#include "include/core/SkRect.h"

#include <memory>
#include <string>
#include <vector>

class SkCanvas;

namespace am {
struct Layer;
struct LayerEffect;
struct Scene;

namespace audiospectrum {

constexpr int kFftSize = 2048;
constexpr int kMaxBands = 128;

void SetPcm(const std::string& uri, int sampleRate, std::shared_ptr<const std::vector<float>> mono);
void ClearPcm(const std::string& uri);
bool HasPcm(const std::string& uri);

void ComputeBands(const std::vector<float>& mono, int sampleRate, double mediaTimeSec,
                  float speed, float gain, int bandCount, float sensitivityPercent,
                  float smoothingPercent, float* outBands);

bool Composite(const LayerEffect& e, float t);
float Reach(const LayerEffect& e, float t);
void Draw(SkCanvas* canvas, const Scene* scene, const Layer& layer, const LayerEffect& e,
          double timeMs, float t, const SkMatrix& m, const SkRect& box, float alpha);

}
}

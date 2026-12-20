#include "nanotrack.h"

#include "onnx.h"

#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <map>
#include <stdexcept>
#include <string>
#include <vector>

namespace faces {
namespace {

using onnx::Graph;
using onnx::Node;
using onnx::Tensor;
using onnx::Weights;

constexpr int kExemplar = 127;
constexpr int kInstance = 255;
constexpr int kStride = 16;
constexpr float kContext = 0.5f;
constexpr float kWindowInfluence = 0.455f;
constexpr float kPenalty = 0.055f;
constexpr float kRate = 0.37f;
constexpr int kMaxSide = 4096;

const Tensor& Input(const std::map<std::string, Tensor>& values, const std::string& name) {
    auto found = values.find(name);
    if (found == values.end()) throw std::runtime_error("The tracking model is damaged");
    return found->second;
}

const Weights* Weight(const Graph& g, const Node& n, std::size_t i) {
    if (i >= n.in.size()) return nullptr;
    auto found = g.weights.find(n.in[i]);
    return found == g.weights.end() ? nullptr : &found->second;
}

std::vector<Tensor> Run(const Graph& g, std::map<std::string, Tensor> values, std::initializer_list<const char*> outputs) {
    std::map<std::string, int> uses;
    for (const Node& n : g.nodes) for (const std::string& name : n.in) uses[name]++;
    for (const char* name : outputs) uses[name]++;
    for (const Node& n : g.nodes) {
        if (n.in.empty() || n.out.size() != 1) throw std::runtime_error("The tracking model is damaged");
        const Tensor& x = Input(values, n.in[0]);
        Tensor out;
        if (n.op == "Conv") {
            const Weights* w = Weight(g, n, 1);
            if (!w || n.get("dilations", 1) != 1 || n.get("dilations", 1, 1) != 1 || n.get("pads", 0, 0) != n.get("pads", 0, 2) ||
                n.get("pads", 0, 0) != n.get("pads", 0, 1) || n.get("strides", 1, 0) != n.get("strides", 1, 1))
                throw std::runtime_error("Unsupported tracking model convolution");
            onnx::Convolve(x, *w, Weight(g, n, 2), int(n.get("strides", 1)), int(n.get("pads", 0)), int(n.get("group", 1)), &out);
        } else if (n.op == "Relu" || n.op == "HardSwish" || n.op == "HardSigmoid" || n.op == "Sigmoid" || n.op == "Exp" || n.op == "Clip") {
            out = x;
            if (n.op == "Relu") for (float& v : out.data) v = std::max(v, 0.0f);
            else if (n.op == "HardSwish") for (float& v : out.data) v *= std::clamp(v / 6 + 0.5f, 0.0f, 1.0f);
            else if (n.op == "Sigmoid") for (float& v : out.data) v = 1.0f / (1.0f + std::exp(-v));
            else if (n.op == "Exp") for (float& v : out.data) v = std::exp(std::min(v, 30.0f));
            else if (n.op == "HardSigmoid") {
                const float alpha = n.real("alpha", 0.2f), beta = n.real("beta", 0.5f);
                for (float& v : out.data) v = std::clamp(alpha * v + beta, 0.0f, 1.0f);
            } else {
                const Weights* lo = Weight(g, n, 1);
                const Weights* hi = Weight(g, n, 2);
                const float a = lo && !lo->values.empty() ? lo->values[0] : -INFINITY, b = hi && !hi->values.empty() ? hi->values[0] : INFINITY;
                for (float& v : out.data) v = std::clamp(v, a, b);
            }
        } else if (n.op == "GlobalAveragePool") {
            out = Tensor(x.c, 1, 1);
            const std::size_t area = std::size_t(x.h) * x.w;
            for (int c = 0; c < x.c; c++) {
                double sum = 0;
                for (std::size_t j = 0; j < area; j++) sum += x.plane(c)[j];
                out.data[c] = float(sum / area);
            }
        } else if (n.op == "Reshape") {
            const Weights* shape = Weight(g, n, 1);
            if (!shape || shape->ints.size() < 2 || shape->ints.size() > 4 || shape->ints[0] != 1) throw std::runtime_error("Unsupported tracking model reshape");
            std::vector<std::int64_t> dims(shape->ints.begin() + 1, shape->ints.end());
            const std::int64_t total = std::int64_t(x.c) * x.h * x.w;
            std::int64_t known = 1;
            for (std::int64_t d : dims) if (d > 0) known *= d;
            for (std::int64_t& d : dims) if (d == -1) d = known > 0 ? total / known : 0;
            const int c = int(dims[0]), h = dims.size() == 3 ? int(dims[1]) : 1, w = dims.size() == 1 ? 1 : int(dims.back());
            if (std::int64_t(c) * h * w != total) throw std::runtime_error("Unsupported tracking model reshape");
            out = x;
            out.c = c;
            out.h = h;
            out.w = w;
        } else if (n.op == "Transpose") {
            if (x.h != 1) throw std::runtime_error("Unsupported tracking model transpose");
            out = Tensor(x.w, 1, x.c);
            for (int i = 0; i < x.c; i++) for (int j = 0; j < x.w; j++) out.data[std::size_t(j) * x.c + i] = x.data[std::size_t(i) * x.w + j];
        } else if (n.op == "MatMul") {
            const Tensor& y = Input(values, n.in.size() > 1 ? n.in[1] : "");
            if (x.h != 1 || y.h != 1 || x.w != y.c) throw std::runtime_error("Unsupported tracking model product");
            out = Tensor(x.c, 1, y.w);
            for (int i = 0; i < x.c; i++) {
                float* row = out.data.data() + std::size_t(i) * y.w;
                for (int t = 0; t < x.w; t++) {
                    const float a = x.data[std::size_t(i) * x.w + t];
                    const float* b = y.data.data() + std::size_t(t) * y.w;
                    for (int j = 0; j < y.w; j++) row[j] += a * b[j];
                }
            }
        } else if (n.op == "Gemm") {
            const Weights* w = Weight(g, n, 1);
            const Weights* b = Weight(g, n, 2);
            const std::size_t k = x.data.size();
            if (!w || w->dims.size() != 2 || std::size_t(w->dims[1]) != k || n.get("transB", 0) != 1 || n.get("transA", 0) != 0 || n.real("alpha", 1.0f) != 1.0f || n.real("beta", 1.0f) != 1.0f || (b && b->values.size() != std::size_t(w->dims[0])))
                throw std::runtime_error("Unsupported tracking model layer");
            out = Tensor(int(w->dims[0]), 1, 1);
            for (int o = 0; o < out.c; o++) {
                float sum = b ? b->values[o] : 0.0f;
                for (std::size_t t = 0; t < k; t++) sum += x.data[t] * w->values[o * k + t];
                out.data[o] = sum;
            }
        } else if (n.op == "Mul" || n.op == "Add") {
            const Tensor& y = Input(values, n.in.size() > 1 ? n.in[1] : "");
            out = x;
            const bool mul = n.op == "Mul";
            if (y.c == x.c && y.h == x.h && y.w == x.w) {
                for (std::size_t j = 0; j < out.data.size(); j++) out.data[j] = mul ? out.data[j] * y.data[j] : out.data[j] + y.data[j];
            } else if (y.c == x.c && y.h == 1 && y.w == 1) {
                const std::size_t area = std::size_t(x.h) * x.w;
                for (int c = 0; c < x.c; c++) for (std::size_t j = 0; j < area; j++) out.plane(c)[j] = mul ? out.plane(c)[j] * y.data[c] : out.plane(c)[j] + y.data[c];
            } else {
                throw std::runtime_error("Unsupported tracking model layer");
            }
        } else {
            throw std::runtime_error("The tracking model uses an unsupported operation");
        }
        for (const std::string& name : n.in) {
            if (--uses[name] <= 0) values.erase(name);
        }
        values[n.out[0]] = std::move(out);
    }
    std::vector<Tensor> found;
    for (const char* name : outputs) found.push_back(Input(values, name));
    return found;
}

Tensor Crop(const std::uint8_t* rgb, int width, int height, float cx, float cy, int original, int size) {
    Tensor t(3, size, size);
    original = std::max(original, 1);
    const int half = (original + 1) / 2;
    const float x0 = float(int(cx) - half), y0 = float(int(cy) - half), scale = float(original) / size;
    float mean[3] = {0, 0, 0};
    if (x0 < 0 || y0 < 0 || x0 + original > width || y0 + original > height) {
        double sum[3] = {0, 0, 0};
        const std::size_t n = std::size_t(width) * height;
        for (std::size_t j = 0; j < n; j++) for (int ch = 0; ch < 3; ch++) sum[ch] += rgb[j * 3 + ch];
        for (int ch = 0; ch < 3; ch++) mean[ch] = float(sum[ch] / n);
    }
    auto px = [&](int x, int y, int ch) -> float {
        return x < 0 || y < 0 || x >= width || y >= height ? mean[ch] : float(rgb[(std::size_t(y) * width + x) * 3 + ch]);
    };
    for (int v = 0; v < size; v++) {
        const float sy = std::clamp(y0 + (v + 0.5f) * scale - 0.5f, y0, y0 + original - 1);
        const int iy = int(std::floor(sy));
        const float fy = sy - iy;
        for (int u = 0; u < size; u++) {
            const float sx = std::clamp(x0 + (u + 0.5f) * scale - 0.5f, x0, x0 + original - 1);
            const int ix = int(std::floor(sx));
            const float fx = sx - ix;
            for (int ch = 0; ch < 3; ch++) {
                const float top = px(ix, iy, ch) * (1 - fx) + px(ix + 1, iy, ch) * fx;
                const float bottom = px(ix, iy + 1, ch) * (1 - fx) + px(ix + 1, iy + 1, ch) * fx;
                t.plane(2 - ch)[std::size_t(v) * size + u] = top * (1 - fy) + bottom * fy;
            }
        }
    }
    return t;
}

float Change(float r) { return std::max(r, 1.0f / r); }

float Extent(float w, float h) {
    const float pad = (w + h) * 0.5f;
    return std::sqrt((w + pad) * (h + pad));
}

}

struct ObjectTracker::State {
    Graph backbone, head;
    Tensor exemplar;
    float cx = 0, cy = 0, w = 0, h = 0;
};

ObjectTracker::ObjectTracker(const std::uint8_t* backbone, std::size_t backboneSize, const std::uint8_t* head, std::size_t headSize) : state_(new State) {
    state_->backbone = onnx::ParseGraph(backbone, backboneSize);
    state_->head = onnx::ParseGraph(head, headSize);
    if (state_->head.inputs.size() != 2) throw std::runtime_error("The tracking model is damaged");
}

ObjectTracker::~ObjectTracker() = default;

void ObjectTracker::start(const std::uint8_t* rgb, int width, int height, const Box& box) {
    if (!rgb || width < 1 || height < 1 || width > kMaxSide || height > kMaxSide) throw std::invalid_argument("Object tracking needs an RGB picture");
    if (!(box.width >= 1 && box.height >= 1 && std::isfinite(box.x) && std::isfinite(box.y))) throw std::invalid_argument("Object tracking needs a box");
    State& s = *state_;
    s.cx = box.x;
    s.cy = box.y;
    s.w = box.width;
    s.h = box.height;
    const float sum = s.w + s.h;
    const int side = int(std::sqrt((s.w + kContext * sum) * (s.h + kContext * sum)));
    s.exemplar = Run(s.backbone, {{s.backbone.inputs.front(), Crop(rgb, width, height, s.cx, s.cy, side, kExemplar)}}, {"output"}).front();
}

Box ObjectTracker::track(const std::uint8_t* rgb, int width, int height, float keep) {
    if (!rgb || width < 1 || height < 1 || width > kMaxSide || height > kMaxSide) throw std::invalid_argument("Object tracking needs an RGB picture");
    State& s = *state_;
    if (s.exemplar.data.empty()) throw std::logic_error("Object tracking has not started");
    const float sum = s.w + s.h;
    const float side = std::sqrt((s.w + kContext * sum) * (s.h + kContext * sum));
    const float scale = kExemplar / side;
    const float tw = s.w * scale, th = s.h * scale;
    Tensor search = Run(s.backbone, {{s.backbone.inputs.front(), Crop(rgb, width, height, s.cx, s.cy, int(side * kInstance / kExemplar), kInstance)}}, {"output"}).front();
    std::vector<Tensor> outs = Run(s.head, {{s.head.inputs[0], s.exemplar}, {s.head.inputs[1], std::move(search)}}, {"output1", "output2"});
    const Tensor& cls = outs[0];
    const Tensor& loc = outs[1];
    const int n = cls.h;
    if (cls.c != 2 || loc.c != 4 || n < 2 || cls.w != n || loc.h != n || loc.w != n) throw std::runtime_error("The tracking model is damaged");
    float best = -1, bestScore = 0, bestPenalty = 0, bx = 0, by = 0, bw = 0, bh = 0;
    const double tau = 6.283185307179586 / (n - 1);
    for (int r = 0; r < n; r++) {
        for (int c = 0; c < n; c++) {
            const std::size_t i = std::size_t(r) * n + c;
            const float gx = float((c - n / 2) * kStride + kInstance / 2), gy = float((r - n / 2) * kStride + kInstance / 2);
            const float x1 = gx - loc.plane(0)[i], y1 = gy - loc.plane(1)[i], x2 = gx + loc.plane(2)[i], y2 = gy + loc.plane(3)[i];
            const float score = 1.0f / (1.0f + std::exp(cls.plane(0)[i] - cls.plane(1)[i]));
            const float pw = std::max(x2 - x1, 1e-3f), ph = std::max(y2 - y1, 1e-3f);
            const float penalty = std::exp(-(Change((tw / th) / (pw / ph)) * Change(Extent(pw, ph) / Extent(tw, th)) - 1) * kPenalty);
            const float window = float(0.25 * (1 - std::cos(tau * c)) * (1 - std::cos(tau * r)));
            const float p = penalty * score * (1 - kWindowInfluence) + window * kWindowInfluence;
            if (p > best) {
                best = p;
                bestScore = score;
                bestPenalty = penalty;
                bx = (x1 + x2) / 2;
                by = (y1 + y2) / 2;
                bw = pw;
                bh = ph;
            }
        }
    }
    const float rate = bestPenalty * bestScore * kRate;
    Box out;
    out.x = std::clamp(s.cx + (bx - kInstance / 2) / scale, 0.0f, float(width));
    out.y = std::clamp(s.cy + (by - kInstance / 2) / scale, 0.0f, float(height));
    out.width = std::clamp(bw / scale * rate + (1 - rate) * s.w, 1.0f, float(width));
    out.height = std::clamp(bh / scale * rate + (1 - rate) * s.h, 1.0f, float(height));
    out.score = bestScore;
    if (bestScore >= keep) {
        s.cx = out.x;
        s.cy = out.y;
        s.w = out.width;
        s.h = out.height;
    }
    return out;
}

}

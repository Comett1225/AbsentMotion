#include "yunet.h"

#include "onnx.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
#include <stdexcept>
#include <string>
#include <utility>

namespace faces {
namespace {

using onnx::Node;
using onnx::Tensor;
using onnx::Weights;

constexpr int kMaxSide = 4096;
constexpr int kMaxFaces = 32;

float Overlap(const Face& a, const Face& b) {
    const float x0 = std::max(a.x, b.x), y0 = std::max(a.y, b.y);
    const float x1 = std::min(a.x + a.width, b.x + b.width), y1 = std::min(a.y + a.height, b.y + b.height);
    const float common = std::max(0.0f, x1 - x0) * std::max(0.0f, y1 - y0);
    const float both = a.width * a.height + b.width * b.height - common;
    return both > 0 ? common / both : 0.0f;
}

}

struct Detector::Graph {
    std::string input;
    std::vector<Node> nodes;
    std::map<std::string, Weights> weights;
};

Detector::Detector(const std::uint8_t* onnx, std::size_t size) : graph_(new Graph) {
    onnx::Graph parsed = onnx::ParseGraph(onnx, size);
    graph_->input = parsed.inputs.front();
    graph_->nodes = std::move(parsed.nodes);
    graph_->weights = std::move(parsed.weights);
    static const char* const kOps[] = {"Conv", "Relu", "MaxPool", "Resize", "Add", "Sigmoid", "Transpose", "Reshape"};
    for (const Node& n : graph_->nodes) {
        if (std::none_of(std::begin(kOps), std::end(kOps), [&](const char* op) { return n.op == op; }) || n.in.empty() || n.out.size() != 1)
            throw std::runtime_error("The face model uses an unsupported operation");
    }
}

Detector::~Detector() = default;

std::vector<Face> Detector::detect(const std::uint8_t* rgb, int width, int height, float threshold) const {
    if (!rgb || width < 1 || height < 1 || width > kMaxSide || height > kMaxSide) throw std::invalid_argument("Face detection needs an RGB picture");
    const int padW = (width + 31) / 32 * 32, padH = (height + 31) / 32 * 32;
    std::map<std::string, Tensor> values;
    std::map<std::string, int> uses;
    for (const Node& n : graph_->nodes) for (const std::string& name : n.in) uses[name]++;
    Tensor& input = values[graph_->input] = Tensor(3, padH, padW);
    for (int y = 0; y < height; y++) {
        for (int x = 0; x < width; x++) {
            const std::uint8_t* px = rgb + (std::size_t(y) * width + x) * 3;
            for (int ch = 0; ch < 3; ch++) input.plane(ch)[std::size_t(y) * padW + x] = px[2 - ch];
        }
    }
    static const char* const kKept[] = {"cls_8", "cls_16", "cls_32", "obj_8", "obj_16", "obj_32", "bbox_8", "bbox_16", "bbox_32"};
    for (const char* name : kKept) uses[name]++;
    for (const Node& n : graph_->nodes) {
        auto in = values.find(n.in[0]);
        if (in == values.end()) throw std::runtime_error("The face model is damaged");
        Tensor out;
        if (n.op == "Conv") {
            auto w = graph_->weights.find(n.in.size() > 1 ? n.in[1] : "");
            auto b = graph_->weights.find(n.in.size() > 2 ? n.in[2] : "");
            if (w == graph_->weights.end() || n.get("dilations", 1) != 1 || n.get("dilations", 1, 1) != 1) throw std::runtime_error("Unsupported face model convolution");
            if (n.get("pads", 0, 0) != n.get("pads", 0, 2) || n.get("pads", 0, 0) != n.get("pads", 0, 1) || n.get("strides", 1, 0) != n.get("strides", 1, 1))
                throw std::runtime_error("Unsupported face model convolution");
            onnx::Convolve(in->second, w->second, b == graph_->weights.end() ? nullptr : &b->second, int(n.get("strides", 1)), int(n.get("pads", 0)),
                     int(n.get("group", 1)), &out);
        } else if (n.op == "Relu" || n.op == "Sigmoid") {
            out = in->second;
            if (n.op == "Relu") for (float& v : out.data) v = std::max(v, 0.0f);
            else for (float& v : out.data) v = 1.0f / (1.0f + std::exp(-v));
        } else if (n.op == "MaxPool") {
            if (n.get("kernel_shape", 0) != 2 || n.get("strides", 0) != 2 || n.get("pads", 0) != 0) throw std::runtime_error("Unsupported face model pooling");
            const Tensor& x = in->second;
            out = Tensor(x.c, x.h / 2, x.w / 2);
            for (int c = 0; c < x.c; c++) {
                for (int y = 0; y < out.h; y++) {
                    const float* a = x.plane(c) + std::size_t(2 * y) * x.w;
                    const float* b = a + x.w;
                    float* dst = out.plane(c) + std::size_t(y) * out.w;
                    for (int j = 0; j < out.w; j++) dst[j] = std::max(std::max(a[2 * j], a[2 * j + 1]), std::max(b[2 * j], b[2 * j + 1]));
                }
            }
        } else if (n.op == "Resize") {
            auto scales = graph_->weights.find(n.in.size() > 2 ? n.in[2] : "");
            if (scales == graph_->weights.end() || scales->second.values.size() != 4) throw std::runtime_error("Unsupported face model resize");
            const float sy = scales->second.values[2], sx = scales->second.values[3];
            if (!(sy >= 1 && sy <= 8 && sx >= 1 && sx <= 8)) throw std::runtime_error("Unsupported face model resize");
            const Tensor& x = in->second;
            out = Tensor(x.c, int(std::floor(x.h * sy)), int(std::floor(x.w * sx)));
            for (int c = 0; c < x.c; c++) {
                for (int y = 0; y < out.h; y++) {
                    const float* src = x.plane(c) + std::size_t(std::min(x.h - 1, int(std::floor(y / sy)))) * x.w;
                    float* dst = out.plane(c) + std::size_t(y) * out.w;
                    for (int j = 0; j < out.w; j++) dst[j] = src[std::min(x.w - 1, int(std::floor(j / sx)))];
                }
            }
        } else if (n.op == "Add") {
            auto other = values.find(n.in.size() > 1 ? n.in[1] : "");
            if (other == values.end() || other->second.c != in->second.c || other->second.h != in->second.h || other->second.w != in->second.w)
                throw std::runtime_error("The face model is damaged");
            out = in->second;
            for (std::size_t j = 0; j < out.data.size(); j++) out.data[j] += other->second.data[j];
        } else {
            out = in->second;
        }
        for (const std::string& name : n.in) {
            if (--uses[name] <= 0) values.erase(name);
        }
        values[n.out[0]] = std::move(out);
    }
    std::vector<Face> found;
    for (int stride : {8, 16, 32}) {
        const std::string s = std::to_string(stride);
        auto cls = values.find("cls_" + s), obj = values.find("obj_" + s), box = values.find("bbox_" + s);
        if (cls == values.end() || obj == values.end() || box == values.end() || box->second.c != 4) throw std::runtime_error("The face model is damaged");
        const Tensor& c = cls->second;
        if (c.c < 1 || obj->second.c < 1 || obj->second.h != c.h || obj->second.w != c.w || box->second.h != c.h || box->second.w != c.w)
            throw std::runtime_error("The face model is damaged");
        for (int r = 0; r < c.h; r++) {
            for (int col = 0; col < c.w; col++) {
                const std::size_t at = std::size_t(r) * c.w + col;
                const float score = std::sqrt(std::clamp(c.data[at], 0.0f, 1.0f) * std::clamp(obj->second.data[at], 0.0f, 1.0f));
                if (!(score >= threshold)) continue;
                const float cx = (col + box->second.plane(0)[at]) * stride, cy = (r + box->second.plane(1)[at]) * stride;
                const float w = std::exp(std::min(box->second.plane(2)[at], 8.0f)) * stride, h = std::exp(std::min(box->second.plane(3)[at], 8.0f)) * stride;
                found.push_back({cx - w / 2, cy - h / 2, w, h, score});
            }
        }
    }
    std::sort(found.begin(), found.end(), [](const Face& a, const Face& b) { return a.score > b.score; });
    std::vector<Face> kept;
    for (const Face& f : found) {
        if (int(kept.size()) >= kMaxFaces) break;
        if (std::all_of(kept.begin(), kept.end(), [&](const Face& k) { return Overlap(f, k) < 0.3f; })) kept.push_back(f);
    }
    return kept;
}

}

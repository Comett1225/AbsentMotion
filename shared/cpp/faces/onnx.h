#ifndef FACES_ONNX_H
#define FACES_ONNX_H

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <map>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace faces::onnx {

constexpr std::int64_t kMaxElements = 1 << 24;

struct Reader {
    const std::uint8_t* p;
    const std::uint8_t* end;

    bool more() const { return p < end; }

    std::uint64_t varint() {
        std::uint64_t value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (p >= end) break;
            const std::uint8_t b = *p++;
            value |= std::uint64_t(b & 0x7f) << shift;
            if (!(b & 0x80)) return value;
        }
        throw std::runtime_error("The model is damaged");
    }

    void advance(std::uint64_t n) {
        if (n > std::uint64_t(end - p)) throw std::runtime_error("The model is damaged");
        p += n;
    }

    Reader bytes() {
        const std::uint64_t n = varint();
        Reader inner{p, p};
        advance(n);
        inner.end = p;
        return inner;
    }

    std::string text() {
        Reader r = bytes();
        return std::string(reinterpret_cast<const char*>(r.p), r.end - r.p);
    }

    void skip(int wire) {
        if (wire == 0) varint();
        else if (wire == 1) advance(8);
        else if (wire == 2) bytes();
        else if (wire == 5) advance(4);
        else throw std::runtime_error("The model is damaged");
    }
};

struct Tensor {
    int c = 0, h = 0, w = 0;
    std::vector<float> data;
    Tensor() = default;
    Tensor(int channels, int height, int width) : c(channels), h(height), w(width) {
        if (c < 1 || h < 1 || w < 1 || std::int64_t(c) * h * w > kMaxElements) throw std::runtime_error("Model tensor out of range");
        data.assign(std::size_t(c) * h * w, 0.0f);
    }
    float* plane(int k) { return data.data() + std::size_t(k) * h * w; }
    const float* plane(int k) const { return data.data() + std::size_t(k) * h * w; }
};

struct Weights {
    std::vector<std::int64_t> dims;
    std::vector<float> values;
    std::vector<std::int64_t> ints;
};

struct Node {
    std::string op;
    std::vector<std::string> in, out;
    std::map<std::string, std::vector<std::int64_t>> ints;
    std::map<std::string, float> floats;

    std::int64_t get(const char* name, std::int64_t fallback, std::size_t i = 0) const {
        auto found = ints.find(name);
        return found == ints.end() || found->second.size() <= i ? fallback : found->second[i];
    }

    float real(const char* name, float fallback) const {
        auto found = floats.find(name);
        return found == floats.end() ? fallback : found->second;
    }
};

struct Graph {
    std::vector<std::string> inputs;
    std::vector<Node> nodes;
    std::map<std::string, Weights> weights;
};

inline void Ints(Reader& r, int wire, std::vector<std::int64_t>* out) {
    if (wire == 0) {
        out->push_back(std::int64_t(r.varint()));
        return;
    }
    Reader inner = r.bytes();
    while (inner.more()) out->push_back(std::int64_t(inner.varint()));
}

inline std::pair<std::string, Weights> ParseTensor(Reader r) {
    std::string name;
    Weights w;
    std::int64_t type = 1;
    const std::uint8_t* raw = nullptr;
    std::size_t rawSize = 0;
    std::vector<float> floats;
    while (r.more()) {
        const std::uint64_t key = r.varint();
        const int field = int(key >> 3), wire = int(key & 7);
        if (field == 1) {
            Ints(r, wire, &w.dims);
        } else if (field == 2 && wire == 0) {
            type = std::int64_t(r.varint());
        } else if (field == 8 && wire == 2) {
            name = r.text();
        } else if (field == 9 && wire == 2) {
            Reader inner = r.bytes();
            raw = inner.p;
            rawSize = std::size_t(inner.end - inner.p);
        } else if (field == 4 && wire == 2) {
            Reader inner = r.bytes();
            const std::size_t n = std::size_t(inner.end - inner.p) / 4;
            floats.resize(n);
            std::memcpy(floats.data(), inner.p, n * 4);
        } else if (field == 7) {
            Ints(r, wire, &w.ints);
        } else {
            r.skip(wire);
        }
    }
    std::int64_t count = 1;
    for (std::int64_t d : w.dims) {
        if (d < 0 || d > kMaxElements) throw std::runtime_error("Model tensor out of range");
        count *= d;
        if (count > kMaxElements) throw std::runtime_error("Model tensor out of range");
    }
    if (type == 1) {
        if (raw) {
            if (rawSize != std::size_t(count) * 4) throw std::runtime_error("The model is damaged");
            w.values.resize(std::size_t(count));
            std::memcpy(w.values.data(), raw, rawSize);
        } else if (std::int64_t(floats.size()) == count) {
            w.values = std::move(floats);
        } else {
            throw std::runtime_error("The model is damaged");
        }
        for (float v : w.values) if (!std::isfinite(v)) throw std::runtime_error("The model is damaged");
    } else if (type == 7 && raw) {
        if (rawSize != std::size_t(count) * 8) throw std::runtime_error("The model is damaged");
        w.ints.resize(std::size_t(count));
        std::memcpy(w.ints.data(), raw, rawSize);
    }
    return {name, std::move(w)};
}

inline Node ParseNode(Reader r) {
    Node n;
    while (r.more()) {
        const std::uint64_t key = r.varint();
        const int field = int(key >> 3), wire = int(key & 7);
        if (field == 1 && wire == 2) n.in.push_back(r.text());
        else if (field == 2 && wire == 2) n.out.push_back(r.text());
        else if (field == 4 && wire == 2) n.op = r.text();
        else if (field == 5 && wire == 2) {
            Reader a = r.bytes();
            std::string name;
            std::vector<std::int64_t> values;
            bool real = false;
            float f = 0;
            while (a.more()) {
                const std::uint64_t k = a.varint();
                const int fa = int(k >> 3), wa = int(k & 7);
                if (fa == 1 && wa == 2) name = a.text();
                else if (fa == 2 && wa == 5) {
                    const std::uint8_t* at = a.p;
                    a.advance(4);
                    std::memcpy(&f, at, 4);
                    real = true;
                } else if (fa == 3 && wa == 0) values.push_back(std::int64_t(a.varint()));
                else if (fa == 8) Ints(a, wa, &values);
                else a.skip(wa);
            }
            if (real) n.floats[name] = f;
            n.ints[name] = std::move(values);
        } else r.skip(wire);
    }
    return n;
}

inline Graph ParseGraph(const std::uint8_t* onnx, std::size_t size) {
    if (!onnx || size < 16) throw std::runtime_error("The model is missing");
    Graph out;
    Reader model{onnx, onnx + size};
    bool found = false;
    while (model.more()) {
        const std::uint64_t key = model.varint();
        const int field = int(key >> 3), wire = int(key & 7);
        if (field != 7 || wire != 2) {
            model.skip(wire);
            continue;
        }
        found = true;
        Reader graph = model.bytes();
        std::vector<std::string> inputs;
        while (graph.more()) {
            const std::uint64_t k = graph.varint();
            const int f = int(k >> 3), w = int(k & 7);
            if (f == 1 && w == 2) out.nodes.push_back(ParseNode(graph.bytes()));
            else if (f == 5 && w == 2) out.weights.insert(ParseTensor(graph.bytes()));
            else if (f == 11 && w == 2) {
                Reader info = graph.bytes();
                while (info.more()) {
                    const std::uint64_t ik = info.varint();
                    if (int(ik >> 3) == 1 && int(ik & 7) == 2) inputs.push_back(info.text());
                    else info.skip(int(ik & 7));
                }
            } else graph.skip(w);
        }
        for (const std::string& name : inputs) {
            if (!out.weights.count(name)) out.inputs.push_back(name);
        }
    }
    if (!found || out.inputs.empty() || out.nodes.empty()) throw std::runtime_error("The model is damaged");
    return out;
}

inline void Convolve(const Tensor& x, const Weights& w, const Weights* bias, int stride, int pad, int group, Tensor* out) {
    if (w.dims.size() != 4 || w.dims[2] != w.dims[3]) throw std::runtime_error("Unsupported model convolution");
    const int co = int(w.dims[0]), cig = int(w.dims[1]), k = int(w.dims[2]);
    if (group < 1 || stride < 1 || pad < 0 || co % group || x.c != cig * group || (bias && int(bias->values.size()) != co) ||
        x.h + 2 * pad < k || x.w + 2 * pad < k || w.values.size() != std::size_t(co) * cig * k * k)
        throw std::runtime_error("Unsupported model convolution");
    const int oh = (x.h + 2 * pad - k) / stride + 1, ow = (x.w + 2 * pad - k) / stride + 1;
    *out = Tensor(co, oh, ow);
    const int cog = co / group;
    const bool pointwise = k == 1 && stride == 1 && pad == 0;
    for (int o = 0; o < co; o++) {
        float* dst = out->plane(o);
        std::fill(dst, dst + std::size_t(oh) * ow, bias ? bias->values[o] : 0.0f);
        const int g = o / cog;
        for (int ic = 0; ic < cig; ic++) {
            const float* src = x.plane(g * cig + ic);
            const float* wk = w.values.data() + (std::size_t(o) * cig + ic) * k * k;
            if (pointwise) {
                const float wt = wk[0];
                const std::size_t n = std::size_t(oh) * ow;
                for (std::size_t j = 0; j < n; j++) dst[j] += src[j] * wt;
                continue;
            }
            for (int ky = 0; ky < k; ky++) {
                for (int kx = 0; kx < k; kx++) {
                    const float wt = wk[ky * k + kx];
                    const int first = std::max(0, (pad - kx + stride - 1) / stride);
                    const int reach = x.w - 1 - kx + pad;
                    const int last = reach < 0 ? 0 : std::min(ow, reach / stride + 1);
                    const int shift = kx - pad;
                    for (int y = 0; y < oh; y++) {
                        const int iy = y * stride + ky - pad;
                        if (iy < 0 || iy >= x.h) continue;
                        float* row = dst + std::size_t(y) * ow;
                        const float* in = src + std::size_t(iy) * x.w;
                        if (stride == 1) {
                            for (int j = first; j < last; j++) row[j] += in[j + shift] * wt;
                        } else {
                            for (int j = first; j < last; j++) row[j] += in[j * stride + shift] * wt;
                        }
                    }
                }
            }
        }
    }
}

}

#endif

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <iterator>
#include <map>
#include <type_traits>

#include "include/core/SkCanvas.h"
#include "include/core/SkImage.h"
#include "include/core/SkPaint.h"
#include "include/core/SkShader.h"
#include "include/core/SkVertices.h"
#include "depth.h"
#include "gpu3d.h"
#include "scene.h"

namespace am {
namespace {

constexpr float kRadians = 3.14159265f / 180;
constexpr float kNear = 1;

std::map<std::string, std::shared_ptr<const Model>>& Models() {
    thread_local std::map<std::string, std::shared_ptr<const Model>> models;
    return models;
}

struct Face {
    float depth;
    int index;
    bool back;
    int clipped;
};

struct ClipVertex {
    SkV4 clip;
    SkV3 normal, world;
    SkV2 uv;
    uint32_t color;
};

struct ClipTri {
    ClipVertex v[3];
    int slot, part;
};

SkM44 Spin(const Layer& l, double timeMs) {
    const float seconds = (float)((l.steppedMs(timeMs) - l.startTime) / 1000);
    return SkM44::Rotate({0, 1, 0}, -l.value("spin", 0, l.localTime(timeMs), 0) * seconds * kRadians);
}

bool AnimMoves(const Anim& a) {
    return a.keys.size() >= 2 || a.hasLead;
}

bool LayerMoves(const Layer& l) {
    const Layer* cur = l.sight.layer ? l.sight.layer : &l;
    for (int depth = 0; cur && depth < 16; depth++) {
        if (AnimMoves(cur->location) || AnimMoves(cur->rotation) || AnimMoves(cur->tilt) || AnimMoves(cur->pivot)) return true;
        for (const Property& p : cur->props) {
            if (p.name == "spin" && (AnimMoves(p.anim) || p.anim.get(0, 0, 0) != 0)) return true;
        }
        if (cur->parent == 0 || !l.sight.layers) break;
        const Layer* next = nullptr;
        for (const Layer& other : *l.sight.layers) if (other.id == cur->parent) { next = &other; break; }
        cur = next;
    }
    return false;
}

SkM44 LayerFrame(const Layer& l, double timeMs, float baseSize, const SkV3& origin, const SkM44& norm, const SkM44& invNorm) {
    Placement p;
    if (l.sight.layers && l.sight.layer) p = EffectivePlacement(*l.sight.layers, *l.sight.layer, timeMs);
    const float inv = baseSize > 1e-4f ? 0.35f / baseSize : 0.35f;
    const SkM44 pose = SkM44::Translate((p.location.fX - origin.x) * inv, (p.location.fY - origin.y) * inv, (p.z - origin.z) * inv) *
                       SkM44::Rotate({0, 0, 1}, p.rotation * kRadians) * p.tilt * SkM44::Scale(p.scale.fX < 0 ? -1 : 1, p.scale.fY < 0 ? -1 : 1, 1) *
                       Spin(l, timeMs);
    return invNorm * pose * norm;
}

uint32_t LerpColor(uint32_t a, uint32_t b, float t) {
    auto ch = [&](int shift) {
        const float ca = (float)((a >> shift) & 0xff), cb = (float)((b >> shift) & 0xff);
        return (uint32_t)std::clamp((int)std::lround(ca + (cb - ca) * t), 0, 255) << shift;
    };
    return ch(24) | ch(16) | ch(8) | ch(0);
}

ClipVertex LerpVertex(const ClipVertex& a, const ClipVertex& b, float t) {
    ClipVertex out;
    out.clip = {a.clip.x + (b.clip.x - a.clip.x) * t, a.clip.y + (b.clip.y - a.clip.y) * t,
                a.clip.z + (b.clip.z - a.clip.z) * t, kNear};
    out.normal = {a.normal.x + (b.normal.x - a.normal.x) * t, a.normal.y + (b.normal.y - a.normal.y) * t,
                  a.normal.z + (b.normal.z - a.normal.z) * t};
    out.world = {a.world.x + (b.world.x - a.world.x) * t, a.world.y + (b.world.y - a.world.y) * t,
                 a.world.z + (b.world.z - a.world.z) * t};
    out.uv = {a.uv.x + (b.uv.x - a.uv.x) * t, a.uv.y + (b.uv.y - a.uv.y) * t};
    out.color = LerpColor(a.color, b.color, t);
    return out;
}

constexpr float kOnPlane = 1e-5f, kSmall = 0.05f;
constexpr size_t kLeaf = 64, kCandidates = 8, kSample = 32, kPosedFaces = 16384;

using Plane = std::array<float, 4>;

struct Node {
    Plane plane;
    int first, count, front, back;
};

struct Tree {
    Model mesh;
    std::vector<Node> nodes;
    std::vector<int> faces;
};

std::shared_ptr<const Tree> Build(const Model& source, const float* positions, const float* normals) {
    auto tree = std::make_shared<Tree>();
    Model& m = tree->mesh;
    const size_t count = source.positions.size() / 3, faces = source.triangles.size() / 3;
    m.positions.assign(positions, positions + count * 3);
    m.normals.assign(normals, normals + count * 3);
    m.uvs = source.uvs;
    m.colors = source.colors;
    m.twoSided = source.twoSided;
    auto at = [&](int v) { return SkV3{m.positions[v * 3], m.positions[v * 3 + 1], m.positions[v * 3 + 2]}; };
    std::vector<Plane> planes;
    std::vector<int> all;
    for (size_t t = 0; t < faces; t++) {
        const int* c = &source.triangles[t * 3];
        double corner[3][3], n[3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) corner[i][j] = m.positions[c[i] * 3 + j];
        const double u[3] = {corner[1][0] - corner[0][0], corner[1][1] - corner[0][1], corner[1][2] - corner[0][2]};
        const double w[3] = {corner[2][0] - corner[0][0], corner[2][1] - corner[0][1], corner[2][2] - corner[0][2]};
        n[0] = u[1] * w[2] - u[2] * w[1];
        n[1] = u[2] * w[0] - u[0] * w[2];
        n[2] = u[0] * w[1] - u[1] * w[0];
        const double length = std::sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        if (!(length > 1e-6 * std::sqrt((u[0] * u[0] + u[1] * u[1] + u[2] * u[2]) * (w[0] * w[0] + w[1] * w[1] + w[2] * w[2]))) || !std::isfinite(length)) continue;
        all.push_back((int)planes.size());
        planes.push_back({(float)(n[0] / length), (float)(n[1] / length), (float)(n[2] / length),
                          (float)(-(n[0] * corner[0][0] + n[1] * corner[0][1] + n[2] * corner[0][2]) / length)});
        m.triangles.insert(m.triangles.end(), c, c + 3);
        m.slots.push_back(source.slots[t]);
        if (!source.parts.empty()) m.parts.push_back(source.parts[t]);
    }
    const size_t limit = all.size() * 3 + 4096;
    size_t budget = all.size() * 512 + 65536;
    auto large = [&](int t) {
        for (int e = 0; e < 3; e++) {
            const SkV3 edge = at(m.triangles[t * 3 + e]) - at(m.triangles[t * 3 + (e + 1) % 3]);
            if (edge.lengthSquared() > kSmall * kSmall) return true;
        }
        return false;
    };
    auto side = [&](int t, const Plane& p, float d[3]) {
        budget -= budget > 0;
        int front = 0, back = 0;
        for (int i = 0; i < 3; i++) {
            const int v = m.triangles[t * 3 + i];
            d[i] = p[0] * m.positions[v * 3] + p[1] * m.positions[v * 3 + 1] + p[2] * m.positions[v * 3 + 2] + p[3];
            if (d[i] > kOnPlane) front++;
            else if (d[i] < -kOnPlane) back++;
            else d[i] = 0;
        }
        return front && back ? 2 : front ? 1 : back ? -1 : 0;
    };
    auto cut = [&](int a, int b, float da, float db) {
        if (a > b) {
            std::swap(a, b);
            std::swap(da, db);
        }
        const float f = da / (da - db);
        for (int i = 0; i < 3; i++) m.positions.push_back(m.positions[a * 3 + i] + (m.positions[b * 3 + i] - m.positions[a * 3 + i]) * f);
        for (int i = 0; i < 3; i++) m.normals.push_back(m.normals[a * 3 + i] + (m.normals[b * 3 + i] - m.normals[a * 3 + i]) * f);
        for (int i = 0; i < 2; i++) m.uvs.push_back(m.uvs[a * 2 + i] + (m.uvs[b * 2 + i] - m.uvs[a * 2 + i]) * f);
        m.colors.push_back(LerpColor(m.colors[a], m.colors[b], f));
        return (int)m.colors.size() - 1;
    };
    auto split = [&](int t, const float d[3], std::vector<int>& front, std::vector<int>& back) {
        const int c[3] = {m.triangles[t * 3], m.triangles[t * 3 + 1], m.triangles[t * 3 + 2]};
        int sides[2][4], n[2] = {0, 0};
        for (int e = 0; e < 3; e++) {
            const int f = (e + 1) % 3;
            if (d[e] >= 0) sides[0][n[0]++] = c[e];
            if (d[e] <= 0) sides[1][n[1]++] = c[e];
            if ((d[e] > 0 && d[f] < 0) || (d[e] < 0 && d[f] > 0)) {
                const int v = cut(c[e], c[f], d[e], d[f]);
                sides[0][n[0]++] = v;
                sides[1][n[1]++] = v;
            }
        }
        for (int s = 0; s < 2; s++) {
            for (int j = 1; j + 1 < n[s]; j++) {
                (s ? back : front).push_back((int)planes.size());
                const Plane copy = planes[t];
                planes.push_back(copy);
                m.triangles.insert(m.triangles.end(), {sides[s][0], sides[s][j], sides[s][j + 1]});
                m.slots.push_back(m.slots[t]);
                if (!m.parts.empty()) m.parts.push_back(m.parts[t]);
            }
        }
    };
    std::vector<float> keys;
    auto choose = [&](const std::vector<int>& tris, bool axes) {
        const size_t k = tris.size();
        if (axes && k > kLeaf) {
            SkV3 lo{INFINITY, INFINITY, INFINITY}, hi{-INFINITY, -INFINITY, -INFINITY};
            for (int t : tris) {
                const SkV3 c = at(m.triangles[t * 3]) + at(m.triangles[t * 3 + 1]) + at(m.triangles[t * 3 + 2]);
                lo = {std::min(lo.x, c.x), std::min(lo.y, c.y), std::min(lo.z, c.z)};
                hi = {std::max(hi.x, c.x), std::max(hi.y, c.y), std::max(hi.z, c.z)};
            }
            const SkV3 extent = hi - lo;
            const int axis = extent.x >= extent.y && extent.x >= extent.z ? 0 : extent.y >= extent.z ? 1 : 2;
            keys.clear();
            for (int t : tris) keys.push_back(at(m.triangles[t * 3]).ptr()[axis] + at(m.triangles[t * 3 + 1]).ptr()[axis] + at(m.triangles[t * 3 + 2]).ptr()[axis]);
            std::nth_element(keys.begin(), keys.begin() + k / 2, keys.end());
            Plane p{0, 0, 0, -keys[k / 2] / 3};
            p[axis] = 1;
            return std::pair{p, -1};
        }
        const size_t made = std::min(kCandidates, k);
        size_t best = 0;
        long bestScore = -1;
        for (size_t c = 0; c < made && made > 1; c++) {
            const Plane& p = planes[tris[k * c / made]];
            long front = 0, back = 0, splits = 0;
            float d[3];
            for (size_t i = 0; i < k; i += std::max<size_t>(1, k / kSample)) {
                const int s = side(tris[i], p, d);
                front += s == 1;
                back += s == -1;
                splits += s == 2 && large(tris[i]);
            }
            const long score = splits * 8 + std::labs(front - back);
            if (bestScore < 0 || score < bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return std::pair{planes[tris[k * best / made]], tris[k * best / made]};
    };
    struct Work {
        int parent;
        bool front, axes;
        std::vector<int> tris;
    };
    std::vector<Work> work;
    if (!all.empty()) work.push_back({-1, false, true, std::move(all)});
    while (!work.empty()) {
        Work w = std::move(work.back());
        work.pop_back();
        const int index = (int)tree->nodes.size();
        if (w.parent >= 0) (w.front ? tree->nodes[w.parent].front : tree->nodes[w.parent].back) = index;
        const auto [plane, splitter] = choose(w.tris, w.axes);
        Node node{plane, (int)tree->faces.size(), 0, -1, -1};
        std::vector<int> front, back;
        float d[3];
        for (int t : w.tris) {
            const int s = t == splitter ? 0 : side(t, plane, d);
            if (s == 0) tree->faces.push_back(t);
            else if (s == 1) front.push_back(t);
            else if (s == -1) back.push_back(t);
            else if (m.triangles.size() / 3 < limit && large(t)) split(t, d, front, back);
            else (d[0] + d[1] + d[2] > 0 ? front : back).push_back(t);
        }
        node.count = (int)tree->faces.size() - node.first;
        tree->nodes.push_back(node);
        const size_t k = w.tris.size();
        if (!back.empty()) work.push_back({index, false, w.axes && back.size() < k, std::move(back)});
        if (!front.empty()) work.push_back({index, true, w.axes && front.size() < k, std::move(front)});
        if (!budget) return nullptr;
    }
    return tree;
}

struct Cached {
    std::weak_ptr<const Model> model;
    std::vector<float> posed, turned, seen, seenTurned;
    std::shared_ptr<const Tree> tree;
    uint64_t used = 0;
};

std::map<std::pair<const Model*, int64_t>, Cached>& Trees() {
    thread_local std::map<std::pair<const Model*, int64_t>, Cached> trees;
    return trees;
}

uint64_t& TreeClock() {
    thread_local uint64_t clock = 0;
    return clock;
}

bool Eye(const SkM44& full, double eye[4]) {
    double r[3][4];
    for (int c = 0; c < 4; c++) {
        r[0][c] = full.rc(0, c);
        r[1][c] = full.rc(1, c);
        r[2][c] = full.rc(3, c);
    }
    auto minor = [&](int a, int b, int c) {
        return r[0][a] * (r[1][b] * r[2][c] - r[1][c] * r[2][b]) - r[0][b] * (r[1][a] * r[2][c] - r[1][c] * r[2][a]) +
               r[0][c] * (r[1][a] * r[2][b] - r[1][b] * r[2][a]);
    };
    eye[0] = minor(1, 2, 3);
    eye[1] = -minor(0, 2, 3);
    eye[2] = minor(0, 1, 3);
    eye[3] = -minor(0, 1, 2);
    const double reach = std::fabs(eye[0]) + std::fabs(eye[1]) + std::fabs(eye[2]);
    if (std::fabs(eye[3]) > reach * 1e-9) {
        for (int i = 0; i < 3; i++) eye[i] /= eye[3];
        eye[3] = 1;
    } else {
        const double toward = full.rc(2, 0) * eye[0] + full.rc(2, 1) * eye[1] + full.rc(2, 2) * eye[2];
        if (!(toward != 0)) return false;
        for (int i = 0; i < 3; i++) eye[i] *= toward > 0 ? -1 : 1;
        eye[3] = 0;
    }
    return std::isfinite(eye[0]) && std::isfinite(eye[1]) && std::isfinite(eye[2]);
}

void Arrange(const Tree& tree, const double eye[4], std::vector<int>* order) {
    order->reserve(tree.faces.size());
    std::vector<int> stack;
    if (!tree.nodes.empty()) stack.push_back(0);
    while (!stack.empty()) {
        const int at = stack.back();
        stack.pop_back();
        if (at < 0) {
            const Node& n = tree.nodes[~at];
            order->insert(order->end(), tree.faces.begin() + n.first, tree.faces.begin() + n.first + n.count);
            continue;
        }
        const Node& n = tree.nodes[at];
        const bool front = n.plane[0] * eye[0] + n.plane[1] * eye[1] + n.plane[2] * eye[2] + n.plane[3] * eye[3] > 0;
        const int nearer = front ? n.front : n.back, farther = front ? n.back : n.front;
        if (nearer >= 0) stack.push_back(nearer);
        if (n.count) stack.push_back(~at);
        if (farther >= 0) stack.push_back(farther);
    }
}

}

void SetModel(const std::string& uri, std::shared_ptr<const Model> model) {
    if (model) Models()[uri] = std::move(model);
    else Models().erase(uri);
    std::erase_if(Trees(), [](const auto& entry) { return entry.second.model.expired(); });
}

bool SetModelParts(Model* model, std::vector<int> parts, std::vector<int> ints, std::vector<float> floats) {
    const size_t faces = model->triangles.size() / 3, count = model->positions.size() / 3;
    if (parts.empty()) parts.assign(faces, -1);
    if (parts.size() != faces) return false;
    if (ints.empty() && floats.empty()) {
        model->parts = std::move(parts);
        return true;
    }
    if (ints.size() < 3) return false;
    const int bones = ints[0], joints = ints[1];
    if (bones <= 0 || joints <= 0 || bones > 65536 || joints > 65536 || (size_t)ints[2] != count) return false;
    const size_t b = (size_t)bones, j = (size_t)joints;
    if (ints.size() != 3 + 2 * b + j + 4 * count || floats.size() != 16 + 16 * b + 16 * j + 10 * count) return false;
    auto skin = std::make_shared<ModelSkin>();
    auto take = [](auto& from, size_t at, size_t n) { return std::vector<typename std::decay_t<decltype(from)>::value_type>(from.begin() + at, from.begin() + at + n); };
    skin->parents = take(ints, 3, b);
    skin->ids = take(ints, 3 + b, b);
    skin->jointBones = take(ints, 3 + 2 * b, j);
    skin->joints = take(ints, 3 + 2 * b + j, 4 * count);
    for (size_t i = 0; i < b; i++) if (skin->parents[i] < -1 || skin->parents[i] >= (int)i) return false;
    for (int bone : skin->jointBones) if (bone < 0 || bone >= bones) return false;
    for (int joint : skin->joints) if (joint < -1 || joint >= joints) return false;
    skin->normalise = SkM44::ColMajor(floats.data());
    skin->locals = take(floats, 16, 16 * b);
    skin->inverseBinds = take(floats, 16 + 16 * b, 16 * j);
    skin->bind = take(floats, 16 + 16 * b + 16 * j, 3 * count);
    skin->bindNormals = take(floats, 16 + 16 * b + 16 * j + 3 * count, 3 * count);
    skin->weights = take(floats, 16 + 16 * b + 16 * j + 6 * count, 4 * count);
    model->parts = std::move(parts);
    model->skin = std::move(skin);
    return true;
}

namespace {

size_t BoneIndex(const ModelSkin& s, const std::string& name) {
    const size_t count = s.ids.size();
    if (name.size() < 8 || name.compare(0, 5, "bone.") != 0) return count;
    const size_t dot = name.size() - 2;
    if (name[dot] != '.' || name.back() < 'x' || name.back() > 'z') return count;
    char* end = nullptr;
    const long id = strtol(name.c_str() + 5, &end, 10);
    if (end != name.c_str() + dot) return count;
    return (size_t)(std::find(s.ids.begin(), s.ids.end(), (int)id) - s.ids.begin());
}

void SetTurn(SkV3& turn, char axis, float degrees) {
    (axis == 'x' ? turn.x : axis == 'y' ? turn.y : turn.z) = degrees;
}

SkM44 BoneLocal(const ModelSkin& s, size_t b, const SkV3& r) {
    SkM44 local = SkM44::ColMajor(&s.locals[b * 16]);
    if (r.x != 0 || r.y != 0 || r.z != 0)
        local = local * SkM44::Rotate({0, 0, 1}, r.z * kRadians) * SkM44::Rotate({0, 1, 0}, r.y * kRadians) * SkM44::Rotate({1, 0, 0}, r.x * kRadians);
    return local;
}

std::vector<SkM44> ExactBoneWorlds(const ModelSkin& s, const Layer& l, float t, bool* moved) {
    const size_t count = s.parents.size();
    std::vector<SkV3> turn(count, SkV3{0, 0, 0});
    bool posed = false;
    for (const Property& p : l.props) {
        const size_t bone = BoneIndex(s, p.name);
        if (bone == count) continue;
        const float degrees = p.anim.get(0, t, 0);
        if (!std::isfinite(degrees) || degrees == 0) continue;
        SetTurn(turn[bone], p.name.back(), degrees);
        posed = true;
        if (moved) *moved = true;
    }
    if (moved && !posed) return {};
    std::vector<SkM44> worlds(count);
    for (size_t b = 0; b < count; b++) {
        const SkM44 local = BoneLocal(s, b, turn[b]);
        worlds[b] = s.parents[b] >= 0 ? worlds[(size_t)s.parents[b]] * local : local;
    }
    return worlds;
}

constexpr int kSpringHz = 120;
constexpr float kSpringStep = 1.f / kSpringHz;
constexpr double kSpringStepsPerMs = kSpringHz / 1000.0;
constexpr int kMaxSpringSteps = 180 * kSpringHz;
using Matrix = std::array<float, 16>;

void NormalizeRotation(Matrix& m, const Matrix& target) {
    const auto column = [](const Matrix& a, int i) { return SkV3{a[i], a[i + 1], a[i + 2]}; };
    const SkV3 x = column(m, 0).normalize();
    const SkV3 y = (column(m, 4) - x * x.dot(column(m, 4))).normalize();
    const SkV3 z = x.cross(y);
    if (!(z.dot(z) > 0.5f)) return;
    const SkV3 tx = column(target, 0), ty = column(target, 4), tz = column(target, 8);
    const SkV3 axes[] = {x * tx.length(), y * ty.length(), z * std::copysign(tz.length(), tx.cross(ty).dot(tz))};
    for (int c = 0; c < 3; c++) {
        m[c * 4] = axes[c].x;
        m[c * 4 + 1] = axes[c].y;
        m[c * 4 + 2] = axes[c].z;
    }
}

struct BoneSpring {
    Matrix value{}, velocity{};

    SkM44 advance(const SkM44& targetWorld, const LiveBoneDynamics& settings) {
        Matrix target;
        targetWorld.getColMajor(target.data());
        for (int i : {0, 1, 2, 4, 5, 6, 8, 9, 10, 12, 13, 14}) {
            velocity[i] += (settings.stiffness * (target[i] - value[i]) - settings.damping * velocity[i]) * kSpringStep;
            value[i] += velocity[i] * kSpringStep;
        }
        if (value == target) return targetWorld;
        Matrix pose = value;
        NormalizeRotation(pose, target);
        return SkM44::ColMajor(pose.data());
    }
};

struct BoneTrack {
    size_t property, bone;
    char axis;
};

struct SpringState {
    std::weak_ptr<const LiveBoneDynamics> settings;
    std::weak_ptr<const ModelSkin> skin;
    int step = -1;
    int historyWidth = 0, historyLength = 0;
    double delaySteps = 0;
    bool layerMoves = false;
    float baseSize = 200;
    SkV3 origin{0, 0, 0};
    SkM44 invNorm;
    std::vector<BoneTrack> tracks;
    std::vector<int> springIndex, historyIndex;
    std::vector<BoneSpring> springs;
    std::vector<SkV3> turns;
    std::vector<SkM44> worlds, history;

    void bind(const Layer& l, const std::shared_ptr<const ModelSkin>& s) {
        settings = l.liveBones;
        skin = s;
        const size_t count = s->parents.size();
        std::vector<bool> keyed(count), animated(count);
        for (size_t i = 0; i < l.props.size(); i++) {
            const Property& p = l.props[i];
            const size_t bone = BoneIndex(*s, p.name);
            if (bone == count) continue;
            tracks.push_back({i, bone, p.name.back()});
            if (p.anim.keys.size() >= 2 || p.anim.hasLead) keyed[bone] = true;
        }
        layerMoves = LayerMoves(l) && s->normalise.invert(&invNorm);
        if (layerMoves) {
            baseSize = std::max(std::fabs(l.value("size", 0, 0, 200)), 1.0f);
            if (l.sight.layers && l.sight.layer) {
                const Placement p0 = EffectivePlacement(*l.sight.layers, *l.sight.layer, l.startTime);
                origin = {p0.location.fX, p0.location.fY, p0.z};
            }
        }
        delaySteps = l.liveBones->delayMs * kSpringStepsPerMs;
        springIndex.assign(count, -1);
        historyIndex.assign(count, -1);
        for (size_t b = 0; b < count; b++) {
            const int parent = s->parents[b];
            const bool movingParent = parent >= 0 && (animated[parent] || layerMoves);
            animated[b] = keyed[b] || movingParent;
            if (!movingParent || keyed[b]) continue;
            springIndex[b] = (int)springs.size();
            springs.emplace_back();
            if (delaySteps > 0 && historyIndex[parent] < 0) historyIndex[parent] = historyWidth++;
        }
        historyLength = (int)std::ceil(delaySteps) + 1;
        history.resize((size_t)historyLength * historyWidth);
        turns.resize(count);
        worlds.resize(count);
    }

    void sampleTurns(const Layer& l, float t) {
        std::fill(turns.begin(), turns.end(), SkV3{0, 0, 0});
        for (const auto& [property, bone, axis] : tracks) {
            const float degrees = l.props[property].anim.get(0, t, 0);
            if (std::isfinite(degrees) && degrees != 0) SetTurn(turns[bone], axis, degrees);
        }
    }

    SkM44& past(int tick, int bone) {
        return history[(size_t)(tick % historyLength) * historyWidth + historyIndex[bone]];
    }

    SkM44 delayedParent(int parent) {
        if (delaySteps == 0) return worlds[parent];
        const double at = std::max(0.0, step - delaySteps);
        const int before = (int)at;
        const float fraction = (float)(at - before);
        if (fraction == 0) return past(before, parent);
        Matrix a, b;
        past(before, parent).getColMajor(a.data());
        past(before + 1, parent).getColMajor(b.data());
        for (size_t i = 0; i < a.size(); i++) a[i] = std::lerp(a[i], b[i], fraction);
        return SkM44::ColMajor(a.data());
    }

    void advance(const ModelSkin& s, const Layer& l, int tick, float t, double stepMs) {
        step = tick;
        sampleTurns(l, t);
        const SkM44 frame = layerMoves ? LayerFrame(l, stepMs, baseSize, origin, s.normalise, invNorm) : SkM44();
        for (size_t b = 0; b < worlds.size(); b++) {
            const int parent = s.parents[b];
            const int spring = springIndex[b];
            const SkM44 local = BoneLocal(s, b, turns[b]);
            if (tick > 0 && spring >= 0) {
                worlds[b] = springs[spring].advance(delayedParent(parent) * local, *l.liveBones);
            } else {
                worlds[b] = parent >= 0 ? worlds[parent] * local : (layerMoves ? frame * local : local);
                if (spring >= 0) {
                    worlds[b].getColMajor(springs[spring].value.data());
                    springs[spring].velocity = {};
                }
            }
            if (historyIndex[b] >= 0) past(tick, (int)b) = worlds[b];
        }
    }
};

std::vector<SkM44> BoneWorlds(const std::shared_ptr<const ModelSkin>& skin, const Layer& l, float t, double timeMs, bool* moved) {
    const ModelSkin& s = *skin;
    if (!l.liveBones) return ExactBoneWorlds(s, l, t, moved);
    const double length = (double)l.endTime - l.startTime;
    const double stepped = l.steppedMs(timeMs);
    const double elapsed = stepped - l.startTime;
    const double tick = elapsed * kSpringStepsPerMs;
    if (!(length > 0 && tick >= 0 && tick <= kMaxSpringSteps)) return ExactBoneWorlds(s, l, t, moved);

    thread_local std::array<SpringState, 4> cache;
    auto found = cache.end();
    for (auto at = cache.begin(); at != cache.end(); ++at) {
        if (at->settings.expired() || at->skin.expired()) *at = {};
        else if (at->settings.lock() == l.liveBones && at->skin.lock() == skin) found = at;
    }
    if (found == cache.end()) {
        found = std::prev(cache.end());
        *found = {};
        found->bind(l, skin);
    }
    std::rotate(cache.begin(), found, std::next(found));
    SpringState& state = cache.front();
    if (state.springs.empty()) return ExactBoneWorlds(s, l, t, moved);

    const int target = (int)tick;
    if (target < state.step) state.step = -1;
    for (int step = state.step + 1; step <= target; step++)
        state.advance(s, l, step, (float)(step / (kSpringStepsPerMs * length)), l.startTime + step / kSpringStepsPerMs);
    if (moved) *moved = true;
    std::vector<SkM44> pose = state.worlds;
    if (state.layerMoves) {
        SkM44 invFrame;
        if (LayerFrame(l, stepped, state.baseSize, state.origin, s.normalise, state.invNorm).invert(&invFrame)) {
            for (SkM44& w : pose) w = invFrame * w;
        }
    }
    state.sampleTurns(l, t);
    for (size_t b = 0; b < pose.size(); b++) {
        if (state.springIndex[b] >= 0) continue;
        const SkM44 local = BoneLocal(s, b, state.turns[b]);
        const int parent = s.parents[b];
        pose[b] = parent >= 0 ? pose[parent] * local : local;
    }
    if (state.layerMoves) {
        const float maxDrift = s.normalise.rc(0, 0) > 1e-6f ? 0.35f / s.normalise.rc(0, 0) : 0.35f;
        for (size_t b = 0; b < pose.size(); b++) {
            if (state.springIndex[b] < 0) continue;
            const int parent = s.parents[b];
            if (parent < 0) continue;
            const SkM44 attached = pose[parent] * BoneLocal(s, b, state.turns[b]);
            Matrix m, a;
            pose[b].getColMajor(m.data());
            attached.getColMajor(a.data());
            const SkV3 delta{m[12] - a[12], m[13] - a[13], m[14] - a[14]};
            const float dist = delta.length();
            if (dist > maxDrift) {
                const float k = maxDrift / dist;
                m[12] = a[12] + delta.x * k;
                m[13] = a[13] + delta.y * k;
                m[14] = a[14] + delta.z * k;
                pose[b] = SkM44::ColMajor(m.data());
            }
        }
    }
    return pose;
}

struct Shape {
    std::vector<float> posed, turned;
    const float* positions(const Model& m) const { return posed.empty() ? m.positions.data() : posed.data(); }
    const float* normals(const Model& m) const { return turned.empty() ? m.normals.data() : turned.data(); }
};

Shape Posed(const Model& m, const Layer& l, float t, double timeMs) {
    Shape shape;
    if (!m.skin) return shape;
    const ModelSkin& s = *m.skin;
    bool moved = false;
    const std::vector<SkM44> worlds = BoneWorlds(m.skin, l, t, timeMs, &moved);
    if (!moved) return shape;
    std::vector<std::array<float, 16>> joints(s.jointBones.size());
    for (size_t j = 0; j < joints.size(); j++)
        (s.normalise * worlds[(size_t)s.jointBones[j]] * SkM44::ColMajor(&s.inverseBinds[j * 16])).getColMajor(joints[j].data());
    shape.posed = m.positions;
    shape.turned = m.normals;
    const size_t count = m.positions.size() / 3;
    for (size_t v = 0; v < count; v++) {
        float k[16] = {};
        bool any = false;
        for (int i = 0; i < 4; i++) {
            const int joint = s.joints[v * 4 + i];
            const float w = s.weights[v * 4 + i];
            if (joint < 0 || !(w > 0)) continue;
            any = true;
            const float* from = joints[(size_t)joint].data();
            for (int e = 0; e < 16; e++) k[e] += from[e] * w;
        }
        if (!any) continue;
        const float* b = &s.bind[v * 3];
        const float* n = &s.bindNormals[v * 3];
        for (int r = 0; r < 3; r++) {
            shape.posed[v * 3 + r] = k[r] * b[0] + k[4 + r] * b[1] + k[8 + r] * b[2] + k[12 + r];
            shape.turned[v * 3 + r] = k[r] * n[0] + k[4 + r] * n[1] + k[8 + r] * n[2];
        }
    }
    return shape;
}

std::shared_ptr<const Tree> TreeOf(const std::shared_ptr<const Model>& model, const Layer& l, const Shape& shape) {
    auto& trees = Trees();
    const std::pair<const Model*, int64_t> key{model.get(), shape.posed.empty() ? -1 : l.id};
    if (trees.find(key) == trees.end() && trees.size() >= 32) {
        std::erase_if(trees, [](const auto& entry) { return entry.second.model.expired(); });
        if (trees.size() >= 32) {
            auto victim = trees.end();
            for (auto it = trees.begin(); it != trees.end(); ++it) {
                if (it->first.second != -1 && (victim == trees.end() || it->second.used < victim->second.used)) victim = it;
            }
            if (victim != trees.end()) trees.erase(victim);
        }
    }
    Cached& slot = trees[key];
    slot.used = ++TreeClock();
    if (slot.model.lock() != model) {
        slot = Cached();
        slot.model = model;
        slot.used = TreeClock();
        if (shape.posed.empty()) slot.tree = Build(*model, model->positions.data(), model->normals.data());
    }
    if (shape.posed.empty() || (slot.posed == shape.posed && slot.turned == shape.turned)) return slot.tree;
    if ((FastShutterBlur() || model->triangles.size() / 3 > kPosedFaces) && (slot.seen != shape.posed || slot.seenTurned != shape.turned)) {
        slot.seen = shape.posed;
        slot.seenTurned = shape.turned;
        return nullptr;
    }
    slot.posed = shape.posed;
    slot.turned = shape.turned;
    slot.tree = Build(*model, shape.positions(*model), shape.normals(*model));
    return slot.tree;
}

uint32_t Tinted(uint32_t c, uint32_t tint) {
    auto mix = [&](int shift) { return ((((c >> shift) & 0xff) * ((tint >> shift) & 0xff) + 127) / 255) << shift; };
    return mix(24) | mix(16) | mix(8) | mix(0);
}

SkM44 Body(const Layer& l, const Placement& p, double timeMs) {
    const float size = l.value("size", 0, l.localTime(timeMs), 200);
    const float sx = p.scale.fX, sy = p.scale.fY;
    return p.space * SkM44::Scale(sx, sy, std::sqrt(std::fabs(sx * sy))) * SkM44::Translate(-p.pivot.fX, -p.pivot.fY) * Spin(l, timeMs) *
           SkM44::Scale(size, size, size);
}

}

size_t ModelFaces(const Layer& l) {
    auto found = Models().find(l.mediaUri);
    return found == Models().end() ? 0 : found->second->triangles.size() / 3;
}

SkRect ModelBounds(const Layer& l, double timeMs) {
    auto found = Models().find(l.mediaUri);
    Placement p;
    if (found == Models().end() || !l.projected || !SeenPlacement(l, timeMs, &p)) return SkRect::MakeEmpty();
    const Model& m = *found->second;
    const SkM44 body = Body(l, p, timeMs);
    const Shape shape = Posed(m, l, l.localTime(timeMs), timeMs);
    const float* positions = shape.positions(m);
    const size_t count = m.positions.size() / 3;
    std::vector<SkV4> clip(count);
    float left = INFINITY, top = INFINITY, right = -INFINITY, bottom = -INFINITY;
    auto include = [&](const SkV4& c) {
        if (!(c.w >= kNear)) return;
        const SkPoint at{c.x / c.w, c.y / c.w};
        if (!at.isFinite()) return;
        left = std::min(left, at.fX);
        top = std::min(top, at.fY);
        right = std::max(right, at.fX);
        bottom = std::max(bottom, at.fY);
    };
    for (size_t v = 0; v < count; v++) {
        clip[v] = body.map(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2], 1);
        include(clip[v]);
    }
    for (size_t k = 0; k + 2 < m.triangles.size(); k += 3) {
        const int idx[3] = {m.triangles[k], m.triangles[k + 1], m.triangles[k + 2]};
        for (int e = 0; e < 3; e++) {
            const SkV4& u = clip[idx[e]];
            const SkV4& w = clip[idx[(e + 1) % 3]];
            const bool ui = u.w >= kNear, wi = w.w >= kNear;
            if (ui == wi) continue;
            const float f = (kNear - u.w) / (w.w - u.w);
            include({u.x + (w.x - u.x) * f, u.y + (w.y - u.y) * f, u.z + (w.z - u.z) * f, kNear});
        }
    }
    return left <= right && top <= bottom ? SkRect::MakeLTRB(left - 1, top - 1, right + 1, bottom + 1) : SkRect::MakeEmpty();
}

std::vector<float> ModelJoints(const std::vector<Layer>& layers, const Layer& layer, int width, int height, double timeMs, bool depthOrder) {
    auto found = Models().find(layer.mediaUri);
    if (found == Models().end() || !found->second->skin) return {};
    const Layer l = Sighted(layers, layer, width, height, timeMs, depthOrder);
    Placement p;
    if (!l.projected || !SeenPlacement(l, timeMs, &p)) return {};
    const ModelSkin& s = *found->second->skin;
    const SkM44 body = Body(l, p, timeMs) * s.normalise;
    const std::vector<SkM44> worlds = BoneWorlds(found->second->skin, l, l.localTime(timeMs), timeMs, nullptr);
    std::vector<float> xy;
    xy.reserve(worlds.size() * 2);
    for (const SkM44& world : worlds) {
        const SkV4 c = (body * world).map(0, 0, 0, 1);
        const bool seen = c.w >= kNear;
        xy.push_back(seen ? c.x / c.w : NAN);
        xy.push_back(seen ? c.y / c.w : NAN);
    }
    return xy;
}

void DrawModel(SkCanvas* canvas, const Layer& l, double timeMs, float alpha, const MediaPictures& pictures) {
    auto found = Models().find(l.mediaUri);
    Placement p;
    if (found == Models().end() || !l.projected || !SeenPlacement(l, timeMs, &p)) return;
    const Model& source = *found->second;
    const float t = l.localTime(timeMs);
    const float size = l.value("size", 0, t, 200);
    const SkM44 spin = Spin(l, timeMs);
    const float sx = p.scale.fX, sy = p.scale.fY;
    const SkM44 full = canvas->getLocalToDevice() * Body(l, p, timeMs);
    const float sz = std::sqrt(std::fabs(sx * sy));
    const SkM44 unscale = SkM44::Scale(sx != 0 ? 1 / sx : 0, sy != 0 ? 1 / sy : 0, sz != 0 ? 1 / sz : 0);
    const SkM44 turn = p.turn * unscale * spin;
    const SkM44 worldTurn = SkM44::Rotate({0, 0, 1}, p.rotation * kRadians) * p.tilt * unscale * spin;
    const SkM44 worldPlace = SkM44::Rotate({0, 0, 1}, p.rotation * kRadians) * p.tilt * SkM44::Scale(sx, sy, sz) *
                             SkM44::Translate(-p.pivot.fX, -p.pivot.fY) * spin * SkM44::Scale(size, size, size);
    const LightSet lights = l.sight.layers ? SceneLights(*l.sight.layers, timeMs) : LightSet{};
    const SkM44 device = canvas->getLocalToDevice();
    const float deviceFlip = device.rc(0, 0) * device.rc(1, 1) - device.rc(0, 1) * device.rc(1, 0) < 0 ? -1.0f : 1.0f;
    const float mirror = (sx * sy * size < 0 ? -1.0f : 1.0f) * deviceFlip;
    const float angle = l.value("lightAngle", 0, t, 135) * kRadians;
    const SkV3 light = SkV3{std::cos(angle), -std::sin(angle), -1.2f}.normalize();
    const float ambient = l.value("ambient", 0, t, 0.35f), intensity = l.value("intensity", 0, t, 1);

    const Shape shape = Posed(source, l, t, timeMs);
    const std::shared_ptr<const Tree> tree = TreeOf(found->second, l, shape);
    const Model& m = tree ? tree->mesh : source;
    const float* vertexAt = tree ? m.positions.data() : shape.positions(source);
    const float* normalAt = tree ? m.normals.data() : shape.normals(source);
    std::map<int, uint32_t> tints;
    if (!l.tints.empty() && !m.parts.empty()) {
        for (const auto& [index, tint] : l.tints) if (index >= 0) tints[index] = tint;
    }
    const int count = (int)(m.positions.size() / 3);
    std::vector<SkV4> clip(count);
    for (int v = 0; v < count; v++) clip[v] = full.map(vertexAt[v * 3], vertexAt[v * 3 + 1], vertexAt[v * 3 + 2], 1);
    auto screen = [&](int v) { return SkPoint{clip[v].x / clip[v].w, clip[v].y / clip[v].w}; };
    auto makeClipVertex = [&](int v) {
        ClipVertex cv;
        cv.clip = clip[v];
        cv.normal = {normalAt[v * 3], normalAt[v * 3 + 1], normalAt[v * 3 + 2]};
        cv.world = {vertexAt[v * 3], vertexAt[v * 3 + 1], vertexAt[v * 3 + 2]};
        cv.uv = {m.uvs[v * 2], m.uvs[v * 2 + 1]};
        cv.color = m.colors[v];
        return cv;
    };

    std::vector<Face> faces;
    std::vector<ClipTri> clipped;
    faces.reserve(m.triangles.size() / 3);
    double eye[4];
    std::vector<int> order;
    const bool ordered = tree && Eye(full, eye);
    if (ordered) Arrange(*tree, eye, &order);
    else if (tree) order = tree->faces;
    const int total = tree ? (int)order.size() : (int)m.triangles.size() / 3;
    for (int i = 0; i < total; i++) {
        const int k = (tree ? order[(size_t)i] : i) * 3;
        const int a = m.triangles[k], b = m.triangles[k + 1], c = m.triangles[k + 2];
        const bool ia = clip[a].w >= kNear, ib = clip[b].w >= kNear, ic = clip[c].w >= kNear;
        if (!ia && !ib && !ic) continue;
        if (ia && ib && ic) {
            const SkPoint pa = screen(a), pb = screen(b), pc = screen(c);
            if (!(pa.isFinite() && pb.isFinite() && pc.isFinite())) continue;
            const bool back = ((pb - pa).cross(pc - pa)) * mirror >= 0;
            if (back && !m.twoSided) continue;
            const float depth = clip[a].z + clip[b].z + clip[c].z;
            if (std::isfinite(depth)) faces.push_back({depth, k / 3, back, -1});
            continue;
        }
        const ClipVertex in[3] = {makeClipVertex(a), makeClipVertex(b), makeClipVertex(c)};
        ClipVertex poly[4];
        int pn = 0;
        for (int e = 0; e < 3; e++) {
            const ClipVertex& u = in[e];
            const ClipVertex& w = in[(e + 1) % 3];
            const bool ui = u.clip.w >= kNear, wi = w.clip.w >= kNear;
            if (ui) poly[pn++] = u;
            if (ui != wi) {
                const float f = (kNear - u.clip.w) / (w.clip.w - u.clip.w);
                poly[pn++] = LerpVertex(u, w, f);
            }
        }
        const int triIndex = k / 3;
        const int slot = m.slots[triIndex];
        const int part = m.parts.empty() ? -1 : m.parts[(size_t)triIndex];
        for (int t0 = 1; t0 + 1 < pn; t0++) {
            const ClipVertex& v0 = poly[0], &v1 = poly[t0], &v2 = poly[t0 + 1];
            const SkPoint p0{v0.clip.x / v0.clip.w, v0.clip.y / v0.clip.w};
            const SkPoint p1{v1.clip.x / v1.clip.w, v1.clip.y / v1.clip.w};
            const SkPoint p2{v2.clip.x / v2.clip.w, v2.clip.y / v2.clip.w};
            if (!(p0.isFinite() && p1.isFinite() && p2.isFinite())) continue;
            const bool back = ((p1 - p0).cross(p2 - p0)) * mirror >= 0;
            if (back && !m.twoSided) continue;
            const float depth = v0.clip.z + v1.clip.z + v2.clip.z;
            if (!std::isfinite(depth)) continue;
            const int cid = (int)clipped.size();
            clipped.push_back({{v0, v1, v2}, slot, part});
            faces.push_back({depth, triIndex, back, cid});
        }
    }
    if (!ordered) std::sort(faces.begin(), faces.end(), [](const Face& x, const Face& y) { return x.depth > y.depth; });

    std::map<int, sk_sp<SkImage>> images;
    auto imageOf = [&](const Face& f) {
        const int slot = f.clipped >= 0 ? clipped[(size_t)f.clipped].slot : m.slots[f.index];
        auto [at, fresh] = images.try_emplace(slot);
        if (fresh && slot >= 0) at->second = pictures(l.mediaUri + "#" + std::to_string(slot), 0);
        return at->second.get();
    };
    auto shade = [&](const SkV3& norm, const SkV3& pos, uint32_t baseColor, uint32_t tint, bool back) -> SkColor {
        const SkV4 n = turn.map(norm.x, norm.y, norm.z, 0);
        const float length = SkV3{n.x, n.y, n.z}.length();
        const float facing = length > 0 ? SkV3{n.x, n.y, n.z}.dot(light) / length * (back ? -1.0f : 1.0f) : 0.0f;
        const float k = std::clamp(ambient + intensity * std::max(facing, 0.0f), 0.0f, 4.0f);
        const uint32_t c = tint == 0xffffffff ? baseColor : Tinted(baseColor, tint);
        SkV3 illumination{k, k, k};
        if (lights.count) {
            const SkV4 wn = worldTurn.map(norm.x, norm.y, norm.z, 0);
            const SkV4 wp = worldPlace.map(pos.x, pos.y, pos.z, 1);
            const float side = back ? -1.0f : 1.0f;
            illumination = Illuminate(lights, {wn.x * side, wn.y * side, wn.z * side}, {wp.x + p.location.x(), wp.y + p.location.y(), wp.z + p.z});
        }
        auto lit = [&](int shift, float value) { return (U8CPU)std::min(255.0f, ((c >> shift) & 0xff) * std::clamp(value, 0.0f, 4.0f) + 0.5f); };
        return SkColorSetARGB(c >> 24, lit(16, illumination.x), lit(8, illumination.y), lit(0, illumination.z));
    };

    depth::Pass* const pass = depth::Active() && depth::Active()->target == &l ? depth::Active() : nullptr;
    std::map<SkImage*, int> sources;
    canvas->save();
    canvas->resetMatrix();
    for (size_t start = 0, end; start < faces.size(); start = end) {
        SkImage* const image = imageOf(faces[start]);
        for (end = start + 1; end < faces.size() && imageOf(faces[end]) == image;) end++;
        SkVertices::Builder builder(SkVertices::kTriangles_VertexMode, (int)(end - start) * 3, 0,
                                    SkVertices::kHasColors_BuilderFlag | (image ? SkVertices::kHasTexCoords_BuilderFlag : 0));
        if (!builder.isValid()) continue;
        SkPoint* positions = builder.positions();
        SkPoint* uvs = builder.texCoords();
        SkColor* colors = builder.colors();
        int out = 0;
        for (auto f = faces.begin() + start; f != faces.begin() + end; ++f) {
            const int part = tints.empty() ? -1 : (f->clipped >= 0 ? clipped[(size_t)f->clipped].part : m.parts[(size_t)f->index]);
            const auto tintAt = part >= 0 ? tints.find(part) : tints.end();
            const uint32_t tint = tintAt != tints.end() ? tintAt->second : 0xffffffff;
            if (f->clipped >= 0) {
                const ClipTri& ct = clipped[(size_t)f->clipped];
                for (int i = 0; i < 3; i++, out++) {
                    const ClipVertex& cv = ct.v[i];
                    positions[out] = {cv.clip.x / cv.clip.w, cv.clip.y / cv.clip.w};
                    if (uvs) uvs[out] = {cv.uv.x * image->width(), cv.uv.y * image->height()};
                    colors[out] = shade(cv.normal, cv.world, cv.color, tint, f->back);
                }
            } else {
                for (int i = 0; i < 3; i++, out++) {
                    const int v = m.triangles[f->index * 3 + i];
                    positions[out] = screen(v);
                    if (uvs) uvs[out] = {m.uvs[v * 2] * image->width(), m.uvs[v * 2 + 1] * image->height()};
                    colors[out] = shade({normalAt[v * 3], normalAt[v * 3 + 1], normalAt[v * 3 + 2]},
                                        {vertexAt[v * 3], vertexAt[v * 3 + 1], vertexAt[v * 3 + 2]}, m.colors[v], tint, f->back);
                }
            }
        }
        SkPaint paint;
        paint.setColor4f({1, 1, 1, std::clamp(alpha, 0.0f, 1.0f)});
        if (image) paint.setShader(image->makeShader(SkTileMode::kRepeat, SkTileMode::kRepeat, SkSamplingOptions(SkFilterMode::kLinear)));
        if (pass) {
            auto [at, fresh] = sources.try_emplace(image);
            if (fresh) at->second = pass->add(SkMatrix::I(), pass->styled(paint));
            for (size_t k = 0; k < end - start; k++) {
                const Face& f = faces[start + k];
                float depths[3];
                if (f.clipped >= 0) {
                    const ClipTri& ct = clipped[(size_t)f.clipped];
                    depths[0] = ct.v[0].clip.z;
                    depths[1] = ct.v[1].clip.z;
                    depths[2] = ct.v[2].clip.z;
                } else {
                    const int* corner = &m.triangles[f.index * 3];
                    depths[0] = clip[corner[0]].z;
                    depths[1] = clip[corner[1]].z;
                    depths[2] = clip[corner[2]].z;
                }
                pass->triangle(at->second, positions + k * 3, uvs ? uvs + k * 3 : nullptr, colors + k * 3, f.depth / 3, depths);
            }
            continue;
        }
        canvas->drawVertices(builder.detach(), SkBlendMode::kModulate, paint);
    }
    canvas->restore();
}

bool CollectModelGpu3d(const Layer& l, double timeMs, float alpha, const MediaPictures& pictures, gpu3d::Pass* outPass) {
    if (!outPass) return false;
    auto found = Models().find(l.mediaUri);
    if (found == Models().end() || !l.placed || !l.sight.layers || !l.sight.layer) return false;
    const Model& m = *found->second;
    if (m.positions.empty() || m.triangles.empty()) return true;

    const Placement wp = EffectivePlacement(*l.sight.layers, *l.sight.layer, timeMs);
    const float t = l.localTime(timeMs);
    const float size = l.value("size", 0, t, 200);
    const SkM44 spin = Spin(l, timeMs);
    const float sx = wp.scale.fX, sy = wp.scale.fY;
    const float sz = std::sqrt(std::fabs(sx * sy));
    const SkM44 worldRot = SkM44::Rotate({0, 0, 1}, wp.rotation * kRadians) * wp.tilt;
    const SkM44 worldMat = SkM44::Translate(wp.location.fX, wp.location.fY, wp.z) * worldRot *
                           SkM44::Scale(sx, sy, sz) * SkM44::Translate(-wp.pivot.fX, -wp.pivot.fY) *
                           spin * SkM44::Scale(size, size, size);
    const SkM44 unscale = SkM44::Scale(sx != 0 ? 1 / sx : 0, sy != 0 ? 1 / sy : 0, sz != 0 ? 1 / sz : 0);
    const SkM44 worldNormalMat = worldRot * unscale * spin;

    const LightSet lights = SceneLights(*l.sight.layers, timeMs);
    if (lights.count > 0 && outPass->lightCount == 0) {
        outPass->lightCount = std::min(lights.count, (int)outPass->lights.size());
        for (int i = 0; i < outPass->lightCount; i++) {
            const Light& src = lights.lights[(size_t)i];
            gpu3d::Light& dst = outPass->lights[(size_t)i];
            dst.type = src.type;
            dst.position = src.position;
            dst.direction = src.direction;
            dst.color = src.color;
            dst.intensity = src.intensity;
            dst.falloff = src.falloff;
        }
    }

    const float angle = l.value("lightAngle", 0, t, 135) * kRadians;
    const SkV3 defaultDir = SkV3{std::cos(angle), -std::sin(angle), -1.2f}.normalize();
    const float ambient = l.value("ambient", 0, t, 0.35f);
    const float intensity = l.value("intensity", 0, t, 1.0f);
    const float centerDepth = outPass->camera.eye.map(wp.location.fX, wp.location.fY, wp.z, 1.0f).z;
    const float clampedAlpha = std::clamp(alpha, 0.0f, 1.0f);

    const Shape shape = Posed(m, l, t, timeMs);
    const float* vertexAt = shape.positions(m);
    const float* normalAt = shape.normals(m);

    std::vector<uint32_t> tints;
    if (!l.tints.empty() && !m.parts.empty()) {
        int most = -1;
        for (const auto& [index, tint] : l.tints) most = std::max(most, index);
        most = std::min(most, *std::max_element(m.parts.begin(), m.parts.end()));
        if (most >= 0) tints.assign((size_t)most + 1, 0xffffffffu);
        for (const auto& [index, tint] : l.tints) {
            if (index >= 0 && (size_t)index < tints.size()) tints[(size_t)index] = tint;
        }
    }

    const size_t vertCount = m.positions.size() / 3;
    const size_t normCount = m.normals.size() / 3;
    const size_t uvCount = m.uvs.size() / 2;
    const size_t colorCount = m.colors.size();

    std::vector<SkV3> wPos(vertCount), wNorm(vertCount);
    for (size_t v = 0; v < vertCount; v++) {
        const SkV4 p4 = worldMat.map(vertexAt[v * 3], vertexAt[v * 3 + 1], vertexAt[v * 3 + 2], 1.0f);
        wPos[v] = {p4.x, p4.y, p4.z};
        if (v < normCount) {
            const SkV4 n4 = worldNormalMat.map(normalAt[v * 3], normalAt[v * 3 + 1], normalAt[v * 3 + 2], 0.0f);
            wNorm[v] = {n4.x, n4.y, n4.z};
        } else {
            wNorm[v] = {0.0f, 0.0f, 1.0f};
        }
    }

    std::map<int, gpu3d::MeshBatch> bySlot;
    const size_t triCount = m.triangles.size() / 3;
    for (size_t f = 0; f < triCount; f++) {
        const int a = m.triangles[f * 3 + 0];
        const int b = m.triangles[f * 3 + 1];
        const int c = m.triangles[f * 3 + 2];
        if (a < 0 || b < 0 || c < 0 ||
            (size_t)a >= vertCount || (size_t)b >= vertCount || (size_t)c >= vertCount) {
            continue;
        }
        const int slot = f < m.slots.size() ? m.slots[f] : -1;
        auto [it, inserted] = bySlot.try_emplace(slot);
        gpu3d::MeshBatch& batch = it->second;
        if (inserted) {
            if (slot >= 0) batch.texture = pictures(l.mediaUri + "#" + std::to_string(slot), 0);
            batch.opacity = clampedAlpha;
            batch.centerDepth = centerDepth;
            batch.twoSided = m.twoSided;
            batch.mirrorWinding = (sx * sy < 0.0f);
            batch.useSceneLights = lights.count > 0;
            batch.defaultLightDir = defaultDir;
            batch.defaultAmbient = ambient;
            batch.defaultIntensity = intensity;
        }
        const int part = (f < m.parts.size() && !tints.empty()) ? m.parts[f] : -1;
        const uint32_t tint = (part >= 0 && (size_t)part < tints.size()) ? tints[(size_t)part] : 0xffffffffu;

        const int corners[3] = {a, b, c};
        for (int i = 0; i < 3; i++) {
            const int v = corners[i];
            const uint32_t rawC = (size_t)v < colorCount ? m.colors[(size_t)v] : 0xffffffffu;
            const uint32_t vc = tint == 0xffffffffu ? rawC : Tinted(rawC, tint);
            gpu3d::MeshVertex mv;
            mv.x = wPos[(size_t)v].x;
            mv.y = wPos[(size_t)v].y;
            mv.z = wPos[(size_t)v].z;
            mv.nx = wNorm[(size_t)v].x;
            mv.ny = wNorm[(size_t)v].y;
            mv.nz = wNorm[(size_t)v].z;
            mv.u = (size_t)v < uvCount ? m.uvs[(size_t)v * 2 + 0] : 0.0f;
            mv.v = (size_t)v < uvCount ? m.uvs[(size_t)v * 2 + 1] : 0.0f;
            mv.a = ((vc >> 24) & 0xffu) / 255.0f;
            mv.r = ((vc >> 16) & 0xffu) / 255.0f;
            mv.g = ((vc >> 8) & 0xffu) / 255.0f;
            mv.b = (vc & 0xffu) / 255.0f;
            batch.vertices.push_back(mv);
        }
    }

    for (auto& [slot, batch] : bySlot) {
        if (!batch.vertices.empty()) {
            outPass->meshes.push_back(std::move(batch));
        }
    }
    return true;
}

}

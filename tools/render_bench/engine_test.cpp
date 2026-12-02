#include <sys/resource.h>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <random>
#include <string>
#include <vector>

#include "effects.h"
#include "scene.h"
#include "include/core/SkCanvas.h"
#include "include/core/SkData.h"
#include "include/core/SkPictureRecorder.h"
#include "include/core/SkPixmap.h"
#include "include/core/SkSurface.h"
#include "include/encode/SkPngEncoder.h"
#include "src/core/SkBase64.h"

namespace {

int failures = 0;

void Expect(bool ok, const char* what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL %s\n", what);
        failures++;
    }
}

double PeakMegabytes() {
    rusage usage{};
    getrusage(RUSAGE_SELF, &usage);
#ifdef __APPLE__
    return usage.ru_maxrss / 1048576.0;
#else
    return usage.ru_maxrss / 1024.0;
#endif
}

std::string Base64(const void* data, size_t size) {
    std::string out(SkBase64::EncodedSize(size), '\0');
    SkBase64::Encode(data, size, out.data());
    return out;
}

std::string Png(int width, int height) {
    std::vector<uint8_t> grey((size_t)width * height, 0);
    const SkPixmap pixels(SkImageInfo::Make(width, height, kGray_8_SkColorType, kOpaque_SkAlphaType), grey.data(), (size_t)width);
    const sk_sp<SkData> png = SkPngEncoder::Encode(pixels, {});
    return png ? Base64(png->data(), png->size()) : std::string();
}

std::string HeaderOnlyPng(uint32_t side) {
    std::vector<uint8_t> out = {0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    const auto big = [](std::vector<uint8_t>* to, uint32_t v) {
        for (int shift = 24; shift >= 0; shift -= 8) to->push_back((uint8_t)(v >> shift));
    };
    const auto chunk = [&](const char* type, const std::vector<uint8_t>& data) {
        big(&out, (uint32_t)data.size());
        std::vector<uint8_t> body(type, type + 4);
        body.insert(body.end(), data.begin(), data.end());
        uint32_t crc = 0xffffffffu;
        for (uint8_t b : body) {
            crc ^= b;
            for (int k = 0; k < 8; k++) crc = (crc >> 1) ^ (0xedb88320u & (0u - (crc & 1)));
        }
        out.insert(out.end(), body.begin(), body.end());
        big(&out, ~crc);
    };
    std::vector<uint8_t> header;
    big(&header, side);
    big(&header, side);
    header.insert(header.end(), {8, 6, 0, 0, 0});
    chunk("IHDR", header);
    chunk("IDAT", {0x78, 0x01, 0x01, 0x00, 0x00, 0xff, 0xff, 0x00, 0x00, 0x00, 0x01});
    chunk("IEND", {});
    return Base64(out.data(), out.size());
}

std::string AddedEffect(const std::string& png) {
    return "<effect id=\"user.fx1\" sksl=\"uniform shader image; uniform shader big; half4 main(float2 p) { return image.eval(p) * big.eval(p).a; }\">"
           "<image name=\"big\" png=\"" + png + "\"/></effect>";
}

void AddedEffectImages() {
    am::EffectRuntime runtime;
    Expect(runtime.load(AddedEffect(Png(64, 64))) == "ok", "added effect: a small image loads");
    const std::string huge = AddedEffect(HeaderOnlyPng(8192));
    const double before = PeakMegabytes();
    Expect(runtime.load(huge) == "shader error: bad image big", "added effect: an image over 1024 px is refused");
    Expect(PeakMegabytes() - before < 100, "added effect: an image over 1024 px is refused before it is decoded");
}

double OldSum(const am::Anim& a, const am::Layer& l, double seconds, float fallback) {
    const double span = std::round((l.endTime - l.startTime) * 0.12) / 120;
    double sum = 0;
    const long n = std::lround(seconds * 120);
    for (long k = 0; k <= n; k++) sum += a.get(0, (float)(k / 120.0 / span), fallback) / 120;
    for (long k = n + 1; k < 0; k++) sum -= a.get(0, (float)(k / 120.0 / span), fallback) / 120;
    return sum;
}

am::Layer Spinning(int lengthMs, const am::Anim& rpm) {
    am::Layer l;
    l.id = 7;
    l.kind = "shape";
    l.startTime = 0;
    l.endTime = lengthMs;
    am::LayerEffect spin;
    spin.id = "absent.spin";
    am::Property style;
    style.name = "style";
    style.anim.value = {1};
    am::Property speed;
    speed.name = "rpm";
    speed.anim = rpm;
    spin.props = {style, speed};
    l.effects.push_back(spin);
    return l;
}

float Turned(const am::Layer& l, double timeMs) {
    am::Placement p{};
    am::ApplyMotion(l, timeMs, &p);
    return p.rotation;
}

void SpinSums() {
    std::mt19937 rng(5);
    std::uniform_real_distribution<float> unit(-0.2f, 1.2f);
    const am::Easing::Type types[] = {am::Easing::kLinear, am::Easing::kCubicBezier, am::Easing::kBounce, am::Easing::kElastic, am::Easing::kStep};
    const int lengths[] = {100, 1000, 7000, 60000, 600000};
    int worst = 0;
    for (int trial = 0; trial < 600; trial++) {
        am::Anim rpm;
        const int n = 1 + (int)(rng() % 6);
        std::vector<float> times;
        for (int k = 0; k < n; k++) times.push_back(rng() % 5 == 0 && k ? times.back() : unit(rng));
        std::sort(times.begin(), times.end());
        if (rng() % 3 == 0) std::reverse(times.begin(), times.end());
        for (float t : times) {
            am::Keyframe key{t, {(float)(rng() % 400) - 100}, {}};
            key.easing.type = types[rng() % 5];
            if (key.easing.type == am::Easing::kCubicBezier) key.easing.p[0] = 0.42f, key.easing.p[2] = 0.58f, key.easing.p[3] = 1;
            rpm.keys.push_back(key);
        }
        const int length = lengths[rng() % 5];
        const am::Layer l = Spinning(length, rpm);
        for (int s = 0; s < 8; s++) {
            const double at = std::uniform_real_distribution<double>(0, length * 1.1)(rng);
            const double expected = std::fmod(6 * OldSum(rpm, l, std::max(0.0, (l.steppedMs(at) - l.startTime) / 1000.0), 60), 360.0);
            const double off = std::fabs(std::remainder((double)Turned(l, at) - (float)expected, 360.0));
            if (off > 1e-3) worst++;
        }
    }
    Expect(worst == 0, "spin style 1: keyed RPM sums match the per-sample sum");
    am::Anim rpm;
    rpm.keys = {{0, {10}, {}}, {0.01f, {200}, {}}};
    const am::Layer l = Spinning(600000, rpm);
    const auto start = std::chrono::steady_clock::now();
    float sink = 0;
    for (int i = 0; i < 2000; i++) sink += Turned(l, 590000 + i);
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    Expect(std::isfinite(sink) && ms < 400, "spin style 1: the cost does not grow with the clip length");
}

const char* kSoftGroup =
    "<scene width=\"1080\" height=\"1920\" fps=\"30\" totalTime=\"2000\">"
    "<embedScene id=\"1\" startTime=\"0\" endTime=\"2000\"><transform><location value=\"540,960,0\"/><scale value=\"4,4\"/></transform>"
    "<scene width=\"270\" height=\"480\" fps=\"30\" totalTime=\"2000\" precompose=\"fixedResolution\">"
    "<shape id=\"2\" startTime=\"0\" endTime=\"2000\" fillType=\"color\" s=\".circle\"><transform><location value=\"135,240,0\"/></transform>"
    "<fillColor value=\"#ffffffff\"/><property name=\"size\" type=\"vec2\" value=\"151,151\"/></shape>"
    "</scene></embedScene></scene>";

std::vector<uint8_t> Render(const am::Scene& scene, bool recorded, int width, int height) {
    const SkImageInfo info = SkImageInfo::MakeN32Premul(width, height);
    sk_sp<SkSurface> surface = SkSurfaces::Raster(info);
    const am::MediaPictures none = [](const std::string&, int64_t) { return sk_sp<SkImage>(); };
    const auto draw = [&](SkCanvas* c) {
        c->scale((float)width / scene.width, (float)height / scene.height);
        am::DrawScene(c, scene, 500, none);
    };
    surface->getCanvas()->clear(SK_ColorBLACK);
    if (recorded) {
        SkPictureRecorder recorder;
        draw(recorder.beginRecording(SkRect::MakeIWH(width, height)));
        surface->getCanvas()->drawPicture(recorder.finishRecordingAsPicture());
    } else {
        draw(surface->getCanvas());
    }
    std::vector<uint8_t> pixels(info.computeMinByteSize());
    surface->readPixels(info, pixels.data(), info.minRowBytes(), 0, 0);
    return pixels;
}

int MostApart(const std::vector<uint8_t>& a, const std::vector<uint8_t>& b) {
    int most = 0;
    for (size_t i = 0; i < a.size() && i < b.size(); i++) most = std::max(most, std::abs((int)a[i] - (int)b[i]));
    return a.size() == b.size() ? most : 255;
}

void FixedGroups() {
    am::Scene scene;
    std::string error;
    Expect(am::ParseScene(kSoftGroup, &scene, &error), "fixed group: scene parses");
    const std::vector<uint8_t> direct = Render(scene, false, 1080, 1920), recorded = Render(scene, true, 1080, 1920);
    Expect(MostApart(direct, recorded) <= 2, "fixed group: drawn through a picture recorder it keeps its fixed resolution");
    std::string big = kSoftGroup;
    const auto swap = [&](const std::string& from, const std::string& to) { big.replace(big.find(from), from.size(), to); };
    swap("width=\"270\" height=\"480\"", "width=\"8192\" height=\"8192\"");
    swap("value=\"135,240,0\"", "value=\"4096,4096,0\"");
    swap("value=\"151,151\"", "value=\"4600,4600\"");
    swap("<scale value=\"4,4\"/>", "<scale value=\"0.1,0.1\"/>");
    Expect(am::ParseScene(big, &scene, &error), "fixed group: large scene parses");
    const double before = PeakMegabytes();
    const std::vector<uint8_t> fixedLook = Render(scene, false, 540, 960);
    Expect(PeakMegabytes() - before < 160, "fixed group: an 8192 px group draws through a smaller surface");
    big = kSoftGroup;
    swap("width=\"270\" height=\"480\"", "width=\"4096\" height=\"4096\"");
    swap("value=\"135,240,0\"", "value=\"2048,2048,0\"");
    swap("value=\"151,151\"", "value=\"2300,2300\"");
    swap("<scale value=\"4,4\"/>", "<scale value=\"0.2,0.2\"/>");
    Expect(am::ParseScene(big, &scene, &error), "fixed group: half-size scene parses");
    Expect(MostApart(fixedLook, Render(scene, false, 540, 960)) <= 2, "fixed group: an 8192 px group looks like the same group made at 4096 px");
}

void HugeNumbers() {
    am::Scene scene;
    std::string error;
    Expect(am::ParseScene("<scene width=\"100\" height=\"100\"><shape id=\"1\" startTime=\"-9999999999\" endTime=\"9999999999\" s=\".circle\"/></scene>",
                          &scene, &error) && scene.layers.size() == 1, "numbers: scene parses");
    Expect(scene.layers.size() == 1 && scene.layers[0].startTime == INT32_MIN && scene.layers[0].endTime == INT32_MAX,
           "numbers: integers past the int range are clamped, not wrapped");
}

}

int main() {
    FixedGroups();
    AddedEffectImages();
    SpinSums();
    HugeNumbers();
    std::printf("engine_test: %d failures\n", failures);
    return failures ? 1 : 0;
}

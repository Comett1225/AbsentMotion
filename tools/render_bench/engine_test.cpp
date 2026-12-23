#include <sys/resource.h>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <random>
#include <string>
#include <vector>

#include "drawing.h"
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

SkColor At(const std::vector<uint8_t>& rgba, int width, int x, int y) {
    const uint8_t* p = &rgba[((size_t)y * width + x) * 4];
    return SK_R32_SHIFT == 0 ? SkColorSetARGB(p[3], p[0], p[1], p[2]) : SkColorSetARGB(p[3], p[2], p[1], p[0]);
}

bool Near(SkColor c, int r, int g, int b) {
    return std::abs((int)SkColorGetR(c) - r) < 12 && std::abs((int)SkColorGetG(c) - g) < 12 && std::abs((int)SkColorGetB(c) - b) < 12;
}

std::string Boxed(const std::string& inside, const std::string& transform = "") {
    return "<scene width=\"200\" height=\"200\" fps=\"30\" totalTime=\"1000\"><shape id=\"1\" startTime=\"0\" endTime=\"1000\" fillType=\"color\" s=\".rect\">"
           "<transform><location value=\"100,100,0\"/>" + transform + "</transform><fillColor value=\"#ff0000ff\"/><property name=\"size\" type=\"vec2\" value=\"50,50\"/>" +
           inside + "</shape></scene>";
}

void PaintOnLayers() {
    am::Scene scene;
    std::string error;
    const std::string paint = "<paint><stroke color=\"#ffff0000\" width=\"10.0\" type=\"pen\" points=\"-80.00,-20.00,1.00;80.00,-20.00,1.00\"/>"
                              "<stroke color=\"#ffffffff\" width=\"16.0\" type=\"eraser\" points=\"20.00,-80.00,1.00;20.00,80.00,1.00\"/></paint>";
    Expect(am::ParseScene(Boxed(paint), &scene, &error) && scene.layers.size() == 1 && scene.layers[0].paint.size() == 2, "paint: strokes parse into the layer");
    const std::vector<uint8_t> direct = Render(scene, false, 200, 200);
    Expect(Near(At(direct, 200, 100, 80), 255, 0, 0), "paint: the pen stroke draws over the layer");
    Expect(Near(At(direct, 200, 100, 120), 0, 0, 255), "paint: the layer shows where nothing was painted");
    Expect(Near(At(direct, 200, 120, 120), 0, 0, 0), "paint: the eraser removes the layer's own pixels");
    Expect(Near(At(direct, 200, 30, 80), 0, 0, 0), "paint: strokes stay inside the layer's box");
    Expect(MostApart(direct, Render(scene, true, 200, 200)) <= 2, "paint: a picture recorder draws the same");
    Expect(am::ParseScene(Boxed(paint, "<opacity value=\"0.5\"/>"), &scene, &error), "paint: faded scene parses");
    Expect(Near(At(Render(scene, false, 200, 200), 200, 100, 80), 128, 0, 0), "paint: opacity fades the layer and its paint as one picture");
}

std::string Brushed(const std::string& look) {
    std::string points;
    for (int x = -80; x <= 80; x += 8) points += std::to_string(x) + ".00,0.00,1.00;";
    return "<scene width=\"200\" height=\"200\" fps=\"30\" totalTime=\"1000\"><drawing id=\"1\" startTime=\"0\" endTime=\"1000\" fillType=\"none\">"
           "<transform><location value=\"100,100,0\"/></transform><stroke color=\"#ffffffff\" width=\"30.0\" type=\"brush\" points=\"" + points + "\" " + look + "/></drawing></scene>";
}

void BrushLooks() {
    am::Scene scene;
    std::string error;
    Expect(am::ParseScene(Brushed("hardness=\"0.00\" brush=\"soft\" minSize=\"0.600\" spacing=\"0.080\" flow=\"0.300\" fade=\"0.600\""), &scene, &error) &&
           scene.layers.size() == 1 && scene.layers[0].strokes.size() == 1 && scene.layers[0].strokes[0].brushed, "brushes: a soft stroke parses");
    const std::vector<uint8_t> soft = Render(scene, false, 200, 200);
    const int middle = SkColorGetR(At(soft, 200, 100, 100)), edge = SkColorGetR(At(soft, 200, 100, 112));
    Expect(middle > 150 && edge < middle - 60, "brushes: soft dabs are strong in the middle and fade to the edge");
    Expect(MostApart(soft, Render(scene, true, 200, 200)) <= 2, "brushes: stamped dabs draw the same through a picture recorder");
    Expect(am::ParseScene(Brushed("hardness=\"0.80\" brush=\"pencil\" minSize=\"0.700\" spacing=\"0.080\" flow=\"0.600\" fade=\"0.700\" grain=\"0.600\" grainSize=\"1.200\""), &scene, &error),
           "brushes: a pencil stroke parses");
    const std::vector<uint8_t> pencil = Render(scene, false, 200, 200);
    int low = 255, high = 0;
    for (int x = 40; x <= 160; x++) {
        const int v = SkColorGetR(At(pencil, 200, x, 100));
        low = std::min(low, v);
        high = std::max(high, v);
    }
    Expect(high > 200 && high - low > 60, "brushes: pencil grain breaks up the stroke");
    Expect(am::ParseScene(Brushed(""), &scene, &error), "brushes: a classic stroke parses");
    const std::vector<uint8_t> classic = Render(scene, false, 200, 200);
    Expect(am::ParseScene(Brushed("brush=\"hard\" minSize=\"1.000\""), &scene, &error), "brushes: a hard stroke parses");
    Expect(MostApart(classic, Render(scene, false, 200, 200)) == 0, "brushes: a hard brush at full pressure is the classic brush");
}

void BrushMasks() {
    am::Scene scene;
    std::string error;
    const std::string strokes = "<stroke color=\"#ffffffff\" width=\"20.0\" type=\"pen\" points=\"-80.00,0.00,1.00;80.00,0.00,1.00\"/>"
                                "<stroke color=\"#ffffffff\" width=\"10.0\" type=\"eraser\" points=\"0.00,-80.00,1.00;0.00,80.00,1.00\"/>";
    Expect(am::ParseScene(Boxed("<brushMask>" + strokes + "</brushMask>"), &scene, &error) && scene.layers.size() == 1 &&
           scene.layers[0].brushMask.strokes.size() == 2 && am::BrushMasked(scene.layers[0]), "mask: strokes parse into the layer");
    const std::vector<uint8_t> masked = Render(scene, false, 200, 200);
    Expect(Near(At(masked, 200, 75, 100), 0, 0, 0), "mask: the brush hides the layer");
    Expect(Near(At(masked, 200, 100, 100), 0, 0, 255), "mask: the restore brush brings it back");
    Expect(Near(At(masked, 200, 75, 75), 0, 0, 255), "mask: the rest of the layer stays");
    Expect(MostApart(masked, Render(scene, true, 200, 200)) <= 2, "mask: a picture recorder draws the same");
    Expect(am::TopLayerAt(scene, 500, 75, 100, [](const std::string&, int64_t) { return sk_sp<SkImage>(); }) == 0, "mask: a hidden part is not picked");
    Expect(am::ParseScene(Boxed("<brushMask invert=\"true\">" + strokes + "</brushMask>"), &scene, &error), "mask: inverted scene parses");
    const std::vector<uint8_t> cut = Render(scene, false, 200, 200);
    Expect(Near(At(cut, 200, 75, 100), 0, 0, 255) && Near(At(cut, 200, 75, 75), 0, 0, 0), "mask: inverted keeps only the painted part");
    Expect(am::ParseScene(Boxed("<brushMask on=\"false\">" + strokes + "</brushMask>"), &scene, &error) && !am::BrushMasked(scene.layers[0]), "mask: switched off");
    Expect(Near(At(Render(scene, false, 200, 200), 200, 75, 100), 0, 0, 255), "mask: switched off shows the whole layer");
}

void SpriteControllers() {
    auto solid = [](uint8_t r, uint8_t g, uint8_t b) -> sk_sp<SkImage> {
        SkImageInfo info = SkImageInfo::Make(4, 4, kRGBA_8888_SkColorType, kPremul_SkAlphaType);
        std::vector<uint8_t> px(4 * 4 * 4);
        for (size_t i = 0; i < px.size(); i += 4) { px[i] = r; px[i + 1] = g; px[i + 2] = b; px[i + 3] = 255; }
        return SkImages::RasterFromData(info, SkData::MakeWithCopy(px.data(), px.size()), 16);
    };
    auto split = []() -> sk_sp<SkImage> {
        SkImageInfo info = SkImageInfo::Make(4, 4, kRGBA_8888_SkColorType, kPremul_SkAlphaType);
        std::vector<uint8_t> px(4 * 4 * 4, 255);
        for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) {
            const size_t i = (size_t)(y * 4 + x) * 4;
            px[i] = x < 2 ? 255 : 0;
            px[i + 1] = 0;
            px[i + 2] = x < 2 ? 0 : 255;
            px[i + 3] = 255;
        }
        return SkImages::RasterFromData(info, SkData::MakeWithCopy(px.data(), px.size()), 16);
    };
    std::map<std::string, sk_sp<SkImage>> bank = {
        {"idle", solid(255, 255, 255)},
        {"r0", solid(255, 0, 0)},
        {"r1", solid(255, 160, 0)},
        {"l0", solid(0, 0, 255)},
        {"l1", solid(0, 200, 255)},
        {"u0", solid(0, 255, 0)},
        {"sheet", split()},
    };
    am::MediaPictures pics = [&](const std::string& uri, int64_t) -> sk_sp<SkImage> {
        auto it = bank.find(uri);
        return it == bank.end() ? nullptr : it->second;
    };
    const std::string xml =
        "<scene width=\"200\" height=\"200\" fps=\"30\" totalTime=\"4000\" bgcolor=\"#ff000000\">"
        "<shape id=\"1\" s=\".rect\" startTime=\"0\" endTime=\"4000\" fillType=\"media\" fillImage=\"idle\">"
        "<transform><location>"
        "<kf t=\"0.0\" v=\"40,100,0\"/>"
        "<kf t=\"0.25\" v=\"160,100,0\"/>"
        "<kf t=\"0.50\" v=\"160,100,0\"/>"
        "<kf t=\"0.75\" v=\"40,100,0\"/>"
        "<kf t=\"1.0\" v=\"40,40,0\"/>"
        "</location></transform>"
        "<property name=\"size\" type=\"vec2\" value=\"20,20\"/>"
        "<property name=\"spriteState\" type=\"float\"><kf t=\"0.0\" v=\"0\"/><kf t=\"0.9\" v=\"1\"/></property>"
        "<effect id=\"absent.spritecontroller\" hidden=\"false\"><property name=\"moveFrom\" type=\"float\" value=\"15\"/>"
        "<spriteState id=\"idle\" name=\"Idle\" trigger=\"idle\" fps=\"4\" loop=\"true\"><spriteFrame uri=\"idle\"/></spriteState>"
        "<spriteState id=\"right\" name=\"Right\" trigger=\"right\" fps=\"4\" loop=\"true\"><spriteFrame uri=\"r0\"/><spriteFrame uri=\"r1\"/></spriteState>"
        "<spriteState id=\"left\" name=\"Left\" trigger=\"left\" fps=\"4\" loop=\"true\"><spriteFrame uri=\"l0\"/><spriteFrame uri=\"l1\"/></spriteState>"
        "<spriteState id=\"up\" name=\"Up\" trigger=\"up\" fps=\"4\" loop=\"true\"><spriteFrame uri=\"u0\"/></spriteState>"
        "</effect></shape></scene>";
    am::Scene scene;
    std::string error;
    Expect(am::ParseScene(xml, &scene, &error) && scene.layers.size() == 1 && scene.layers[0].sprite, "sprite: parses controller");
    auto drawAt = [&](double ms) {
        std::vector<uint8_t> rgba(200 * 200 * 4);
        SkImageInfo info = SkImageInfo::Make(200, 200, kRGBA_8888_SkColorType, kPremul_SkAlphaType);
        sk_sp<SkSurface> s = SkSurfaces::Raster(info);
        s->getCanvas()->clear(SK_ColorBLACK);
        am::DrawScene(s->getCanvas(), scene, ms, pics);
        s->readPixels(info, rgba.data(), 200 * 4, 0, 0);
        return rgba;
    };
    const auto r0 = drawAt(100);
    Expect(Near(At(r0, 200, 52, 100), 255, 0, 0), "sprite: moving right frame 0 draws r0");
    const auto r1 = drawAt(350);
    Expect(Near(At(r1, 200, 82, 100), 255, 160, 0), "sprite: moving right frame 1 draws r1");
    const auto stopR = drawAt(1500);
    Expect(Near(At(stopR, 200, 160, 100), 255, 0, 0), "sprite: stopping holds last direction frame 0");
    const auto l0 = drawAt(2100);
    Expect(Near(At(l0, 200, 148, 100), 0, 0, 255), "sprite: moving left frame 0 draws l0");
    const auto l1 = drawAt(2350);
    Expect(Near(At(l1, 200, 118, 100), 0, 200, 255), "sprite: moving left frame 1 draws l1");
    const auto u0 = drawAt(3200);
    Expect(Near(At(u0, 200, 40, 88), 0, 255, 0), "sprite: moving up draws u0");
    const auto manual = drawAt(3800);
    Expect(Near(At(manual, 200, 40, 52), 255, 255, 255), "sprite: manual keyframe overrides auto movement");

    const std::string mirrorXml =
        "<scene width=\"100\" height=\"100\" fps=\"30\" totalTime=\"1000\" bgcolor=\"#ff000000\">"
        "<shape id=\"1\" s=\".rect\" startTime=\"0\" endTime=\"1000\" fillType=\"media\" fillImage=\"sheet\">"
        "<transform><location><kf t=\"0.0\" v=\"80,50,0\"/><kf t=\"1.0\" v=\"20,50,0\"/></location></transform>"
        "<property name=\"size\" type=\"vec2\" value=\"20,20\"/>"
        "<effect id=\"absent.spritecontroller\" hidden=\"false\"><property name=\"directions\" type=\"float\" value=\"1\"/><property name=\"moveFrom\" type=\"float\" value=\"10\"/>"
        "<spriteState id=\"right\" name=\"Right\" trigger=\"right\" fps=\"4\" loop=\"true\"><spriteFrame uri=\"sheet\"/></spriteState>"
        "</effect></shape></scene>";
    am::Scene mirrorScene;
    Expect(am::ParseScene(mirrorXml, &mirrorScene, &error), "sprite: mirror scene parses");
    std::vector<uint8_t> mrgba(100 * 100 * 4);
    SkImageInfo minfo = SkImageInfo::Make(100, 100, kRGBA_8888_SkColorType, kPremul_SkAlphaType);
    sk_sp<SkSurface> ms = SkSurfaces::Raster(minfo);
    ms->getCanvas()->clear(SK_ColorBLACK);
    am::DrawScene(ms->getCanvas(), mirrorScene, 500, pics);
    ms->readPixels(minfo, mrgba.data(), 100 * 4, 0, 0);
    Expect(Near(At(mrgba, 100, 42, 50), 0, 0, 255) && Near(At(mrgba, 100, 58, 50), 255, 0, 0), "sprite: auto-mirrors right sprite when moving left");
}

}

int main() {
    PaintOnLayers();
    BrushLooks();
    BrushMasks();
    FixedGroups();
    AddedEffectImages();
    SpinSums();
    HugeNumbers();
    SpriteControllers();
    std::printf("engine_test: %d failures\n", failures);
    return failures ? 1 : 0;
}

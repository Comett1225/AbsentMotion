#pragma once

#include <cmath>
#include <cstdint>
#include <string>
#include <iosfwd>
#include <vector>
#include <functional>
#include <map>
#include <memory>
#include <array>

#include "depth.h"
#include "easing.h"
#include "frames.h"
#include "xml.h"
#include "include/core/SkM44.h"
#include "include/core/SkBlendMode.h"
#include "include/core/SkColor.h"
#include "include/core/SkMatrix.h"
#include "include/core/SkPath.h"
#include "include/core/SkImage.h"

class SkCanvas;
class SkImageFilter;

namespace am {

using MediaPictures = std::function<sk_sp<SkImage>(const std::string&, int64_t)>;

struct Keyframe {
    float t;
    std::vector<float> v;
    Easing easing;
};

struct LinkContext;

struct ValueLink {
    int component = 0, sourceComponent = 0, effect = -1, slot = 0;
    int64_t layer = 0;
    std::string kind, property;
    float multiply = 1, add = 0, delay = 0, fallback = 0;
};

struct Anim {
    std::vector<float> value;
    std::vector<Keyframe> keys;
    Keyframe lead;
    bool hasLead = false;
    bool extend = false;
    std::vector<ValueLink> links;
    std::shared_ptr<const LinkContext> linkContext;
    int linkStart = 0, linkEnd = 0, linkRole = 0;
    int64_t linkOwner = 0;
    int loopMode = 0;
    float loopPause = 0;

    bool empty() const { return value.empty() && keys.empty() && links.empty(); }
    float get(int i, float t, float fallback) const;
    bool steady(float from, float to) const;
};

struct Property {
    std::string name, type;
    Anim anim;
    std::string text;
};

struct Stroke {
    bool present = false;
    std::string direction;
    bool enabled = true;
    std::string cap = "round", join = "bevel", start = "none", end = "none";
    float endSize = 1.0f;
    Anim color, size;
};

struct Edge {
    bool enabled = true;
    std::string direction;
    Anim color, size, opacity, hardness, offset;
};

struct Gradient {
    bool present = false;
    std::string type = "linear";
    float startColor[4] = {1, 0, 0, 0}, endColor[4] = {1, 1, 1, 1};
    float start[2] = {0, 0}, end[2] = {1, 1};
};

struct TextLayout;

struct Camera {
    bool orthographic = false;
    bool focusBlur = false, fog = false;
    Anim fov;
    Anim focusStrength, focusDepth, focusDistance;
    Anim fogColor, fogNear, fogFar;
};

struct LayerEffect {
    std::string id;
    bool hidden = false, locallyApplied = false, toChildren = false;
    int64_t owner = 0;
    int ownerStart = 0;
    std::vector<Property> props;

    float value(const char* name, float t, float fallback) const;
    const Property* prop(const char* name) const;
};

struct FreehandStroke {
    int tool = 0;
    float width = 5, color[4] = {1, 1, 1, 1}, hardness = 1;
    bool brushed = false;
    float minSize = 0, curve = 1, spacing = 0, flow = 1, fade = 0, grain = 0, grainSize = 1;
    sk_sp<SkImage> tip, texture;
    SkPath geometry;
    bool filled = false;
    std::vector<SkPoint> points;
    std::vector<float> radius, alpha;
};

struct BrushMask {
    std::vector<FreehandStroke> strokes;
    bool on = true, invert = false;
};

struct PathKnot {
    Anim p, in, out;
    bool hasIn = false, hasOut = false;
};
struct PathContour {
    SkPath path;
    bool exclude = false, closed = false, evenOdd = false;
    std::vector<PathKnot> knots;
};

struct Retiming {
    std::string method = "off";
    int length = 0, in = 0, out = 0, hostFps = 30, cut = 0, clock = -1;
    double fps = 30;
    float speed = 1.0f;
};

struct Layer;

struct Sight {
    const std::vector<Layer>* layers = nullptr;
    const Layer* layer = nullptr;
    const Layer* camera = nullptr;
    int width = 0, height = 0;
    bool depthOrder = false;
    int run = 0;
    float depth = 0;
    std::vector<depth::Cut> cuts;
};

struct MediaCrop {
    float left = 0, top = 0, right = 1, bottom = 1;
};

struct LiveBoneDynamics {
    float stiffness, damping, delayMs;
};

struct SpriteFrame {
    std::string uri;
    MediaCrop crop;
    bool hasCrop = false;
};

struct SpriteState {
    std::string id, name, trigger;
    float fps = 8.0f;
    bool loop = true;
    bool flipX = false;
    std::vector<SpriteFrame> frames;
};

struct SpriteController {
    std::string mode = "auto4";
    float threshold = 20.0f;
    std::string idleMode = "lastDir";
    bool pixelArt = true;
    std::vector<SpriteState> states;
};

struct ResolvedSprite {
    bool active = false;
    std::string uri;
    MediaCrop crop;
    bool hasCrop = false;
    bool flipX = false;
    bool pixelArt = false;
    int stateIndex = -1;
    int frameIndex = 0;
};

struct Layer {
    int64_t id = 0;
    int64_t noiseId = 0;
    std::string kind;
    std::string label, shape, fillType, outlineShape;
    std::string mediaUri, mediaFillMode;
    MediaCrop mediaCrop;
    int startTime = 0, endTime = 0;
    bool hidden = false, video = false, force3d = false, mixPieces = true, alight = false;
    Anim location, pivot, scale, rotation, skew, opacity, fillColor, tilt;
    Anim locationX, locationY, locationZ, tiltX, tiltY;
    bool hasLocationX = false, hasLocationY = false, hasLocationZ = false, hasTiltX = false, hasTiltY = false;
    std::vector<Property> props;
    std::shared_ptr<const LiveBoneDynamics> liveBones;
    std::shared_ptr<const SpriteController> sprite;
    std::vector<LayerEffect> effects;
    Stroke stroke;
    std::shared_ptr<TextLayout> text;
    std::vector<float> textGlyphs;
    SkPath outline;
    std::vector<Edge> borders;
    Edge shadow;
    Gradient gradient;
    std::string blending;
    bool premulBlend = false;
    bool clippingMask = false;
    bool ignoresCamera = false;
    int64_t parent = 0;
    int64_t pathLayer = 0;
    std::shared_ptr<std::vector<Layer>> children;
    const std::vector<Layer>& inner() const;
    int innerWidth = 0, innerHeight = 0;
    uint32_t innerBackground = 0;
    Retiming retiming;
    Anim frame;
    bool fixedPrecompose = false;
    std::vector<PathContour> contours;
    bool keyedPoints = false;
    bool outlineEdited = false;
    std::vector<FreehandStroke> strokes, paint;
    BrushMask brushMask;
    Camera camera;
    std::string lightType;
    std::vector<std::pair<int, uint32_t>> tints;
    Anim steps;
    bool stepMiddle = false;
    bool placed = false;
    bool projected = false;
    Sight sight;

    float value(const char* name, int i, float t, float fallback) const;

    const Property* prop(const char* name) const;
    const LayerEffect* effect(const char* id) const;
    bool activeAt(double timeMs) const {
        if (hidden) return false;
        if (!alight || endTime <= startTime) return timeMs >= startTime && timeMs < endTime + 1.0;
        const double perMs = std::max(1, retiming.hostFps) / 1000.0;
        const double middle = std::floor(timeMs * perMs + 0.1) + 0.5;
        return startTime * perMs < middle && middle <= endTime * perMs;
    }
    float stepRate(double timeMs) const {
        if (steps.empty() || endTime <= startTime) return 0;
        return steps.get(0, (float)((timeMs - startTime) / (endTime - startTime)), 0);
    }
    double steppedMs(double timeMs) const {
        const float fps = stepRate(timeMs);
        return fps > 0 ? (stepMiddle ? MiddleMs(timeMs, startTime, fps) : HeldMs(timeMs, startTime, fps)) : timeMs;
    }
    float localTime(double timeMs) const {
        return endTime > startTime ? (float)((steppedMs(timeMs) - startTime) / (endTime - startTime)) : 0.0f;
    }
    float locationAxis(int axis, float t) const {
        if (axis == 0 && hasLocationX) return locationX.get(0, t, 0);
        if (axis == 1 && hasLocationY) return locationY.get(0, t, 0);
        if (axis == 2 && hasLocationZ) return locationZ.get(0, t, 0);
        return location.get(axis, t, 0);
    }
    float tiltAxis(int axis, float t) const {
        if (axis == 0 && hasTiltX) return tiltX.get(0, t, 0);
        if (axis == 1 && hasTiltY) return tiltY.get(0, t, 0);
        return tilt.get(axis, t, 0);
    }
};

inline const std::vector<Layer>& Layer::inner() const {
    static const std::vector<Layer> none;
    return children ? *children : none;
}

struct Placement {
    SkPoint location, pivot, scale;
    float rotation, z;
    SkM44 tilt, space, turn;
};

struct Light {
    int type = 0;
    SkV3 position, direction, color;
    float intensity = 1, falloff = 0;
};

struct LightSet {
    std::array<Light, 4> lights;
    int count = 0;
};

struct PieceView {
    SkV3 origin, shift{0, 0, 0};
    float unit = 1;
    SkM44 turn, lens;
    bool tilted = false;
};

LightSet SceneLights(const std::vector<Layer>& layers, double timeMs);
SkV3 Illuminate(const LightSet& lights, SkV3 normal, SkV3 position);

struct Echo {
    int count = 0;
    float seconds = 0, alpha = 1;
    bool atop = false, standard = false;
};

struct TimeSlice {
    int count = 0, direction = 0;
    float frames = 0;
};

struct ShutterBlur {
    float angle = 0;
    int samples = 0;
    bool fast = false;
    bool adaptive = false;
    bool trailing = false;
    bool anyTime = false;
    bool position = true, scale = true, rotation = true;
};

bool MotionEffect(const std::string& id);
bool TilesEffect(const std::string& id);
bool TextEffect(const std::string& id);
bool DrawingEffect(const std::string& id);
const Anim* StrokeRecolor(const Layer& layer);
bool ShutterBlurOf(const Layer& layer, double timeMs, ShutterBlur* blur);
void SetFastShutterBlur(bool fast);
bool FastShutterBlur();
void SetShutterAnyTime(bool on);
bool ShutterAnyTime();
sk_sp<SkImageFilter> SmearFilter(SkVector moved);
void ApplyMotion(const Layer& layer, double timeMs, Placement* placement, size_t from = 0);
void ParentTerms(const Layer& layer, double timeMs, const Placement& parent, SkPoint* scale, float* rotation);
void ParentRoll(const Layer& layer, double timeMs, Placement* own);
float MotionOpacity(const Layer& layer, double timeMs);
bool EchoOf(const Layer& layer, double timeMs, Echo* echo);
bool TimeSliceOf(const Layer& layer, double timeMs, TimeSlice* slice);
bool FollowsPath(const Layer& layer);
bool UsesLegacyPathCoordinates(const Layer& layer, double timeMs);
SkPath PathFromTop(const Layer& layer, double timeMs, const SkPath& path);
bool TextGuideBelow(const Layer& layer, float t, SkPath* path);
void FollowPath(const Layer& layer, double timeMs, const SkPath& path, Placement* placement);
void ParseSteps(Layer* layer);

struct RepeatCopy {
    SkMatrix outer = SkMatrix::I(), local = SkMatrix::I();
    double shiftMs = 0;
    float alpha = 1, tinted = 0;
    SkColor4f tint = {1, 1, 1, 1};
    SkBlendMode tintMode = SkBlendMode::kSrcIn, mode = SkBlendMode::kSrcOver;
};

struct RepeatSpace {
    SkPoint anchor = {0, 0}, pivot = {0, 0};
    SkMatrix layer = SkMatrix::I();
    SkPath below;
    float width = 0, height = 0, radius = 0;
};

bool RepeatEffect(const std::string& id);
bool ParticleEffect(const std::string& id);
bool HasRepeat(const Layer& layer);
bool RepeatsAlongPath(const Layer& layer);
void RepeatCopies(const Layer& layer, double timeMs, const RepeatSpace& space, std::vector<RepeatCopy>* copies);

struct Scene {
    int width = 0, height = 0, fps = 30, totalTime = 0;
    bool depthOrder = false, pieceOrder = false;
    uint32_t bgColor = 0;
    std::vector<Layer> layers;
    std::map<std::string, int> mediaOrientation;
    std::vector<double> beats;

    const Layer* layer(int64_t id) const;
};

bool PropertyNumbers(const Layer& layer, int effect, const std::string& name, double timeMs, float values[3]);
struct SceneKeys {
    std::vector<uint64_t> layers;
    int fps = 0;
};

bool ParseScene(const std::string& xml, Scene* scene, std::string* error);
bool ParseScene(const std::string& xml, Scene* scene, std::string* error, SceneKeys* keys);
bool ParseScene(std::istream& source, Scene* scene, std::string* error);
Anim ParseAnimNode(const XmlNode* node);
void ParseStyle(const XmlNode& node, Layer* layer);
Placement EffectivePlacement(const std::vector<Layer>& siblings, const Layer& layer, double timeMs);
const Layer* ActiveCamera(const std::vector<Layer>& layers, double timeMs);
double NestedTime(const Layer& group, double timeMs);
double RetimedTime(const Retiming& r, int startTime, int endTime, double at);
void SetCameraView(bool on);
SkMatrix PlaneMatrix(const std::vector<Layer>& layers, const Layer& layer, int width, int height, double timeMs, bool depthOrder = false);
bool CameraViewOn();
bool CameraFrame(const std::vector<Layer>& layers, const Layer& camera, int width, int height, double timeMs, SkPoint corners[4], bool depthOrder = false);
bool SeeLayers(const std::vector<Layer>& layers, int width, int height, bool top, int fps, double timeMs, bool depthOrder, std::vector<Layer>* seen,
               bool pieces = false);
bool SeenPlacement(const Layer& layer, double timeMs, Placement* placement, bool flat = false);
void SeenPieces(const Layer& layer, double timeMs, SkPoint center, const SkM44& orientation, PieceView* view);
bool SeenFlat(const Layer& layer, double timeMs, depth::Flat* flat);
void SplitSeen(std::vector<Layer>* seen, double timeMs);
float DepthPerPixel(const Layer& layer, double timeMs);
SkMatrix WorldMatrix(const Scene& scene, const Layer& layer, double timeMs);
int64_t TopLayerAt(const Scene& scene, double timeMs, float x, float y, const MediaPictures& masks);
SkRect SelectionBounds(const Layer& layer, double timeMs, const SkMatrix& matrix);
SkRect DrawnBounds(const Layer& layer, double timeMs, const SkMatrix& matrix, size_t before = SIZE_MAX);
struct LayerEffects;
bool SelectionQuad(const Scene& scene, const Layer& layer, double timeMs, SkPoint corners[4], const LayerEffects* effects = nullptr);
bool ContentIconBounds(const Layer& layer, SkRect* bounds);
void DrawContentIcon(SkCanvas* canvas, const Layer& layer, const MediaPictures& pictures);
void DrawLayerList(SkCanvas* canvas, const Scene& scene, const std::vector<Layer>& layers, double timeMs, const MediaPictures& pictures);

SkPath ShapePath(const Layer& layer, float t, bool rounded = true);
bool ShapeOutlineSvg(const std::string& sceneXml, float t, bool rounded, std::string* svg);
SkRect CroppedBox(const Layer& layer, float t, size_t before);
SkPath Cropped(const Layer& layer, float t, const SkPath& path, size_t before = SIZE_MAX);
SkPath StrokePath(const Layer& layer, const SkPath& path, float t);
SkPath OutlineAt(const Layer& layer, float t);
SkMatrix LayerMatrix(const Layer& layer, float t);

SkRect MediaSourceRect(const Layer& layer, int width, int height);
SkRect MediaRect(const Layer& layer, const SkRect& bounds, float width, float height);
ResolvedSprite ResolveSprite(const std::vector<Layer>* siblings, const Layer& layer, double timeMs);
void DrawMedia(SkCanvas* canvas, const Layer& layer, const SkPath& path, float opacity,
               const MediaPictures& pictures, float t = -1, double timeMs = -1);

struct ModelSkin {
    std::vector<int> parents, ids, jointBones, joints;
    std::vector<float> locals, inverseBinds, bind, bindNormals, weights;
    SkM44 normalise;
};
struct Model {
    std::vector<float> positions, normals, uvs;
    std::vector<uint32_t> colors;
    std::vector<int> triangles, slots, parts;
    bool twoSided = false;
    std::shared_ptr<const ModelSkin> skin;
};
bool SetModelParts(Model* model, std::vector<int> parts, std::vector<int> skinInts, std::vector<float> skinFloats);
void SetModel(const std::string& uri, std::shared_ptr<const Model> model);
void DrawModel(SkCanvas* canvas, const Layer& layer, double timeMs, float alpha, const MediaPictures& pictures);
SkRect ModelBounds(const Layer& layer, double timeMs);
size_t ModelFaces(const Layer& layer);
std::vector<float> ModelJoints(const std::vector<Layer>& layers, const Layer& layer, int width, int height, double timeMs, bool depthOrder);
Layer Sighted(const std::vector<Layer>& layers, const Layer& layer, int width, int height, double timeMs, bool depthOrder);
struct LayerEffects {
    std::function<bool(const Layer&)> active;
    std::function<bool(const Layer&)> lifted;
    std::function<bool(const Layer&, double)> spills;
    std::function<bool(const Layer&)> behind;
    std::function<float(const Layer&, double)> reach;
    std::function<bool(const Layer&)> wraps;
    std::function<bool(SkCanvas*, const Scene&, const Layer&, double, const SkRect&, const SkMatrix&, const std::function<void(SkCanvas*)>&,
                       const std::function<void(SkCanvas*)>&, const std::function<void(SkCanvas*)>&)> draw;
    std::function<bool(const Layer&, float, float)> steady;
    std::function<sk_sp<SkImage>(const sk_sp<SkImage>&, bool)> upload;
    std::function<sk_sp<SkImage>(const std::string&, int64_t, int, float)> past;
    std::function<sk_sp<SkImage>(const std::string&, int64_t, int, int)> slice;
    std::function<bool(const Layer&, double, SkPoint*)> turn;
};
void DrawScene(SkCanvas* canvas, const Scene& scene, double timeMs, const MediaPictures& pictures,
               const LayerEffects* effects = nullptr);
void SetLayerEffects(const LayerEffects* effects, const Scene* scene, bool world = false);
int ProjectFps();
SkSize ProjectSize();
const std::vector<Layer>* EffectSiblings();
class SceneScope {
public:
    explicit SceneScope(const Scene& scene);
    ~SceneScope();
private:
    const Scene* fPrevious;
};
void SetLayerBreak(const std::function<void()>* each);
const std::function<void()>* LayerBreak();
constexpr uint64_t kSmallMemoryBytes = 5ull << 30;
void SetMemoryTight(bool tight);
bool MemoryTight();
void SetPreviewSettle(const std::function<void()>* settle);
void StopPreview();
int64_t LayerWork();
void NoteWork();
void NoteOrientedEffect(const std::string& id, bool oriented = true);
bool WorldView();
bool InsideGroup();
bool EffectOwnerMatrix(int64_t owner, double timeMs, SkMatrix* matrix);

}

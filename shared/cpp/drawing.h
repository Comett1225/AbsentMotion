#pragma once

#include <string>
#include <vector>

#include "scene.h"
#include "xml.h"

class SkCanvas;

namespace am {

void ParseStrokes(const XmlNode& drawing, Layer* layer);
void ParsePaint(const XmlNode& node, Layer* layer);
void DrawDrawing(SkCanvas* canvas, const Layer& layer, float opacity, float t);
void DrawPaint(SkCanvas* canvas, const Layer& layer);
bool BrushMasked(const Layer& layer);
bool BrushMaskHides(const Layer& layer, SkPoint local);
void DrawBrushMask(SkCanvas* canvas, const Layer& layer);
SkPath DrawingBounds(const Layer& layer);
SkPath DrawingStrokes(const Layer& layer);
SkPath DrawingProgressPath(const Layer& layer, const SkPath& path, float t);
SkPath TaperedStroke(const Layer& layer, const SkPath& path, float width, float t);
bool DrawingContains(const Layer& layer, SkPoint local);

constexpr int kPointEdit = 1 << 28;
void DrawPointEdit(SkCanvas* canvas, const Layer& layer, const SkMatrix& toTarget, float px, int code, float t);

std::string OutlineSvg(const SkPath& path);

struct Piece {
    SkPathVerb verb;
    SkPoint c1, c2, p;
};
std::vector<Piece> Pieces(const SkPath& path);

void ClearBrushImages();

}

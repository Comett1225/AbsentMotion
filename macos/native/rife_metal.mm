#import <Metal/Metal.h>
#import <MetalPerformanceShadersGraph/MetalPerformanceShadersGraph.h>
#include <TargetConditionals.h>

#include <climits>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#include "net.h"
#include "layer/binaryop.h"
#include "layer/concat.h"
#include "layer/convolution.h"
#include "layer/crop.h"
#include "layer/deconvolution.h"
#include "layer/eltwise.h"
#include "layer/interp.h"
#include "layer/memorydata.h"
#include "layer/pixelshuffle.h"
#include "layer/relu.h"

struct RifeMetal {
    const ncnn::Net *net = nullptr;
    int flow = -1;
    int mask = -1;
    bool failed = false;
    int w = 0;
    int h = 0;
    id<MTLDevice> device;
    id<MTLCommandQueue> queue;
    MPSGraphDevice *graphDevice;
    MPSGraph *graph;
    MPSGraphTensor *in[3];
    MPSGraphTensor *outFlow;
    MPSGraphTensor *outMask;
};

namespace {

NSArray<NSNumber *> *Shape(std::initializer_list<long> dims) {
    NSMutableArray<NSNumber *> *shape = [NSMutableArray array];
    for (long d : dims) [shape addObject:@(d)];
    return shape;
}

long Dim(MPSGraphTensor *t, int i) { return t.shape[i].longValue; }

MPSGraphTensor *Constant(MPSGraph *g, const float *data, size_t count, NSArray<NSNumber *> *shape) {
    return [g constantWithData:[NSData dataWithBytes:data length:count * sizeof(float)] shape:shape dataType:MPSDataTypeFloat32];
}

MPSGraphTensor *Scalar(MPSGraph *g, double v) { return [g constantWithScalar:v dataType:MPSDataTypeFloat32]; }

MPSGraphTensor *Activate(MPSGraph *g, MPSGraphTensor *x, int type, const ncnn::Mat &params) {
    if (type == 0) return x;
    if (type == 1) return [g reLUWithTensor:x name:nil];
    if (type == 2) {
        float slope = params.w > 0 ? params[0] : 0.f;
        return [g maximumWithPrimaryTensor:x secondaryTensor:[g multiplicationWithPrimaryTensor:x secondaryTensor:Scalar(g, slope) name:nil] name:nil];
    }
    if (type == 4) return [g sigmoidWithTensor:x name:nil];
    return nil;
}

MPSGraphTensor *Bias(MPSGraph *g, MPSGraphTensor *x, const ncnn::Mat &bias, int count) {
    if (bias.empty()) return x;
    return [g additionWithPrimaryTensor:x secondaryTensor:Constant(g, bias, count, Shape({1, count, 1, 1})) name:nil];
}

MPSGraphTensor *Binary(MPSGraph *g, int op, MPSGraphTensor *a, MPSGraphTensor *b) {
    switch (op) {
    case 0: return [g additionWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 1: return [g subtractionWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 2: return [g multiplicationWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 3: return [g divisionWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 4: return [g maximumWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 5: return [g minimumWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 6: return [g powerWithPrimaryTensor:a secondaryTensor:b name:nil];
    case 7: return [g subtractionWithPrimaryTensor:b secondaryTensor:a name:nil];
    case 8: return [g divisionWithPrimaryTensor:b secondaryTensor:a name:nil];
    default: return nil;
    }
}

API_AVAILABLE(macos(13.0), ios(16.0))
MPSGraphTensor *Warp(MPSGraph *g, MPSGraphTensor *image, MPSGraphTensor *flow) {
    const long h = Dim(flow, 2), w = Dim(flow, 3);
    if (h < 2 || w < 2 || Dim(flow, 1) < 2) return nil;
    std::vector<float> xs(w), ys(h);
    for (long x = 0; x < w; x++) xs[x] = x * 2.f / (w - 1) - 1.f;
    for (long y = 0; y < h; y++) ys[y] = y * 2.f / (h - 1) - 1.f;
    MPSGraphTensor *fx = [g sliceTensor:flow dimension:1 start:0 length:1 name:nil];
    MPSGraphTensor *fy = [g sliceTensor:flow dimension:1 start:1 length:1 name:nil];
    MPSGraphTensor *gx = [g additionWithPrimaryTensor:[g multiplicationWithPrimaryTensor:fx secondaryTensor:Scalar(g, 2.0 / (w - 1)) name:nil]
                                      secondaryTensor:Constant(g, xs.data(), w, Shape({1, 1, 1, w})) name:nil];
    MPSGraphTensor *gy = [g additionWithPrimaryTensor:[g multiplicationWithPrimaryTensor:fy secondaryTensor:Scalar(g, 2.0 / (h - 1)) name:nil]
                                      secondaryTensor:Constant(g, ys.data(), h, Shape({1, 1, h, 1})) name:nil];
    gx = [g reshapeTensor:gx withShape:Shape({1, h, w, 1}) name:nil];
    gy = [g reshapeTensor:gy withShape:Shape({1, h, w, 1}) name:nil];
    MPSGraphTensor *grid = [g concatTensors:@[gx, gy] dimension:3 name:nil];
    return [g sampleGridWithSourceTensor:image coordinateTensor:grid layout:MPSGraphTensorNamedDataLayoutNCHW normalizeCoordinates:YES
                      relativeCoordinates:NO alignCorners:YES paddingMode:MPSGraphPaddingModeClampToEdge samplingMode:MPSGraphResizeBilinear
                            constantValue:0.0 name:nil];
}

API_AVAILABLE(macos(13.0), ios(16.0))
bool Build(RifeMetal *r, int w, int h) {
    MPSGraph *g = [MPSGraph new];
    const auto &layers = r->net->layers();
    const auto &blobs = r->net->blobs();
    std::vector<MPSGraphTensor *> t(blobs.size(), nil);
    MPSGraphTensor *in[3] = {nil, nil, nil};
    for (const ncnn::Layer *layer : layers) {
        const std::string &type = layer->type;
        std::vector<MPSGraphTensor *> x;
        for (int b : layer->bottoms) {
            if (!t[b]) return false;
            x.push_back(t[b]);
        }
        MPSGraphTensor *y = nil;
        if (type == "Input") {
            const std::string name = blobs[layer->tops[0]].name;
            const int slot = name == "in0" ? 0 : name == "in1" ? 1 : name == "in2" ? 2 : -1;
            if (slot < 0) return false;
            y = in[slot] = [g placeholderWithShape:Shape({1, slot == 2 ? 1 : 3, h, w}) dataType:MPSDataTypeFloat32 name:nil];
        } else if (type == "Split") {
            for (int top : layer->tops) t[top] = x[0];
            continue;
        } else if (type == "MemoryData") {
            const auto *m = static_cast<const ncnn::MemoryData *>(layer);
            const ncnn::Mat &d = m->data;
            if (d.dims != 3) return false;
            std::vector<float> v(static_cast<size_t>(d.c) * d.h * d.w);
            for (int q = 0; q < d.c; q++) std::memcpy(v.data() + static_cast<size_t>(q) * d.h * d.w, d.channel(q), sizeof(float) * d.h * d.w);
            y = Constant(g, v.data(), v.size(), Shape({1, d.c, d.h, d.w}));
        } else if (type == "Crop") {
            const auto *c = static_cast<const ncnn::Crop *>(layer);
            if (c->starts.w != 1 || c->ends.w != 1 || c->axes.w != 1) return false;
            const int axis = static_cast<const int *>(c->axes)[0];
            if (axis != 0 && axis != -3) return false;
            const long channels = Dim(x[0], 1);
            long start = static_cast<const int *>(c->starts)[0], end = static_cast<const int *>(c->ends)[0];
            if (start < 0) start += channels;
            if (end < 0) end += channels;
            end = std::min(end, channels);
            if (start < 0 || end <= start) return false;
            y = [g sliceTensor:x[0] dimension:1 start:start length:end - start name:nil];
        } else if (type == "BinaryOp") {
            const auto *b = static_cast<const ncnn::BinaryOp *>(layer);
            y = Binary(g, b->op_type, x[0], b->with_scalar ? Scalar(g, b->b) : x.size() > 1 ? x[1] : nil);
            if (!b->with_scalar && x.size() < 2) return false;
        } else if (type == "Eltwise") {
            const auto *e = static_cast<const ncnn::Eltwise *>(layer);
            for (size_t i = 0; i < x.size(); i++) {
                MPSGraphTensor *v = x[i];
                if (e->op_type == 1 && e->coeffs.w > static_cast<int>(i)) v = [g multiplicationWithPrimaryTensor:v secondaryTensor:Scalar(g, e->coeffs[i]) name:nil];
                if (!y) y = v;
                else if (e->op_type == 0) y = [g multiplicationWithPrimaryTensor:y secondaryTensor:v name:nil];
                else if (e->op_type == 1) y = [g additionWithPrimaryTensor:y secondaryTensor:v name:nil];
                else if (e->op_type == 2) y = [g maximumWithPrimaryTensor:y secondaryTensor:v name:nil];
                else return false;
            }
        } else if (type == "ReLU") {
            const float slope = static_cast<const ncnn::ReLU *>(layer)->slope;
            y = slope == 0.f ? [g reLUWithTensor:x[0] name:nil]
                             : [g maximumWithPrimaryTensor:x[0] secondaryTensor:[g multiplicationWithPrimaryTensor:x[0] secondaryTensor:Scalar(g, slope) name:nil] name:nil];
        } else if (type == "Sigmoid") {
            y = [g sigmoidWithTensor:x[0] name:nil];
        } else if (type == "Concat") {
            const int axis = static_cast<const ncnn::Concat *>(layer)->axis;
            if (axis != 0 && axis != -3) return false;
            y = [g concatTensors:[NSArray arrayWithObjects:x.data() count:x.size()] dimension:1 name:nil];
        } else if (type == "PixelShuffle") {
            const auto *p = static_cast<const ncnn::PixelShuffle *>(layer);
            if (p->mode != 0) return false;
            y = [g depthToSpace2DTensor:x[0] widthAxis:3 heightAxis:2 depthAxis:1 blockSize:p->upscale_factor usePixelShuffleOrder:YES name:nil];
        } else if (type == "Interp") {
            const auto *p = static_cast<const ncnn::Interp *>(layer);
            if (p->resize_type != 2 || x.size() != 1) return false;
            const long ih = Dim(x[0], 2), iw = Dim(x[0], 3);
            const long oh = p->output_height > 0 ? p->output_height : static_cast<long>(ih * p->height_scale);
            const long ow = p->output_width > 0 ? p->output_width : static_cast<long>(iw * p->width_scale);
            if (oh <= 0 || ow <= 0) return false;
            y = oh == ih && ow == iw ? x[0]
                                     : [g resizeTensor:x[0] size:Shape({oh, ow}) mode:MPSGraphResizeBilinear centerResult:p->align_corner ? NO : YES
                                           alignCorners:p->align_corner ? YES : NO layout:MPSGraphTensorNamedDataLayoutNCHW name:nil];
        } else if (type == "Convolution") {
            const auto *c = static_cast<const ncnn::Convolution *>(layer);
            const int k = c->kernel_w * c->kernel_h;
            if (c->int8_scale_term || c->pad_value != 0.f || c->pad_left < 0 || c->pad_top < 0 || k <= 0 || c->weight_data_size % (c->num_output * k)) return false;
            const int inputs = c->weight_data_size / (c->num_output * k);
            if (inputs != Dim(x[0], 1) || c->weight_data.empty()) return false;
            MPSGraphConvolution2DOpDescriptor *d = [MPSGraphConvolution2DOpDescriptor descriptorWithStrideInX:c->stride_w strideInY:c->stride_h
                dilationRateInX:c->dilation_w dilationRateInY:c->dilation_h groups:1 paddingLeft:c->pad_left paddingRight:c->pad_right
                paddingTop:c->pad_top paddingBottom:c->pad_bottom paddingStyle:MPSGraphPaddingStyleExplicit
                dataLayout:MPSGraphTensorNamedDataLayoutNCHW weightsLayout:MPSGraphTensorNamedDataLayoutOIHW];
            MPSGraphTensor *weights = Constant(g, c->weight_data, c->weight_data_size, Shape({c->num_output, inputs, c->kernel_h, c->kernel_w}));
            y = Activate(g, Bias(g, [g convolution2DWithSourceTensor:x[0] weightsTensor:weights descriptor:d name:nil], c->bias_data, c->num_output),
                         c->activation_type, c->activation_params);
        } else if (type == "Deconvolution") {
            const auto *c = static_cast<const ncnn::Deconvolution *>(layer);
            const int k = c->kernel_w * c->kernel_h;
            if (c->output_w > 0 || c->output_h > 0 || c->pad_left < 0 || c->pad_top < 0 || k <= 0 || c->weight_data_size % (c->num_output * k)) return false;
            const int inputs = c->weight_data_size / (c->num_output * k);
            if (inputs != Dim(x[0], 1) || c->weight_data.empty()) return false;
            std::vector<float> v(c->weight_data_size);
            const float *src = c->weight_data;
            for (int o = 0; o < c->num_output; o++)
                for (int i = 0; i < inputs; i++) std::memcpy(v.data() + (static_cast<size_t>(i) * c->num_output + o) * k, src + (static_cast<size_t>(o) * inputs + i) * k, sizeof(float) * k);
            const long ih = Dim(x[0], 2), iw = Dim(x[0], 3);
            const long oh = (ih - 1) * c->stride_h + c->dilation_h * (c->kernel_h - 1) + 1 + c->output_pad_bottom - c->pad_top - c->pad_bottom;
            const long ow = (iw - 1) * c->stride_w + c->dilation_w * (c->kernel_w - 1) + 1 + c->output_pad_right - c->pad_left - c->pad_right;
            MPSGraphConvolution2DOpDescriptor *d = [MPSGraphConvolution2DOpDescriptor descriptorWithStrideInX:c->stride_w strideInY:c->stride_h
                dilationRateInX:c->dilation_w dilationRateInY:c->dilation_h groups:1 paddingLeft:c->pad_left paddingRight:c->pad_right
                paddingTop:c->pad_top paddingBottom:c->pad_bottom paddingStyle:MPSGraphPaddingStyleExplicit
                dataLayout:MPSGraphTensorNamedDataLayoutNCHW weightsLayout:MPSGraphTensorNamedDataLayoutOIHW];
            MPSGraphTensor *weights = Constant(g, v.data(), v.size(), Shape({inputs, c->num_output, c->kernel_h, c->kernel_w}));
            y = [g convolutionTranspose2DWithSourceTensor:x[0] weightsTensor:weights outputShape:Shape({1, c->num_output, oh, ow}) descriptor:d name:nil];
            y = Activate(g, Bias(g, y, c->bias_data, c->num_output), c->activation_type, c->activation_params);
        } else if (type == "rife.Warp") {
            if (x.size() != 2) return false;
            y = Warp(g, x[0], x[1]);
        } else {
            return false;
        }
        if (!y || layer->tops.size() != 1) return false;
        t[layer->tops[0]] = y;
    }
    if (!in[0] || !in[1] || !in[2] || !t[r->flow] || !t[r->mask]) return false;
    r->graph = g;
    r->in[0] = in[0];
    r->in[1] = in[1];
    r->in[2] = in[2];
    r->outFlow = t[r->flow];
    r->outMask = t[r->mask];
    r->w = w;
    r->h = h;
    return true;
}

MPSGraphTensorData *Feed(RifeMetal *r, const ncnn::Mat &m) {
    NSMutableData *data = [NSMutableData dataWithLength:sizeof(float) * m.c * m.h * m.w];
    float *out = static_cast<float *>(data.mutableBytes);
    for (int q = 0; q < m.c; q++) std::memcpy(out + static_cast<size_t>(q) * m.h * m.w, m.channel(q), sizeof(float) * m.h * m.w);
    return [[MPSGraphTensorData alloc] initWithDevice:r->graphDevice data:data shape:Shape({1, m.c, m.h, m.w})
                                             dataType:MPSDataTypeFloat32];
}

bool Read(MPSGraphTensorData *d, ncnn::Mat &m) {
    if (!d || d.shape.count != 4) return false;
    const int c = d.shape[1].intValue, h = d.shape[2].intValue, w = d.shape[3].intValue;
    std::vector<float> buf(static_cast<size_t>(c) * h * w);
    [[d mpsndarray] readBytes:buf.data() strideBytes:nil];
    m.create(w, h, c);
    if (m.empty()) return false;
    for (int q = 0; q < c; q++) std::memcpy(m.channel(q), buf.data() + static_cast<size_t>(q) * h * w, sizeof(float) * h * w);
    return true;
}

}

RifeMetal *RifeMetalOpen(const ncnn::Net &net, int flow, int mask) {
#if TARGET_OS_SIMULATOR
    return nullptr;
#else
    if (@available(macOS 13.0, iOS 16.0, *)) {
        if (flow < 0 || mask < 0) return nullptr;
        id<MTLDevice> device = MTLCreateSystemDefaultDevice();
        if (!device) return nullptr;
        auto *r = new RifeMetal;
        r->net = &net;
        r->flow = flow;
        r->mask = mask;
        r->device = device;
        @try {
            r->queue = [device newCommandQueue];
            r->graphDevice = [MPSGraphDevice deviceWithMTLDevice:device];
        } @catch (NSException *) {
            r->graphDevice = nil;
        }
        if (!r->queue || !r->graphDevice) {
            delete r;
            return nullptr;
        }
        return r;
    }
    return nullptr;
#endif
}

bool RifeMetalRun(RifeMetal *r, const ncnn::Mat &in0, const ncnn::Mat &in1, const ncnn::Mat &in2, ncnn::Mat &flow, ncnn::Mat &mask) {
    if (!r || r->failed) return false;
    if (@available(macOS 13.0, iOS 16.0, *)) {
        @autoreleasepool {
          @try {
            if (r->w != in0.w || r->h != in0.h) {
                r->graph = nil;
                if (!Build(r, in0.w, in0.h)) {
                    r->failed = true;
                    return false;
                }
            }
            NSDictionary<MPSGraphTensor *, MPSGraphTensorData *> *feeds = @{r->in[0]: Feed(r, in0), r->in[1]: Feed(r, in1), r->in[2]: Feed(r, in2)};
            NSDictionary<MPSGraphTensor *, MPSGraphTensorData *> *out = [r->graph runWithMTLCommandQueue:r->queue feeds:feeds
                                                                                          targetTensors:@[r->outFlow, r->outMask] targetOperations:nil];
            if (!Read(out[r->outFlow], flow) || !Read(out[r->outMask], mask)) {
                r->failed = true;
                return false;
            }
            return true;
          } @catch (NSException *) {
            r->failed = true;
            r->graph = nil;
            return false;
          }
        }
    }
    return false;
}

void RifeMetalClose(RifeMetal *r) { delete r; }

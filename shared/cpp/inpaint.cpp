#include "inpaint.h"

#include <algorithm>
#include <cmath>

namespace inpaint {

namespace {

constexpr double Pi = 3.14159265358979323846;

const char *const Names[] = {"in0", "in1", "in2", "in3", "in4", "in5", "in6", "in7"};

bool spectrum(ncnn::Extractor &ex, int h, int w) {
    const int half = w / 2 + 1;
    const double rows = 1.0 / std::sqrt(static_cast<double>(h));
    const double cols = 1.0 / std::sqrt(static_cast<double>(w));
    ncnn::Mat ch(h, h), sh(h, h), cw(half, w), sw(half, w), icw(w, half), isw(w, half);
    if (ch.empty() || sh.empty() || cw.empty() || sw.empty() || icw.empty() || isw.empty()) return false;
    for (int k = 0; k < h; k++) {
        for (int m = 0; m < h; m++) {
            double a = 2 * Pi * static_cast<double>((static_cast<int64_t>(k) * m) % h) / h;
            ch.row(k)[m] = static_cast<float>(std::cos(a) * rows);
            sh.row(k)[m] = static_cast<float>(std::sin(a) * rows);
        }
    }
    for (int n = 0; n < w; n++) {
        for (int l = 0; l < half; l++) {
            double b = 2 * Pi * static_cast<double>((static_cast<int64_t>(n) * l) % w) / w;
            double c = l == 0 || (w % 2 == 0 && l == half - 1) ? 1.0 : 2.0;
            cw.row(n)[l] = static_cast<float>(std::cos(b) * cols);
            sw.row(n)[l] = static_cast<float>(std::sin(b) * cols);
            icw.row(l)[n] = static_cast<float>(c * std::cos(b) * cols);
            isw.row(l)[n] = static_cast<float>(c * std::sin(b) * cols);
        }
    }
    return ex.input(Names[2], ch) == 0 && ex.input(Names[3], sh) == 0 && ex.input(Names[4], cw) == 0 &&
           ex.input(Names[5], sw) == 0 && ex.input(Names[6], icw) == 0 && ex.input(Names[7], isw) == 0;
}

}

int run(ncnn::Extractor &ex, int inputs, const uint32_t *argb, const int8_t *mask, int width, int height, uint32_t *out) {
    if (width < 8 || height < 8 || (inputs != 2 && inputs != 8) || (inputs == 8 && (width % 8 || height % 8))) return -1;
    const size_t count = static_cast<size_t>(width) * height;
    ncnn::Mat result;
    {
        ncnn::Mat image(width, height, 3), hole(width, height, 1);
        if (image.empty() || hole.empty()) return -2;
        for (int c = 0; c < 3; c++) {
            const int shift = 16 - 8 * c;
            for (int y = 0; y < height; y++) {
                float *row = image.channel(c).row(y);
                const uint32_t *src = argb + static_cast<size_t>(y) * width;
                for (int x = 0; x < width; x++) row[x] = static_cast<float>((src[x] >> shift) & 0xFF) * (1 / 255.f);
            }
        }
        for (int y = 0; y < height; y++) {
            float *row = hole.row(y);
            const int8_t *src = mask + static_cast<size_t>(y) * width;
            for (int x = 0; x < width; x++) row[x] = static_cast<uint8_t>(src[x]) >= 128 ? 1.f : 0.f;
        }
        if (ex.input(Names[0], image) != 0 || ex.input(Names[1], hole) != 0) return -3;
        if (inputs == 8 && !spectrum(ex, height / 8, width / 8)) return -2;
        if (ex.extract("out0", result) != 0) return -3;
    }
    if (result.w != width || result.h != height || result.c < 3) return -3;
    for (size_t i = 0; i < count; i++) {
        uint32_t v = 0xFF000000u;
        for (int c = 0; c < 3; c++) {
            const float f = static_cast<const float *>(result.channel(c).data)[i];
            v |= static_cast<uint32_t>(std::clamp(static_cast<int>(std::lround(f * 255.f)), 0, 255)) << (16 - 8 * c);
        }
        out[i] = v;
    }
    return 0;
}

}

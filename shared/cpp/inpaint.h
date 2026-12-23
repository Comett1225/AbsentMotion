#pragma once

#include <cstdint>

#include "net.h"

namespace inpaint {

int run(ncnn::Extractor &ex, int inputs, const uint32_t *argb, const int8_t *mask, int width, int height, uint32_t *out);

}

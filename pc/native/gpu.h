#pragma once

#include <memory>
#include <string>
#include "include/core/SkRefCnt.h"
class GrDirectContext;
struct DesktopGpu {
    virtual ~DesktopGpu() = default;
    virtual GrDirectContext* context() = 0;
    std::string name;
    size_t budget = 0;
};
std::unique_ptr<DesktopGpu> CreateDesktopGpu();
std::unique_ptr<DesktopGpu> CreateVulkanGpu();

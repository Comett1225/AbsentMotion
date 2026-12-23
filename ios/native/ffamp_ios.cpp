#include "absent/capture.h"

namespace absent {

std::vector<CaptureDevice> captureDevices() { return {}; }

CaptureAccess captureAccess(bool) { return CaptureAccess::Restricted; }

struct CaptureSession::Impl {};

CaptureSession::CaptureSession() : impl(new Impl) {}
CaptureSession::~CaptureSession() = default;

std::unique_ptr<CaptureSession> CaptureSession::open(const CaptureSpec&, std::string* error) {
    if (error) *error = "The camera is not ready on iOS yet";
    return nullptr;
}

bool CaptureSession::failed(std::string* error) const {
    if (error) *error = "The camera is not ready on iOS yet";
    return true;
}

CaptureTotals CaptureSession::totals() const { return {}; }

bool CaptureSession::finish(std::string* error) { return failed(error); }

}

#include "absent/media.h"

namespace absent {

struct OpusEncoder::Impl {};

OpusEncoder::OpusEncoder() : impl(new Impl) {}
OpusEncoder::~OpusEncoder() = default;

std::unique_ptr<OpusEncoder> OpusEncoder::open(int, int, std::string* error) {
    if (error) *error = "Opus is not in this iOS build";
    return nullptr;
}

bool OpusEncoder::encode(const int16_t*, size_t, const AudioSink&) { return false; }
bool OpusEncoder::finish(const AudioSink&) { return false; }
std::vector<uint8_t> OpusEncoder::config() const { return {}; }
int OpusEncoder::priming() const { return 0; }

}

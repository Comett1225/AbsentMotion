#ifndef FACES_NANOTRACK_H
#define FACES_NANOTRACK_H

#include <cstddef>
#include <cstdint>
#include <memory>

namespace faces {

struct Box {
    float x = 0, y = 0, width = 0, height = 0, score = 0;
};

class ObjectTracker {
public:
    ObjectTracker(const std::uint8_t* backbone, std::size_t backboneSize, const std::uint8_t* head, std::size_t headSize);
    ~ObjectTracker();
    ObjectTracker(const ObjectTracker&) = delete;
    ObjectTracker& operator=(const ObjectTracker&) = delete;

    void start(const std::uint8_t* rgb, int width, int height, const Box& box);
    Box track(const std::uint8_t* rgb, int width, int height, float keep);

private:
    struct State;
    std::unique_ptr<State> state_;
};

}

#endif

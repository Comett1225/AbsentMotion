#define EXPORT(name) __attribute__((export_name(#name)))
#define MAX 4096

static float parts[MAX * 4];

EXPORT(particles) float* particles(void) { return parts; }
EXPORT(capacity) int capacity(void) { return MAX; }

EXPORT(init) void init(int n, float spacing) {
    for (int i = 0; i < n && i < MAX; i++) {
        float* p = parts + i * 4;
        p[0] = (float)(i % 32) * spacing;
        p[1] = (float)(i / 32) * spacing;
        p[2] = (float)((i * 7) % 13) - 6.0f;
        p[3] = 0.0f;
    }
}

EXPORT(step) void step(int n, float dt, float gravity, float floor_y) {
    for (int i = 0; i < n && i < MAX; i++) {
        float* p = parts + i * 4;
        p[3] += gravity * dt;
        p[0] += p[2] * dt;
        p[1] += p[3] * dt;
        if (p[1] > floor_y) {
            p[1] = floor_y;
            p[3] = -p[3] * 0.6f;
            p[2] = p[2] * 0.9f;
        }
    }
}

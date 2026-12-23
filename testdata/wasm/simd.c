#define EXPORT(name) __attribute__((export_name(#name)))
typedef float v4 __attribute__((vector_size(16)));
EXPORT(vadd) void vadd(v4* a, const v4* b) { *a += *b; }

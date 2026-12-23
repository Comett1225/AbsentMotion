#define EXPORT(name) __attribute__((export_name(#name)))

typedef struct { int q; int r; } DivMod;
typedef struct { double x; float y; long long z; } Mixed;

EXPORT(divmod) DivMod divmod(int a, int b) { DivMod d = { a / b, a % b }; return d; }
EXPORT(mixed) Mixed mixed(double x) { Mixed m = { x * 2, (float)x, (long long)x }; return m; }
EXPORT(packed) int packed(int a, int b) { DivMod d = divmod(a, b); return d.q * 1000 + d.r; }

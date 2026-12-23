#define EXPORT(name) __attribute__((export_name(#name)))
#define P(a) ((void*)(unsigned long)(unsigned)(a))

double sin(double);
double cos(double);
double tan(double);
double asin(double);
double acos(double);
double atan(double);
double atan2(double, double);
double exp(double);
double log(double);
double pow(double, double);
double fmod(double, double);
float sinf(float);
float cosf(float);
float tanf(float);
float atan2f(float, float);
float expf(float);
float logf(float);
float powf(float, float);
float fmodf(float, float);
__attribute__((import_module("am"), import_name("am_print"))) void am_print(const char* text, int length);

typedef int (*Fn)(int);

static const char greeting[] = "hello from wasm";
static unsigned char scratch[1024];
static int counter = 7;

EXPORT(fib) int fib(int n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); }
EXPORT(hash_loop) unsigned hash_loop(int n) {
    unsigned h = 2166136261u;
    for (int i = 0; i < n; i++) { h ^= (unsigned)i; h *= 16777619u; }
    return h;
}
EXPORT(deep) int deep(int n) { return n <= 0 ? 0 : deep(n - 1) * 3 + n; }
EXPORT(spin) void spin(void) { volatile int x = 0; for (;;) x++; }
EXPORT(hello) void hello(void) { am_print(greeting, sizeof greeting - 1); }
EXPORT(print_at) void print_at(int p, int n) { am_print((const char*)P(p), n); }
EXPORT(buffer) unsigned char* buffer(void) { return scratch; }
EXPORT(bump) int bump(void) { return ++counter; }
EXPORT(stack_use) int stack_use(int n) {
    volatile int a[16];
    for (int i = 0; i < 16; i++) a[i] = i * n;
    return a[n & 15];
}

EXPORT(ld_i32_8s) int ld_i32_8s(int a) { return *(volatile signed char*)P(a); }
EXPORT(ld_i32_8u) int ld_i32_8u(int a) { return *(volatile unsigned char*)P(a); }
EXPORT(ld_i32_16s) int ld_i32_16s(int a) { return *(volatile short*)P(a); }
EXPORT(ld_i32_16u) int ld_i32_16u(int a) { return *(volatile unsigned short*)P(a); }
EXPORT(ld_i32) int ld_i32(int a) { return *(volatile int*)P(a); }
EXPORT(ld_i64_8s) long long ld_i64_8s(int a) { return *(volatile signed char*)P(a); }
EXPORT(ld_i64_8u) long long ld_i64_8u(int a) { return *(volatile unsigned char*)P(a); }
EXPORT(ld_i64_16s) long long ld_i64_16s(int a) { return *(volatile short*)P(a); }
EXPORT(ld_i64_16u) long long ld_i64_16u(int a) { return *(volatile unsigned short*)P(a); }
EXPORT(ld_i64_32s) long long ld_i64_32s(int a) { return *(volatile int*)P(a); }
EXPORT(ld_i64_32u) long long ld_i64_32u(int a) { return *(volatile unsigned*)P(a); }
EXPORT(ld_i64) long long ld_i64(int a) { return *(volatile long long*)P(a); }
EXPORT(ld_f32) float ld_f32(int a) { return *(volatile float*)P(a); }
EXPORT(ld_f64) double ld_f64(int a) { return *(volatile double*)P(a); }
EXPORT(st_i32_8) void st_i32_8(int a, int v) { *(volatile char*)P(a) = (char)v; }
EXPORT(st_i32_16) void st_i32_16(int a, int v) { *(volatile short*)P(a) = (short)v; }
EXPORT(st_i32) void st_i32(int a, int v) { *(volatile int*)P(a) = v; }
EXPORT(st_i64_8) void st_i64_8(int a, long long v) { *(volatile char*)P(a) = (char)v; }
EXPORT(st_i64_16) void st_i64_16(int a, long long v) { *(volatile short*)P(a) = (short)v; }
EXPORT(st_i64_32) void st_i64_32(int a, long long v) { *(volatile int*)P(a) = (int)v; }
EXPORT(st_i64) void st_i64(int a, long long v) { *(volatile long long*)P(a) = v; }
EXPORT(st_f32) void st_f32(int a, float v) { *(volatile float*)P(a) = v; }
EXPORT(st_f64) void st_f64(int a, double v) { *(volatile double*)P(a) = v; }

EXPORT(grow) int grow(int n) { return __builtin_wasm_memory_grow(0, n); }
EXPORT(pages) int pages(void) { return __builtin_wasm_memory_size(0); }
EXPORT(copy) void copy(int d, int s, int n) { __builtin_memcpy(P(d), P(s), (unsigned)n); }
EXPORT(fill) void fill(int d, int v, int n) { __builtin_memset(P(d), v, (unsigned)n); }

static int add1(int x) { return x + 1; }
static int twice(int x) { return x * 2; }
static int square(int x) { return x * x; }
static Fn table[3] = { add1, twice, square };
EXPORT(apply) int apply(int i, int x) { return table[i](x); }
EXPORT(fn_index) int fn_index(int i) { return (int)(unsigned long)table[i]; }
EXPORT(call_ptr) int call_ptr(int p, int x) { return ((Fn)P(p))(x); }
EXPORT(call_bad_sig) int call_bad_sig(int p) { return ((int (*)(int, int))P(p))(1, 2); }

EXPORT(sx8) int sx8(int x) { return (signed char)x; }
EXPORT(sx16) int sx16(int x) { return (short)x; }
EXPORT(f2i) int f2i(float f) { return (int)f; }
EXPORT(d2u) unsigned d2u(double d) { return (unsigned)d; }
EXPORT(div_s) int div_s(int a, int b) { return a / b; }
EXPORT(div_u64) unsigned long long div_u64(unsigned long long a, unsigned long long b) { return a / b; }
EXPORT(trap) void trap(void) { __builtin_trap(); }

EXPORT(m_sin) double m_sin(double x) { return sin(x); }
EXPORT(m_cos) double m_cos(double x) { return cos(x); }
EXPORT(m_tan) double m_tan(double x) { return tan(x); }
EXPORT(m_asin) double m_asin(double x) { return asin(x); }
EXPORT(m_acos) double m_acos(double x) { return acos(x); }
EXPORT(m_atan) double m_atan(double x) { return atan(x); }
EXPORT(m_atan2) double m_atan2(double y, double x) { return atan2(y, x); }
EXPORT(m_exp) double m_exp(double x) { return exp(x); }
EXPORT(m_log) double m_log(double x) { return log(x); }
EXPORT(m_pow) double m_pow(double x, double y) { return pow(x, y); }
EXPORT(m_fmod) double m_fmod(double x, double y) { return fmod(x, y); }
EXPORT(m_sinf) float m_sinf(float x) { return sinf(x); }
EXPORT(m_cosf) float m_cosf(float x) { return cosf(x); }
EXPORT(m_tanf) float m_tanf(float x) { return tanf(x); }
EXPORT(m_atan2f) float m_atan2f(float y, float x) { return atan2f(y, x); }
EXPORT(m_expf) float m_expf(float x) { return expf(x); }
EXPORT(m_logf) float m_logf(float x) { return logf(x); }
EXPORT(m_powf) float m_powf(float x, float y) { return powf(x, y); }
EXPORT(m_fmodf) float m_fmodf(float x, float y) { return fmodf(x, y); }

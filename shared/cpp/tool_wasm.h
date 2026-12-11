#ifndef AM_TOOL_WASM_H
#define AM_TOOL_WASM_H

#include <stddef.h>
#include <stdint.h>
#include "quickjs.h"

typedef struct {
    int64_t* fuel;
    size_t max_memory;
    int* instances_left;
    int (*stopped)(void* opaque);
    void (*print)(void* opaque, const char* text, size_t length);
    char* (*exchange)(void* opaque, int kind, const char* data, size_t length, size_t* answer_length);
    void* opaque;
} ToolWasmLimits;

enum { TOOL_READ_FILE = -1, TOOL_WRITE_FILE = -2 };

typedef struct WasmInstance WasmInstance;

enum { WASM_I32 = 0x7F, WASM_I64 = 0x7E, WASM_F32 = 0x7D, WASM_F64 = 0x7C };

typedef struct {
    uint8_t type;
    union { int32_t i32; int64_t i64; float f32; double f64; } v;
} WasmValue;

WasmInstance* wasm_instantiate(const uint8_t* bytes, size_t length, const ToolWasmLimits* limits, char* error, size_t error_size);
int wasm_call(WasmInstance* instance, const char* name, const WasmValue* args, int argc, WasmValue* results, int max_results, int* result_count, char* error, size_t error_size);
uint8_t* wasm_memory(WasmInstance* instance, uint32_t* size);
void wasm_free(WasmInstance* instance);
int wasm_inventory(const uint8_t* bytes, size_t length, char* out, size_t out_size);

JSValue tool_wasm_bind(JSContext* ctx, const uint8_t* bytes, size_t length, const ToolWasmLimits* limits);

#endif

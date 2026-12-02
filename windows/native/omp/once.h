#pragma once
#define WIN32_LEAN_AND_MEAN
#include <malloc.h>
#include <windows.h>

typedef INIT_ONCE pthread_once_t;
#define PTHREAD_ONCE_INIT INIT_ONCE_STATIC_INIT

static BOOL CALLBACK AmOnceRun(PINIT_ONCE, PVOID routine, PVOID*) {
    reinterpret_cast<void (*)()>(routine)();
    return TRUE;
}

static int pthread_once(pthread_once_t* once, void (*routine)()) {
    return InitOnceExecuteOnce(once, AmOnceRun, reinterpret_cast<PVOID>(routine), nullptr) ? 0 : 1;
}

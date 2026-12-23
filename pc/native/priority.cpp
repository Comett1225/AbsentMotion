#include <jni.h>
#ifdef _WIN32
#include <windows.h>
#else
#include <pthread.h>
#include <sys/resource.h>
#ifdef __linux__
#include <sys/syscall.h>
#include <unistd.h>
#endif
#endif

extern "C" {
JNIEXPORT void JNICALL Java_app_absentmotion_pc_engine_DesktopNative_exportPriority(JNIEnv*, jobject, jboolean low) {
#ifdef _WIN32
    const DWORD now = GetPriorityClass(GetCurrentProcess());
    if (low && now == NORMAL_PRIORITY_CLASS) SetPriorityClass(GetCurrentProcess(), BELOW_NORMAL_PRIORITY_CLASS);
    if (!low && now == BELOW_NORMAL_PRIORITY_CLASS) SetPriorityClass(GetCurrentProcess(), NORMAL_PRIORITY_CLASS);
#endif
}

JNIEXPORT void JNICALL Java_app_absentmotion_pc_engine_DesktopNative_lowerThread(JNIEnv*, jobject) {
#ifdef _WIN32
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL);
#elif defined(__APPLE__)
    pthread_set_qos_class_self_np(QOS_CLASS_UTILITY, 0);
#else
    setpriority(PRIO_PROCESS, (id_t)syscall(SYS_gettid), 5);
#endif
}
}

#include <jni.h>
#include <dlfcn.h>
#include <stddef.h>
#include <android/log.h>

#define LOG_TAG "WaLightJNI"

typedef int (*StartWaBridgeFn)(char*, int);

JNIEXPORT jint JNICALL
Java_com_netcompss_walight_web_WaNativeBridge_nativeStart(
        JNIEnv* env,
        jobject thiz,
        jstring dataDir,
        jint port) {
    void* handle = dlopen("libwacore.so", RTLD_NOW | RTLD_NOLOAD);
    if (!handle) {
        handle = dlopen("libwacore.so", RTLD_NOW);
    }
    if (!handle) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "dlopen failed: %s", dlerror());
        return -1;
    }

    StartWaBridgeFn fn = (StartWaBridgeFn) dlsym(handle, "StartWaBridge");
    if (!fn) {
        __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "dlsym StartWaBridge failed: %s", dlerror());
        return -2;
    }

    const char* dirChars = (*env)->GetStringUTFChars(env, dataDir, NULL);
    if (!dirChars) {
        return -3;
    }

    int result = fn((char*) dirChars, (int) port);
    (*env)->ReleaseStringUTFChars(env, dataDir, dirChars);
    return (jint) result;
}

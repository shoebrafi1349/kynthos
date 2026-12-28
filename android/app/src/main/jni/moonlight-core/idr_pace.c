// Kynthos: paces the requests for a full picture on a link with data queued up.
//
// Every lost picture makes the core ask for a full one, many times a second. A full picture is the largest thing the
// PC can send, and on a full link the answer needs a whole round trip (seconds), so the repeats only fill the queue
// again. The linker sends the core's calls here (--wrap in Android.mk), so the core itself stays unchanged.

#include <Limelight.h>

#include <jni.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <time.h>

void __real_LiRequestIdrFrame(void);
void __real_connectionDetectedFrameLoss(uint32_t startFrame, uint32_t endFrame);

static atomic_int intervalMs;
static atomic_llong lastSentMs;
static atomic_bool waiting;

static long long nowMs(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

void __wrap_LiRequestIdrFrame(void) {
    long long now = nowMs();
    if (now - atomic_load(&lastSentMs) < atomic_load(&intervalMs)) {
        // Sent by the next paceFullPictures() call, so a lost full picture is still asked for again.
        atomic_store(&waiting, true);
        return;
    }
    atomic_store(&waiting, false);
    atomic_store(&lastSentMs, now);
    __real_LiRequestIdrFrame();
}

// The other way the core reports lost pictures. It asks for a full one from inside its own file, where --wrap does not
// reach, so while the requests are paced it is answered here.
void __wrap_connectionDetectedFrameLoss(uint32_t startFrame, uint32_t endFrame) {
    if (atomic_load(&intervalMs) > 0) {
        __wrap_LiRequestIdrFrame();
        return;
    }
    __real_connectionDetectedFrameLoss(startFrame, endFrame);
}

// Sets the shortest time between two requests (0 = no limit) and sends one that waited long enough. Only while a
// stream is up: the request needs the control connection.
JNIEXPORT void JNICALL
Java_app_kynthos_stream_nvstream_jni_MoonBridge_paceFullPictures(JNIEnv *env, jclass clazz, jint ms) {
    atomic_store(&intervalMs, ms);
    if (atomic_load(&waiting)) {
        __wrap_LiRequestIdrFrame();
    }
}

// The stream ended: no limit and nothing waiting for the next one.
JNIEXPORT void JNICALL
Java_app_kynthos_stream_nvstream_jni_MoonBridge_resetFullPicturePace(JNIEnv *env, jclass clazz) {
    atomic_store(&intervalMs, 0);
    atomic_store(&waiting, false);
}

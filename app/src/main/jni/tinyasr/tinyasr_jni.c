/*
 * TinyASR JNI bridge (arm64 Android).
 *
 * The Xime keyboard records 16 kHz mono PCM16 and pushes it chunk by chunk.
 * This bridge converts the chunks to float, runs TinyASR's streaming session
 * and returns TinyASR's JSON event arrays to Kotlin, which accumulates the
 * committed and partial text.
 *
 * Memory policy: models are loaded via tinyasr_load_file (tensor-streaming, no
 * whole-file RAM buffer); beam=2 with low_cpu=1; tinypar is not loaded to save
 * ~5MB RSS and avoid "\n\n" paragraph breaks; nativeFinish frees the session
 * immediately after copying its JSON so per-session audio/context memory is
 * returned right away.
 */
#define _GNU_SOURCE

#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

#define TAG "TinyAsrJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

typedef struct {
    tinyasr_models *models;
    tinyasr_session *session;
    char lang[32];
    unsigned char carry;
    int has_carry;
} TinyHolder;

/* ------------------------------------------------------------------------- *
 * CPU affinity: prefer the faster CPU cluster. Runs are short and frequent,
 * so reading the capacities once and pinning the binder thread is enough.
 * ------------------------------------------------------------------------- */
static cpu_set_t g_big_set;
static int g_big_count = -2;
static int g_threads = 1;
static pthread_once_t g_affinity_once = PTHREAD_ONCE_INIT;

static void init_affinity(void) {
    int caps[CPU_SETSIZE];
    int n = 0;
    int maxcap = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[96];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        int cap = 0;
        if (fscanf(f, "%d", &cap) != 1) cap = 0;
        fclose(f);
        caps[n] = cap;
        if (cap > maxcap) maxcap = cap;
    }
    if (n == 0 || maxcap <= 0) {
        g_big_count = -1;
        return;
    }
    CPU_ZERO(&g_big_set);
    int count = 0;
    for (int i = 0; i < n; i++) {
        if (caps[i] * 10 >= maxcap * 7) {
            CPU_SET(i, &g_big_set);
            count++;
        }
    }
    if (count == 0) {
        g_big_count = -1;
        return;
    }
    g_big_count = count;
    g_threads = count >= 2 ? 2 : 1;
}

static void pin_current_thread(void) {
    pthread_once(&g_affinity_once, init_affinity);
    if (g_big_count > 0) {
        (void) sched_setaffinity(0, sizeof g_big_set, &g_big_set);
    }
}

/* ------------------------------------------------------------------------- */

static void copy_utf(JNIEnv *env, jstring s, char *out, size_t out_size) {
    if (out_size == 0) return;
    out[0] = '\0';
    if (s == NULL) return;
    const char *p = (*env)->GetStringUTFChars(env, s, NULL);
    if (p == NULL) return;
    snprintf(out, out_size, "%s", p);
    (*env)->ReleaseStringUTFChars(env, s, p);
}

static jstring new_json_string(JNIEnv *env, const char *json) {
    if (json == NULL) json = "[]";
    jstring result = (*env)->NewStringUTF(env, json);
    if (result == NULL) return (*env)->NewStringUTF(env, "[]");
    return result;
}

static tinyasr_session *make_session(TinyHolder *holder, char *err, size_t err_len) {
    err[0] = '\0';
    pin_current_thread();
    return tinyasr_session_new(holder->models, holder->lang, NULL, 2, 1, err, err_len);
}

JNIEXPORT jlong JNICALL
Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeCreate(
        JNIEnv *env, jobject thiz, jstring j_asr, jstring j_vad,
        jstring j_lang) {
    (void) thiz;
    char asr[1024];
    char vad[1024];
    char lang[32];
    char err[512];
    copy_utf(env, j_asr, asr, sizeof asr);
    copy_utf(env, j_vad, vad, sizeof vad);
    copy_utf(env, j_lang, lang, sizeof lang);
    if (lang[0] == '\0') snprintf(lang, sizeof lang, "%s", "zh-Hans");
    if (asr[0] == '\0' || vad[0] == '\0') {
        LOGE("missing model path");
        return 0;
    }

    pin_current_thread();
    TinyHolder *holder = (TinyHolder *) calloc(1, sizeof(TinyHolder));
    if (holder == NULL) return 0;
    snprintf(holder->lang, sizeof holder->lang, "%s", lang);

    err[0] = '\0';
    holder->models = tinyasr_load_file(asr, vad, err, sizeof err);
    if (holder->models == NULL) {
        LOGE("tinyasr_load_file failed: %s", err);
        free(holder);
        return 0;
    }
    tinyasr_set_threads(holder->models, (uint32_t) g_threads);
    holder->session = make_session(holder, err, sizeof err);
    if (holder->session == NULL) {
        LOGE("tinyasr_session_new failed: %s", err);
        tinyasr_free(holder->models);
        free(holder);
        return 0;
    }
    LOGI("loaded tinyasr, lang=%s, threads=%d, big_cores=%d", holder->lang, g_threads, g_big_count);
    return (jlong) (intptr_t) holder;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeReset(
        JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    TinyHolder *holder = (TinyHolder *) (intptr_t) handle;
    if (holder == NULL || holder->models == NULL) return JNI_FALSE;
    char err[512];
    if (holder->session != NULL) {
        tinyasr_session_free(holder->session);
        holder->session = NULL;
    }
    holder->has_carry = 0;
    holder->carry = 0;
    holder->session = make_session(holder, err, sizeof err);
    if (holder->session == NULL) {
        LOGE("reset failed: %s", err);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_speech_TinyAsrNative_nativePush(
        JNIEnv *env, jobject thiz, jlong handle, jbyteArray pcm) {
    (void) thiz;
    TinyHolder *holder = (TinyHolder *) (intptr_t) handle;
    if (holder == NULL || holder->session == NULL || pcm == NULL) {
        return new_json_string(env, "[]");
    }
    jsize len = (*env)->GetArrayLength(env, pcm);
    if (len <= 0) return new_json_string(env, "[]");
    jbyte *bytes = (*env)->GetByteArrayElements(env, pcm, NULL);
    if (bytes == NULL) return new_json_string(env, "[]");

    size_t samples = (size_t) (len + (holder->has_carry ? 1 : 0)) / 2;
    float stack_floats[2048];
    float *floats = samples <= 2048 ? stack_floats
        : (float *) malloc(samples * sizeof(float));
    if (floats == NULL) {
        (*env)->ReleaseByteArrayElements(env, pcm, bytes, JNI_ABORT);
        return new_json_string(env, "[]");
    }
    size_t k = 0;
    int has = holder->has_carry;
    unsigned char prev = holder->carry;
    for (jsize i = 0; i < len; i++) {
        unsigned char b = (unsigned char) bytes[i];
        if (!has) {
            prev = b;
            has = 1;
        } else {
            int16_t v = (int16_t) ((uint16_t) prev | ((uint16_t) b << 8));
            floats[k++] = (float) v / 32768.0f;
            has = 0;
        }
    }
    holder->has_carry = has;
    holder->carry = prev;
    (*env)->ReleaseByteArrayElements(env, pcm, bytes, JNI_ABORT);

    if (k == 0) return new_json_string(env, "[]");
    pin_current_thread();
    const char *out = tinyasr_session_push(holder->session, floats, k);
    if (floats != stack_floats) free(floats);
    return new_json_string(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeFinish(
        JNIEnv *env, jobject thiz, jlong handle) {
    (void) thiz;
    TinyHolder *holder = (TinyHolder *) (intptr_t) handle;
    if (holder == NULL || holder->session == NULL) {
        return new_json_string(env, "[]");
    }
    pin_current_thread();
    const char *out = tinyasr_session_finish(holder->session);
    jstring result = new_json_string(env, out);
    tinyasr_session_free(holder->session);
    holder->session = NULL;
    holder->has_carry = 0;
    holder->carry = 0;
    return result;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeRelease(
        JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    TinyHolder *holder = (TinyHolder *) (intptr_t) handle;
    if (holder == NULL) return;
    if (holder->session != NULL) tinyasr_session_free(holder->session);
    if (holder->models != NULL) tinyasr_free(holder->models);
    free(holder);
}

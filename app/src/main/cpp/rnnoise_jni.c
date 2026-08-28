/*
 * JNI-мост между Kotlin (util/RnnoiseDenoiser.kt) и нативной библиотекой
 * RNNoise (файлы rnnoise/denoise.c и соседние, взято из
 * https://github.com/xiph/rnnoise, коммит 231b9c0 — последняя версия с
 * ВШИТОЙ моделью в rnn_data.c, до того как апстрим перешёл на скачивание
 * весов отдельным файлом; нам это удобнее, т.к. не нужно тащить модель
 * отдельным ассетом в APK).
 *
 * ПОЧЕМУ это вообще нужно (см. ANDROID_AUDIT.md, раздел 2 "Обработка звука"):
 * десктоп-клиент прогоняет микрофон через RNNoise (нейросетевой шумодав,
 * WASM в браузере / FFI в WinForms) ПЕРЕД отправкой в LiveKit — пользователь
 * попросил "полноценный RNNoise, как на десктопе" для Android, а не просто
 * положиться на штатный NoiseSuppressor телефона (тот сильно уступает по
 * качеству и вообще может отсутствовать на бюджетных чипах).
 *
 * Контракт по кадрам СТРОГО совпадает с десктопным описанием: 480 сэмплов
 * (10 мс) @ 48000 Гц, моно, звук подаётся как float (RNNoise ожидает
 * PCM-семплы в диапазоне примерно [-32768..32767], т.е. "как short, но
 * float"), а не нормализованный [-1..1] — это особенность самого RNNoise,
 * не наша придумка (см. rnnoise_process_frame в оригинале Xiph).
 */
#include <jni.h>
#include <stdlib.h>
#include "rnnoise/rnnoise.h"

JNIEXPORT jlong JNICALL
Java_com_pismo_messenger_util_RnnoiseDenoiser_nativeCreate(JNIEnv *env, jobject thiz) {
    DenoiseState *st = rnnoise_create(NULL); // NULL модель = встроенная (rnn_data.c)
    return (jlong) (intptr_t) st;
}

JNIEXPORT void JNICALL
Java_com_pismo_messenger_util_RnnoiseDenoiser_nativeDestroy(JNIEnv *env, jobject thiz, jlong handle) {
    DenoiseState *st = (DenoiseState *) (intptr_t) handle;
    if (st != NULL) rnnoise_destroy(st);
}

/**
 * Обрабатывает РОВНО один кадр (480 float-сэмплов) на месте (in==out
 * допустимо — используем один и тот же jfloatArray туда и обратно, чтобы не
 * гонять лишние аллокации 100 раз в секунду на каждый кадр звонка).
 * Возвращает вероятность речи (VAD) — на Kotlin-стороне может пригодиться
 * для будущего voice-gate (см. RnnoiseDenoiser.kt), как на десктопе.
 */
JNIEXPORT jfloat JNICALL
Java_com_pismo_messenger_util_RnnoiseDenoiser_nativeProcessFrame(
        JNIEnv *env, jobject thiz, jlong handle, jfloatArray buffer) {
    DenoiseState *st = (DenoiseState *) (intptr_t) handle;
    if (st == NULL) return 0.0f;

    jfloat *frame = (*env)->GetFloatArrayElements(env, buffer, NULL);
    if (frame == NULL) return 0.0f;

    float vadProb = rnnoise_process_frame(st, frame, frame);

    (*env)->ReleaseFloatArrayElements(env, buffer, frame, 0);
    return vadProb;
}

JNIEXPORT jint JNICALL
Java_com_pismo_messenger_util_RnnoiseDenoiser_nativeFrameSize(JNIEnv *env, jobject thiz) {
    return 480; // FRAME_SIZE в rnnoise (10мс @ 48кГц) — см. denoise.c оригинала
}

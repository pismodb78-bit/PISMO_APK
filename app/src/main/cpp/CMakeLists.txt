# Сборка нативного шумодава RNNoise + JNI-моста для Android.
#
# РАНЬШЕ на Android звонки вообще не имели никакой обработки шума (см.
# ANDROID_AUDIT.md) — десктоп прогоняет микрофон через RNNoise (нейросеть),
# а Android полагался только на голые дефолты WebRTC/LiveKit SDK. Здесь
# собирается ТА ЖЕ библиотека RNNoise (исходники Xiph, BSD-лицензия, см.
# rnnoise/COPYING), что стоит за WASM-версией в вебе и FFI-версией в
# WinForms — чтобы качество шумоподавления было максимально близким между
# всеми тремя платформами.
cmake_minimum_required(VERSION 3.22.1)
project(pismo_rnnoise C)

set(CMAKE_C_STANDARD 99)

# -O3: RNNoise — это по факту инференс маленькой нейросети на каждые 10мс
# аудио в реальном времени во время звонка; без оптимизации на слабых
# телефонах он не будет успевать укладываться в 10-миллисекундный бюджет
# кадра, из-за чего звук начнёт заикаться/тормозить.
#
# ВАЖНО: -ffast-math сюда добавлять НЕЛЬЗЯ (даже ради скорости) — код
# RNNoise унаследован от libopus (arch.h) и сам явно проверяет это на этапе
# компиляции: "Cannot build libopus with -ffast-math unless FLOAT_APPROX is
# defined. This could result in crashes on extreme (e.g. NaN) input". То
# есть агрессивные флоат-оптимизации компилятора могут привести к тому, что
# нейросеть выдаст NaN на редком "экстремальном" входном сигнале (например,
# полная тишина или клиппинг микрофона) — и это КРАШНЕТ звонок прямо во
# время разговора. -O3 без -ffast-math даёт почти всю практическую скорость
# без этого риска.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3")

add_library(pismo_rnnoise SHARED
    rnnoise_jni.c
    rnnoise/denoise.c
    rnnoise/kiss_fft.c
    rnnoise/pitch.c
    rnnoise/celt_lpc.c
    rnnoise/rnn.c
    rnnoise/rnn_data.c
)

target_include_directories(pismo_rnnoise PRIVATE rnnoise)

find_library(log-lib log)
target_link_libraries(pismo_rnnoise ${log-lib} m)

#include <jni.h>
#include <algorithm>
#include <cmath>
#include <string>
#include <vector>
#include "tone_curves.h"

namespace filmsim {
void runPureRawEngine(float* rgb, int width, int height, float pureDenoise, float pureDetail);
std::vector<float> decodeRawToLinearFloat(const std::string& path, bool fullSensor);
} // namespace filmsim

extern "C" JNIEXPORT void JNICALL
Java_com_example_editor_pipeline_NativeBridge_nativeProcessLinearBuffer(
    JNIEnv* env,
    jobject /* this */,
    jfloatArray linearRgb,
    jint width,
    jint height,
    jfloat exposureEv,
    jfloat contrast,
    jfloat highlights,
    jfloat shadows,
    jfloat whites,
    jfloat blacks,
    jfloat warmth,
    jfloat tint,
    jfloat pureDenoise,
    jfloat pureDetail,
    jint /* filmSimId */,
    jfloat /* filmSimStrength */
) {
    const int n = width * height;
    jfloat* data = env->GetFloatArrayElements(linearRgb, nullptr);
    if (!data) return;

    filmsim::runPureRawEngine(data, width, height, pureDenoise, pureDetail);

    const float expMul = std::pow(2.0f, std::clamp(exposureEv, -4.0f, 4.0f));
    const float wbR = 1.0f + warmth * 0.28f + tint * 0.09f;
    const float wbG = 1.0f - tint * 0.16f;
    const float wbB = 1.0f - warmth * 0.28f + tint * 0.09f;
    const float cExp = std::clamp(1.0f + contrast * 0.55f, 0.45f, 1.75f);

    for (int i = 0; i < n; ++i) {
        float r = std::max(0.0f, data[i * 3] * expMul * wbR);
        float g = std::max(0.0f, data[i * 3 + 1] * expMul * wbG);
        float b = std::max(0.0f, data[i * 3 + 2] * expMul * wbB);
        const float lIn = filmsim::luminance(r, g, b);
        float lOut = filmsim::applyZoneTone(lIn, blacks, shadows, highlights, whites);
        lOut = 0.18f * std::pow(std::max(lOut / 0.18f, 1e-6f), cExp);
        filmsim::scaleRgbPreserveHue(r, g, b, lOut);
        data[i * 3] = r;
        data[i * 3 + 1] = g;
        data[i * 3 + 2] = b;
    }

    env->ReleaseFloatArrayElements(linearRgb, data, 0);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_editor_pipeline_NativeBridge_nativeDecodeRaw(
    JNIEnv* env,
    jobject /* this */,
    jstring filePath,
    jboolean fullSensor
) {
    const char* cPath = env->GetStringUTFChars(filePath, nullptr);
    if (!cPath) return nullptr;
    std::string path(cPath);
    env->ReleaseStringUTFChars(filePath, cPath);

    auto decoded = filmsim::decodeRawToLinearFloat(path, fullSensor == JNI_TRUE);
    if (decoded.empty()) return nullptr;
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(decoded.size()));
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(decoded.size()), decoded.data());
    return out;
}

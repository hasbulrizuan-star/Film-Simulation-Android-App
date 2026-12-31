#include "tone_curves.h"
#include <algorithm>
#include <cmath>
#include <thread>
#include <vector>

namespace filmsim {

namespace {
inline float softCore(float v, float threshold) {
    const float av = std::abs(v);
    if (av <= threshold) return 0.0f;
    return (v > 0.0f) ? (av - threshold) : -(av - threshold);
}
} // namespace

void runPureRawEngine(
    float* rgb,
    int width,
    int height,
    float pureDenoise,
    float pureDetail
) {
    const int n = width * height;
    if (n < 9 || (pureDenoise < 0.005f && pureDetail < 0.005f)) return;

    std::vector<float> sqrtL(n), cr(n), cb(n);
    for (int i = 0; i < n; ++i) {
        const float r = std::max(0.0f, rgb[i * 3]);
        const float g = std::max(0.0f, rgb[i * 3 + 1]);
        const float b = std::max(0.0f, rgb[i * 3 + 2]);
        const float s = std::sqrt(std::max(0.0f, luminance(r, g, b)));
        sqrtL[i] = s;
        cr[i] = std::sqrt(r) - s;
        cb[i] = std::sqrt(b) - s;
    }

    const int numThreads = std::clamp(static_cast<int>(std::thread::hardware_concurrency()), 2, 8);

    // Stage 1: Multi-scale NLM luma denoise in sqrt(luma) + wide-radius outlier-rejected chroma NR
    if (pureDenoise > 0.005f) {
        std::vector<float> outL(n), outCr(n), outCb(n);
        const float hLuma = 0.018f + pureDenoise * 0.085f;
        const float invHL2 = 1.0f / (hLuma * hLuma);
        const float hChroma = 0.025f + pureDenoise * 0.11f;
        const float invHC2 = 1.0f / (hChroma * hChroma);
        const int sr = (pureDenoise > 0.55f) ? 2 : 1;
        const int crRad = (pureDenoise > 0.45f) ? 3 : 2;

        auto worker = [&](int yStart, int yEnd) {
            for (int y = yStart; y < yEnd; ++y) {
                const int row = y * width;
                for (int x = 0; x < width; ++x) {
                    const int idx = row + x;
                    const float cL = sqrtL[idx];
                    const float cCr = cr[idx];
                    const float cCb = cb[idx];

                    const float gx = std::abs(sqrtL[row + std::min(width - 1, x + 1)] - sqrtL[row + std::max(0, x - 1)]);
                    const float gy = std::abs(sqrtL[std::min(height - 1, y + 1) * width + x] - sqrtL[std::max(0, y - 1) * width + x]);
                    const float flatness = std::exp(-(gx + gy) * 14.0f);
                    const float edgeGate = 0.55f + 0.95f * flatness;

                    float wSum = 1.0f, vSum = cL;
                    for (int dy = -sr; dy <= sr; ++dy) {
                        const int ny = std::clamp(y + dy, 0, height - 1);
                        for (int dx = -sr; dx <= sr; ++dx) {
                            if (dx == 0 && dy == 0) continue;
                            const int nx = std::clamp(x + dx, 0, width - 1);
                            const int nIdx = ny * width + nx;
                            const float dl = sqrtL[nIdx] - cL;
                            const float dCr = cr[nIdx] - cCr;
                            const float dCb = cb[nIdx] - cCb;
                            const float w = std::exp(-((dl * dl) * invHL2 + (dCr * dCr + dCb * dCb) * invHC2 * 0.5f) / edgeGate);
                            vSum += sqrtL[nIdx] * w;
                            wSum += w;
                        }
                    }
                    outL[idx] = cL + (vSum / wSum - cL) * pureDenoise * (0.65f + 0.35f * flatness);

                    float cwSum = 1.0f, crSum = cCr, cbSum = cCb;
                    for (int dy = -crRad; dy <= crRad; ++dy) {
                        const int ny = std::clamp(y + dy, 0, height - 1);
                        for (int dx = -crRad; dx <= crRad; ++dx) {
                            if (dx == 0 && dy == 0) continue;
                            const int nx = std::clamp(x + dx, 0, width - 1);
                            const int nIdx = ny * width + nx;
                            const float dl = std::abs(sqrtL[nIdx] - cL);
                            if (dl > 0.14f) continue;
                            const float dCr = cr[nIdx] - cCr;
                            const float dCb = cb[nIdx] - cCb;
                            const float cd = dCr * dCr + dCb * dCb;
                            const float og = (cd > 0.06f) ? 0.15f : 1.0f;
                            const float w = std::exp(-cd * invHC2) * std::exp(-dl * dl * 28.0f) * og;
                            crSum += cr[nIdx] * w;
                            cbSum += cb[nIdx] * w;
                            cwSum += w;
                        }
                    }
                    outCr[idx] = cCr + (crSum / cwSum - cCr) * pureDenoise;
                    outCb[idx] = cCb + (cbSum / cwSum - cCb) * pureDenoise;
                }
            }
        };

        std::vector<std::thread> pool;
        const int slice = (height + numThreads - 1) / numThreads;
        for (int t = 0; t < numThreads; ++t) {
            int y0 = t * slice;
            int y1 = std::min(height, y0 + slice);
            if (y0 < y1) pool.emplace_back(worker, y0, y1);
        }
        for (auto& th : pool) th.join();

        sqrtL.swap(outL);
        cr.swap(outCr);
        cb.swap(outCb);

        for (int i = 0; i < n; ++i) {
            const float s = std::max(0.0f, sqrtL[i]);
            const float nl = s * s;
            const float sr = std::max(0.0f, s + cr[i]);
            const float sb = std::max(0.0f, s + cb[i]);
            rgb[i * 3] = sr * sr;
            rgb[i * 3 + 2] = sb * sb;
            rgb[i * 3 + 1] = std::max(0.0f, (nl - 0.2126f * rgb[i * 3] - 0.0722f * rgb[i * 3 + 2]) / 0.7152f);
        }
    }

    // Stage 2: Two-scale Difference-of-Gaussians Pure Detail + 3x3 min/max overshoot clamping
    if (pureDetail > 0.005f) {
        const float coring = 0.003f + pureDenoise * 0.016f;
        const float fineGain = pureDetail * 0.85f;
        const float microGain = pureDetail * 0.45f;

        for (int y = 0; y < height; ++y) {
            const int yt = std::max(0, y - 1);
            const int yb = std::min(height - 1, y + 1);
            const int yt2 = std::max(0, y - 2);
            const int yb2 = std::min(height - 1, y + 2);
            const int row = y * width;
            for (int x = 0; x < width; ++x) {
                const int xl = std::max(0, x - 1);
                const int xr = std::min(width - 1, x + 1);
                const int xl2 = std::max(0, x - 2);
                const int xr2 = std::min(width - 1, x + 2);
                const int idx = row + x;
                const float c = sqrtL[idx];
                float lMin = c, lMax = c, b3 = 0.0f;
                for (int ky = yt; ky <= yb; ++ky) {
                    for (int kx = xl; kx <= xr; ++kx) {
                        const float v = sqrtL[ky * width + kx];
                        b3 += v;
                        if (v < lMin) lMin = v;
                        if (v > lMax) lMax = v;
                    }
                }
                b3 /= 9.0f;
                const float b5 = (b3 * 4.0f + sqrtL[yt2 * width + x] + sqrtL[yb2 * width + x] +
                                  sqrtL[row + xl2] + sqrtL[row + xr2]) / 8.0f;
                float sOut = c + softCore(c - b3, coring) * fineGain +
                             softCore(b3 - b5, coring * 1.4f) * microGain;
                const float pad = (lMax - lMin) * 0.12f;
                sOut = std::clamp(sOut, std::max(0.0f, lMin - pad), lMax + pad);
                const float oldL = c * c;
                if (oldL > 1e-6f) {
                    const float ratio = std::clamp((sOut * sOut) / oldL, 0.4f, 2.5f);
                    rgb[idx * 3] *= ratio;
                    rgb[idx * 3 + 1] *= ratio;
                    rgb[idx * 3 + 2] *= ratio;
                }
            }
        }
    }
}

} // namespace filmsim

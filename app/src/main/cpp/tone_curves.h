#pragma once
#include <algorithm>
#include <cmath>

namespace filmsim {

constexpr float kBlacksEnd = 0.08f;
constexpr float kShadowsEnd = 0.19f;
constexpr float kMidtonesEnd = 0.36f;
constexpr float kWhitesStart = 0.52f;

inline float luminance(float r, float g, float b) {
    return 0.2126f * r + 0.7152f * g + 0.0722f * b;
}

inline float evalZoneShadow(float l, float s, float zoneEnd = kShadowsEnd,
                            float liftK = 1.75f, float darkenK = 0.85f) {
    if (l <= 0.0f || l >= zoneEnd || std::abs(s) < 1e-5f) return l;
    const float u = l / zoneEnd;
    const float k = (s >= 0.0f) ? (s * liftK) : (s * darkenK);
    const float o = 1.0f - u;
    return (u + k * u * o * o) * zoneEnd;
}

inline float evalZoneBlacks(float l, float b) {
    if (l <= 0.0f || std::abs(b) < 1e-5f) return l;
    float base = (l < kBlacksEnd) ? evalZoneShadow(l, b, kBlacksEnd, 1.55f, 0.88f) : l;
    if (b > 0.0f && base < 0.14f) {
        const float t = std::clamp(1.0f - base / 0.14f, 0.0f, 1.0f);
        base += b * 0.012f * t * t;
    }
    return base;
}

inline float evalZoneHighlight(float l, float h, float zoneStart = kMidtonesEnd) {
    if (l <= zoneStart || std::abs(h) < 1e-5f) return l;
    const float d = l - zoneStart;
    if (h < 0.0f) {
        return zoneStart + d / (1.0f + (-h) * 1.85f * d);
    }
    return zoneStart + d * (1.0f + h * 1.15f * d / (d + 0.35f));
}

inline float evalZoneWhites(float l, float w) {
    if (l <= kWhitesStart || std::abs(w) < 1e-5f) return l;
    const float d = l - kWhitesStart;
    if (w < 0.0f) {
        return kWhitesStart + d / (1.0f + (-w) * 1.65f * d);
    }
    return kWhitesStart + d * (1.0f + w * 1.25f * d / (d + 0.30f));
}

inline float applyZoneTone(float lIn, float blacks, float shadows, float highlights, float whites) {
    if (lIn <= 0.0f) return 0.0f;
    float l = evalZoneBlacks(lIn, std::clamp(blacks, -1.0f, 1.0f));
    l = evalZoneShadow(l, std::clamp(shadows, -1.0f, 1.0f));
    l = evalZoneHighlight(l, std::clamp(highlights, -1.0f, 1.0f));
    l = evalZoneWhites(l, std::clamp(whites, -1.0f, 1.0f));
    return std::max(0.0f, l);
}

inline void scaleRgbPreserveHue(float& r, float& g, float& b, float lOut) {
    const float l = std::max(luminance(r, g, b), 1e-6f);
    const float prePeak = std::max({r, g, b});
    const float ratio = lOut / l;
    r *= ratio;
    g *= ratio;
    b *= ratio;

    if (prePeak > 1.0f && l > kWhitesStart) {
        const float ds = std::min(0.28f, (prePeak - 1.0f) * 0.22f *
            std::clamp((l - kWhitesStart) / 0.48f, 0.0f, 1.0f));
        const float outL = luminance(r, g, b);
        r += (outL - r) * ds;
        g += (outL - g) * ds;
        b += (outL - b) * ds;
    }
    r = std::max(0.0f, r);
    g = std::max(0.0f, g);
    b = std::max(0.0f, b);
}

} // namespace filmsim

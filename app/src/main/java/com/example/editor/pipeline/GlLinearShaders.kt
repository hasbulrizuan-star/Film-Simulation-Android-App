package com.example.editor.pipeline

/**
 * OpenGL ES 3.2 fragment shader source for real-time 60fps 16-bit/half-float linear-light preview.
 * Runs the exact same zone-isolated C1-smooth monotonic tone math on GPU as the C++ export engine.
 */
object GlLinearShaders {
    const val VERTEX_SHADER = """#version 320 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
out vec2 vUv;
void main() {
    vUv = aTexCoord;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val FRAGMENT_SHADER = """#version 320 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTexture;
uniform float uExposureEv;
uniform float uContrast;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uWarmth;
uniform float uTint;
uniform float uSaturation;
uniform float uVibrance;
uniform float uVignette;

vec3 srgbToLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}

vec3 linearToSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

float evalZoneShadow(float l, float s, float zEnd, float liftK, float darkK) {
    if (l <= 0.0 || l >= zEnd) return l;
    float u = l / zEnd;
    float k = s >= 0.0 ? s * liftK : s * darkK;
    float o = 1.0 - u;
    return (u + k * u * o * o) * zEnd;
}

float evalZoneHighlight(float l, float h, float zStart) {
    if (l <= zStart) return l;
    float d = l - zStart;
    if (h < 0.0) {
        return zStart + d / (1.0 + (-h) * 1.85 * d);
    }
    return zStart + d * (1.0 + h * 1.15 * d / (d + 0.35));
}

void main() {
    vec3 rgb = srgbToLinear(texture(uTexture, vUv).rgb);
    float expMul = exp2(uExposureEv);
    rgb *= vec3(
        expMul * (1.0 + uWarmth * 0.28 + uTint * 0.09),
        expMul * (1.0 - uTint * 0.16),
        expMul * (1.0 - uWarmth * 0.28 + uTint * 0.09)
    );
    rgb = max(rgb, vec3(0.0));

    float lIn = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    float l = evalZoneShadow(lIn, uBlacks, 0.08, 1.55, 0.88);
    l = evalZoneShadow(l, uShadows, 0.19, 1.75, 0.85);
    l = evalZoneHighlight(l, uHighlights, 0.36);
    if (l > 0.52) {
        float d = l - 0.52;
        l = uWhites < 0.0 ? 0.52 + d / (1.0 + (-uWhites) * 1.65 * d)
                          : 0.52 + d * (1.0 + uWhites * 1.25 * d / (d + 0.30));
    }
    l = 0.18 * pow(max(l / 0.18, 1e-5), clamp(1.0 + uContrast * 0.55, 0.45, 1.75));

    float prePeak = max(rgb.r, max(rgb.g, rgb.b));
    rgb *= (l / max(lIn, 1e-5));
    if (prePeak > 1.0 && lIn > 0.52) {
        float ds = min(0.28, (prePeak - 1.0) * 0.22 * clamp((lIn - 0.52) / 0.48, 0.0, 1.0));
        float lOut = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
        rgb = mix(rgb, vec3(lOut), ds);
    }

    float lS = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    rgb = max(mix(vec3(lS), rgb, 1.0 + uSaturation), vec3(0.0));

    float dist = length(vUv - 0.5) * 1.4142;
    rgb *= clamp(1.0 + uVignette * 0.85 * smoothstep(0.35, 1.0, dist), 0.1, 1.8);

    fragColor = vec4(linearToSrgb(rgb), 1.0);
}
"""
}

// The MIT License(MIT)
//
// Copyright(c) 2022-2023 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy of
// this software and associated documentation files(the "Software"), to deal in
// the Software without restriction, including without limitation the rights to
// use, copy, modify, merge, publish, distribute, sublicense, and / or sell copies of
// the Software, and to permit persons to whom the Software is furnished to do so,
// subject to the following conditions :
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
// FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.IN NO EVENT SHALL THE AUTHORS OR
// COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
// IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
// CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

// NVIDIA Image Scaling SDK v1.0.3, SDR FP32 NVSharpen.
// https://github.com/NVIDIAGameWorks/NVIDIAImageScaling/tree/main/NIS
// Adapted from NIS_Config.h and NIS_Scaler.h for a one-to-one fragment pass.
// The four profiles below consume only 13 of the compute shader's 5x5 taps.

float nisLuma(ivec2 p) {
    return luma(texelFetch(InSampler, clamp(p, ivec2(0), ivec2(InSize) - 1), 0).rgb);
}

// GetEdgeMap at the center of the support. Return weights in SDK order
// (0, 90, 45, 135 degrees), including the mixed axial/diagonal case.
vec4 nisEdgeMap(float nw, float n, float ne, float w, float e, float sw, float s, float se) {
    const float kDetectRatio = 2.0 * 1127.0 / 1024.0;
    const float kDetectThres = 64.0 / 1024.0;
    float g0 = abs(nw + n + ne - sw - s - se);
    float g45 = abs(w + nw + n - s - se - e);
    float g90 = abs(nw + w + sw - ne - e - se);
    float g135 = abs(w + sw + s - n - ne - e);

    float axial = max(g0, g90), axialMin = min(g0, g90);
    float diagonal = max(g45, g135), diagonalMin = min(g45, g135);
    bool a = axial > axialMin * kDetectRatio && axial > kDetectThres && axial > diagonalMin;
    bool d = diagonal > diagonalMin * kDetectRatio && diagonal > kDetectThres && diagonal > axialMin;
    float wa = a ? 1.0 : 0.0;
    float wd = d ? 1.0 : 0.0;
    if (a && d) {
        wa = min(axial / (axial + diagonal), 1.0);
        wd = 1.0 - wa;
    }
    return vec4(g0 >= g90 ? wa : 0.0, g0 < g90 ? wa : 0.0,
                g45 >= g135 ? wd : 0.0, g45 < g135 ? wd : 0.0);
}

// EvalUSM and CalcLTIFast evaluated in parallel for all four directions.
vec4 nisDirUSM(vec4 p0, vec4 p1, float center, vec4 p3, vec4 p4, float sharpness) {
    // NVSharpenUpdateConfig uses separate slopes above and below 50%.
    float slider = clamp(sharpness, 0.0, 1.0) - 0.5;
    float minScale = slider >= 0.0 ? 1.25 : 1.0;
    float maxScale = slider >= 0.0 ? 1.25 : 1.75;
    float strengthMin = max(0.0, 0.4 + slider * minScale * 1.2);
    float strengthMax = 1.6 + slider * maxScale * 1.8;
    float limitMin = max(0.1, 0.14 + slider * minScale * 0.32);
    float limitMax = 0.5 + slider * minScale * 0.6;

    float scaleY = 1.0 - clamp((center - 0.45) * (1.0 / (0.9 - 0.45)), 0.0, 1.0);
    float strength = scaleY * (strengthMax - strengthMin) + strengthMin;
    float limit = (scaleY * (limitMax - limitMin) + limitMin) * center;
    vec4 usm = (-0.6001 * p1 + 1.2002 * center - 0.6001 * p3) * strength;

    vec4 a = max(max(p0, p1), center) - min(min(p0, p1), center);
    vec4 b = max(max(p3, p4), center) - min(min(p3, p4), center);
    vec4 ratio = max(a, b) / (min(a, b) + 1.0 / 255.0);
    vec4 lti = 1.0 - clamp((ratio - 2.0) * (1.0 / 8.0), 0.0, 1.0);
    return clamp(usm, -limit, limit) * lti;
}

vec4 NVSharpen(ivec2 p, float sharpness) {
    vec4 source = texelFetch(InSampler, p, 0);
    if (sharpness <= 0.0) return source;
    float nw = nisLuma(p + ivec2(-1, -1));
    float n  = nisLuma(p + ivec2( 0, -1));
    float ne = nisLuma(p + ivec2( 1, -1));
    float w  = nisLuma(p + ivec2(-1,  0));
    float e  = nisLuma(p + ivec2( 1,  0));
    float sw = nisLuma(p + ivec2(-1,  1));
    float s  = nisLuma(p + ivec2( 0,  1));
    float se = nisLuma(p + ivec2( 1,  1));
    vec4 weights = nisEdgeMap(nw, n, ne, w, e, sw, s, se);
    if (all(equal(weights, vec4(0.0)))) return source;

    vec4 p0 = vec4(nisLuma(p + ivec2(0, -2)), nisLuma(p + ivec2(-2, 0)), nw, sw);
    vec4 p1 = vec4(n, w, mix(w, n, 0.5), mix(s, w, 0.5));
    vec4 p3 = vec4(s, e, mix(s, e, 0.5), mix(e, n, 0.5));
    vec4 p4 = vec4(nisLuma(p + ivec2(0, 2)), nisLuma(p + ivec2(2, 0)), se, ne);
    float usmY = dot(nisDirUSM(p0, p1, luma(source.rgb), p3, p4, sharpness), weights);
    return vec4(clamp(source.rgb + usmY, 0.0, 1.0), source.a);
}

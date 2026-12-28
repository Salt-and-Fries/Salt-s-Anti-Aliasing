highp vec4 sgsrSrgbOutput(highp vec4 linearColor) {
    // Match the RGBA16F intermediate that the separate encode pass sampled.
    highp vec2 rg = unpackHalf2x16(packHalf2x16(linearColor.rg));
    highp vec2 ba = unpackHalf2x16(packHalf2x16(linearColor.ba));
    highp vec3 positive = max(vec3(rg, ba.x), vec3(0.0));
    highp vec3 low = positive * 12.92;
    highp vec3 high = 1.055 * pow(positive, vec3(1.0 / 2.4)) - 0.055;
    return vec4(mix(high, low, lessThanEqual(positive, vec3(0.0031308))), ba.y);
}

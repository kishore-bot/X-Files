#include <metal_stdlib>
using namespace metal;

// Normalized coordinates keep the wallpaper aligned with the Android AGSL version.
[[ stitchable ]] half4 xfilesWave(float2 point, half4 color, float4 bounds, float dark, float intensity) {
    float2 uv = (point - bounds.xy) / max(bounds.zw, float2(1.0));
    float x = uv.x;
    float y = uv.y;
    float ridge = y + x * 0.65 + 0.045 * sin(6.1 * x);
    float crest = ridge - 0.66;
    float fold = ridge - 0.77 - 0.035 * sin(7.2 * x);
    float tail = y + x * 0.50 - 1.10 + 0.03 * sin(6.0 * x);
    float3 pearl = mix(float3(0.94, 0.97, 1.0), float3(0.035, 0.085, 0.18), dark);
    float3 iris = mix(float3(0.82, 0.78, 1.0), float3(0.06, 0.07, 0.19), dark);
    float3 blue = mix(float3(0.06, 0.58, 1.0), float3(0.01, 0.21, 0.62), dark);
    float3 cyan = mix(float3(0.29, 0.91, 1.0), float3(0.02, 0.46, 0.88), dark);
    float3 base = mix(pearl, iris, smoothstep(0.58, 1.43, ridge));
    float3 result = mix(base, blue, 0.38 * smoothstep(0.20, 0.75, ridge));
    result = mix(result, cyan, 0.66 * (1.0 - smoothstep(0.0, 0.15, abs(crest))));
    result = mix(result, blue, smoothstep(-0.003, 0.005, crest) * (1.0 - smoothstep(0.0, 0.16, crest)));
    result = mix(result, cyan, 0.8 * smoothstep(-0.005, 0.0, fold) * (1.0 - smoothstep(0.0, 0.13, fold)));
    result = mix(result, iris, smoothstep(0.81, 1.13, ridge));
    result = mix(result, blue, 0.62 * smoothstep(-0.006, 0.0, tail) * (1.0 - smoothstep(0.0, 0.09, tail)));
    float glint = 1.0 - smoothstep(0.0, 0.0025, min(abs(crest), min(abs(fold), abs(tail))));
    float3 rgb = mix(base, mix(result, float3(1.0), 0.62 * glint), intensity);
    return half4(half3(rgb), 1.0h) * color.a;
}

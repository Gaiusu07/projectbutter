#version 330
#extension GL_ARB_separate_shader_objects : require

// Each output texel holds the farthest depth of the block of the depth buffer it covers.
// Depth is reversed-Z (near = 1, far = 0), so farthest is the minimum.

uniform sampler2D DepthSampler;

layout(location = 0) out vec4 FragColor;

void main() {
    ivec2 srcSize = textureSize(DepthSampler, 0);
    ivec2 outSize = ivec2(OUT_WIDTH, OUT_HEIGHT);
    ivec2 texel = ivec2(gl_FragCoord.xy);
    ivec2 start = texel * srcSize / outSize;
    ivec2 end = max((texel + 1) * srcSize / outSize, start + 1);
    end = min(end, srcSize);

    float farthest = 1.0;
    for (int y = start.y; y < end.y; y++) {
        for (int x = start.x; x < end.x; x++) {
            farthest = min(farthest, texelFetch(DepthSampler, ivec2(x, y), 0).r);
        }
    }
    FragColor = vec4(farthest, 0.0, 0.0, 0.0);
}

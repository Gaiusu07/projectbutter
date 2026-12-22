#version 330
#extension GL_ARB_separate_shader_objects : require
#extension GL_ARB_texture_gather : require

// Each output texel holds the farthest depth of the block of the depth buffer it covers.
// Depth is reversed-Z (near = 1, far = 0), so farthest is the minimum. Texels are read four at a
// time; a block with an odd side also takes in its neighbor's first texels, which only makes the
// result farther (safer).

uniform sampler2D DepthSampler;

layout(location = 0) out vec4 FragColor;

void main() {
    ivec2 srcSize = textureSize(DepthSampler, 0);
    ivec2 outSize = ivec2(OUT_WIDTH, OUT_HEIGHT);
    ivec2 texel = ivec2(gl_FragCoord.xy);
    ivec2 start = texel * srcSize / outSize;
    ivec2 end = max((texel + 1) * srcSize / outSize, start + 1);
    end = min(end, srcSize);

    vec2 texelSize = 1.0 / vec2(srcSize);
    vec4 farthest = vec4(1.0);
    for (int y = start.y; y < end.y; y += 2) {
        for (int x = start.x; x < end.x; x += 2) {
            farthest = min(farthest, textureGather(DepthSampler, vec2(x + 1, y + 1) * texelSize));
        }
    }
    FragColor = vec4(min(min(farthest.x, farthest.y), min(farthest.z, farthest.w)), 0.0, 0.0, 0.0);
}

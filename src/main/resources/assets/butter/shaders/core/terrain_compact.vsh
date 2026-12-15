#version 330
#extension GL_ARB_separate_shader_objects : require

// Butter's compact terrain vertex (20 bytes, see CompactTerrainCodec). After decoding, this is
// vanilla's core/terrain vertex shader line for line, so the fragment shader and every define
// (MULTIDRAW_TERRAIN, OIT_ALPHA_ONLY, ...) behave exactly as in vanilla.

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <minecraft:terrainglobals.glsl>
#ifndef MULTIDRAW_TERRAIN
    #include <minecraft:chunksection.glsl>
#endif

layout(location = 0) in uvec2 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in uvec2 UV0;
layout(location = 3) in uvec4 UV2;
#ifdef MULTIDRAW_TERRAIN
layout(location = 4) in ivec3 ChunkPosition;
layout(location = 5) in float ChunkVisibility;
#endif

#ifndef OIT_ALPHA_ONLY
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord0;
layout(location = 4) out float chunkVisibility;

vec3 butter_section_position() {
    uvec3 hi = (uvec3(Position.x) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    uvec3 lo = (uvec3(Position.y) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    return vec3((hi << 10u) | lo) * (1.0 / 32768.0) - 8.0;
}

void main() {
    vec3 pos = butter_section_position() + (ChunkPosition - CameraBlockPos) + CameraOffset;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    #ifndef OIT_ALPHA_ONLY
    vertexColor = Color * sample_lightmap(Sampler2, ivec2(UV2.xy));
    #else
    vertexColor = Color;
    #endif
    texCoord0 = vec2(UV0) * (1.0 / 65536.0);

    const float chunkFullyVisibleRange = 16.0;
    float dist = length(pos);
    chunkVisibility = mix(1.0, ChunkVisibility, clamp((dist - chunkFullyVisibleRange) / chunkFullyVisibleRange, 0.0, 1.0));
}

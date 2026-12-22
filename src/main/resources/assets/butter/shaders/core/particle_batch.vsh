#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>

// One record per particle; see ParticleBatches. The rest is what the game's core/particle does.
layout(location = 0) in vec4 PositionTurn;
layout(location = 1) in vec4 TurnSize;
layout(location = 2) in vec4 Texture;
layout(location = 3) in vec4 Color;
layout(location = 4) in ivec2 UV2;

uniform sampler2D Sampler2;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec2 texCoord0;
layout(location = 3) out vec4 vertexColor;

void main() {
    int corner = gl_VertexIndex & 3;
    bool right = corner < 2;
    bool top = corner == 1 || corner == 2;
    vec3 point = vec3(right ? 1.0 : -1.0, top ? 1.0 : -1.0, 0.0);
    vec4 turn = vec4(PositionTurn.w, TurnSize.xyz);
    point += 2.0 * cross(turn.xyz, cross(turn.xyz, point) + turn.w * point);
    vec3 position = PositionTurn.xyz + point * TurnSize.w;

    gl_Position = ProjMat * ModelViewMat * vec4(position, 1.0);

    sphericalVertexDistance = fog_spherical_distance(position);
    cylindricalVertexDistance = fog_cylindrical_distance(position);
    texCoord0 = vec2(right ? Texture.y : Texture.x, top ? Texture.z : Texture.w);
    vertexColor = Color * sample_lightmap(Sampler2, UV2);
}

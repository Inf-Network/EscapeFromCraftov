#version 330
#moj_import <minecraft:globals.glsl>

uniform sampler2D InSampler;
uniform sampler2D DepthSampler;

out vec4 fragColor;

// Craftov tactical light: see tools/art/flashlight.py for how the mode arrives in GameTime.
void main() {
    vec4 base = texelFetch(InSampler, ivec2(gl_FragCoord.xy), 0);
    float t = GameTime * 24000.0 + 24000.0;
    int mode = int(floor(t / 3000.0));
    if (GameTime >= 0.0 || mode < 1 || mode > 2) {
        fragColor = base;
        return;
    }
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    float depth = texture(DepthSampler, uv).r;
    if (depth >= 1.0) {
        fragColor = base; // sky: nothing to light
        return;
    }
    // Eye distance with the far plane taken as infinite (near plane 0.05).
    float dist = 0.05 / max(1.0 - depth, 0.000001);
    vec2 p = (uv - 0.5) * vec2(ScreenSize.x / ScreenSize.y, 1.0);
    float r = length(p);
    float cone = 1.0 - smoothstep(0.10, 0.42, r);
    float hot = 1.0 - smoothstep(0.0, 0.13, r);
    float reach = 1.0 - smoothstep(4.0, 36.0, dist);
    // Strobe: 4 ticks bright, 4 dim (2.5 Hz), in step with the server's light blocks.
    float pulse = mode == 2 ? (mod(t, 8.0) < 4.0 ? 1.4 : 0.2) : 1.0;
    float light = (0.8 * cone + 0.35 * hot) * reach * pulse;
    vec3 lit = base.rgb * (1.0 + 2.4 * light) + vec3(1.0, 0.95, 0.84) * 0.05 * light;
    fragColor = vec4(min(lit, vec3(1.0)), base.a);
}

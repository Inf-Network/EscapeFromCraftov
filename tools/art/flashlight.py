"""Tactical light cone, drawn on the holder's own screen by a pass added to vanilla's
transparency post chain (it only runs with Improved Transparency on).

The server tells this client the light is on through the game time it sends (Nms SelfHandler):
-24000 + 3000 * mode + tick % 240, mode 1 steady and 2 strobe. The client keeps ticking the time
between the server's once-a-second updates, so the mode stays readable and the strobe's 8-tick
phase follows the server's tick. Day time, and so the sky, is untouched. Everyone else (and anyone
without the option) still sees the light blocks, spot and flare the server places."""


# Vanilla 1.21.11 post_effect/transparency.json with the light pass between the composite and
# the copy back to main.
TRANSPARENCY_JSON = """{
  "targets": {
    "final": {},
    "craftov:lit": {}
  },
  "passes": [
    {
      "vertex_shader": "minecraft:core/screenquad",
      "fragment_shader": "minecraft:post/transparency",
      "inputs": [
        {
          "sampler_name": "Main",
          "target": "minecraft:main"
        },
        {
          "sampler_name": "MainDepth",
          "target": "minecraft:main",
          "use_depth_buffer": true
        },
        {
          "sampler_name": "Translucent",
          "target": "minecraft:translucent"
        },
        {
          "sampler_name": "TranslucentDepth",
          "target": "minecraft:translucent",
          "use_depth_buffer": true
        },
        {
          "sampler_name": "ItemEntity",
          "target": "minecraft:item_entity"
        },
        {
          "sampler_name": "ItemEntityDepth",
          "target": "minecraft:item_entity",
          "use_depth_buffer": true
        },
        {
          "sampler_name": "Particles",
          "target": "minecraft:particles"
        },
        {
          "sampler_name": "ParticlesDepth",
          "target": "minecraft:particles",
          "use_depth_buffer": true
        },
        {
          "sampler_name": "Clouds",
          "target": "minecraft:clouds"
        },
        {
          "sampler_name": "CloudsDepth",
          "target": "minecraft:clouds",
          "use_depth_buffer": true
        },
        {
          "sampler_name": "Weather",
          "target": "minecraft:weather"
        },
        {
          "sampler_name": "WeatherDepth",
          "target": "minecraft:weather",
          "use_depth_buffer": true
        }
      ],
      "output": "final"
    },
    {
      "vertex_shader": "minecraft:core/screenquad",
      "fragment_shader": "craftov:post/flashlight",
      "inputs": [
        {
          "sampler_name": "In",
          "target": "final"
        },
        {
          "sampler_name": "Depth",
          "target": "minecraft:main",
          "use_depth_buffer": true
        }
      ],
      "output": "craftov:lit",
      "uniforms": {
        "Globals": []
      }
    },
    {
      "vertex_shader": "minecraft:core/screenquad",
      "fragment_shader": "minecraft:post/blit",
      "inputs": [
        {
          "sampler_name": "In",
          "target": "craftov:lit"
        }
      ],
      "uniforms": {
        "BlitConfig": [
          {
            "name": "ColorModulate",
            "type": "vec4",
            "value": [
              1.0,
              1.0,
              1.0,
              1.0
            ]
          }
        ]
      },
      "output": "minecraft:main"
    }
  ]
}
"""


FLASHLIGHT_FSH = """#version 330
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
"""

// Ciderlight composite pass: runs once after the world is drawn, before the hand and HUD.
// Reads the scene color straight from tile memory (framebuffer fetch) and the scene depth as a texture.
// Terrain shadows itself in its own shader and writes alpha 0; anything else opaque (entities, items,
// particles) still has alpha 1 and is shadowed here from the depth buffer. A shadowed scattering
// volume supplies both fog absorption and illumination, then screen-space sun rays and a final grade.

#include <metal_stdlib>
using namespace metal;

#include "frame.metal"

// Samples along the fog, underwater and screen-space shaft marches. Low quality (Quality.LOW) takes fewer, longer
// steps; the fog and water are accumulated over frames with a moving dither, which hides most of the difference.
#ifdef MC_QUALITY_LOW
constant int AIR_STEPS = 16;
constant int WATER_STEPS = 16;
constant int SHAFT_STEPS = 8;
constant float SHAFT_DECAY = 0.884736; // 0.96 cubed: the same falloff towards the sun in a third of the samples
#else
constant int AIR_STEPS = 24;
constant int WATER_STEPS = 24;
constant int SHAFT_STEPS = 24;
constant float SHAFT_DECAY = 0.96; // each shaft sample counts this much less than the one before it
#endif

struct VOut {
    float4 position [[position]];
    float2 uv;            // GL-style: y up, matches render target row order
    float2 lightUV;       // screen position of the sun or moon
    float lightOnScreen;
};

vertex VOut composite_vertex(uint vid [[vertex_id]], constant FrameData &frame [[buffer(0)]]) {
    float2 p = float2((vid << 1) & 2, vid & 2);
    VOut o;
    o.position = float4(p * 2.0 - 1.0, 0.0, 1.0);
    o.position.y = -o.position.y;
    o.uv = p;
    float4 clip = frame.viewProj * float4(frame.sunDir.xyz * 1000.0, 1.0);
    o.lightOnScreen = clip.w > 0.0 ? 1.0 : 0.0;
    o.lightUV = clip.xy / max(clip.w, 1e-4) * 0.5 + 0.5;
    return o;
}

static float3 grade(float3 c, constant FrameData &frame) {
    // Gentle filmic S-curve, a touch of saturation and warmth, after the exposure slider.
    c *= frame.lightTuning.z;
    float3 x = saturate(c); // the S-curve folds values above 1 back down
    // The contrast curve only applies to mid and bright tones; dark tones are left alone so nights stay readable
    // (Complementary lifts its tonemap off dark colours the same way).
    float l0 = dot(x, float3(0.2126, 0.7152, 0.0722));
    float contrast = 0.2 * frame.colorTuning.x;
    x = mix(x, x * x * (3.0 - 2.0 * x) * contrast + x * (1.0 - contrast), smoothstep(0.05, 0.3, l0));
    float l = dot(x, float3(0.2126, 0.7152, 0.0722));
    x = mix(float3(l), x, frame.lightTuning.w);
    float temp = frame.colorTuning.y;
    x *= float3(1.01 + temp * 0.08, 1.0, 0.98 - temp * 0.08);
    return saturate(x);
}

static float3 reconstruct(constant FrameData &frame, float2 uv, float depth) {
    float4 clip = float4(uv * 2.0 - 1.0, depth, 1.0);
    float4 world = frame.invViewProj * clip;
    return world.xyz / world.w;
}

struct ViewRay {
    float3 origin;    // effective eye in camera-relative world space, including projection-space view bob
    float3 direction;
};

static ViewRay view_ray(constant FrameData &frame, float2 uv) {
    // Minecraft multiplies the walking/hurt bob transform into its perspective projection. Consequently
    // unprojecting a near-plane point does NOT give a vector from (0,0,0). Unproject the perspective eye
    // (a homogeneous clip-space direction) too, and subtract it before normalizing. Otherwise a few cm
    // of walking bob become a large, periodic angular error in the fog and its forward-scattering glow.
    float4 eye = frame.invViewProj * float4(0.0, 0.0, 1.0, 0.0);
    ViewRay ray;
    ray.origin = eye.xyz / eye.w;
    ray.direction = normalize(reconstruct(frame, uv, 1.0) - ray.origin);
    return ray;
}

// Interleaved gradient noise: a stable per-pixel dither for the volumetric march.
static float gradient_noise(float2 p) {
    return fract(52.9829189 * fract(0.06711056 * p.x + 0.00583715 * p.y));
}

#include "shadow.metal"
#include "water.metal"
#include "atmosphere.metal"
#include "ao.metal"
// Local water visibility. The underwater volume stays within the near cascade.
static float3 shadow_point(constant FrameData &frame, depth2d<float> shadowMap, sampler shadowSampler, texture2d<float> shadowColor,
                           texture2d<float> cloudMap, float3 worldPos) {
    float4 sp = frame.shadowMat * float4(worldPos + frame.camToAnchor.xyz, 1.0);
    float2 uv = float2(sp.x * 0.5 + 0.5, 0.5 - sp.y * 0.5);
    if (any(uv < 0.0) || any(uv > 1.0) || sp.z < 0.0 || sp.z >= 1.0) {
        return float3(1.0);
    }
    float3 transmission = shadow_transmission(shadowColor, uv, sp.z - 0.0006) * cloud_shadow_point(frame, cloudMap, uv, worldPos.y);
    return shadowMap.sample_compare(shadowSampler, uv, sp.z - 0.0006) * transmission;
}

// Blend shadow cascades by actual map coverage, retaining the matrix of each captured map.
// Missing coverage supplies ambient fog only; it must never invent a sunlit shaft.
// `nearPoint` and `farPoint` are `p` in the two maps' clip spaces. Both projections are orthographic, so a ray march
// can step them along the ray instead of transforming every sample.
static float3 air_visibility(constant FrameData &frame, depth2d<float> nearMap, depth2d<float> farMap,
                             sampler compare, texture2d<float> transmission, texture2d<float> farTransmission,
                             texture2d<float> cloudMap, float3 p, float3 nearPoint, float3 farPoint) {
    // How much of the answer comes from the near map: all of it well inside, none outside.
    float nearWeight = 0.0;
    float2 nearUV = float2(nearPoint.x * 0.5 + 0.5, 0.5 - nearPoint.y * 0.5);
    if (frame.params.w >= 0.5 && all(nearUV >= 0.0) && all(nearUV <= 1.0) && nearPoint.z >= 0.0 && nearPoint.z < 1.0) {
        float edge = min(min(nearUV.x, nearUV.y), min(1.0 - nearUV.x, 1.0 - nearUV.y));
        nearWeight = smoothstep(0.025, 0.10, edge);
    }
    float3 farVis = float3(0.0);
    float farOpen = 1.0; // the far map's occlusion alone, 1 where it has no coverage
    // Well inside the near map the far map adds nothing: the near map holds every caster between it and the light
    // (it is drawn with depth clamping), and the far map's tint is not blended in there.
    if (frame.farCamToAnchor.w > 0.5 && nearWeight < 1.0) {
        float3 sp = farPoint;
        float2 uv = float2(sp.x * 0.5 + 0.5, 0.5 - sp.y * 0.5);
        if (all(uv >= 0.0) && all(uv <= 1.0) && sp.z >= 0.0 && sp.z < 1.0) {
            farOpen = farMap.sample_compare(compare, uv, sp.z - 0.00035);
            float edge = min(min(uv.x, uv.y), min(1.0 - uv.x, 1.0 - uv.y));
            farVis = farOpen * smoothstep(0.0, 0.025, edge) * shadow_transmission(farTransmission, uv, sp.z - 0.00035);
        }
    }
    if (nearWeight <= 0.0) return farVis;
    // In the band where the maps blend, the far map's occlusion is applied to the near map's answer too.
    // Clouds are in the far map's tint and, for the near map's area, in the cloud map.
    float nearOpen = min(nearMap.sample_compare(compare, nearUV, nearPoint.z - 0.0006), farOpen);
    // Fully shadowed: no glass or cloud tint to look up.
    float3 nearVis = nearOpen > 0.0 ? nearOpen * shadow_transmission(transmission, nearUV, nearPoint.z - 0.0006)
                                      * cloud_shadow_point(frame, cloudMap, nearUV, p.y)
                                    : float3(0.0);
    return mix(farVis, nearVis, nearWeight);
}

static float3 air_visibility(constant FrameData &frame, depth2d<float> nearMap, depth2d<float> farMap,
                             sampler compare, texture2d<float> transmission, texture2d<float> farTransmission,
                             texture2d<float> cloudMap, float3 p) {
    float3 nearPoint = (frame.shadowMat * float4(p + frame.camToAnchor.xyz, 1.0)).xyz;
    float3 farPoint = (frame.farShadowMat * float4(p + frame.farCamToAnchor.xyz, 1.0)).xyz;
    return air_visibility(frame, nearMap, farMap, compare, transmission, farTransmission, cloudMap, p, nearPoint, farPoint);
}

template <typename Noise>
static AirVolume march_air(constant FrameData &frame, depth2d<float> nearMap, depth2d<float> farMap,
                            sampler compare, texture2d<float> transmission, texture2d<float> farTransmission,
                            texture2d<float> cloudMap, depth2d<float> lightningMap, float3 origin, float3 V, float rayEnd,
                            float dither, Noise noise, bool skyRay = false) {
    AirVolume volume = {float3(0.0), 1.0, 0.0};
    AirMedium medium = air_medium(frame);
    // No medium (deep caves, dimensions without an atmosphere): nothing to march.
    if (all(medium.scale <= 0.0)) return volume;
    bool moon = frame.lightParams.z > 0.5;
    // Retain sky-coloured fill, but leave enough contrast for shadowed gaps to separate the shafts.
    float3 ambient = atmosphere_ambient(frame) * 0.35;
    // Far away the air takes on the colour of the sky behind it (aerial perspective): distant hills fade into the
    // pale horizon rather than into a dark blue veil. Nearby, the dimmer fill keeps shafts and shade contrasty.
    float3 skyBehind = atmosphere_sky(frame, V) * (skyRay ? 0.97 : 0.85);
    // The low sun lights the mist most strongly (golden hour), and keeps doing so until it is at the horizon, but
    // somewhat less than at noon: looking towards it, the haze around the sun would glare.
    float3 direct = frame.sunColor.rgb * frame.sunDir.w * (moon ? 0.5 : 1.65 * (1.0 - 0.2 * frame.airNear.z))
                  * smoothstep(0.0, 0.04, frame.sunDir.y) * air_phase(dot(V, frame.sunDir.xyz))
                  * frame.fogTuning.y;
    bool lit = any(direct > 0.0);
    // A lightning bolt shines through the air too, with its own shadows: shafts between the trees for a moment.
    bool flash = frame.lightning.w > 0.0;
    float3 flashLight = float3(0.78, 0.84, 1.0) * (frame.lightning.w * 1.7);
    // The dither moves the samples every frame and the result is accumulated over frames (volumetric_fragment).
    // The ray's start and direction in both shadow maps.
    float3 nearOrigin = (frame.shadowMat * float4(origin + frame.camToAnchor.xyz, 1.0)).xyz;
    float3 nearStep = (frame.shadowMat * float4(V, 0.0)).xyz;
    float3 farOrigin = (frame.farShadowMat * float4(origin + frame.farCamToAnchor.xyz, 1.0)).xyz;
    float3 farStep = (frame.farShadowMat * float4(V, 0.0)).xyz;
    const int steps = AIR_STEPS;
    for (int i = 0; i < steps; i++) {
        float a = float(i) / float(steps), b = float(i + 1) / float(steps);
        float start = a * a * rayEnd, width = (b * b - a * a) * rayEnd;
        // Integrate the smooth density layers at each step's midpoint so open sky has zero dither pattern,
        // while still jittering shadow/visibility lookups per step to break up light-shaft slicing.
        float distance = start + width * 0.5;
        float shadowDist = start + width * fract(dither + float(i) * 0.61803399);
        float3 p = origin + V * distance;
        float density = dot(air_density_layers(medium, noise, p + frame.cameraPos.xyz), float3(1.0));
        // Thicker air around the camera, so nearby scenery sits in mist and shafts show close by without the
        // distance whiting out. It depends on distance along the ray only, so walking does not sway it.
        // (Half of it around sunrise and sunset: with the sun low and ahead, thick mist at the camera glares.)
        density *= 1.0 + frame.airNear.x * (1.0 - 0.5 * frame.airNear.z) * exp(-distance / max(frame.airNear.y, 1.0));
        // A ray into the open sky scatters the sky's own colour all along it: the sky already is the light the air
        // scatters, and the dim fill would lay a grey veil over its blue.
        float3 incident = skyRay ? skyBehind : mix(ambient, skyBehind, smoothstep(48.0, 200.0, distance));
        // A step that scatters next to nothing (thin air high up) is not worth the shadow lookups.
        if (lit && density * width > 1e-4) {
            float3 ps = origin + V * shadowDist;
            incident += direct * air_visibility(frame, nearMap, farMap, compare, transmission, farTransmission, cloudMap, ps,
                                                nearOrigin + nearStep * shadowDist, farOrigin + farStep * shadowDist);
        }
        if (flash && density * width > 1e-4) {
            float3 toBolt = float3(frame.lightning.x - p.x, 0.0, frame.lightning.z - p.z);
            float distance2 = dot(toBolt, toBolt);
            toBolt.y = 0.6 * sqrt(distance2) + 4.0;
            incident += flashLight * (air_phase(dot(V, normalize(toBolt))) / (1.0 + distance2 / (160.0 * 160.0)))
                      * lightning_shadow(frame, lightningMap, compare, p, float3(0.0));
        }
        air_integrate(volume, density, width, distance, incident);
    }
    return volume;
}

static AirVolume march_air(constant FrameData &frame, depth2d<float> nearMap, depth2d<float> farMap,
                            sampler compare, texture2d<float> transmission, texture2d<float> farTransmission,
                            texture2d<float> cloudMap, depth2d<float> lightningMap, float3 origin, float3 V, float rayEnd,
                            float dither) {
    return march_air(frame, nearMap, farMap, compare, transmission, farTransmission, cloudMap, lightningMap, origin, V, rayEnd,
                     dither, AirHashNoise{});
}

// Refracted entry point into the local water surface. Above-water occluders shadow this
// point; the receiver lookup additionally prevents light leaking through submerged geometry.
static float3 water_visibility(constant FrameData &frame, depth2d<float> shadowMap, sampler shadowSampler,
                              texture2d<float> shadowColor, texture2d<float> cloudMap, float3 p, float3 entry) {
    if (frame.params.w < 0.5 || frame.sunDir.w <= 0.0) return float3(0.0);
    return min(shadow_point(frame, shadowMap, shadowSampler, shadowColor, cloudMap, entry + float3(0.0, 0.03, 0.0)),
               shadow_point(frame, shadowMap, shadowSampler, shadowColor, cloudMap, p));
}

static float3 march_water(constant FrameData &frame, depth2d<float> shadowMap, sampler shadowSampler,
                          texture2d<float> shadowColor, texture2d<float> cloudMap, float3 origin, float3 V, float rayEnd,
                          float dither) {
    float3 extinction = water_extinction(frame);
    float3 scatter = float3(0.026, 0.043, 0.040) * max(frame.waterParams.w, 0.1);
    float3 L = water_light_direction(frame.sunDir.xyz);
    float phase = water_phase(dot(V, L));
    bool moon = frame.lightParams.z > 0.5;
    float3 sun = frame.sunColor.rgb * frame.sunDir.w * (moon ? 0.14 : 3.5)
               * smoothstep(0.0, 0.2, frame.sunDir.y);
    float3 ambient = float3(0.25, 0.35, 0.40) * frame.waterParams.z
                  * mix(0.15, 1.0, frame.lightParams.x);
    float3 sum = float3(0.0);
    const int steps = WATER_STEPS;
    for (int i = 0; i < steps; i++) {
        // Quadratic spacing resolves nearby beams more densely without leaving unintegrated gaps.
        float a = float(i) / float(steps), b = float(i + 1) / float(steps);
        float start = a * a * rayEnd, width = (b * b - a * a) * rayEnd;
        float3 p = origin + V * (start + width * dither);
        float depth = max(frame.waterParams.y - p.y, 0.0);
        float lightPath = depth / L.y;
        float3 entry = p + L * lightPath;
        float3 visibility = water_visibility(frame, shadowMap, shadowSampler, shadowColor, cloudMap, p, entry);
        float focus = water_caustics(entry.xz + frame.cameraPos.xz, frame.params.x, depth);
        float3 incident = sun * visibility * phase * focus * exp(-extinction * lightPath)
                        + ambient * exp(-extinction * depth * 0.65);
        sum += incident * scatter * water_interval(extinction, start, width);
    }
    return sum;
}

// Bilateral upsampling of the half-resolution fog: foreground silhouettes must not inherit a long,
// bright background ray. When none of the neighbours represents this surface no light is added, except under water
// (`diffuse`), where the neighbour closest in depth is used, scaled down to this pixel's shorter ray: most of a
// pixel's brightness there is this light, so adding none leaves black pixels along the outlines of thin things
// (seaweed, a squid, the water line).
static float3 volumetric_scattering(texture2d<float> volumetric, float2 uv, float rayFraction, bool diffuse = false) {
    float2 p = uv * float2(volumetric.get_width(), volumetric.get_height()) - 0.5;
    int2 base = int2(floor(p));
    int2 hi = int2(volumetric.get_width(), volumetric.get_height()) - 1;
    float3 sum = float3(0.0);
    float total = 0.0;
    float4 closest = float4(0.0);
    float closestGap = 1e9;
    // Water's moving caustics need a slightly broader reconstruction footprint than air fog.
    int first = diffuse ? -1 : 0, end = diffuse ? 3 : 2;
    float radius = diffuse ? 2.0 : 1.0;
    for (int y = first; y < end; y++) {
        for (int x = first; x < end; x++) {
            float4 v = volumetric.read(uint2(clamp(base + int2(x, y), int2(0), hi)));
            float2 tent = saturate(1.0 - abs(float2(base + int2(x, y)) - p) / radius);
            float weight = tent.x * tent.y;
            weight *= saturate(1.0 - abs(v.a - rayFraction) * 40.0);
            sum += v.rgb * weight;
            total += weight;
            if (abs(v.a - rayFraction) < closestGap) {
                closestGap = abs(v.a - rayFraction);
                closest = v;
            }
        }
    }
    if (total > 0.001) return sum / total;
    if (!diffuse) return float3(0.0);
    return closest.rgb * saturate(rayFraction / max(closest.a, 1e-4));
}

// Reconstruct scattering and transmission with the same depth-aware weights.
// The open sky and what stands in front of it never share a texel: far terrain is at nearly the sky's ray length but
// in different fog, and blending the two redraws distant silhouettes at the fog buffer's coarse resolution.
static float4 air_sample(texture2d<float> light, texture2d<float> extinction, float2 uv, float rayFraction, bool sky) {
    float2 p = uv * float2(light.get_width(), light.get_height()) - 0.5;
    int2 base = int2(floor(p)), hi = int2(light.get_width(), light.get_height()) - 1;
    float4 sum = float4(0.0);
    float total = 0.0;
    float4 closest = float4(0.0, 0.0, 0.0, 1.0);
    float closestFraction = 1.0, closestGap = 1e9;
    // Open sky is smooth and sits behind a coarse volumetric buffer (320 rows on Low): a 2x2 tent leaves the
    // march's interleaved-gradient dither visible as a fine grid over clear blue sky. A C1-continuous 4x4 kernel
    // gated to sky texels cancels the Nyquist grid without bleeding foreground fog across tree or hill edges.
    if (sky) {
        for (int y = -1; y <= 2; y++) for (int x = -1; x <= 2; x++) {
            int2 coord = base + int2(x, y);
            uint2 texel = uint2(clamp(coord, int2(0), hi));
            float4 v = light.read(texel);
            float2 k = saturate(1.0 - abs(float2(coord) - p) * 0.5);
            k = k * k * (3.0 - 2.0 * k);
            bool sameKind = v.a > 0.999;
            float weight = sameKind ? k.x * k.y : 0.0;
            float4 fog = float4(v.rgb, extinction.read(texel).r);
            sum += fog * weight;
            total += weight;
            float gap = abs(v.a - rayFraction) + (sameKind ? 0.0 : 1.0);
            if (gap < closestGap) {
                closestGap = gap;
                closest = fog;
                closestFraction = v.a;
            }
        }
    } else {
        for (int y = 0; y < 2; y++) for (int x = 0; x < 2; x++) {
            uint2 texel = uint2(clamp(base + int2(x, y), int2(0), hi));
            float4 v = light.read(texel);
            float2 tent = saturate(1.0 - abs(float2(base + int2(x, y)) - p));
            // Only the open sky stores exactly 1 (volumetric_fragment).
            bool sameKind = (v.a > 0.999) == sky;
            float weight = sameKind ? tent.x * tent.y * saturate(1.0 - abs(v.a - rayFraction) * 40.0) : 0.0;
            float4 fog = float4(v.rgb, extinction.read(texel).r);
            sum += fog * weight;
            total += weight;
            float gap = abs(v.a - rayFraction) + (sameKind ? 0.0 : 1.0);
            if (gap < closestGap) {
                closestGap = gap;
                closest = fog;
                closestFraction = v.a;
            }
        }
    }
    if (total > 0.001) return sum / total;
    // No neighbour is at this pixel's depth (a leaf in front of a far hill, or the hill seen through a gap in the
    // leaves). Leaving such pixels without fog shows as dark specks in distant trees, so the neighbour closest in depth
    // is rescaled to this ray's length as if the fog were even along it.
    float ratio = clamp(rayFraction / max(closestFraction, 1e-4), 0.0, 2.0);
    float transmittance = pow(saturate(closest.a), ratio);
    float scale = closest.a < 0.999 ? (1.0 - transmittance) / (1.0 - closest.a) : ratio;
    return float4(closest.rgb * scale, transmittance);
}

// Edge-preserving face normal from the depth buffer: picks the closer neighbour on each axis
// so depth steps (3D skin layers, entity silhouettes, thin geometry) do not bend the normal or flicker lighting.
static float3 reconstruct_normal(constant FrameData &frame, depth2d<float> depth, float2 uv, float3 P,
                                 thread float2 &distanceGradient) {
    float2 size = float2(depth.get_width(), depth.get_height());
    int2 hi = int2(size) - 1;
    int2 pixel = clamp(int2(uv * size), int2(0), hi);
    const int2 offsets[4] = {int2(1, 0), int2(-1, 0), int2(0, 1), int2(0, -1)};
    float3 n[4];
    for (int i = 0; i < 4; i++) {
        int2 q = clamp(pixel + offsets[i], int2(0), hi);
        float dq = depth.read(uint2(q));
        n[i] = reconstruct(frame, (float2(q) + 0.5) / size, max(dq, 1e-6)) - P;
    }
    float3 dx = length_squared(n[0]) < length_squared(n[1]) ? n[0] : -n[1];
    float3 dy = length_squared(n[2]) < length_squared(n[3]) ? n[2] : -n[3];
    float dist = length(P);
    distanceGradient = float2(length(P + dx) - dist, length(P + dy) - dist);
    float3 c = cross(dx, dy);
    float len2 = length_squared(c);
    return len2 > 1e-12 ? c * rsqrt(len2) : normalize(-P);
}

// Color plus the TAA reactive mask: 1 tells MetalFX to ignore this pixel's history. Entities, particles and the held
// item have no motion vectors (the depth reprojection only follows the camera), so reprojecting them would smear them.
struct CompositeOut {
    float4 color [[color(0)]];
    float reactive [[color(1)]];
};

fragment CompositeOut composite_fragment(VOut in [[stage_in]],
                                   float4 scene [[color(0)]],
                                   constant FrameData &frame [[buffer(0)]],
                                   depth2d<float> depth [[texture(0)]],
                                   depth2d<float> shadowMap [[texture(1)]],
                                   sampler shadowSampler [[sampler(1)]],
                                   texture2d<float> volumetric [[texture(2)]],
                                   texture2d<float> shadowColor [[texture(3)]],
                                   texture2d<float> surfaceHistory [[texture(4)]],
                                   texture2d<float> extinctionHistory [[texture(5)]],
                                   texture2d<float> ambientOcclusion [[texture(6)]],
                                   texture2d<float> cloudShadow [[texture(7)]],
                                   depth2d<float> lightningShadow [[texture(8)]]) {
    constexpr sampler s(filter::nearest, address::clamp_to_edge);
    float3 color = scene.rgb;
    float d = depth.sample(s, in.uv);
    bool isSky = d <= 0.0; // reverse-Z: the sky never wrote depth
    float lightStrength = frame.sunDir.w;
    float3 lightDir = frame.sunDir.xyz;
    bool moon = frame.lightParams.z > 0.5;
    float nightSky = frame.lightParams.y;
    float far = max(frame.fogParams.y, 32.0);

    // Edge-preserving face normal from depth neighbours so 3D skin layers and silhouettes don't flicker.
    float3 worldPos = reconstruct(frame, in.uv, max(d, 1e-6));
    float2 distanceGradient = float2(0.0);
    float3 normal = isSky ? float3(0.0, 1.0, 0.0) : reconstruct_normal(frame, depth, in.uv, worldPos, distanceGradient);
    ViewRay ray = view_ray(frame, in.uv);
    float3 V = ray.direction;
    float dist = isSky ? far : length(worldPos - ray.origin);

    // Ambient occlusion for terrain, from this frame's GTAO pass. Terrain's alpha holds how much of the pixel's light
    // is ambient (sky light in shade, cave ambience, a little of the torch light), which is all that AO takes away.
    if (scene.a < TERRAIN_AO_ALPHA + 0.012 && !isSky && frame.fogParams.w > 0.5) {
        float ao = ao_apply(ao_lookup(ambientOcclusion, in.uv, length(worldPos), distanceGradient, ao_scale(frame)).x, frame.airNear.z, frame.shadowTuning.z);
        color *= 1.0 - saturate(scene.a / TERRAIN_AO_ALPHA) * (1.0 - ao);
    }

    // Deferred shadows and night darkening for non-terrain geometry (terrain already lit itself and wrote alpha below 0.5).
    // Alpha in [0.5, 0.95] carries the entity's block light from the marker pass; 1 means no information.
    // Flame particles are light sources: full brightness and unshaded, like the flames of blocks (terrain.metal).
    // Glowing eyes are unshaded too, at their own colour.
    bool emissive = entity_emissive(scene.a) && !isSky;
    if (emissive && entity_flame(scene.a)) {
        color *= 1.25 * frame.lightExtra.z;
    }
    if (entity_flash(scene.a) && !isSky) {
        // The white flash: the item/entity shader multiplied its white by the night lightmap before the composite, so
        // restore the white here instead of showing the flash tinted blue after dark; a soft white, not full brightness.
        color = float3(ENTITY_FLASH_BRIGHTNESS);
    }
    if (scene.a >= 0.5 && !isSky && !emissive) {
        float blockL = decode_entity_light(scene.a);
        bool inCave = entity_in_cave(scene.a);
        float3 shade = float3(1.0);
        float directShare = 0.0;
        float3 vis = float3(0.0); // sun or moon reaching this pixel; stays 0 on faces turned away from the light
        if (!inCave && lightStrength > 0.0 && frame.params.w > 0.5) {
            if (dot(normal, ray.origin - worldPos) < 0.0) {
                normal = -normal;
            }
            float ndotl = saturate(dot(normal, lightDir));
            if (ndotl > 0.0) {
                vis = shadow_visibility(frame, shadowMap, shadowSampler, shadowColor, cloudShadow, worldPos, normal, ndotl);
                vis = shadow_temporal(frame, surfaceHistory, worldPos, vis, distanceGradient * 2.0);
            }
            // Vanilla already applies its own directional entity lighting, so only soften by facing.
            float3 direct = saturate(mix(float3(1.0), vis, frame.lightShadow.x)) * saturate(ndotl * 3.0);
            directShare = dot(direct, float3(0.333)) * lightStrength;
            // The same sky and sun light as terrain (terrain.metal).
            shade = mix(float3(1.0), frame.surfaceAmbient.rgb, lightStrength) + frame.surfaceSun.rgb * direct * lightStrength;
        }
        // Where torch light dominates, the sun/moon shading and night darkening give way to a warm torch tint, so a
        // mob next to a torch is lit like the ground around it.
        float torch = torch_light(blockL) * frame.lightTuning.y;
        // Ambient occlusion from this frame's GTAO pass: it darkens the sky/ambient share of the light only, so it
        // fades out where the mob is in direct sun or torch light.
        if (frame.fogParams.w > 0.5) {
            float ao = ao_apply(ao_lookup(ambientOcclusion, in.uv, length(worldPos), distanceGradient, ao_scale(frame)).x, frame.airNear.z, frame.shadowTuning.z);
            shade *= mix(ao, 1.0, saturate(directShare));
        }
        // In caves (sky light < 4/15), skip outdoor sky/night darkening. Boosting caveLight > 100% is handled before
        // RGBA8 quantization in EntityRendererMixin / BlockEntityRenderDispatcherMixin; values <= 100% still darken here.
        float3 sunShade = inCave
            ? shade * float3(1.0, 1.05, 1.2) * frame.lightTuning.x * min(frame.lightExtra.y, 1.0)
            : shade * mix(1.0, nightSky, 0.6);
        float3 torchShade = mix(float3(1.0, 0.98, 0.94), float3(1.05, 0.9, 0.7), saturate(frame.lightExtra.x));
        color = highlight_rolloff(color * mix(sunShade, max(sunShade, torchShade), saturate(torch * 1.5)));
        // Mobs and items have no sky-light value here, so a lightning bolt brightens all of them around it.
        if (frame.lightning.w > 0.0) {
            float3 facing = dot(normal, ray.origin - worldPos) < 0.0 ? -normal : normal;
            color *= 1.0 + lightning_light(frame, worldPos, facing) * lightning_shadow(frame, lightningShadow, shadowSampler, worldPos, facing)
                         + lightning_sky_light(frame);
        }
        // The same explosion light brightens the mobs and items around it.
        if (frame.burstLights[0].w > 0.0) {
            color *= 1.0 + burst_light(frame, worldPos, normal);
        }
        // Gold-coloured things drawn through the entity path (bells, gold armour) shine in direct light. There is no
        // material information here, so gold is recognised by its colour.
        float maxC = max(color.r, max(color.g, color.b));
        float sat = maxC > 0.0 ? (maxC - min(color.r, min(color.g, color.b))) / maxC : 0.0;
        float gold = (color.r > 0.45 && color.r >= color.g && color.g > color.b * 1.5 && sat > 0.4) ? 1.0 : 0.0;
        if (gold > 0.0 && lightStrength > 0.0 && frame.params.w > 0.5) {
            float3 h = normalize(lightDir - V);
            float ndoth = saturate(dot(normal, h));
            color += frame.sunColor.rgb * vis * (pow(ndoth, 48.0) * 0.9 + pow(ndoth, 6.0) * 0.1) * lightStrength * frame.lightExtra.w;
        }
    }

    if (frame.waterParams.x > 0.5) {
        float waterDistance = water_ray_length(ray.origin, V, dist, frame.waterParams.y);
        float3 extinction = water_extinction(frame);
        if (!isSky && worldPos.y < frame.waterParams.y && frame.params.w > 0.5) {
            if (dot(normal, ray.origin - worldPos) < 0.0) normal = -normal;
            float3 L = water_light_direction(lightDir);
            float depthBelow = max(frame.waterParams.y - worldPos.y, 0.0);
            float3 entry = worldPos + L * (depthBelow / L.y);
            float3 visibility = water_visibility(frame, shadowMap, shadowSampler, shadowColor, cloudShadow,
                                                worldPos + normal * 0.05, entry);
            float caustic = water_caustics(entry.xz + frame.cameraPos.xz, frame.params.x, depthBelow);
            color += color * max(caustic - 1.0, 0.0) * visibility * saturate(dot(normal, L))
                   * exp(-extinction * depthBelow / L.y) * lightStrength * (moon ? 0.08 : 0.65) * frame.worldTuning.x;
        }
        color = color * exp(-extinction * waterDistance)
              + volumetric_scattering(volumetric, in.uv, min(waterDistance / 48.0, 1.0), true);
    } else {
        float4 fog = air_sample(volumetric, extinctionHistory, in.uv, min(dist / air_range(frame), 1.0), isSky);
        // Clouds take less of the haze than the ground does: most of the air is below them, and they should stand
        // out white against the sky rather than melt into it.
        bool cloud = !isSky && frame.cameraPos.w > -1.0e8 && worldPos.y > frame.cameraPos.w - 0.5;
        color = mix(color * saturate(fog.a) + fog.rgb, color, cloud ? 0.6 : 0.0);
        // Aerial perspective: far terrain fades into the colour of the sky behind it, little within a hundred blocks
        // and most of the way at the edge of the render distance, so hills stack up in paler layers. It follows the
        // render distance, and stays out of caves.
        if (!isSky && !cloud && frame.solarDir.w > 0.5) {
            float reach = dist * min(1.0, 192.0 / far);
            float aerial = (1.0 - exp(-reach * reach * reach * 1.0e-6)) * (0.3 * frame.shadowTuning.w) * frame.fogTuning.x
                         * smoothstep(0.1, 0.6, frame.fogParams.x);
            color = mix(color, atmosphere_sky(frame, V) * 0.95, aerial);
        }

        // Screen-space shafts: march towards the sun and count how much open sky there is. Anything else blocks it,
        // clouds and distant terrain included, so light streams through the gaps between clouds. The volumetric
        // texture's alpha holds each pixel's distance as a fraction of the fog range, exactly 1 only for the sky.
        float shaftStrength = lightStrength * in.lightOnScreen * (moon ? 0.45 : 1.0) * frame.fogTuning.y;
        float2 delta = in.lightUV - in.uv;
        float falloff = saturate(1.0 - length(delta * float2(1.6, 1.0)) * 0.9);
        if (shaftStrength > 0.0 && falloff > 0.0) {
            const int steps = SHAFT_STEPS;
            float2 stepUV = delta / float(steps);
            constexpr sampler lin(filter::linear, address::clamp_to_edge);
            float2 uv = in.uv + stepUV * gradient_noise(in.position.xy);
            float sky = 0.0;
            float weight = 1.0;
            float total = 0.0;
            for (int i = 0; i < steps; i++) {
                uv += stepUV;
                sky += smoothstep(0.998, 0.9995, volumetric.sample(lin, uv).a) * weight;
                total += weight;
                weight *= SHAFT_DECAY;
            }
            // The glow has the same strength whether or not anything covers the sun: occluders only carve their own
            // shadows out of it, per pixel. Scaling it by how much is covered near the sun would switch the whole
            // screen's glow on as a block drifts in front of it. It is kept moderate so the open-sky glow does not
            // wash out the square sun.
            float shafts = sky / total * falloff * falloff;
            // Additive, so the rays still glow over the already bright sky around the sun.
            float3 rayCol = moon ? float3(0.55, 0.65, 0.95) : frame.sunColor.rgb * float3(1.0, 0.86, 0.64);
            // Weaker at golden hour: with the sun low, the shafts land on the already bright horizon and glare.
            color += rayCol * shafts * 0.10 * (1.0 - 0.45 * frame.airNear.z) * shaftStrength * smoothstep(0.1, 0.6, frame.fogParams.x);
        }
    }

#ifdef MC_DEBUG_AO
    if (!isSky && frame.fogParams.w > 0.5) {
        CompositeOut out;
        out.color = float4(float3(ao_lookup(ambientOcclusion, in.uv, length(worldPos), distanceGradient, ao_scale(frame)).x), 1.0);
        out.reactive = 0.0;
        return out;
    }
#endif
    color = grade(color, frame);

    // Soft vignette.
    float2 v = in.uv - 0.5;
    color *= 1.0 - dot(v, v) * (0.18 * frame.colorTuning.z);
    // At render scale 1 there is no upscale pass, so this composite is the final RGBA8 write: dither the night-sky
    // banding here. With an upscale, that pass dithers instead (doing both would double the noise).
    if (frame.finalParams.x >= 0.999) {
        color += (gradient_noise(in.position.xy) - 0.5) / 255.0;
    }
    CompositeOut out;
    out.color = float4(color, 1.0);
    // Terrain (alpha below 0.5) has motion vectors, vegetation has vertex velocity, and the sky is static. Depth-writing
    // entities and block entities (chests, signs, beds, mobs) get accurate camera motion from depth, so a proportional
    // mask keeps stationary edges stable while dropping self-motion trails quickly; emissive/unmarked particles use a stronger mask.
    out.reactive = (!isSky && scene.a >= 0.5) ? (scene.a > 0.9625 ? 0.85 : 0.5) : 0.0;
    return out;
}

// --- volumetric light pass ---
// Runs before the composite into its own texture. Each frame marches a different, dithered set of points along the
// view ray through the shadow map (the way Complementary does) and blends the result with the previous frame's,
// reprojected to this camera. Averaging over frames is what makes the light stable while moving; a single frame's
// march would swim as the sample points slide through the shadows.

struct VolumeOutput {
    float4 light [[color(0)]];
    float transmittance [[color(1)]];
};

fragment VolumeOutput volumetric_fragment(VOut in [[stage_in]],
                                    constant FrameData &frame [[buffer(0)]],
                                    depth2d<float> depth [[texture(0)]],
                                    depth2d<float> shadowMap [[texture(1)]],
                                    sampler shadowSampler [[sampler(1)]],
                                    texture2d<float> history [[texture(2)]],
                                    texture2d<float> shadowColor [[texture(3)]],
                                    depth2d<float> farMap [[texture(4)]],
                                    texture2d<float> extinctionHistory [[texture(5)]],
                                    texture2d<float> farTransmission [[texture(6)]],
                                    texture2d<float> cloudShadow [[texture(7)]],
                                    depth2d<float> lightningShadow [[texture(8)]],
                                    texture2d<float> airNoise [[texture(9)]]) {
    constexpr sampler s(filter::nearest, address::clamp_to_edge);
    constexpr sampler lin(filter::linear, address::clamp_to_edge);
    float d = depth.sample(s, in.uv);
    bool isSky = d <= 0.0;
    float3 worldPos = reconstruct(frame, in.uv, max(d, 1e-6));
    ViewRay ray = view_ray(frame, in.uv);
    float3 V = ray.direction;
    bool underwater = frame.waterParams.x > 0.5;
    float maxDist = underwater ? 48.0 : air_range(frame);
    float dist = isSky ? maxDist : min(length(worldPos - ray.origin), maxDist);
    if (underwater) dist = water_ray_length(ray.origin, V, dist, frame.waterParams.y);
    float dither = fract(gradient_noise(in.position.xy) + frame.temporal.x * 0.618034);
    AirVolume fog = {float3(0.0), 1.0, 0.0};
    float3 lit;
    if (underwater) lit = march_water(frame, shadowMap, shadowSampler, shadowColor, cloudShadow, ray.origin, V, dist, dither);
    else {
        fog = march_air(frame, shadowMap, farMap, shadowSampler, shadowColor, farTransmission, cloudShadow, lightningShadow, ray.origin, V, dist, dither,
                        AirTableNoise{airNoise}, isSky || (frame.cameraPos.w > -1.0e8 && worldPos.y > frame.cameraPos.w - 0.5));
        lit = fog.scattering;
    }

    // Temporal blend with the previous frame, reprojected: the same world point in the previous camera's view.
    if (frame.temporal.y > 0.5) {
        float anchorDistance = fog.transmittance < 0.999 ? fog.moment / (1.0 - fog.transmittance) : dist * 0.5;
        float3 anchor = underwater ? (isSky ? ray.origin + V * 4096.0 : worldPos)
                                  : ray.origin + V * anchorDistance;
        float3 prevRel = anchor + frame.cameraDelta.xyz;
        float4 clip = frame.prevViewProj * float4(prevRel, 1.0);
        if (clip.w > 0.0) {
            float2 uv = clip.xy / clip.w * 0.5 + 0.5;
            if (all(uv > 0.001) && all(uv < 0.999)) {
                float4 h = history.sample(lin, uv);
                // Reject history from a very different depth (something moved in front or behind).
                float depthDiff = abs(h.a - dist / maxDist);
                float keep = depthDiff < 0.025 ? (underwater ? 0.92 : frame.airParams.w) : 0.0;
                // Nor across the edge between the open sky (stored as exactly 1) and far terrain in front of it.
                if (!underwater && (h.a > 0.999) != isSky) keep = 0.0;
                // Water is denser and animated: clamp old radiance to avoid dragging bright beams through shadows.
                float limit = underwater ? 0.12 : 0.06;
                float3 old = clamp(h.rgb, max(lit - limit, 0.0), lit + limit);
                if (!underwater) {
                    float oldT = clamp(extinctionHistory.sample(lin, uv).r, fog.transmittance - 0.04, fog.transmittance + 0.04);
                    fog.transmittance = mix(fog.transmittance, oldT, keep);
                }
                lit = mix(lit, old, keep);
            }
        }
    }
    // Above water, only the open sky stores exactly 1, so the sun rays can tell it from clouds and far terrain.
    float rayFraction = underwater ? dist / maxDist : (isSky ? 1.0 : min(dist / maxDist, 0.998));
    return {float4(lit, rayFraction), saturate(fog.transmittance)};
}

// Save visibility, independently of material colour and lighting, for next frame's forward terrain pass.
// Terrain and composite both blend history with a full-resolution current sample.
// Alpha stores camera distance for disocclusion rejection.
// Fills the fog's noise table (AirTableNoise): texel (x, y) holds air_hash of cell (x, y). Drawn once.
fragment float4 air_noise_table_fragment(VOut in [[stage_in]]) {
    return float4(air_hash(floor(in.position.xy)), 0.0, 0.0, 1.0);
}

fragment float4 shadow_history_fragment(VOut in [[stage_in]],
                                        constant FrameData &frame [[buffer(0)]],
                                        depth2d<float> depth [[texture(0)]],
                                        depth2d<float> shadowMap [[texture(1)]],
                                        sampler shadowSampler [[sampler(1)]],
                                        texture2d<float> history [[texture(2)]],
                                        texture2d<float> shadowColor [[texture(3)]],
                                        texture2d<float> cloudShadow [[texture(7)]]) {
    float2 size = float2(depth.get_width(), depth.get_height());
    int2 hi = int2(size) - 1;
    int2 pixel = clamp(int2(in.uv * size), int2(0), hi);
    float d = depth.read(uint2(pixel));
    if (d <= 0.0 || frame.params.w < 0.5) {
        return float4(1.0, 1.0, 1.0, 0.0);
    }
    float2 centerUV = (float2(pixel) + 0.5) / size;
    float3 p = reconstruct(frame, centerUV, max(d, 1e-6));
    float2 distanceGradient = float2(0.0);
    float3 n = reconstruct_normal(frame, depth, centerUV, p, distanceGradient);
    if (dot(n, -p) < 0.0) {
        n = -n;
    }
    float ndotl = saturate(dot(n, frame.sunDir.xyz));
    float3 vis = shadow_visibility(frame, shadowMap, shadowSampler, shadowColor, cloudShadow, p, n, ndotl);
    return float4(shadow_temporal(frame, history, p, vis, distanceGradient * 2.0), min(length(p), 65000.0));
}

// --- ambient occlusion passes ---
// Reduced-resolution GTAO (see ao.metal, ao_scale) in two passes: ao_fragment evaluates two noisy slices per pixel; ao_filter_fragment
// averages each 3x3 block of the same surface (interleaved gradient noise spreads the slice angles evenly over any 3x3
// block) and blends with the reprojected previous result. Forward terrain reads that result one frame later through
// ao_reprojected; the composite reads it directly for entities.
// fogParams.w: 0 AO disabled, 1 enabled without history, 2 enabled with valid history.
// Raw texture: r visibility, gb distance gradient per full-resolution pixel, a camera distance (0 for sky).
fragment float4 ao_fragment(VOut in [[stage_in]],
                            constant FrameData &frame [[buffer(0)]],
                            depth2d<float> depth [[texture(0)]],
                            texture2d<float> scene [[texture(1)]]) {
    float2 size = float2(depth.get_width(), depth.get_height());
    // Each AO texel evaluates full-resolution pixel scale * i + scale / 2; ao_lookup relies on this.
    int scale = int(ao_scale(frame));
    int2 pixel = min(int2(in.position.xy) * scale + scale / 2, int2(size) - 1);
    float d = depth.read(uint2(pixel));
    if (d <= 0.0) return float4(1.0, 0.0, 0.0, 0.0);
    float3 P = ao_reconstruct(frame, (float2(pixel) + 0.5) / size, d);
    float2 noise = fract(float2(gradient_noise(in.position.xy), gradient_noise(in.position.yx + 17.0))
                         + frame.temporal.x * float2(0.618034, 0.754878));
    float2 gradient;
    float ao = gtao(frame, depth, pixel, noise, gradient, AoSceneMask{scene});
    return float4(ao, gradient, min(length(P), 65000.0));
}

fragment float4 ao_filter_fragment(VOut in [[stage_in]],
                                   constant FrameData &frame [[buffer(0)]],
                                   depth2d<float> depth [[texture(0)]],
                                   texture2d<float> raw [[texture(1)]],
                                   texture2d<float> history [[texture(2)]]) {
    int2 texel = int2(in.position.xy);
    int2 hi = int2(raw.get_width(), raw.get_height()) - 1;
    float4 centre = raw.read(uint2(texel));
    if (centre.a <= 0.0) return float4(1.0, 0.0, 0.0, 0.0);
    float2 gradient = centre.gb;
    float tolerance = max(0.05, centre.a * 0.004) + 0.5 * length(gradient);
    float sum = 0.0, total = 0.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            float4 v = raw.read(uint2(clamp(texel + int2(x, y), int2(0), hi)));
            float predicted = centre.a + dot(gradient, float2(x, y) * ao_scale(frame));
            if (v.a <= 0.0 || abs(v.a - predicted) > tolerance) continue;
            sum += v.r;
            total += 1.0;
        }
    }
    float ao = sum / total; // the centre always matches itself
    float2 size = float2(depth.get_width(), depth.get_height());
    int scale = int(ao_scale(frame));
    int2 pixel = min(texel * scale + scale / 2, int2(size) - 1);
    float3 P = ao_reconstruct(frame, (float2(pixel) + 0.5) / size, depth.read(uint2(pixel)));
    float2 previous = ao_reprojected(frame, history, P, gradient);
    if (previous.y > 0.0) {
        // Bounded history: a moving mob's contact shadow cannot trail for long, the remaining noise still averages.
        // The bound must stay wider than the per-frame slice noise, or that noise shows as fine diagonal stripes.
        ao = mix(ao, clamp(previous.x, ao - 0.2, ao + 0.2), 0.85);
    }
    return float4(ao, 0.0, 0.0, centre.a);
}

// --- per-frame constants ---
// A 1x1 texture of values that depend on the frame alone but are too costly to work out at every terrain pixel:
// rgb the tint of shadowed sky light (three evaluations of the sky).
fragment float4 frame_constants_fragment(VOut in [[stage_in]], constant FrameData &frame [[buffer(0)]]) {
    return float4(atmosphere_shadow_tint(frame), 1.0);
}

// World render scale (RenderScale): the world, drawn at a fraction of the window's resolution, is stretched over the
// full window before the HUD is drawn on it. Bilinear, then contrast-adaptive sharpening (after AMD's FidelityFX CAS,
// written from its published description) to win back some of the crispness the stretch softens: each pixel is pushed
// away from its four neighbours, less so where they already differ a lot, so edges do not ring.
constant float UPSCALE_SHARPNESS = 0.6; // 0: plain bilinear, 1: the strongest CAS setting

fragment float4 upscale_fragment(VOut in [[stage_in]], constant FrameData &frame [[buffer(0)]], texture2d<float> source [[texture(0)]]) {
    constexpr sampler lin(filter::linear, address::clamp_to_edge);
    float2 texel = 1.0 / float2(source.get_width(), source.get_height());
    float3 c = source.sample(lin, in.uv).rgb;
    float3 n = source.sample(lin, in.uv + float2(0.0, -texel.y)).rgb;
    float3 s = source.sample(lin, in.uv + float2(0.0, texel.y)).rgb;
    float3 w = source.sample(lin, in.uv + float2(-texel.x, 0.0)).rgb;
    float3 e = source.sample(lin, in.uv + float2(texel.x, 0.0)).rgb;
    float3 lo = min(c, min(min(n, s), min(w, e)));
    float3 hi = max(c, max(max(n, s), max(w, e)));
    float3 amount = sqrt(saturate(min(lo, 1.0 - hi) / max(hi, 1e-4)));
    float sharpness = saturate(frame.colorTuning.w);
    float3 weight = sharpness > 0.0 ? -amount / mix(8.0, 5.0, sharpness) * min(sharpness * 2.0, 1.0) : float3(0.0);
    float3 upscaled = saturate((c + (n + s + w + e) * weight) / (1.0 + 4.0 * weight));
    // The sky is stored in an RGBA8 target at render scale, so its dark night gradient is already quantized before
    // this full-resolution upscale. A full-resolution half-step dither hides the resulting ring/band edges without
    // turning the low-resolution grid into a visible pattern.
    upscaled += (gradient_noise(in.position.xy) - 0.5) / 255.0;
    return float4(upscaled, 1.0);
}

// TAA motion vectors (-Dciderlight.taa): where this pixel's surface was in the previous frame, in render-scale
// pixels, which is MetalFX's convention (pixels of the color texture, pointing at the previous location).
// The matrices carry each frame's subpixel jitter, so the difference includes it and the scaler takes it back out
// (jitteredMotionVectorsEnabled). World positions are camera-relative here; cameraDelta moves them into the previous
// frame's camera-relative space, the same way the AO history reprojects.
// Also updates the reactive mask where the first-person hand was drawn after composite (handDepth > 0).
struct MotionResolveOut {
    float2 motion [[color(0)]];
    float reactive [[color(1)]];
};

fragment MotionResolveOut motion_vector_fragment(VOut in [[stage_in]],
                                                 float prevReactive [[color(1)]],
                                                 constant FrameData &frame [[buffer(0)]],
                                                 depth2d<float> depth [[texture(0)]],
                                                 texture2d<float> vegetationMotion [[texture(1)]],
                                                 texture2d<float> vegetationCoverage [[texture(2)]],
                                                 depth2d<float> handDepth [[texture(3)]]) {
    constexpr sampler s(filter::nearest, address::clamp_to_edge);
    if (handDepth.sample(s, in.uv) > 0.0) {
        // First-person hand: drawn after composite (and depth-integrated into mainDepth), locked to the camera view.
        return {frame.aoParams.yz, frame.aoParams.w};
    }
    if (vegetationCoverage.sample(s, in.uv).r > 0.5) {
        return {vegetationMotion.sample(s, in.uv).rg, prevReactive};
    }
    float d = depth.sample(s, in.uv);
    // Reverse-Z: the sky writes no depth (0 is the far plane, at infinity). Unprojecting that divides by zero and
    // puts NaN in the motion vectors, which makes the resolve unstable on every sky pixel. Keep it finite and far:
    // at that distance the reprojection is the camera's rotation alone, which is what the sky does.
    float z = max(d, 1e-6);
    float4 world = frame.invViewProj * float4(in.uv * 2.0 - 1.0, z, 1.0);
    world /= world.w;
    float4 prev = frame.prevViewProj * float4(world.xyz + frame.cameraDelta.xyz, 1.0);
    if (prev.w <= 0.0 || !isfinite(prev.x) || !isfinite(prev.y)) {
        return {float2(0.0), prevReactive};
    }
    float2 prevUv = prev.xy / prev.w * 0.5 + 0.5;
    // Render targets sit in flipped GL row order (out.position.y negated), so uv.y already grows with Metal texture y.
    float2 delta = prevUv - in.uv;
    return {float2(delta.x * depth.get_width(), delta.y * depth.get_height()), prevReactive};
}


// Debug view of the motion vectors (-Dciderlight.taaDebug=true): |x| in red, |y| in green, eight pixels full scale.
// Vegetation should be faint (a few pixels) with the camera still, and the ground/sky black.
fragment float4 motion_debug_fragment(VOut in [[stage_in]], texture2d<float> motion [[texture(0)]]) {
    constexpr sampler s(filter::nearest, address::clamp_to_edge);
    float2 mv = motion.sample(s, in.uv).rg;
    return float4(saturate(abs(mv) / 8.0), 0.0, 1.0);
}

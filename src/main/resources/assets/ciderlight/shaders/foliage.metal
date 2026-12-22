// Waving leaves and plants, shared by the terrain and shadow vertex shaders so shadows sway with the plants.
// Motion tuned after Complementary Shaders (amplitudes and speeds); the code is original.
//
// Which blocks wave is decided on the CPU (MetalShaders.updateFoliageMap) from block tags and classes: every
// sprite those blocks' models use is marked in a small grid over the block atlas, one byte per grid cell.
// The vertex shader finds its quad's sprite from the middle of the quad's UVs (a vertex's own UV sits on the
// sprite's border, shared with the neighbouring sprite): the diagonally opposite vertex of the quad is decoded
// straight from TerrainVertexBuffer (`vertexId ^ 2u`). MC_WAVING enables waving; without it nothing waves.

#define IDX_FOLIAGE 13

struct PulledVertex {
    float3 position;
    float4 color;
    float2 UV0;
    float2 UV2; // block, sky lightmap coordinates (0..240)
    int bakedQuadIndex;
    float bakedY;
};

static PulledVertex decode_terrain_vertex(texture_buffer<uint, access::read> vertexBuffer, int2 vertexBufferOffsets, uint vertexID) {
    uint faceID = vertexID >> 2u;
    uint cornerID = vertexID & 3u;
    int startOffset = vertexBufferOffsets.x + int(faceID) * 2;

    uint4 packedData1 = vertexBuffer.read(uint(startOffset));
    uint4 packedData2 = vertexBuffer.read(uint(startOffset + 1));

    int posPacked = int(packedData1.x);
    uint colorPacked = packedData1.y;
    int bakedQuadIndex = int(packedData2.y);

    uint brightnessUint = (packedData1.z >> (8u * cornerID)) & 0xFFu;
    float brightness = float(brightnessUint) / 255.0;

    uint lightCoordUint = ((cornerID >> 1u) == 1u) ? packedData2.x : packedData1.w;
    lightCoordUint = (lightCoordUint >> (16u * (cornerID & 1u))) & 0xFFFFu;
    float2 UV2 = float2(float(lightCoordUint & 0xFFu), float((lightCoordUint >> 8u) & 0xFFu));

    int bakedQuadBufferIndex = vertexBufferOffsets.y + bakedQuadIndex * 8 + int(cornerID) * 2;
    float4 bakedPackedData1 = as_type<float4>(vertexBuffer.read(uint(bakedQuadBufferIndex)));
    float uv0V = as_type<float>(vertexBuffer.read(uint(bakedQuadBufferIndex + 1)).x);

    float3 packedBase = float3(float((posPacked & 0xFF) - 7), float(((posPacked >> 8) & 0xFF) - 7), float(((posPacked >> 16) & 0xFF) - 7)) / 15.0;
    float3 position = packedBase + bakedPackedData1.xyz;
    float3 rgb = float3(float((colorPacked >> 8u) & 0xFFu), float((colorPacked >> 16u) & 0xFFu), float((colorPacked >> 24u) & 0xFFu)) / 255.0;
    float4 color = float4(rgb * brightness, 1.0);
    float2 UV0 = float2(bakedPackedData1.w, uv0V);

    return {position, color, UV0, UV2, bakedQuadIndex, bakedPackedData1.y};
}

// Position-only pull for depth-only solid shadow passes: 3 texture-buffer reads instead of 4 (and zero color/UV/lightmap unpack).
static float3 decode_terrain_position(texture_buffer<uint, access::read> vertexBuffer, int2 vertexBufferOffsets, uint vertexID) {
    uint faceID = vertexID >> 2u;
    uint cornerID = vertexID & 3u;
    int startOffset = vertexBufferOffsets.x + int(faceID) * 2;

    int posPacked = int(vertexBuffer.read(uint(startOffset)).x);
    int bakedQuadIndex = int(vertexBuffer.read(uint(startOffset + 1)).y);

    int bakedQuadBufferIndex = vertexBufferOffsets.y + bakedQuadIndex * 8 + int(cornerID) * 2;
    float3 bakedPos = as_type<float4>(vertexBuffer.read(uint(bakedQuadBufferIndex))).xyz;
    float3 packedBase = float3(float((posPacked & 0xFF) - 7), float(((posPacked >> 8) & 0xFF) - 7), float(((posPacked >> 16) & 0xFF) - 7)) / 15.0;
    return packedBase + bakedPos;
}

// Reads only the diagonally opposite corner's UV0 and baked Y using the face's already-fetched bakedQuadIndex
// (2 texture-buffer reads instead of re-reading face packedData1/2 and re-unpacking colour/lightmap).
static float3 decode_opposite_uv_and_y(texture_buffer<uint, access::read> vertexBuffer, int2 vertexBufferOffsets,
                                       int bakedQuadIndex, uint vertexID) {
    uint oppCorner = (vertexID & 3u) ^ 2u;
    int oppBakedIndex = vertexBufferOffsets.y + bakedQuadIndex * 8 + int(oppCorner) * 2;
    float4 oppBaked1 = as_type<float4>(vertexBuffer.read(uint(oppBakedIndex)));
    float oppUv0V = as_type<float>(vertexBuffer.read(uint(oppBakedIndex + 1)).x);
    return float3(oppBaked1.w, oppUv0V, oppBaked1.y);
}

#define FOLIAGE_NONE 0
#define FOLIAGE_LEAVES 1      // whole block moves
#define FOLIAGE_PLANT 2       // anchored at the bottom: the higher a vertex sits in its quad, the more it moves
#define FOLIAGE_LOWER 3       // lower half of a two-block plant: as a plant
#define FOLIAGE_UPPER 4       // upper half: its bottom matches the lower half's top, its top swings a little further
#define FOLIAGE_HANGING 5     // vines, hanging roots, sugar cane: whole block, gently (they touch walls and stack)

// The sway is under a pixel at this distance (blocks) and fades out before it; vertices beyond skip the lookups.
constant float FOLIAGE_FADE_START = 64.0;
constant float FOLIAGE_FADE_END = 96.0;

// Sprite map layout: float2 cells per atlas UV, uint2 grid size, then one byte per cell (row-major): the low three
// bits are the foliage kind above (the fourth is sprite_unshaded), the high four the sprite's material (SPRITE_* in terrain.metal).
static int sprite_map_cell(const device uchar *map, float2 uv) {
    float2 scale = *(const device float2 *)map;
    uint2 grid = *(const device uint2 *)(map + 8);
    int2 cell = int2(floor(uv * scale));
    if (cell.x < 0 || cell.y < 0 || uint(cell.x) >= grid.x || uint(cell.y) >= grid.y) {
        return 0;
    }
    return int(map[16 + uint(cell.y) * grid.x + uint(cell.x)]);
}

static int foliage_kind(const device uchar *map, float2 uv) {
    return sprite_map_cell(map, uv) & 7;
}

// Bit 8 of the low four: vanilla lights this sprite's quads as if they faced up, whatever their direction.
static bool sprite_unshaded(const device uchar *map, float2 uv) {
    return (sprite_map_cell(map, uv) & 8) != 0;
}

// A smooth, world-anchored wind field: slow gusts roll across the world along a prevailing direction, a sway
// rides on them, and rain adds a faster flutter. Everything is a continuous function of position and time, so
// vertices shared between blocks (or between the halves of a tall plant) always move together.
static float3 wind_field(float3 p, float t, float rain) {
    const float2 windDir = float2(0.8, 0.6);
    const float2 crossDir = float2(-0.6, 0.8);
    float along = dot(p.xz, windDir);
    float across = dot(p.xz, crossDir);
    float gust = 0.6 + 0.4 * sin(t * 0.37 - along * 0.09) * sin(t * 0.23 + across * 0.05 + 1.7);
    float sway = 0.65 * sin(t * 1.9 - along * 0.55 + p.y * 0.35) + 0.35 * sin(t * 3.3 - along * 0.9 + across * 0.4 + p.y * 0.2);
    float side = sin(t * 2.6 + across * 0.8 + p.y * 0.5 + along * 0.2);
    float flutter = sin(t * 7.1 + p.x * 2.1 + p.z * 1.7 + p.y * 1.3) * rain;
    float3 w;
    w.xz = windDir * (sway * gust + flutter * 0.5) + crossDir * (side * 0.35 * gust + flutter * 0.25);
    w.y = 0.5 * sin(t * 2.3 + p.x * 0.7 + p.z * 0.9 + p.y * 0.4) * gust;
    return w * (1.0 + 0.7 * rain);
}

// Displacement of this vertex in blocks. chunkPos + v.position is its absolute world position, cameraDistance its
// distance from the camera; skyLight is v.UV2.y (0..240).
static float3 foliage_offset_at(int3 chunkPos, PulledVertex v, float cameraDistance, uint vertexId,
                                int2 bufferStartOffsets, texture_buffer<uint, access::read> terrainVertexBuffer,
                                const device uchar *map, constant FrameData &frame, float time) {
#ifdef MC_WAVING
    if (cameraDistance >= FOLIAGE_FADE_END) {
        return float3(0.0);
    }
    // Terrain is drawn as quads (4 vertices per face); vertex i's diagonal partner is i ^ 2 and shares bakedQuadIndex.
    float3 opp = decode_opposite_uv_and_y(terrainVertexBuffer, bufferStartOffsets, v.bakedQuadIndex, vertexId);
    int kind = foliage_kind(map, (v.UV0 + opp.xy) * 0.5);
    if (kind == FOLIAGE_NONE) {
        return float3(0.0);
    }
    // Height above the quad's lowest edge: 0 at the ground, 1 at the top of a cross-shaped plant. Flat quads
    // (petals, lily pads) stay put. Both corners share packedBase.y so the difference is bakedY - opp.z.
    float rise = saturate(v.bakedY - opp.z);
    float3 absPos = float3(chunkPos) + v.position;
    float3 w = wind_field(absPos, time * frame.worldTuning.w, frame.params.y);
    // No wind deep underground (lush caves); fades in over the first few sky light levels.
    float open = saturate(v.UV2.y / 64.0);
    float3 offset;
    if (kind == FOLIAGE_LEAVES) {
        offset = float3(w.x * 0.04, w.y * 0.025, w.z * 0.04);
    } else if (kind == FOLIAGE_HANGING) {
        offset = float3(w.x * 0.025, w.y * 0.01, w.z * 0.025);
    } else {
        float weight = kind == FOLIAGE_UPPER ? 1.0 + 0.5 * rise : rise;
        offset = float3(w.x, 0.0, w.z) * (0.065 * weight);
    }
    return offset * (open * (1.0 - smoothstep(FOLIAGE_FADE_START, FOLIAGE_FADE_END, cameraDistance)) * frame.worldTuning.z);
#else
    return float3(0.0);
#endif
}

static float3 foliage_offset(int3 chunkPos, PulledVertex v, float cameraDistance, uint vertexId,
                             int2 bufferStartOffsets, texture_buffer<uint, access::read> terrainVertexBuffer,
                             const device uchar *map, constant FrameData &frame) {
    return foliage_offset_at(chunkPos, v, cameraDistance, vertexId, bufferStartOffsets, terrainVertexBuffer,
                             map, frame, frame.params.x);
}

// The foliage kind of this vertex's quad, found the same way foliage_offset does (the diagonal vertex's UV gives the
// sprite the quad belongs to). FOLIAGE_NONE when it does not wave, or when the layout is not the expected one.
static int foliage_vertex_kind(PulledVertex v, uint vertexId, int2 bufferStartOffsets,
                               texture_buffer<uint, access::read> terrainVertexBuffer, const device uchar *map) {
#ifdef MC_WAVING
    float3 opp = decode_opposite_uv_and_y(terrainVertexBuffer, bufferStartOffsets, v.bakedQuadIndex, vertexId);
    return foliage_kind(map, (v.UV0 + opp.xy) * 0.5);
#else
    return FOLIAGE_NONE;
#endif
}

#if defined(MC_WAVING_DEBUG) && defined(MC_WAVING)
// -Dciderlight.wavingDebug=true: colour terrain by foliage kind (grey still, green leaves, yellow plants, red/blue
// lower/upper halves, magenta hanging).
static float3 foliage_debug_color(PulledVertex v, uint vertexId, int2 bufferStartOffsets,
                                  texture_buffer<uint, access::read> terrainVertexBuffer, const device uchar *map) {
    float3 opp = decode_opposite_uv_and_y(terrainVertexBuffer, bufferStartOffsets, v.bakedQuadIndex, vertexId);
    const float3 colors[6] = {float3(0.2), float3(0, 1, 0), float3(1, 1, 0), float3(1, 0, 0), float3(0, 0, 1), float3(1, 0, 1)};
    return colors[clamp(foliage_kind(map, (v.UV0 + opp.xy) * 0.5), 0, 5)];
}
#endif

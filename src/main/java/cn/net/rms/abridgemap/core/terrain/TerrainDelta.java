package cn.net.rms.abridgemap.core.terrain;

public record TerrainDelta(
    long sessionToken,
    long revision,
    int chunkX,
    int chunkZ,
    int localX,
    int y,
    int localZ,
    int stateId
) {
}

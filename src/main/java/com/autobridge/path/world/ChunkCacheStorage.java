package com.autobridge.path.world;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * {@link PathChunkData} 的压缩二进制持久化（gzip 流，单文件 = 一个会话/维度的全部缓存区块）。
 *
 * <p>格式（大端 DataOutputStream）：
 * <pre>
 * int   MAGIC   = 0x41425043 ("ABPC")
 * int   VERSION = 8
 * int   chunkCount
 * 每个区块：
 *   int    chunkX, chunkZ, minY, height
 *   boolean allowOpenDoors
 *   boolean breakabilityCaptured
 *   long   packedAtMillis
 *   (v8+) 256 个 short：每列地表脚位 Y（Short.MIN_VALUE 表示未知）；索引 (localZ << 4) | localX
 *   int    sectionCount (= height / 16)
 *   sectionCount 次：
 *     boolean present; present 时跟 4096 字节原始标志位
 *     boolean doorPresent; present 时跟 4096 字节（门轴/表面偏移/灵魂沙/岩浆块）
 *     (v6+) boolean stairPresent; present 时跟 2048 字节（每格 4 bit 楼梯朝向）
 * </pre>
 *
 * <p>读取兼容 v1..v8：v6 之前没有楼梯朝向段（读出为 {@code null}，对应查询返回 {@code false}）；
 * v7 之前在门/表面偏移段未使用 bit 7（岩浆块）与 bit 2（灵魂沙），读取后自然为 {@code false}；
 * v8 之前没有每列地表脚位数组，读取后由区块标志位推导（近似，不含植被排除）。
 *
 * <p>不是 Baritone 的区域格式（{@code CachedRegion} 的 512x512 区域文件），只保存本模组的
 * 逐格标志位，重新进入世界时按会话键整文件读取。
 */
public final class ChunkCacheStorage {

    private static final int MAGIC = 0x41425043;
    private static final int VERSION = 8;
    private static final int SECTION_CELLS = 4096;
    private static final int MAX_CHUNKS_READ = 4096;

    private ChunkCacheStorage() {
    }

    /**
     * 原子写入：先写同目录 {@code .tmp} 文件再替换目标文件。
     */
    public static void write(Path file, List<PathChunkData> chunks) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("file");
        }
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try (OutputStream raw = Files.newOutputStream(tmp);
             OutputStream buffered = new BufferedOutputStream(raw, 64 * 1024);
             GZIPOutputStream gzip = new GZIPOutputStream(buffered, 64 * 1024);
             DataOutputStream out = new DataOutputStream(gzip)) {
            List<PathChunkData> list = chunks == null ? List.of() : chunks;
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(list.size());
            for (PathChunkData chunk : list) {
                if (chunk == null) {
                    continue;
                }
                out.writeInt(chunk.chunkX());
                out.writeInt(chunk.chunkZ());
                out.writeInt(chunk.minY());
                out.writeInt(chunk.height());
                out.writeBoolean(chunk.allowOpenDoors());
                out.writeBoolean(chunk.breakabilityCaptured());
                out.writeLong(chunk.packedAtMillis());
                int[] surfaceFeetY = chunk.rawSurfaceFeetY();
                for (int i = 0; i < 256; i++) {
                    int value = surfaceFeetY == null ? com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN
                            : surfaceFeetY[i];
                    out.writeShort(value == com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN
                            ? Short.MIN_VALUE : (short) value);
                }
                int sectionCount = chunk.sectionCount();
                out.writeInt(sectionCount);
                for (int i = 0; i < sectionCount; i++) {
                    byte[] section = chunk.rawSection(i);
                    if (section == null) {
                        out.writeBoolean(false);
                    } else {
                        out.writeBoolean(true);
                        out.write(section);
                        byte[] doors = chunk.rawDoorSection(i);
                        out.writeBoolean(doors != null);
                        if (doors != null) {
                            out.write(doors);
                        }
                        byte[] stairs = chunk.rawStairSection(i);
                        out.writeBoolean(stairs != null);
                        if (stairs != null) {
                            out.write(stairs);
                        }
                    }
                }
            }
            out.flush();
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 读取持久化文件；文件不存在返回空列表。格式错误/截断会抛 {@link IOException}（由调用方决定是否忽略）。
     */
    public static List<PathChunkData> read(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return List.of();
        }
        List<PathChunkData> result = new ArrayList<>();
        try (InputStream raw = Files.newInputStream(file);
             InputStream buffered = new BufferedInputStream(raw, 64 * 1024);
             GZIPInputStream gzip = new GZIPInputStream(buffered);
             DataInputStream in = new DataInputStream(gzip)) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("bad magic: 0x" + Integer.toHexString(magic));
            }
            int version = in.readInt();
            if (version < 1 || version > VERSION) {
                throw new IOException("unsupported version: " + version);
            }
            int chunkCount = in.readInt();
            if (chunkCount < 0 || chunkCount > MAX_CHUNKS_READ) {
                throw new IOException("chunkCount out of range: " + chunkCount);
            }
            for (int c = 0; c < chunkCount; c++) {
                int chunkX = in.readInt();
                int chunkZ = in.readInt();
                int minY = in.readInt();
                int height = in.readInt();
                if (height < 0 || height % 16 != 0 || minY % 16 != 0 || height > 4096) {
                    throw new IOException("bad chunk geometry: minY=" + minY + ", height=" + height);
                }
                boolean allowOpenDoors = in.readBoolean();
                boolean breakabilityCaptured = in.readBoolean();
                long packedAt = in.readLong();
                int[] surfaceFeetY = null;
                if (version >= 8) {
                    surfaceFeetY = new int[256];
                    for (int i = 0; i < 256; i++) {
                        short value = in.readShort();
                        surfaceFeetY[i] = value == Short.MIN_VALUE
                                ? com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN : value;
                    }
                }
                int sectionCount = in.readInt();
                int expectedSections = height >> 4;
                if (sectionCount != expectedSections) {
                    throw new IOException("sectionCount mismatch: " + sectionCount + " != " + expectedSections);
                }
                byte[][] sections = new byte[sectionCount][];
                byte[][] doorSections = new byte[sectionCount][];
                byte[][] stairSections = new byte[sectionCount][];
                for (int s = 0; s < sectionCount; s++) {
                    boolean present = in.readBoolean();
                    if (present) {
                        byte[] data = new byte[SECTION_CELLS];
                        in.readFully(data);
                        sections[s] = data;
                        if (version >= 2) {
                            boolean doorPresent = in.readBoolean();
                            if (doorPresent) {
                                byte[] doors = new byte[SECTION_CELLS];
                                in.readFully(doors);
                                doorSections[s] = doors;
                            }
                        }
                        if (version >= 6) {
                            boolean stairPresent = in.readBoolean();
                            if (stairPresent) {
                                byte[] stairs = new byte[PathChunkData.STAIR_SECTION_BYTES];
                                in.readFully(stairs);
                                stairSections[s] = stairs;
                            }
                        }
                    }
                }
                result.add(new PathChunkData(chunkX, chunkZ, minY, height, sections, doorSections, stairSections,
                        surfaceFeetY, allowOpenDoors, breakabilityCaptured, packedAt));
            }
        }
        return result;
    }
}

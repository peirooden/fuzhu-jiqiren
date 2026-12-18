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
 * int   VERSION = 1
 * int   chunkCount
 * 每个区块：
 *   int    chunkX, chunkZ, minY, height
 *   boolean allowOpenDoors
 *   boolean breakabilityCaptured
 *   long   packedAtMillis
 *   int    sectionCount (= height / 16)
 *   sectionCount 次：boolean present; present 时跟 4096 字节原始标志位
 * </pre>
 *
 * <p>不是 Baritone 的区域格式（{@code CachedRegion} 的 512x512 区域文件），只保存本模组的
 * 逐格标志位，重新进入世界时按会话键整文件读取。
 */
public final class ChunkCacheStorage {

    private static final int MAGIC = 0x41425043;
    private static final int VERSION = 1;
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
                int sectionCount = chunk.sectionCount();
                out.writeInt(sectionCount);
                for (int i = 0; i < sectionCount; i++) {
                    byte[] section = chunk.rawSection(i);
                    if (section == null) {
                        out.writeBoolean(false);
                    } else {
                        out.writeBoolean(true);
                        out.write(section);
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
            if (version != VERSION) {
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
                int sectionCount = in.readInt();
                int expectedSections = height >> 4;
                if (sectionCount != expectedSections) {
                    throw new IOException("sectionCount mismatch: " + sectionCount + " != " + expectedSections);
                }
                byte[][] sections = new byte[sectionCount][];
                for (int s = 0; s < sectionCount; s++) {
                    boolean present = in.readBoolean();
                    if (present) {
                        byte[] data = new byte[SECTION_CELLS];
                        in.readFully(data);
                        sections[s] = data;
                    }
                }
                result.add(new PathChunkData(chunkX, chunkZ, minY, height, sections,
                        allowOpenDoors, breakabilityCaptured, packedAt));
            }
        }
        return result;
    }
}

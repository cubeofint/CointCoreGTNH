package coint.migration;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.BitSet;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.InflaterInputStream;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;

/** Rebuilds staged Anvil files deterministically, retaining timestamps and unmodified compressed chunks. */
final class MigrationRegionRewrite {

    private static final int SECTOR = 4096;
    private static final int ENTRIES = 1024;
    private static final int MAX_CHUNK_BYTES = 64 * 1024 * 1024;

    private MigrationRegionRewrite() {}

    static boolean rewrite(Path region, MigrationRegistryRemap remap) throws IOException {
        if (Files.size(region) == 0) return false;
        Path scratch = Files.createTempFile(region.getParent(), ".migration-region-", ".tmp");
        try {
            if (!rewrite(region, scratch, remap)) return false;
            Files.move(scratch, region, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            Files.deleteIfExists(scratch);
        }
    }

    private static boolean rewrite(Path region, Path scratch, MigrationRegistryRemap remap) throws IOException {
        boolean changed = false;
        try (RandomAccessFile source = new RandomAccessFile(region.toFile(), "r");
            RandomAccessFile target = new RandomAccessFile(scratch.toFile(), "rw")) {
            long length = source.length();
            if (length < 2 * SECTOR || length % SECTOR != 0) throw new IOException("Повреждён заголовок региона");
            int[] offsets = new int[ENTRIES];
            for (int i = 0; i < ENTRIES; i++) offsets[i] = source.readInt();
            byte[] timestamps = new byte[SECTOR];
            source.readFully(timestamps);
            target.seek(SECTOR);
            target.write(timestamps);
            int nextSector = 2;
            BitSet used = new BitSet();
            for (int i = 0; i < ENTRIES; i++) {
                if (offsets[i] == 0) continue;
                if (Thread.currentThread()
                    .isInterrupted()) throw new IOException("Сессия импорта остановлена");
                int start = offsets[i] >>> 8, count = offsets[i] & 255;
                long offset = (long) start * SECTOR;
                if (start < 2 || count == 0 || offset + 5 > length)
                    throw new IOException("Некорректный адрес чанка " + i);
                source.seek(offset);
                int size = source.readInt();
                if (size < 2 || size > MAX_CHUNK_BYTES) throw new IOException("Некорректный размер чанка " + i);
                // Hodgepodge uses 255 as an extended sector count marker.
                int sectors = count == 255 ? sectors(size) : count;
                if (size + 4 > (long) sectors * SECTOR || offset + (long) sectors * SECTOR > length)
                    throw new IOException("Обрезанный чанк " + i);
                int overlap = used.nextSetBit(start);
                if (overlap >= 0 && overlap < start + sectors) throw new IOException("Сектора чанков пересекаются");
                used.set(start, start + sectors);
                int codec = source.readUnsignedByte();
                byte[] payload = new byte[size - 1];
                source.readFully(payload);
                NBTTagCompound chunk = decode(new ByteArrayInputStream(payload), codec);
                if (remap.chunk(chunk)) {
                    payload = encode(chunk, codec);
                    changed = true;
                }
                int outputSize = payload.length + 1;
                int outputSectors = sectors(outputSize);
                if (outputSize > MAX_CHUNK_BYTES || nextSector > 0xff_ffff)
                    throw new IOException("Размер перепакованного региона превышен");
                offsets[i] = (nextSector << 8) | Math.min(255, outputSectors);
                target.seek((long) nextSector * SECTOR);
                target.writeInt(outputSize);
                target.writeByte(codec);
                target.write(payload);
                nextSector += outputSectors;
            }
            if (changed) {
                target.setLength((long) nextSector * SECTOR);
                target.seek(0);
                for (int offset : offsets) target.writeInt(offset);
            }
        }
        return changed;
    }

    private static int sectors(int sizeWithCodec) {
        return (sizeWithCodec + 4) / SECTOR + 1;
    }

    static NBTTagCompound decode(InputStream raw, int codec) throws IOException {
        try (InputStream decoded = switch (codec) {
            case 0 -> raw;
            case 1 -> new GZIPInputStream(raw);
            case 2 -> new InflaterInputStream(raw);
            default -> throw new IOException("Неизвестный тип сжатия NBT " + codec);
        }; DataInputStream input = new DataInputStream(new BufferedInputStream(decoded))) {
            NBTTagCompound nbt = CompressedStreamTools.func_152456_a(input, new NBTSizeTracker(MAX_CHUNK_BYTES));
            if (input.read() != -1) throw new IOException("Лишние данные после NBT");
            return nbt;
        }
    }

    static byte[] encode(NBTTagCompound nbt, int codec) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(switch (codec) {
            case 0 -> bytes;
            case 1 -> new GZIPOutputStream(bytes);
            case 2 -> new DeflaterOutputStream(bytes);
            default -> throw new IOException("Неизвестный тип сжатия NBT " + codec);
        })) {
            CompressedStreamTools.write(nbt, out);
        }
        return bytes.toByteArray();
    }
}

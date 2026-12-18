package cn.net.rms.confluxmap.compat;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;

/** Default-preserving reads across the optional NBT API introduced in 1.21.5. */
public final class Nbts {
    private Nbts() {
    }

    public static boolean hasCompound(final NbtCompound compound, final String key) {
        return compound.contains(key, 10);
    }

    public static NbtCompound compound(final NbtCompound compound, final String key) {
        return compound.contains(key, 10) ? compound.getCompound(key) : new NbtCompound();
    }

    public static String string(final NbtCompound compound, final String key) {
        return compound.getString(key);
    }

    public static int integer(final NbtCompound compound, final String key) {
        return compound.getInt(key);
    }

    public static int byteValue(final NbtCompound compound, final String key) {
        return compound.getByte(key);
    }

    public static long longValue(final NbtCompound compound, final String key) {
        return compound.getLong(key);
    }

    public static long[] longArray(final NbtCompound compound, final String key) {
        return compound.getLongArray(key);
    }

    public static int[] intArray(final NbtCompound compound, final String key) {
        return compound.getIntArray(key);
    }

    public static byte[] byteArray(final NbtCompound compound, final String key) {
        return compound.getByteArray(key);
    }

    public static NbtList list(final NbtCompound compound, final String key, final int elementType) {
        return compound.contains(key, 9) ? compound.getList(key, elementType) : new NbtList();
    }

    public static NbtCompound compound(final NbtList list, final int index) {
        return list.getCompound(index);
    }

    public static String string(final NbtList list, final int index) {
        return list.getString(index);
    }
}

package cn.net.rms.abridgemap.compat;

/** Compile-time Minecraft release identity for the active version subproject. */
public final class MinecraftVersion {
    private MinecraftVersion() {
    }

    public static String current() {
        return "1.21.1";
    }
}

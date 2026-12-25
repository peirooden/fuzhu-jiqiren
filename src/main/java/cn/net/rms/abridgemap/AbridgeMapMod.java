package cn.net.rms.abridgemap;

import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Metadata holder for the bundled map client code.
 *
 * <p>Storage and asset identifiers use the {@code abridgemap} namespace. The owning Fabric mod is
 * {@code autobridge_special}.</p>
 */
public final class AbridgeMapMod {
    public static final String ID = "abridgemap";
    public static final String OWNER_MOD_ID = "autobridge_special";
    public static final Logger LOGGER = LogManager.getLogger("AbridgeMap");

    private AbridgeMapMod() {
    }

    public static String getName() {
        return FabricLoader.getInstance().getModContainer(OWNER_MOD_ID)
            .map(mod -> mod.getMetadata().getName())
            .orElse("AutoBridge Special");
    }

    public static String getVersion() {
        return FabricLoader.getInstance().getModContainer(OWNER_MOD_ID)
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
            .orElse("0.0.0");
    }
}

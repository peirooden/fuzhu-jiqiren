package cn.net.rms.confluxmap;

import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Metadata holder for the vendored Conflux Map client code.
 *
 * <p>Storage and asset identifiers intentionally keep the historical {@code confluxmap}
 * namespace so existing map caches/configs remain readable. The owning Fabric mod is
 * {@code autobridge_special}.</p>
 */
public final class ConfluxMapMod {
    public static final String ID = "confluxmap";
    public static final String OWNER_MOD_ID = "autobridge_special";
    public static final Logger LOGGER = LogManager.getLogger("ConfluxMap");

    private ConfluxMapMod() {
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

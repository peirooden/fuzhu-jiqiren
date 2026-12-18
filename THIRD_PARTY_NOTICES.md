# Third-party notices

## Conflux Map 0.1.20

This project includes source code, assets, shaders, and prebuilt native prediction libraries derived from
[Conflux-Union/conflux-map](https://github.com/Conflux-Union/conflux-map) version 0.1.20
(`conflux-map-0.1.20.zip` / extracted reference source).

Conflux Map is licensed under the **GNU General Public License v3.0**. The full license text is
included in `LICENSE` and `LICENSE-Conflux-GPL-3.0.txt`. As a derivative work, AutoBridge Special is
distributed under GPL-3.0; see `fabric.mod.json` (`"license": "GPL-3.0-only"`).

### Included and modified files

- `src/main/java/cn/net/rms/confluxmap/**` — vendored client-side map rendering engine, prediction/search/loot/portal services, and slim map UI. This copy was preprocessed for Minecraft 1.21.1 / Yarn and modified for AutoBridge Special: server/paper/web/MaliLib integration and advanced map features (waypoints, drawings, timeline, export/import, shared waypoints, multiworld, HUD minimap, etc.) were removed; map settings and interaction were adapted for the white-purple AutoBridge console and fullscreen map.
- `src/main/resources/assets/confluxmap/**` — Conflux textures, language files, and shaders.
- `src/main/resources/confluxmap.mixins.json`, `src/main/resources/confluxmap.accesswidener`.
- `src/main/resources/natives/**` — prebuilt native libraries from the Conflux Map distribution (cubiomes-based predictor / loot support, MIT-licensed cubiomes as recorded by Conflux Map).
- `src/main/resources/assets/autobridge_special/textures/gui/conflux/**` — GUI icons copied from Conflux Map.

The original reference archive and extracted source (`conflux-map-0.1.20.zip`, `conflux-map-0.1.20/`) are kept for development/reference only and must not be bundled into the release jar.

### Modifications summary

AutoBridge-specific layering lives in `com.autobridge.map` (`ConfluxMapIntegration`, `MapSettings`, `MapActionExecutor`) and `com.autobridge.ui.PathingPanelScreen`; the vendored map itself retains its package namespace and is in the process of further dependency cleanup. Do not install the official `confluxmap` mod alongside this mod (declared as a break in `fabric.mod.json` due to duplicate class names).

## Other components

- Fabric API / Fabric Loader / Minecraft / ModMenu (ModMenu is no longer a dependency as of this update).
- See Conflux Map's original `THIRD_PARTY_NOTICES.md` (in the reference archive) for cubiomes, OpenJDK headers, and other upstream notices.

# AutoUpgrade

AutoUpgrade is a self-contained client mod that packages a whole Minecraft instance into a single portable `.zip` data bundle, restores it into a fresh Minecraft version or loader, and keeps tracked mods, resource packs and shaders updated.

## Features

- **Whole-instance bundles**: exports `saves/`, `config/`, `mods/`, `resourcepacks/`, `shaderpacks/`, `options.txt` and `servers.dat` into one `.zip` under `autoupgrade/bundles/`.
- **Multi-source resolution**: resolves installed files against GitHub Releases, Modrinth and CurseForge. Files without a remote source are stored as local fallback blobs inside the bundle.
- **Version and loader aware**: selects the newest compatible release for the current Minecraft version and loader (`fabric`, `neoforge` or `forge`), resolves required dependencies and verifies every download by hash before installing it.
- **Local file safety**: local fallback mods, resource packs and shaders are validated against the current Minecraft version, loader, Java version and resource pack format before they are enabled.
- **Automatic updates**: optional startup check in the background, manual one-click update, configurable release/beta channel, optional automatic download, and a restart prompt listing everything waiting to load.
- **In-game interface**: vanilla `Screen` settings, data bundle manager and paginated report screen, fully translated in English and Simplified Chinese.
- **Self-contained**: runs with only AutoUpgrade installed. Fabric API, ModMenu, Cloth Config and Architectury are optional.

## Supported builds

| Minecraft | Fabric | NeoForge | Forge |
| --- | --- | --- | --- |
| 26.4 | yes | yes | yes |
| 1.21.1 | yes |  |  |
| 1.20.6 | yes |  |  |
| 1.20.4 | yes |  |  |
| 1.20.1 | yes | yes | yes |

## Getting started

1. Install the jar matching your Minecraft version and loader into `mods/`.
2. Launch the game and open **Options → Controls → Key Binds** to bind the AutoUpgrade shortcuts (all start unbound).
3. Open the settings screen from the key binding to export or import data bundles, check for updates, and start one-click updates.

## Links

- Source code and issue tracker: https://github.com/sinecraft-dev/autoupgrade
- License: MIT

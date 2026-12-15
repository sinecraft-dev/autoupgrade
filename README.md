# AutoUpgrade

AutoUpgrade is a self-contained client mod for **Minecraft 26.4 (Fabric, NeoForge, Forge)** and **Minecraft 1.20.1 (Fabric, NeoForge, Forge)**, with additional Fabric builds for 1.20.4, 1.20.6 and 1.21.1. It packages a whole instance into one portable `.zip` data bundle, restores it into a fresh Minecraft version, resolves projects for the new version and current mod loader from **GitHub Releases, Modrinth and CurseForge**, validates local fallback files before enabling anything, and keeps tracked projects updated in the background.

- **Self-contained runtime**: runs on Fabric Loader alone using Minecraft's bundled Gson and vanilla `Screen` widgets. Fabric API, ModMenu, Cloth Config, and Architectury are optional companions and can be absent.
- **In-game UI**: a vanilla settings screen plus data-bundle manager and paginated report screen, fully localized in `en_us` and `zh_cn`.
- **Key bindings**: registered through vanilla `KeyMapping` plus a client mixin; all three bindings start **unbound by default** so users choose their own keys.
- **License**: [MIT](LICENSE).

> 中文速览：把整个实例打包成 zip，升级 MC 后只装 `autoupgrade` 即可导入；导出时按 **GitHub Releases → Modrinth → CurseForge → 本地 blob** 的顺序识别来源，导入/更新时按当前 MC 版本与加载器重新解析并下载，无适配版本的条目跳过并记入报告；GitHub 通过 jar 元数据与 Modrinth 项目源码地址定位仓库（可在配置中用 `githubRepositories` 手动映射），CurseForge 通过环境变量 `CURSEFORGE_API_KEY` 启用；未匹配到远程来源的本地 mod / 资源包 / 光影包存入 `blobs/`，导入时严格校验，仅启用通过校验的本地文件；新增必需依赖会在报告“本次更新新增的必需依赖”与提示消息中单独列出，可在配置中关闭“自动安装必需依赖”（关闭后需要新依赖的更新会被跳过并标记）；启动时后台检查更新，下载校验后提示重启生效。全部界面文本提供 `en_us` 与完整 `zh_cn`。

## Requirements and Installation

| Component | Version |
| --- | --- |
| Minecraft | 26.4, 1.20.1, and Fabric builds for 1.20.4 / 1.20.6 / 1.21.1 (client only) |
| Mod loaders | Fabric Loader 0.20.1 (26.4) / 0.15.11 (1.20.1, 1.20.4) / 0.16.14 (1.20.6, 1.21.1); NeoForge 26.4.0.31-beta / 47.1.106; Forge 26.4-67.0.2 / 1.20.1-47.4.16 |
| Java | 25 (26.4), 21 (1.20.6, 1.21.1), 17 (1.20.1, 1.20.4) |
| Build toolchain | Gradle wrappers (9.8.2 Fabric, 9.2.1 NeoForge, 9.7.1 Forge) |

1. Build the jar (see [Building](#building)) or download a release.
2. Put the matching jar into the instance's `mods/` directory. Use one loader build per instance: `autoupgrade-1.0.0.jar` (26.4 Fabric), `autoupgrade-neoforge-1.0.0.jar` (26.4 NeoForge), `autoupgrade-forge-1.0.0.jar` (26.4 Forge), or the corresponding `autoupgrade-<mc>-<loader>-1.0.0.jar`.
3. Launch the game with only AutoUpgrade installed; Fabric API and ModMenu are optional companions.
4. Open **Options → Controls → Key Binds**, find the **AutoUpgrade** category, and bind the shortcuts you want (they start unbound by default).

### Multi-loader and multi-version builds

- **Shared core**: loader-independent logic (bundle export/import, manifest validation, hashing, Modrinth/GitHub/CurseForge clients, version selection, dependency planning, state and reports) lives in `src/main/java/dev/sinecraft/autoupgrade/core`.
- **Platform modules**: `platforms/neoforge` (NeoForge 26.4, ModDevGradle) and `platforms/forge` (Forge 26.4, lightweight Gradle build against official Forge/Minecraft jars) reuse the shared core and UI, with platform entry points in their own source sets. Both register the three key mappings, run the client tick, and expose the settings screen through the loader's config-screen extension or key binding.
- **Version projects**: `versions/<mc>-<loader>` projects reuse `src/client-legacy` (1.20-line UI and runtime, 1.20.1 `LegacyHooks`) or the 26.4 client sources, and carry a per-version `autoupgrade-platform.properties` (`minecraft.version`, `resourcePackFormat.major`, `java.version`) read by `PlatformInfo` at runtime. Remote filtering uses the current Minecraft version and current loader (`fabric`, `neoforge`, `forge`); local mod validation reads `fabric.mod.json` / `quilt.mod.json` on Fabric and `META-INF/mods.toml` / `META-INF/neoforge.mods.toml` (with Maven-style version ranges) on NeoForge/Forge.

Built combinations:

| Minecraft | Fabric | NeoForge | Forge |
| --- | --- | --- | --- |
| 26.4 | `autoupgrade-1.0.0.jar` | `autoupgrade-neoforge-1.0.0.jar` | `autoupgrade-forge-1.0.0.jar` |
| 1.21.1 | `autoupgrade-1.21.1-fabric-1.0.0.jar` | | |
| 1.20.6 | `autoupgrade-1.20.6-fabric-1.0.0.jar` | | |
| 1.20.4 | `autoupgrade-1.20.4-fabric-1.0.0.jar` | | |
| 1.20.1 | `autoupgrade-1.20.1-fabric-1.0.0.jar` | `autoupgrade-1.20.1-neoforge-1.0.0.jar` | `autoupgrade-1.20.1-forge-1.0.0.jar` |

The settings screen opens from its key binding, and every feature is reachable from that screen. AutoUpgrade runs standalone.

### Key bindings

| Translation key | Default | Action |
| --- | --- | --- |
| `key.autoupgrade.open_config` | Unbound | Open AutoUpgrade settings |
| `key.autoupgrade.check_updates` | Unbound | Check for updates; downloads when **Auto-download updates** is ON, otherwise only reports available updates |
| `key.autoupgrade.restart` | Unbound | Open the restart confirmation (saves config/state, saves the world, relaunches Minecraft) |

All bindings are stored in the normal `options.txt` (`key_key.autoupgrade.*`). `OptionsMixin` appends AutoUpgrade's keys to vanilla's `Options.keyMappings`, so they appear in the controls screen and persist across restarts.

## Configuration

Settings are stored in `config/autoupgrade.json` and saved immediately when changed:

```json
{
  "autoCheckOnStartup": true,
  "autoDownload": true,
  "updateChannel": "RELEASE",
  "includeResourcePacksAndShaders": true,
  "backupOldFiles": true,
  "autoInstallRequiredDependencies": true,
  "enableGitHubSource": true,
  "enableCurseForgeSource": true,
  "githubRepositories": {}
}
```

| Option | Default | Meaning |
| --- | --- | --- |
| `autoCheckOnStartup` | `true` | Run an update check in a background thread after the client starts. |
| `autoDownload` | `true` | On startup/manual **Check for updates**, download and install newer compatible versions. When `false`, only an availability report is produced. The explicit **Update now** button and confirmation always download. |
| `updateChannel` | `RELEASE` | `RELEASE` selects `release` versions. `BETA` selects `release` + `beta`. Automatic selection uses these two channels. |
| `includeResourcePacksAndShaders` | `true` | Include tracked resource packs and shaders in update checks. Bundle import still processes all entries. |
| `backupOldFiles` | `true` | Copy replaced files to `autoupgrade/backups/` before overwriting. Disabling this removes the automatic backup safety net. |
| `autoInstallRequiredDependencies` | `true` | Automatically resolve and install/update required dependencies of remote mods. When `false`, only dependencies already installed/tracked or included in the same bundle are accepted; an update that needs a new required dependency is skipped and listed under **Skipped: new required dependency auto-install is OFF**. |
| `enableGitHubSource` | `true` | Enable GitHub Releases source recognition (first priority) and GitHub-based dependency lookup. Existing tracked GitHub entries keep updating from GitHub. |
| `enableCurseForgeSource` | `true` | Enable CurseForge fingerprint lookup when `CURSEFORGE_API_KEY` is set in the environment. |
| `githubRepositories` | `{}` | Optional manual mapping `modId` or file name → `owner/repo` (or GitHub URL), used before metadata-derived repositories. Example: `{"sodium": "CaffeineMC/sodium"}`. |

Environment variables (read at startup, never written to config/state/logs):

- `CURSEFORGE_API_KEY` — CurseForge API key. Without it, CurseForge lookup is skipped with a report note and other sources are used.
- `GITHUB_TOKEN` or `GH_TOKEN` — optional GitHub token for a higher API rate limit; public release downloads work without a token.

A corrupt config is backed up as `config/autoupgrade.json.corrupt-<timestamp>` and defaults are used. Config and state writes use a temporary sibling file plus atomic move.

### Settings screen

The settings screen shows:

- toggles for startup checks, auto-download, resource pack/shader updates, old-file backups, required-dependency auto-install, GitHub Releases source, CurseForge source, and the update channel;
- **Check for updates** and **Update now** buttons; all network work runs asynchronously on one daemon worker thread away from the render thread;
- **Data bundles** entry (export, existing bundle list, import by list or path);
- current status line, pending-restart item list, last-report summary, and configured file locations;
- **View report**, **Restart**, and **Done** buttons.

The bundle manager lists `*.zip` files in `autoupgrade/bundles/` newest first (3 per page), supports exporting, importing a listed bundle, or typing any `.zip` path (relative paths resolve against the game directory). Import always shows a confirmation with backup/world-upgrade/local-compatibility/shader warnings.

The report screen renders these sections, even when empty:

1. Updated / installed from remote sources
2. New required dependencies added by this update
3. Already up to date
4. Restored local compatible files
5. Updates available (not downloaded)
6. Skipped: no compatible version
7. Skipped: new required dependency auto-install is OFF
8. Local files incompatible or unverifiable — not enabled
9. Download / verification failure
10. Restart required to take effect
11. Notes

## Files and Directories

Paths are relative to the instance/game directory:

| Path | Purpose |
| --- | --- |
| `config/autoupgrade.json` | Mod configuration. |
| `autoupgrade/bundles/` | Exported data bundles: `autoupgrade-bundle-<UTC timestamp>.zip`. |
| `autoupgrade/state.json` | Tracked remote entries (source, project/repo/mod id, version, path), pending-restart items, last check time, last report. |
| `autoupgrade/reports/last-report.json` | Copy of the latest operation report. |
| `autoupgrade/backups/<operation>-<timestamp>/...` | Backups of replaced files, preserving their relative paths. |
| `autoupgrade/staging/` | Download/extraction staging; per-operation subdirectories are deleted afterwards. |

## Data Bundle Format

A bundle is a normal ZIP file containing:

```text
manifest.json
blobs/<sha256>.bin            # local fallback content only (unknown source)
raw/config/<relative path>    # config files, saves, raw directory-pack files, options.txt, servers.dat
raw/saves/<relative path>
raw/options.txt
raw/resourcepacks/...
raw/shaderpacks/...
raw/servers.dat
```

`manifest.json` (`format: 1`) looks like:

```json
{
  "format": 1,
  "bundleId": "uuid",
  "createdAt": "2026-12-15T12:00:00Z",
  "source": {
    "minecraft": "26.4",
    "loader": "fabric",
    "loaderVersion": "0.20.1",
    "java": "25",
    "modVersion": "1.0.0"
  },
  "entries": [
    {
      "kind": "mod",
      "name": "sodium-fabric-0.6.0.jar",
      "source": "modrinth",
      "path": "mods/sodium-fabric-0.6.0.jar",
      "sha1": "...",
      "sha512": "...",
      "sha256": "...",
      "size": 123456,
      "modrinth": {
        "projectId": "AANobbMI",
        "versionId": "...",
        "versionNumber": "0.6.0",
        "modVersion": "0.6.0+mc26.4",
        "name": "Sodium",
        "downloadUrl": "https://cdn.modrinth.com/...",
        "filename": "sodium-fabric-0.6.0.jar",
        "versionType": "release",
        "datePublished": "2026-...",
        "sha1": "...",
        "sha512": "...",
        "gameVersions": ["26.4"],
        "loaders": ["fabric"],
        "size": 123456
      }
    },
    {
      "kind": "shader",
      "name": "MyShader.zip",
      "source": "local",
      "path": "shaderpacks/MyShader.zip",
      "blob": "blobs/<sha256>.bin",
      "sha1": "...",
      "sha512": "...",
      "sha256": "...",
      "size": 654321
    },
    {
      "kind": "save",
      "name": "saves/World/level.dat",
      "source": "raw",
      "path": "saves/World/level.dat",
      "sha1": "...",
      "sha512": "...",
      "size": 4567
    }
  ]
}
```

- `kind`: `mod`, `resourcepack`, `shader`, `config`, `save`, `options`, `file`.
- `source`: `github`, `modrinth`, or `curseforge` (remote reference with `sourceRef`/`modrinth` metadata), `local` (payload in `blobs/`), or `raw` (payload at `raw/<path>`).
- Every local blob and raw file is hash-verified during import. Remote downloads are verified against the source metadata before installation: SHA-512 for Modrinth (plus SHA-1 when present), SHA-256 from the GitHub release asset `digest` or a `.sha256`/`.sha512` sidecar, and SHA-1 from CurseForge file hashes.
- A GitHub/CurseForge `sourceRef` records the repository or mod id, version/release/file id, download URL, file name, version type, publication date, hashes, size, game versions and loaders. CurseForge entries also carry `modId`/`fileId`; GitHub entries carry `repo`/`releaseId`/`assetId`/`tagName`.
- `modVersion` records the actual `version` declared inside the mod jar's `fabric.mod.json` (or `quilt.mod.json`'s `quilt_loader.version`), which can differ from Modrinth's `versionNumber`; for example Sodium's Modrinth version `mc26.4-0.9.4-fabric` is `0.9.4+mc26.4` inside the jar. It is recorded on export, after import, and after every update.
- Manifest validation rejects unsupported formats, non-HTTPS or credential-bearing URLs, path traversal, drive/UNC/backslash/ADS/reserved Windows names, duplicate destinations, unsafe blob paths, and missing hashes. ZIP entries are never extracted using attacker-controlled paths; known payload paths are copied to staging and hash-checked first.
- Limits: 100,000 entries, 32 MiB manifest, 1 GiB per blob/raw file, 512 MiB per remote download, 32 GiB total extracted import payload.

### What export includes

- `saves/` recursively, except `session.lock`.
- `config/` recursively, except `config/autoupgrade.json` (so a bundle cannot overwrite the new instance's current AutoUpgrade settings) and AutoUpgrade temporary files.
- `mods/`: enabled top-level `*.jar` files. `*.jar.disabled` files are ignored. AutoUpgrade's own jar (mod id `autoupgrade`) is excluded so importing cannot replace the running bootstrap mod.
- `resourcepacks/`: top-level `*.zip` files are hashed and checked against GitHub Releases, Modrinth and CurseForge; directory resource packs and other files are stored raw and re-validated at import.
- `shaderpacks/`: top-level `*.zip` files are hashed and checked against GitHub Releases, Modrinth and CurseForge; directory packs and other files are stored raw.
- `options.txt` and `servers.dat` if present.

Scan scope covers `saves/`, `config/`, `mods/`, `resourcepacks/`, `shaderpacks/`, `options.txt`, and `servers.dat`. `logs/`, `crash-reports/`, `cache/`, `.cache/`, `autoupgrade/`, and symlinks are excluded. Exporting from the title screen or after closing the world captures a consistent snapshot of world files.

### Download source recognition

For `mods/`, `resourcepacks/` and `shaderpacks/` top-level ZIP/JAR files, AutoUpgrade computes SHA-1/SHA-512/SHA-256 and resolves sources in this priority order:

1. **GitHub Releases** (when `enableGitHubSource` is on)
   - Candidate repositories come from local jar metadata (`fabric.mod.json` / `quilt.mod.json` contact URLs, `mods.toml` / `neoforge.mods.toml` URLs, `MANIFEST.MF` and Maven `pom.xml` GitHub links), from the matched Modrinth project's `source_url`/`issues_url`, and from the `githubRepositories` mapping in config.
   - `GET https://api.github.com/repos/{owner}/{repo}/releases` lists releases (up to 3 pages of 100; cached in memory for 2 minutes). Draft releases are ignored; prereleases map to the `beta` channel.
   - An asset matches the local file only when its release digest (or `.sha256`/`.sha512` sidecar asset) equals the local hash and its asset name/release tag matches the current Minecraft version. Mod assets must carry the current loader token in the asset file name (so multi-loader releases such as `lithium-fabric-…` never select an `-api` or `-neoforge` jar). Source-suffix jars (`-sources`, `-javadoc`, `-dev`) are skipped.
   - GitHub requests use `User-Agent`, HTTPS-only transport, timeouts, retries with capped backoff, and an optional `GITHUB_TOKEN`/`GH_TOKEN` from the environment. Failures or rate limits are recorded as notes and the file falls back to the next source.
2. **Modrinth**
   - `POST https://api.modrinth.com/v2/version_files` with `{"algorithm":"sha1","hashes":[...]}` in batches of 50, with a descriptive `User-Agent`, timeouts, and at most 3 attempts per request (including bounded `429 Retry-After` handling).
   - Matched projects are classified with `GET /v2/projects?ids=[...]`. Only `mod`, `resourcepack`, and `shader` projects whose type matches the scanned directory are recorded as remote references.
   - Modrinth errors degrade gracefully: export still succeeds and other sources or local blobs are used.
3. **CurseForge** (when `enableCurseForgeSource` is on and `CURSEFORGE_API_KEY` is set)
   - AutoUpgrade computes CurseForge fingerprints (MurmurHash2, seed 1, over the file bytes with whitespace bytes `0x09/0x0A/0x0D/0x20` removed) and calls `POST https://api.curseforge.com/v1/fingerprints/432` in batches of 100 with the `x-api-key` header.
   - Matched files are classified by their mod's CurseForge class (`6` mods, `12` resource packs, `6552` shader packs); entries without an API-provided download URL are skipped with a note and fall back to another source.
   - Without `CURSEFORGE_API_KEY`, the lookup is skipped with a report note and other sources or local blobs are used.
4. **Local blobs** — everything not resolved by a remote source is stored in `blobs/` with `source: "local"`.

Export report notes show counts per source: `report.note.export_github`, `report.note.export_remote` (Modrinth), `report.note.export_curseforge`, `report.note.export_local`, plus source-specific failure notes when a source was unreachable. Environment variables are the only place API keys/tokens are read from; they are never written into config, bundles, state, reports or logs.

## Import and Compatibility Rules

The import confirmation warns that existing saves/configs/options are overwritten, old worlds will be upgraded by vanilla Minecraft (missing modded content may be lost), and installed files need a restart.

### Remote entries (GitHub, Modrinth, CurseForge)

Each remote entry is planned using its own source and the current Minecraft version, loader and update channel:

1. **GitHub**: query `GET /repos/{owner}/{repo}/releases`, select the newest release asset whose asset name/release text matches the current Minecraft version and whose asset file name carries the current loader token, with a verifiable SHA-256/SHA-512 hash. Mod jars are additionally checked against their metadata constraints after download (`mc_constraint`, `loader_constraint`, `java_constraint`, `wrong_loader`) and rejected if they contradict the current instance.
2. **Modrinth**: query `GET /v2/project/{projectId}/version`; select the newest version where `game_versions` contains the current Minecraft version, loaders match the current loader (`fabric`/`neoforge`/`forge` for mods; `minecraft`/loader for resource packs; `iris`/`optifine`/`canvas` for shaders) and the version type is allowed by the channel.
3. **CurseForge**: query `GET /v1/mods/{modId}/files` and select the newest file whose `gameVersions` contain the current Minecraft version, whose loader labels match the current loader (mods), and whose `releaseType` is allowed (release/beta). Files must provide a download URL and at least one hash (SHA-1).
4. Download to `autoupgrade/staging/`, verify size and hashes according to the source, inspect resource pack format, back up the existing target, then atomically move the staged file into `mods/`, `resourcepacks/`, or `shaderpacks/`.
5. Resolve **required** dependencies recursively (capped at 64 entries, deduplicated by project id) using each source's dependency data:
   - Modrinth project/version dependencies (pinned or latest compatible);
   - CurseForge required dependency relations (`relationType == 3`), resolved by fetching that mod's files;
   - GitHub mod jars: required dependency ids are read from the downloaded jar's `fabric.mod.json` / `quilt.mod.json` / `mods.toml` / `neoforge.mods.toml`. Platform-provided ids (`minecraft`, loader, `java`, `mixinextras`) and jar-in-jar bundled mods (nested jars under `META-INF/jars` / `META-INF/jarjar` or listed in `jars`) are skipped. Each remaining id is resolved by `githubRepositories` mapping → Modrinth exact-slug project (with its GitHub repo tried first) → CurseForge exact-slug lookup.
   - A parent is installed only after all required dependencies are resolved and verified; an unresolvable required dependency makes the parent skipped and reported. Optional/embedded/incompatible dependencies are recorded as notes.
6. **Dependency auto-install switch**: when `autoInstallRequiredDependencies` is `false`, dependencies that are already installed/tracked or included in the same bundle are accepted, but any update that needs a new required dependency is skipped without installing it and reported under **Skipped: new required dependency auto-install is OFF** (`remote.reason.dependency_install_disabled`).
7. **New dependency notification**: dependencies added by an update or import that were not previously tracked/bundled are listed separately under **New required dependencies added by this update** (`report.newDependencies`) and appended to the completion toast/chat message as “New required dependencies installed: …”.
8. Projects with a compatible version are installed; projects without one are skipped and listed under **no compatible version**, while other entries continue.

Already tracked dependencies keep their existing destination path during updates, preventing duplicate jars when a new release changes its filename.

### Local blobs: mods

A local `mods/*.jar` is enabled only if **all** checks pass:

1. Parse `fabric.mod.json`; only if it is absent, parse `quilt.mod.json` (`quilt_loader`).
2. Require a non-empty mod id and dependency constraints for:
   - `minecraft` — checked against `26.4`;
   - `fabricloader` — checked against `0.20.1` (for Quilt metadata, `fabricloader` or `quilt_loader` is used);
   - `java` — checked against `25`.
3. Constraint syntax supports exact versions, wildcards (`26.4.x`, `*`), comparison operators, `~` patch ranges, `^` ranges, space/comma AND, `||` alternatives, and arrays as OR alternatives.
4. Check conflicts:
   - mod id conflicts with a Modrinth mod installed/updated in this import;
   - mod id duplicates another enabled local mod;
   - target `mods/<name>.jar` path is claimed by a remote entry.

Every local jar that fails any check (incompatible version, missing/corrupt/ambiguous metadata, invalid constraints, or conflicts) is handled by the safety path:

- its payload is saved as `mods/<name>.jar.disabled`;
- any existing enabled `mods/<name>.jar` at that path is backed up and removed from the enabled directory;
- the report lists it under **local files incompatible or unverifiable — not enabled** with a specific reason.

All three constraints (`minecraft`, `fabricloader`, `java`) are mandatory; a local mod that omits any constraint is saved as `.disabled` and reported.

For NeoForge and Forge jars, the same safety path applies to `META-INF/neoforge.mods.toml` / `META-INF/mods.toml` metadata:

- `modLoader`, `loaderVersion`, `minecraft`, `neoforge` / `forge` version ranges and required dependencies are parsed and checked against the current Minecraft, loader and Java versions.
- Version ranges are era-guarded: when the target Minecraft major is 26, open-ended legacy ranges such as `[1.21.1,)` do not match 26.4; a bounded range matches only when its lower bound belongs to the same era. Exact versions still compare exactly.
- NeoForge 1.20.1 accepts legacy `META-INF/mods.toml` files whose loader dependency uses `modId="forge"`; NeoForge 26.4 reads `META-INF/neoforge.mods.toml` and treats a Forge-style `mods.toml` as another loader's metadata.
- `${version}` and `${file.jarVersion}` placeholders in TOML metadata are resolved from the jar manifest. When a jar carries both Fabric and TOML metadata, a resolved TOML version is preferred over an unresolved Fabric placeholder for reporting.

### Local blobs: resource packs

For local resource pack ZIPs (and raw directory packs):

1. Read `pack.mcmeta` (limited to 1 MiB; corrupt/missing metadata is unverifiable).
2. Validate against the current resource pack format **104.0**:
   - new style: `min_format` / `max_format` (integer, `[major, minor]` array, dotted string, or object), requiring both bounds;
   - old style: `supported_formats` range (object `{min_inclusive,max_inclusive}`, `[min,max]` array, or single value) if present, otherwise `pack_format == 104`.
3. Compatible files are restored and kept enabled when selected in `options.txt`; incompatible/unverifiable files remain in `resourcepacks/` for manual inspection and are excluded from the enabled list.
4. When restoring the bundle's `options.txt`, every `resourcePacks` entry is filtered:
   - built-in packs (not starting with `file/`) are kept;
   - a `file/<name>` entry is kept only if `resourcepacks/<name>` exists and its `pack.mcmeta` is compatible with format 104.0;
   - incompatible, unverifiable, or missing packs are removed from both `resourcePacks` and `incompatibleResourcePacks`.
5. A malformed `resourcePacks` line is reset to `[]` and reported.

Enabled state follows the filtered `options.txt` list: a pack stays enabled when the old `options.txt` selected it and it passes the format filter.

### Local blobs: shader packs

Local shader selection stays in the user's hands. During import AutoUpgrade:

- restores local shader ZIPs into `shaderpacks/` for manual selection in the shader loader;
- lists each local shader in the report under **local files incompatible or unverifiable — not enabled** with a reason asking the user to confirm compatibility and select the pack manually;
- clears `shaderPack=`/`shaderPackName=` values in restored `config/iris.properties` or `config/oculus.properties` that pointed at a local shader from the bundle, and records a note;
- downloads remote shaders when Modrinth lists a 26.4 version for a shader loader (`iris`/`optifine`/`canvas`); selecting a shader in Iris/Oculus remains a user choice.

### options, saves, configs and backups

- `saves/`, `config/`, raw directory-pack files, and `servers.dat` are verified and restored via staging + backup + atomic move.
- The current instance's `config/autoupgrade.json` stays in effect; a copy inside a bundle is skipped and recorded as a report note.
- `options.txt` is restored last, after local and remote resource packs are in place, so the filter can inspect actual files.
- Existing files overwritten by import or updates are copied to `autoupgrade/backups/...` when `backupOldFiles` is enabled.
- Every content file installed from a bundle (remote mods/dependencies/resource packs/shaders or an enabled compatible local mod), plus restored `options.txt`, is listed under **restart required** and added to the persisted pending-restart list. The settings screen lists pending names, and a toast/chat notification appears on completion.
- Pending-restart items are acknowledged on the next client start (the new process has loaded the files).

> **Privacy note:** data bundles include worlds, configs, and local fallback files; logs, crash reports, caches, and AutoUpgrade's own directories are excluded. Review a bundle's contents and keep personal bundles private before sharing. AutoUpgrade keeps Minecraft account credentials and access tokens private and leaves them out of logs, state, and bundle files.

## Automatic and Manual Updates

- After the client starts, on the first client tick, AutoUpgrade schedules a background check if `autoCheckOnStartup` is enabled. The worker is a single daemon thread named `autoupgrade-worker`; file and network work runs on that worker, and UI callbacks are drained on the client thread.
- Manual **Check for updates** behaves like the startup check; **Update now** forces downloads even if `autoDownload` is off.
- For each tracked project (`autoupgrade/state.json`), AutoUpgrade queries the entry's own source (GitHub Releases, Modrinth `/v2/project/{projectId}/version`, or CurseForge `/v1/mods/{modId}/files`), filters by the current Minecraft version + loader + channel, and compares the candidate with the tracked version (id, version number, publication date). The installed version is kept when the newest compatible release is older.
- After every install or update, AutoUpgrade reads the installed jar's `fabric.mod.json` / `quilt.mod.json` / TOML metadata and stores the actual mod version as `modVersion` on the tracked entry and on the report item (with `oldModVersion` for comparison). The report screen displays the jar mod version when it differs from the source version number.
- If the tracked file is missing, the same compatible version is reinstalled and marked as such.
- Newer candidates are planned with required dependencies, downloaded to staging, verified, backed up, and atomically moved. Updates reuse the tracked destination path, including dependencies whose filename changed. Each project is processed once per check.
- Newly introduced required dependencies are listed in **New required dependencies added by this update** and included in the toast/chat line; when `autoInstallRequiredDependencies` is off, updates needing new dependencies are skipped and listed under **Skipped: new required dependency auto-install is OFF**.
- A failed check, HTTP error, hash/size mismatch, or unavailable required dependency is reported as a failed item; unrelated items continue. Installation happens only after full verification passes.
- After a download, a toast and in-game chat line show **“Updates downloaded — Restart Minecraft to apply: …”** (with any new dependencies appended), the pending list is visible in settings, and the report has a **restart required** section. Downloaded jars load on the next game start.
- If a project has no compatible version, it stays at its previous version and appears under **no compatible version** in the report.
- When `autoDownload` is off, updates found by startup/check are listed under **updates available (not downloaded)** until **Update now** or a manual download is performed.

## Restart Behavior

The restart binding / settings button opens a confirmation showing pending items. On confirmation AutoUpgrade:

1. saves config and state before closing anything;
2. calls vanilla `disconnectWithSavingScreen()` when a world is loaded and waits for the save and title screen transition;
3. relaunches the same Java command using `ProcessHandle.current().info().command()` and `.arguments()` with the current working directory (`user.dir`);
4. waits briefly for the new process, then calls `Minecraft.stop()` for a graceful shutdown of the old process;
5. keeps the command line, launch arguments, tokens, and credentials out of logs, state files, and UI text.

When process information or launching is unavailable, AutoUpgrade displays a clear localized message asking the user to save and restart manually, and also records the restart status with a toast or chat line.

## Security and Robustness

- All API, CDN and redirect URLs must be absolute `https://` URLs with no user-info and no custom port. `http://`, `file://`, non-default ports, and unsafe redirects are rejected.
- Network operations use timeouts, at most 3 attempts, capped exponential/backoff retries, and `429 Retry-After` handling (capped at 10 seconds). Batch lookup continues if one batch fails and degrades those files to other sources or local blobs.
- Downloads and local blobs are always hash-verified before replacing anything: Modrinth uses SHA-512 + SHA-1, GitHub uses SHA-256 (release digest or sidecar) and/or SHA-512 sidecar, CurseForge uses SHA-1 from file metadata. Existing files are backed up first when enabled; replacement uses staging + atomic move (with a non-atomic fallback only if the filesystem does not support atomic moves).
- GitHub tokens (`GITHUB_TOKEN`/`GH_TOKEN`) and the CurseForge API key (`CURSEFORGE_API_KEY`) are read only from the process environment. They are never persisted to config/state/bundles and never included in error details or logs; redirects to a different host strip `Authorization`, `x-api-key` and `Cookie` headers.
- All bundle paths are validated against traversal, absolute/UNC/drive paths, backslashes, ADS/colon, Windows reserved names, trailing dots/spaces, symlink components, and traversal through manifest `blob`/`filename` fields. Destinations are checked again at installation time.
- Corrupt ZIPs, missing manifests, unsupported formats, missing payloads, size mismatches, ZIP bombs/oversized entries, malformed metadata, directory/file collisions, and IO errors produce readable localized errors/report entries; they do not crash the client.
- Network/worker exceptions are reduced to class names and safe HTTP detail; no tokens or launch arguments are logged.
- State/config corruption is isolated with a `.corrupt-<timestamp>` backup and defaults/empty tracking are used.

## Supported Scope

- **Minecraft 26.4** (Fabric Loader 0.20.1, NeoForge 26.4.0.31-beta, Forge 67.0.2, Java 25), **Minecraft 1.20.1** (Fabric Loader 0.15.11, NeoForge 47.1.106, Forge 47.4.16, Java 17), and **Fabric builds for 1.20.4, 1.20.6 and 1.21.1**, client side.
- Remote version and dependency selection uses the current Minecraft version and current loader (`fabric`, `neoforge`, `forge`); local mod metadata is parsed from `fabric.mod.json` / `quilt.mod.json` on Fabric and from `mods.toml` / `neoforge.mods.toml` Maven version ranges on NeoForge and Forge.
- Remote sources, in priority order: **GitHub Releases** (metadata/Modrinth-source-URL/`githubRepositories`-derived repositories, release assets with verifiable SHA-256/SHA-512 hashes), **Modrinth** (SHA-1 version-file lookup, project versions, dependencies), **CurseForge** (MurmurHash2 fingerprint lookup and file list when `CURSEFORGE_API_KEY` is set). Anything unresolved is stored as a local fallback blob.
- Dependency auto-install can be disabled with `autoInstallRequiredDependencies`; newly added dependencies and dependency-blocked updates are reported in dedicated sections and notification text.
- Local fallback files (blobs) are restored and validated for the current version. Local mods require `minecraft`, `fabricloader`, and `java` constraints so AutoUpgrade can verify compatibility before enabling them.
- Local shader packs are restored for manual selection, and local resource packs are enabled only after `pack.mcmeta` matches the current format.
- Data bundles restore saves, configs, resource packs, shader packs, and options into the current instance; vanilla Minecraft upgrades old worlds on first load. Keep the bundle and the backups in `autoupgrade/backups/` as restore points.
- Validation covers unit tests for core logic, engine flows with fake Modrinth/GitHub/CurseForge APIs, CurseForge fingerprint reference vectors, live Modrinth API and GitHub Releases export/import/update checks, a real 26.4 in-game version update, a real 1.21.1 → 26.4 cross-version bundle migration across six loader/version targets, and a Minecraft 26.4 client launch smoke test of the settings, bundle, and report screens.

## Building

Requirements: JDK 25 (`JAVA_HOME` pointing to it) and network access for the first dependency resolution. The wrapper pins Gradle 9.8.2.

```powershell
# Windows PowerShell
.\gradlew.bat test --console=plain
.\gradlew.bat build --console=plain
```

```bash
# Linux/macOS
./gradlew test
./gradlew build
```

Artifacts:

- `build/libs/autoupgrade-1.0.0.jar` — 26.4 Fabric mod jar to install in `mods/`;
- `build/libs/autoupgrade-1.0.0-sources.jar` — sources jar;
- `platforms/neoforge/build/libs/autoupgrade-neoforge-1.0.0.jar` — 26.4 NeoForge mod jar;
- `platforms/forge/build/libs/autoupgrade-forge-1.0.0.jar` — 26.4 Forge mod jar;
- `versions/<mc>-<loader>/build/libs/autoupgrade-<mc>-<loader>-1.0.0.jar` — version-specific Fabric/NeoForge/Forge jars.

The Fabric 26.4 jar contains `fabric.mod.json`, `autoupgrade.client.mixins.json`, `assets/autoupgrade/lang/en_us.json`, `assets/autoupgrade/lang/zh_cn.json`, `assets/autoupgrade/icon.png`, and the compiled classes. NeoForge/Forge jars contain `META-INF/neoforge.mods.toml` or `META-INF/mods.toml` plus the same assets and classes. Build outputs, jars, and Gradle directories are ignored by Git.

Platform and version builds:

```powershell
# 26.4 NeoForge (ModDevGradle)
cd platforms\neoforge; .\gradlew.bat build --console=plain
# 26.4 Forge (uses cached NeoForge-patched or Mojang 26.4 client jar; downloads if absent)
cd platforms\forge; .\gradlew.bat build --console=plain
# 1.20.1 / 1.20.4 / 1.20.6 / 1.21.1 Fabric, NeoForge and Forge
cd versions\1.20.1-fabric; .\gradlew.bat build --offline --console=plain
cd versions\1.20.1-neoforge; .\gradlew.bat build --console=plain
cd versions\1.20.1-forge; .\gradlew.bat build --console=plain
cd versions\1.20.4-fabric; .\gradlew.bat build --console=plain
cd versions\1.20.6-fabric; .\gradlew.bat build --offline --console=plain
cd versions\1.21.1-fabric; .\gradlew.bat build --offline --console=plain
```

### Tests

`src/test/java` contains JUnit 5 tests covering pure core behavior and engine flows with fake Modrinth, GitHub and CurseForge APIs:

- version predicates and semantic version comparisons;
- Modrinth version filtering, latest selection, channel/loader/game-version checks, and no-downgrade comparisons;
- GitHub release asset compatibility matching (Minecraft version tokens, loader tokens in asset names, source-suffix exclusion), GitHub metadata repository hints, and small/source-hash VersionFile support;
- CurseForge MurmurHash2 fingerprint reference vectors, CurseForge fingerprint/slug lookup, file selection by game version/loader/channel, and missing-key fallback;
- GitHub-first export → import → update flows with GitHub dependencies, new-dependency reporting, and `autoInstallRequiredDependencies=false` blocking;
- jar-in-jar bundled mod filtering and platform-provided dependency filtering for GitHub dependency resolution;
- Fabric/Quilt local mod metadata validation (all constraints, missing/corrupt cases);
- resource pack `pack.mcmeta` compatibility for old/new format styles;
- `options.txt` resource pack filtering and Iris/Oculus shader selection sanitization;
- path traversal/unsafe-name rejection, HTTPS policy, and manifest validation;
- SHA-1/SHA-256/SHA-512 hashing and Modrinth JSON parsing;
- bundle export/import round trips covering remote recognition and fallback, local blobs, dependency installation, backups, `options.txt` filtering, report sections, pending restart, and rejection of corrupt or unsafe bundles;
- background/update engine flows covering automatic download and availability-only mode, hash mismatch handling, network error reporting, dependency handling, resource pack/shader toggles, and duplicate-free dependency path reuse;
- restart command extraction from `ProcessHandle.Info` without leaking values.

### Real migration verification

The core engine was exercised against the live Modrinth and GitHub APIs and CDNs with real release files:

- **1.21.1 source bundle**: exported an instance containing real 1.21.1 releases of Fabric API `0.116.19+1.21.1`, Sodium `mc1.21.1-0.8.15-fabric`, Mod Menu `11.0.5`, Iris `1.8.14-beta.1+1.21.1-fabric`, Fresh Animations `1.11.2` (`FreshAnimations_v1.11.2_1.20+.zip`) and Complementary Reimagined `r5.10.1`, plus local blobs, configs, saves and `options.txt`.
- **26.4 import result**: Fabric API → `0.169.4+26.4`; Sodium → `mc26.4-0.9.4-fabric`; Iris → `1.12.4+26.4-fabric` with its pinned required Sodium dependency `Q5eO2uNw` resolved; Fresh Animations → `FreshAnimations_v1.11.2_26.1+.zip`; Complementary Reimagined → `r5.10.1`; Mod Menu skipped as having no 26.4 release version on the Release channel.
- **Local safety checks**: an old 1.21.1 local Sodium copy and old format-34 resource packs (ZIP and directory) were withheld from enabled state; a local Lithium 26.4 copy missing the `java` constraint was saved as `.disabled`; a metadata-less local jar was saved as `.disabled`; a local 26.4 shader remained for manual selection with `iris.properties` selections cleared; a local mod with all three constraints and a local format-104 resource pack were enabled and reported as installed.
- **Result checks**: installed files matched live Modrinth SHA-512 metadata; old 1.21.1 filenames stayed out of the 26.4 instance; `options.txt` kept only compatible enabled file packs; target configs, save files and `options.txt` were backed up; five projects were tracked in `state.json`; seven restart-required paths were recorded and acknowledged on next start; the follow-up 26.4 check reported all five migrated projects up to date.
- **26.4 in-version update**: Fabric API `0.169.3+26.4` → `0.169.4+26.4` was downloaded, hash-verified, backed up, atomically replaced on the tracked path, and acknowledged by a second check as up to date.
- **Client launch smoke test**: Minecraft 26.4 started with only AutoUpgrade installed, and the settings, data bundle and report screens rendered in both `zh_cn` and `en_us`.
- **Multi-loader, multi-version migration**: a real 1.21.11 Fabric mod set (10 installed mods, including a real 1.21.1 NeoForge FTB Ultimine jar) was exported with live Modrinth hash lookup and imported into six target contexts with zero failed entries: 1.20.1 Fabric (11 updated, 2 no compatible version, 1 local incompatible), 1.20.1 NeoForge (9 no compatible version, 1 local incompatible), 1.20.1 Forge (5 updated, 7 no compatible version, 1 local incompatible), 26.4 Fabric (8 updated, 3 no compatible version, 1 local incompatible), 26.4 NeoForge (5 updated, 5 no compatible version, 1 local incompatible) and 26.4 Forge (9 no compatible version, 1 local incompatible). Remote releases were selected for each target's Minecraft version and loader; the real 1.21.1 NeoForge FTB Ultimine jar was rejected as `local.reason.mc_constraint` and saved as `.disabled` in 26.4 NeoForge and as a loader mismatch on Fabric/Forge targets.
- **Multi-loader launch check**: the NeoForge 26.4 development client started with only AutoUpgrade installed, loaded the mod and recorded the startup update check in `autoupgrade/state.json` with `config/autoupgrade.json` in place.
- **Multi-source live verification**: ten real Minecraft 26.4 Fabric mod jars (Fabric API, Sodium, Lithium, Mod Menu, Clumps, Controlling, Searchables, MaLiLib, MiniHUD, Iris) were exported with the live source clients: 7 entries were recorded from Modrinth, 1 entry (Lithium) was recorded from GitHub Releases (`CaffeineMC/lithium-fabric`, asset `lithium-fabric-0.27.0+mc26.4.jar` with SHA-256 digest), and 2 locally modified jars were stored as local blobs; with no CurseForge API key the report recorded the CurseForge key note and used the other sources. Importing that bundle into a fresh 26.4 Fabric instance updated 6 Modrinth entries, installed Lithium from its GitHub release (`lithium-fabric-0.27.0+mc26.4.jar`), filtered platform-provided `mixinextras` and jar-in-jar modules when resolving GitHub jar dependencies, selected the loader-specific `lithium-fabric` asset instead of the `-api` jar, restored 1 local compatible file, skipped Mod Menu (no Release-channel 26.4 version), and reported 0 failures. A subsequent live update check returned 7 up-to-date entries including the GitHub-tracked Lithium entry with 0 failures.
- **Dependency policy tests**: automated tests cover new-dependency reporting, import/update blocking when `autoInstallRequiredDependencies` is disabled, acceptance of already-tracked dependencies, and CurseForge required-dependency installation.

## License

MIT © 2026 sinecraft-dev. See [LICENSE](LICENSE).

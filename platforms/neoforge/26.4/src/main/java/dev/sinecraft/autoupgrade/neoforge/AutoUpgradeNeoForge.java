package dev.sinecraft.autoupgrade.neoforge;

import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

@Mod(value = AutoUpgradeNeoForge.MOD_ID)
public final class AutoUpgradeNeoForge {
	public static final String MOD_ID = AutoUpgradeConstants.MOD_ID;
	public static final String LOADER_NAME = AutoUpgradeConstants.LOADER_NEOFORGE;
	public static final String FALLBACK_LOADER_VERSION = "26.4.0.31-beta";

	public AutoUpgradeNeoForge(ModContainer container) {
		if (FMLEnvironment.getDist() == Dist.CLIENT) {
			AutoUpgradeNeoForgeClient.register(container);
		}
	}

	public static String resolveLoaderVersion() {
		String resolved = FALLBACK_LOADER_VERSION;
		try {
			resolved = net.neoforged.fml.ModList.get().getMods().stream()
				.filter(info -> LOADER_NAME.equals(info.getModId()))
				.map(info -> info.getVersion() == null ? null : info.getVersion().toString())
				.filter(version -> version != null && !version.isBlank())
				.findFirst()
				.orElse(FALLBACK_LOADER_VERSION);
		} catch (RuntimeException | LinkageError ignored) {
		}
		return resolved;
	}
}


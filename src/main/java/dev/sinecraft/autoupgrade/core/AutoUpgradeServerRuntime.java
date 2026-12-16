package dev.sinecraft.autoupgrade.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Dedicated-server entry point used by every loader module: publishes the instance's
 * pack into the AutoModpack-format host directory and serves it over HTTP.
 */
public final class AutoUpgradeServerRuntime {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static AutoModpackHttpHost host;
	private static AutoModpackPackPublisher.PublishResult lastPublish;

	private AutoUpgradeServerRuntime() {
	}

	public static synchronized void start(GameContext context) {
		if (host != null) {
			return;
		}
		Path configFile = context.gameDir().resolve("config").resolve(AutoUpgradeConstants.MOD_ID + "-server.json");
		AutoUpgradeServerConfig config = AutoUpgradeServerConfig.load(configFile, java.time.Instant.now());
		if (!config.enabled) {
			LOGGER.log(Level.INFO, "AutoUpgrade server sync is disabled in {0}", configFile);
			return;
		}
		Path hostDir = AutoModpackPackPublisher.hostDir(context);
		if (config.publishOnStart) {
			try {
				lastPublish = new AutoModpackPackPublisher(context, Clock.systemUTC()).publish(config);
				if (lastPublish.changed()) {
					LOGGER.log(Level.INFO, "AutoUpgrade published server pack {0}: +{1} ~{2} -{3}",
						new Object[]{hostDir, lastPublish.added(), lastPublish.changedFiles(), lastPublish.removed()});
				} else {
					LOGGER.log(Level.INFO, "AutoUpgrade server pack is unchanged in {0}", hostDir);
				}
			} catch (AutoUpgradeException e) {
				LOGGER.log(Level.SEVERE, "AutoUpgrade could not publish server pack: {0}", e.reasonKey() + " " + (e.detail() == null ? "" : e.detail()));
			}
		}
		if (!Files.isRegularFile(hostDir.resolve("head"))) {
			LOGGER.log(Level.WARNING, "AutoUpgrade server sync did not start: no published pack in {0}", hostDir);
			return;
		}
		String secret = System.getenv(AutoUpgradeServerConfig.SECRET_ENV);
		AutoModpackHttpHost started = new AutoModpackHttpHost(hostDir, config.bindAddress, config.port, secret == null ? "" : secret);
		try {
			started.start();
			host = started;
			LOGGER.log(Level.INFO, "AutoUpgrade server sync listening on {0} (AutoModpack HTTP contract: /head, /journal, /objects/<sha1>)", started.baseUrl());
		} catch (AutoUpgradeException e) {
			LOGGER.log(Level.SEVERE, "AutoUpgrade server sync failed to bind {0}:{1} ({2})", new Object[]{config.bindAddress, config.port, e.detail()});
		}
	}

	public static synchronized void stop() {
		if (host != null) {
			host.stop();
			host = null;
		}
	}

	public static synchronized String baseUrl() {
		return host == null ? "" : host.baseUrl();
	}

	public static synchronized AutoModpackPackPublisher.PublishResult lastPublish() {
		return lastPublish;
	}
}

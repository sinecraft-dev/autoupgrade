package dev.sinecraft.autoupgrade.client;

import dev.sinecraft.autoupgrade.client.ui.ConfigScreen;
import dev.sinecraft.autoupgrade.client.ui.MessageScreen;
import dev.sinecraft.autoupgrade.client.ui.ReportScreen;
import dev.sinecraft.autoupgrade.client.ui.UiText;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConfig;
import dev.sinecraft.autoupgrade.core.AutoUpgradeEngine;
import dev.sinecraft.autoupgrade.core.AutoUpgradeException;
import dev.sinecraft.autoupgrade.core.AutoModpackSyncClient;
import dev.sinecraft.autoupgrade.core.BundleExporter;
import dev.sinecraft.autoupgrade.core.ConfigStore;
import dev.sinecraft.autoupgrade.core.GameContext;
import dev.sinecraft.autoupgrade.core.OperationReport;
import dev.sinecraft.autoupgrade.core.RemoteSources;
import dev.sinecraft.autoupgrade.core.ProcessRestart;
import dev.sinecraft.autoupgrade.core.StateData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class ClientRuntime {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "autoupgrade-worker");
		thread.setDaemon(true);
		return thread;
	});
	private static final AtomicBoolean BUSY = new AtomicBoolean(false);
	private static final ConcurrentLinkedQueue<Runnable> UI_QUEUE = new ConcurrentLinkedQueue<>();

	private static volatile GameContext context;
	private static volatile AutoUpgradeEngine engine;
	private static volatile AutoUpgradeConfig config;
	private static volatile StateData state = new StateData();
	private static volatile Component statusMessage = Component.translatable("autoupgrade.status.idle");
	private static volatile long revision;
	private static boolean initialized;
	private static boolean startupCheckDone;
	private static boolean startupSyncDone;
	private static boolean restartInProgress;
	private static boolean restartChildStarted;
	private static int restartWaitTicks;
	private static int restartChildTicks;

	private ClientRuntime() {
	}

	@FunctionalInterface
	private interface WorkerJob {
		void run() throws Exception;
	}

	@FunctionalInterface
	private interface FailureUi {
		void accept(AutoUpgradeException error);
	}

	public static void initialize(Minecraft minecraft, String loaderName, String loaderVersion) {
		if (initialized) {
			return;
		}
		context = GameContext.forCurrentInstance(minecraft.gameDirectory.toPath(), loaderName, loaderVersion);
		config = ConfigStore.load(context.configFile(), Instant.now());
		engine = new AutoUpgradeEngine(context, RemoteSources.fromEnvironment(context), Clock.systemUTC());
		engine.acknowledgeStartup();
		state = engine.loadState();
		statusMessage = Component.translatable("autoupgrade.status.idle");
		initialized = true;
		revision++;
	}

	public static void tick(Minecraft minecraft) {
		if (!initialized) {
			return;
		}
		drainUiQueue();
		if (!startupCheckDone) {
			startupCheckDone = true;
			if (config.autoCheckOnStartup) {
				startCheck(minecraft, true, false, false, null);
			}
		}
		if (!startupSyncDone) {
			startupSyncDone = true;
			if (config.serverSyncAutoCheckOnStartup && config.serverSyncUrl != null && !config.serverSyncUrl.isBlank()) {
				startServerSyncCheck(minecraft, null);
			}
		}
		tickRestart(minecraft);
	}

	private static void drainUiQueue() {
		Runnable task;
		int processed = 0;
		while (processed < 64 && (task = UI_QUEUE.poll()) != null) {
			processed++;
			try {
				task.run();
			} catch (RuntimeException e) {
				LOGGER.log(Level.WARNING, "AutoUpgrade UI callback failed ({0})", e.getClass().getSimpleName());
			}
		}
	}

	private static void ui(Runnable task) {
		UI_QUEUE.add(task);
	}

	public static GameContext context() {
		return context;
	}

	public static AutoUpgradeConfig config() {
		return config;
	}

	public static void saveConfig() {
		if (context != null && config != null) {
			ConfigStore.save(context.configFile(), config);
			revision++;
		}
	}

	public static StateData state() {
		return state;
	}

	public static Component statusMessage() {
		return statusMessage;
	}

	public static boolean isBusy() {
		return BUSY.get();
	}

	public static boolean isRestartInProgress() {
		return restartInProgress;
	}

	public static long revision() {
		return revision;
	}

	public static void openConfig(Minecraft minecraft, Screen parent) {
		minecraft.gui.setScreen(new ConfigScreen(parent));
	}

	public static void openRestartConfirm(Minecraft minecraft, Screen returnScreen) {
		if (restartInProgress) {
			return;
		}
		saveConfig();
		Component pending = UiText.pendingNames(state.pendingRestart, 5);
		Component message = Component.translatable("autoupgrade.restart.confirm_message", pending);
		minecraft.gui.setScreen(new ConfirmScreen(
			confirmed -> {
				if (confirmed) {
					requestRestart(minecraft);
				} else {
					minecraft.gui.setScreen(returnScreen);
				}
			},
			Component.translatable("autoupgrade.restart.title"),
			message,
			Component.translatable("autoupgrade.button.restart_now"),
			Component.translatable("autoupgrade.button.cancel")
		));
	}

	public static void requestRestart(Minecraft minecraft) {
		if (restartInProgress) {
			return;
		}
		saveConfig();
		restartInProgress = true;
		restartChildStarted = false;
		restartWaitTicks = 0;
		restartChildTicks = 0;
		statusMessage = Component.translatable("autoupgrade.status.restarting");
		revision++;
		if (minecraft.level != null || minecraft.player != null) {
			minecraft.disconnectWithSavingScreen();
		} else {
			minecraft.gui.setScreen(null);
		}
	}

	private static void tickRestart(Minecraft minecraft) {
		if (!restartInProgress) {
			return;
		}
		Screen screen = minecraft.gui.screen();
		boolean safe = minecraft.level == null && minecraft.player == null && minecraft.gui.overlay() == null
			&& (screen == null || screen instanceof TitleScreen);
		if (!safe) {
			restartWaitTicks++;
			if (restartWaitTicks > 20 * 180) {
				failRestart(minecraft, "autoupgrade.restart.error.save_timeout", minecraft.level == null);
			}
			return;
		}
		if (!restartChildStarted) {
			try {
				ProcessRestart.launchCurrentProcessCopy();
				restartChildStarted = true;
				restartChildTicks = 0;
				statusMessage = Component.translatable("autoupgrade.status.restarting_new_process");
				revision++;
			} catch (IOException | RuntimeException e) {
				failRestart(minecraft, "autoupgrade.restart.error.launch_failed", true);
				return;
			}
		}
		restartChildTicks++;
		if (restartChildTicks >= 30) {
			restartInProgress = false;
			minecraft.stop();
		}
	}

	private static void failRestart(Minecraft minecraft, String reasonKey, boolean showScreen) {
		restartInProgress = false;
		restartChildStarted = false;
		restartWaitTicks = 0;
		restartChildTicks = 0;
		statusMessage = Component.translatable("autoupgrade.status.restart_failed");
		revision++;
		Component message = Component.translatable("autoupgrade.restart.failed_message", Component.translatable(reasonKey));
		notify(minecraft, Component.translatable("autoupgrade.restart.failed_title"), message);
		if (showScreen && minecraft.level == null && minecraft.player == null) {
			Screen screen = minecraft.gui.screen();
			if (screen == null || screen instanceof TitleScreen) {
				minecraft.gui.setScreen(new MessageScreen(new TitleScreen(), Component.translatable("autoupgrade.restart.failed_title"), message));
			}
		}
	}

	public static void startCheck(Minecraft minecraft, boolean startup, boolean forceDownload, boolean openReport, Screen returnScreen) {
		if (!initialized) {
			return;
		}
		AutoUpgradeConfig snapshot = config.copy();
		String startKey = forceDownload ? "autoupgrade.status.updating" : "autoupgrade.status.checking";
		boolean submitted = submit(startKey, () -> {
			OperationReport report = engine.checkForUpdates(snapshot, startup, forceDownload);
			StateData fresh = engine.loadState();
			ui(() -> completeCheck(minecraft, report, fresh, startup, openReport, returnScreen));
		}, error -> {
			notify(minecraft, Component.translatable("autoupgrade.toast.check_failed.title"), localizedError(error));
			if (openReport) {
				OperationReport last = state.lastReport;
				if (last != null) {
					minecraft.gui.setScreen(new ReportScreen(returnScreen, last));
				} else {
					minecraft.gui.setScreen(new MessageScreen(new ConfigScreen(returnScreen), Component.translatable("autoupgrade.error.check_title"), localizedError(error)));
				}
			}
		});
		if (!submitted && !startup) {
			statusMessage = Component.translatable("autoupgrade.status.busy");
			revision++;
		}
	}

	private static void completeCheck(Minecraft minecraft, OperationReport report, StateData fresh, boolean startup, boolean openReport, Screen returnScreen) {
		state = fresh;
		BUSY.set(false);
		statusMessage = Component.translatable("autoupgrade.status.check_done");
		revision++;
		if (!report.updated.isEmpty()) {
			notify(minecraft, Component.translatable("autoupgrade.toast.updates_downloaded.title"), restartMessage(report, fresh));
		} else if (report.dependencySkipped != null && !report.dependencySkipped.isEmpty()) {
			notify(minecraft, Component.translatable("autoupgrade.toast.dependencies_skipped.title"),
				Component.translatable("autoupgrade.toast.dependencies_skipped.message", report.dependencySkipped.size(), UiText.reportItemNames(report.dependencySkipped, 3)));
		} else if (!report.available.isEmpty()) {
			notify(minecraft, Component.translatable("autoupgrade.toast.updates_available.title"),
				Component.translatable("autoupgrade.toast.updates_available.message", report.available.size()));
		} else if (!report.failed.isEmpty()) {
			notify(minecraft, Component.translatable("autoupgrade.toast.check_failed.title"),
				Component.translatable("autoupgrade.toast.check_failed.message", report.failed.size()));
		} else if (!startup) {
			notify(minecraft, Component.translatable("autoupgrade.toast.no_updates.title"),
				Component.translatable("autoupgrade.toast.no_updates.message", report.noCompatible.size()));
		} else {
			statusMessage = Component.translatable("autoupgrade.status.idle");
		}
		if (openReport) {
			minecraft.gui.setScreen(new ReportScreen(returnScreen, report));
		}
	}

	public static void startExport(Minecraft minecraft) {
		if (!initialized) {
			return;
		}
		AutoUpgradeConfig snapshot = config.copy();
		submit("autoupgrade.status.exporting", () -> {
			BundleExporter.ExportOutcome outcome = engine.exportBundle(snapshot);
			StateData fresh = engine.loadState();
			ui(() -> {
				state = fresh;
				BUSY.set(false);
				statusMessage = Component.translatable("autoupgrade.status.export_done");
				revision++;
				notify(minecraft, Component.translatable("autoupgrade.toast.export_done.title"),
					Component.translatable("autoupgrade.toast.export_done.message", outcome.bundlePath().getFileName().toString()));
			});
		}, error -> {
			notify(minecraft, Component.translatable("autoupgrade.toast.export_failed.title"), localizedError(error));
			statusMessage = Component.translatable("autoupgrade.status.export_failed");
			revision++;
		});
	}

	public static void startImport(Minecraft minecraft, Path bundlePath, Screen returnAfterReport) {
		if (!initialized) {
			return;
		}
		AutoUpgradeConfig snapshot = config.copy();
		submit("autoupgrade.status.importing", () -> {
			OperationReport report = engine.importBundle(bundlePath, snapshot);
			StateData fresh = engine.loadState();
			ui(() -> {
				state = fresh;
				BUSY.set(false);
				statusMessage = Component.translatable("autoupgrade.status.import_done");
				revision++;
				if (!fresh.pendingRestart.isEmpty()) {
					notify(minecraft, Component.translatable("autoupgrade.toast.import_done.title"), restartMessage(report, fresh));
				} else if (report.dependencySkipped != null && !report.dependencySkipped.isEmpty()) {
					notify(minecraft, Component.translatable("autoupgrade.toast.dependencies_skipped.title"),
						Component.translatable("autoupgrade.toast.dependencies_skipped.message", report.dependencySkipped.size(), UiText.reportItemNames(report.dependencySkipped, 3)));
				} else {
					notify(minecraft, Component.translatable("autoupgrade.toast.import_done.title"),
						Component.translatable("autoupgrade.toast.import_done.message", report.updated.size() + report.installed.size(), report.noCompatible.size() + report.localIncompatible.size()));
				}
				minecraft.gui.setScreen(new ReportScreen(returnAfterReport, report));
			});
		}, error -> {
			Component message = localizedError(error);
			notify(minecraft, Component.translatable("autoupgrade.toast.import_failed.title"), message);
			statusMessage = Component.translatable("autoupgrade.status.import_failed");
			revision++;
			minecraft.gui.setScreen(new MessageScreen(new ConfigScreen(null), Component.translatable("autoupgrade.error.import_title"), message));
		});
	}

	public static void startServerSyncCheck(Minecraft minecraft, Screen returnScreen) {
		if (!initialized) {
			return;
		}
		AutoUpgradeConfig snapshot = config.copy();
		if (snapshot.serverSyncUrl == null || snapshot.serverSyncUrl.isBlank()) {
			notify(minecraft, Component.translatable("autoupgrade.toast.server_sync_failed.title"), Component.translatable("server-sync.error.no_url"));
			return;
		}
		boolean submitted = submit("autoupgrade.status.server_sync_checking", () -> {
			AutoModpackSyncClient.SyncOffer offer = engine.checkServerSync(snapshot);
			ui(() -> completeServerSyncOffer(minecraft, offer, snapshot, returnScreen));
		}, error -> {
			notify(minecraft, Component.translatable("autoupgrade.toast.server_sync_failed.title"), localizedError(error));
			statusMessage = Component.translatable("autoupgrade.status.server_sync_failed");
			revision++;
		});
		if (!submitted) {
			statusMessage = Component.translatable("autoupgrade.status.busy");
			revision++;
		}
	}

	private static void completeServerSyncOffer(Minecraft minecraft, AutoModpackSyncClient.SyncOffer offer, AutoUpgradeConfig snapshot, Screen returnScreen) {
		BUSY.set(false);
		revision++;
		String packName = offer.modpackName == null || offer.modpackName.isBlank() ? offer.baseUrl : offer.modpackName;
		if (!offer.hasChanges()) {
			statusMessage = Component.translatable("autoupgrade.status.server_sync_up_to_date");
			revision++;
			notify(minecraft, Component.translatable("autoupgrade.toast.server_sync_ok.title"),
				Component.translatable("autoupgrade.toast.server_sync_ok.message", packName, offer.upToDate));
			return;
		}
		if (snapshot.serverSyncAutoInstall) {
			startServerSyncApply(minecraft, offer, snapshot, returnScreen);
			return;
		}
		statusMessage = Component.translatable("autoupgrade.status.server_sync_waiting");
		revision++;
		Component message = Component.translatable("autoupgrade.server_sync.confirm_message", packName, offer.toInstall, offer.toUpdate, offer.toRemove);
		minecraft.gui.setScreen(new ConfirmScreen(
			confirmed -> {
				if (confirmed) {
					startServerSyncApply(minecraft, offer, snapshot, returnScreen);
				} else {
					statusMessage = Component.translatable("autoupgrade.status.idle");
					revision++;
					minecraft.gui.setScreen(returnScreen);
				}
			},
			Component.translatable("autoupgrade.server_sync.confirm_title"),
			message,
			Component.translatable("autoupgrade.server_sync.confirm_yes"),
			Component.translatable("autoupgrade.button.cancel")
		));
	}

	public static void startServerSyncApply(Minecraft minecraft, AutoModpackSyncClient.SyncOffer offer, AutoUpgradeConfig snapshot, Screen returnScreen) {
		if (!initialized) {
			return;
		}
		boolean submitted = submit("autoupgrade.status.server_syncing", () -> {
			OperationReport report = engine.applyServerSync(offer, snapshot);
			StateData fresh = engine.loadState();
			ui(() -> {
				state = fresh;
				BUSY.set(false);
				statusMessage = report.failed.isEmpty()
					? Component.translatable("autoupgrade.status.server_sync_done")
					: Component.translatable("autoupgrade.status.server_sync_partial");
				revision++;
				notify(minecraft, Component.translatable("autoupgrade.toast.server_sync_done.title"),
					Component.translatable("autoupgrade.toast.server_sync_done.message", report.installed.size() + report.updated.size(), report.failed.size()));
				if (!fresh.pendingRestart.isEmpty()) {
					notify(minecraft, Component.translatable("autoupgrade.toast.restart_required.title"), restartMessage(report, fresh));
				}
				minecraft.gui.setScreen(new ReportScreen(returnScreen, report));
			});
		}, error -> {
			notify(minecraft, Component.translatable("autoupgrade.toast.server_sync_failed.title"), localizedError(error));
			statusMessage = Component.translatable("autoupgrade.status.server_sync_failed");
			revision++;
		});
		if (!submitted) {
			statusMessage = Component.translatable("autoupgrade.status.busy");
			revision++;
		}
	}

	private static boolean submit(String startKey, WorkerJob job, FailureUi failureUi) {
		if (!BUSY.compareAndSet(false, true)) {
			return false;
		}
		statusMessage = Component.translatable(startKey);
		revision++;
		WORKER.execute(() -> {
			try {
				job.run();
			} catch (AutoUpgradeException e) {
				StateData fresh = loadFreshState();
				ui(() -> {
					state = fresh;
					BUSY.set(false);
					statusMessage = Component.translatable("autoupgrade.status.failed");
					revision++;
					failureUi.accept(e);
				});
			} catch (Throwable error) {
				LOGGER.log(Level.WARNING, "AutoUpgrade background operation failed ({0})", error.getClass().getSimpleName());
				StateData fresh = loadFreshState();
				ui(() -> {
					state = fresh;
					BUSY.set(false);
					statusMessage = Component.translatable("autoupgrade.status.failed");
					revision++;
					failureUi.accept(new AutoUpgradeException("autoupgrade.error.unexpected", error.getClass().getSimpleName()));
				});
			}
		});
		return true;
	}

	private static StateData loadFreshState() {
		try {
			return engine.loadState();
		} catch (RuntimeException e) {
			return state;
		}
	}

	private static Component localizedError(AutoUpgradeException error) {
		if (error.detail() != null && !error.detail().isBlank()) {
			String detail = error.detail().replaceAll("[\\r\\n]+", " ").trim();
			if (detail.length() > 200) {
				detail = detail.substring(0, 200) + "...";
			}
			return Component.translatable(error.reasonKey(), detail);
		}
		return Component.translatable(error.reasonKey());
	}

	private static Component restartMessage(OperationReport report, StateData fresh) {
		var message = Component.translatable("autoupgrade.toast.restart_required", UiText.pendingNames(fresh.pendingRestart, 3));
		if (report.newDependencies != null && !report.newDependencies.isEmpty()) {
			message.append(" ").append(Component.translatable("autoupgrade.toast.new_dependencies", UiText.reportItemNames(report.newDependencies, 3)));
		}
		if (report.dependencySkipped != null && !report.dependencySkipped.isEmpty()) {
			message.append(" ").append(Component.translatable("autoupgrade.toast.dependencies_skipped_short", report.dependencySkipped.size()));
		}
		return message;
	}

	private static void notify(Minecraft minecraft, Component title, Component message) {
		try {
			SystemToast.add(minecraft.gui.toastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, message);
		} catch (RuntimeException e) {
			LOGGER.log(Level.FINE, "AutoUpgrade toast failed ({0})", e.getClass().getSimpleName());
		}
		if (minecraft.level != null && minecraft.player != null) {
			try {
				minecraft.gui.hud.getChat().addClientSystemMessage(Component.empty().append(title).append(" ").append(message));
			} catch (RuntimeException e) {
				LOGGER.log(Level.FINE, "AutoUpgrade chat notification failed ({0})", e.getClass().getSimpleName());
			}
		}
	}
}

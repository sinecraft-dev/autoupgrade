package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class StateStore {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final long MAX_STATE_BYTES = 32L * 1024 * 1024;

	private StateStore() {
	}

	public static StateData load(GameContext context, Instant now) {
		Path file = context.stateFile();
		if (!Files.exists(file)) {
			return new StateData();
		}
		try {
			StateData state = JsonSupport.read(file, StateData.class, MAX_STATE_BYTES);
			state.normalize();
			return state;
		} catch (IOException | RuntimeException e) {
			LOGGER.log(Level.WARNING, "Could not read AutoUpgrade state; starting with empty tracking ({0})", e.getClass().getSimpleName());
			try {
				Path corrupt = file.resolveSibling("state.corrupt-" + IoUtils.fileTimestamp(now) + ".json");
				Files.copy(file, corrupt);
			} catch (IOException ignored) {
			}
			return new StateData();
		}
	}

	public static void save(GameContext context, StateData state) throws IOException {
		state.normalize();
		IoUtils.atomicWriteString(context.stateFile(), JsonSupport.GSON.toJson(state));
		IoUtils.atomicWriteString(context.lastReportFile(), JsonSupport.GSON.toJson(state.lastReport));
	}
}

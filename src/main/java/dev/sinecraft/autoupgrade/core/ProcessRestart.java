package dev.sinecraft.autoupgrade.core;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class ProcessRestart {
	private ProcessRestart() {
	}

	public static List<String> buildCommand(ProcessHandle.Info info) throws IOException {
		if (info == null) {
			throw new IOException("process information unavailable");
		}
		Optional<String> command = info.command();
		Optional<String[]> arguments = info.arguments();
		if (command.isEmpty() || command.get().isBlank()) {
			throw new IOException("process command unavailable");
		}
		if (arguments.isEmpty() || arguments.get().length == 0) {
			throw new IOException("process arguments unavailable");
		}
		List<String> result = new ArrayList<>(1 + arguments.get().length);
		result.add(command.get());
		for (String argument : arguments.get()) {
			if (argument != null) {
				result.add(argument);
			}
		}
		if (result.size() <= 1) {
			throw new IOException("process arguments unavailable");
		}
		return result;
	}

	public static Process launchCurrentProcessCopy() throws IOException {
		List<String> command = buildCommand(ProcessHandle.current().info());
		ProcessBuilder builder = new ProcessBuilder(command);
		String workingDir = System.getProperty("user.dir");
		if (workingDir != null && !workingDir.isBlank()) {
			builder.directory(new File(workingDir));
		}
		builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
		builder.redirectError(ProcessBuilder.Redirect.DISCARD);
		return builder.start();
	}
}

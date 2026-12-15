package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProcessRestartTest {
	private record StubInfo(Optional<String> command, Optional<String[]> arguments) implements ProcessHandle.Info {
		@Override
		public Optional<Instant> startInstant() {
			return Optional.empty();
		}

		@Override
		public Optional<Duration> totalCpuDuration() {
			return Optional.empty();
		}

		@Override
		public Optional<String> user() {
			return Optional.empty();
		}

		@Override
		public Optional<String> commandLine() {
			return Optional.empty();
		}
	}

	@Test
	void buildsLaunchCommandFromCurrentProcessInfo() throws Exception {
		StubInfo info = new StubInfo(Optional.of("C:/Java/bin/javaw.exe"), Optional.of(new String[]{"-Xmx4G", "-cp", "a b;c", "net.minecraft.client.main.Main", "--version", "26.4"}));
		List<String> command = ProcessRestart.buildCommand(info);
		assertEquals(7, command.size());
		assertEquals("C:/Java/bin/javaw.exe", command.get(0));
		assertEquals("a b;c", command.get(3));
		assertEquals("26.4", command.get(6));
	}

	@Test
	void missingCommandOrArgumentsFailsWithoutEchoingValues() {
		StubInfo noCommand = new StubInfo(Optional.empty(), Optional.of(new String[]{"--accessToken", "secret-value"}));
		IOException error = assertThrows(IOException.class, () -> ProcessRestart.buildCommand(noCommand));
		assertEquals("process command unavailable", error.getMessage());

		StubInfo noArgs = new StubInfo(Optional.of("javaw.exe"), Optional.empty());
		assertEquals("process arguments unavailable", assertThrows(IOException.class, () -> ProcessRestart.buildCommand(noArgs)).getMessage());

		StubInfo emptyArgs = new StubInfo(Optional.of("javaw.exe"), Optional.of(new String[0]));
		assertEquals("process arguments unavailable", assertThrows(IOException.class, () -> ProcessRestart.buildCommand(emptyArgs)).getMessage());
	}
}

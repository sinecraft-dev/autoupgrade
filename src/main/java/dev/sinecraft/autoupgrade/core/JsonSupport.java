package dev.sinecraft.autoupgrade.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class JsonSupport {
	public static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	public static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

	private JsonSupport() {
	}

	public static <T> T read(Path file, Class<T> type, long maxBytes) throws IOException {
		long size = Files.size(file);
		if (size > maxBytes) {
			throw new IOException("JSON file exceeds size limit: " + file.getFileName());
		}
		try {
			String content = Files.readString(file, StandardCharsets.UTF_8);
			T value = GSON.fromJson(content, type);
			if (value == null) {
				throw new JsonParseException("JSON document is null");
			}
			return value;
		} catch (JsonParseException e) {
			throw new IOException("Invalid JSON: " + e.getMessage(), e);
		}
	}

	public static JsonElement parseObject(String content) throws JsonParseException {
		JsonElement element = JsonParser.parseString(content);
		if (element == null || !element.isJsonObject()) {
			throw new JsonParseException("Expected a JSON object");
		}
		return element;
	}
}

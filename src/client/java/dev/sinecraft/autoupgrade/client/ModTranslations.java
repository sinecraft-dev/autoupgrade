package dev.sinecraft.autoupgrade.client;

import com.google.gson.reflect.TypeToken;
import dev.sinecraft.autoupgrade.core.JsonSupport;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class ModTranslations {
	private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {
	}.getType();
	private static final Map<String, Map<String, String>> CACHE = new ConcurrentHashMap<>();

	private ModTranslations() {
	}

	public static Map<String, String> load(String languageCode) {
		String normalized = languageCode == null ? "en_us" : languageCode.toLowerCase(java.util.Locale.ROOT);
		String selected = switch (normalized) {
			case "zh_cn" -> "zh_cn";
			default -> "en_us";
		};
		return CACHE.computeIfAbsent(selected, ModTranslations::readResource);
	}

	private static Map<String, String> readResource(String code) {
		String path = "/assets/autoupgrade/lang/" + code + ".json";
		try (InputStream stream = ModTranslations.class.getResourceAsStream(path)) {
			if (stream == null) {
				return Map.of();
			}
			try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
				Map<String, String> parsed = JsonSupport.GSON.fromJson(reader, MAP_TYPE);
				return parsed == null ? Map.of() : Map.copyOf(new HashMap<>(parsed));
			}
		} catch (IOException | RuntimeException e) {
			return Map.of();
		}
	}
}

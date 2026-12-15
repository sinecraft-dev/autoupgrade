package dev.sinecraft.autoupgrade.client;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.util.Map;

final class AutoUpgradeLanguage extends Language {
	private final Language delegate;
	private final Map<String, String> translations;

	AutoUpgradeLanguage(Language delegate, Map<String, String> translations) {
		this.delegate = delegate;
		this.translations = translations;
	}

	Language delegate() {
		return delegate;
	}

	@Override
	public String getOrDefault(String key) {
		String value = translations.get(key);
		return value != null ? value : delegate.getOrDefault(key);
	}

	@Override
	public String getOrDefault(String key, String defaultValue) {
		String value = translations.get(key);
		return value != null ? value : delegate.getOrDefault(key, defaultValue);
	}

	@Override
	public boolean has(String key) {
		return translations.containsKey(key) || delegate.has(key);
	}

	@Override
	public boolean isDefaultRightToLeft() {
		return delegate.isDefaultRightToLeft();
	}

	@Override
	public FormattedCharSequence getVisualOrder(FormattedText text) {
		return delegate.getVisualOrder(text);
	}
}

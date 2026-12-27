package me.aap.fermata.ui.voice;

import androidx.annotation.Nullable;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Small deterministic grammar for common car commands. It deliberately does not use an LLM
 * and returns null when the utterance is ambiguous or outside the supported grammar.
 */
public final class VoiceIntentParser {
	private static final Map<String, String> ADDON_ALIASES = new LinkedHashMap<>();

	static {
		alias("youtube", "youtube", "you tube", "yt", "youtube’da", "youtube\'da", "youtube'u", "youtube’u");
		alias("tv", "tv", "television", "tivi", "televizyonu", "tv'yi", "tv’yi", "truyền hình", "truyen hinh",
				"xtream", "xtreme", "iptv", "televizyon");
		alias("radio", "radio", "đài", "dai", "radyo", "radyoyu");
		alias("stremio", "stremio");
		alias("podcast", "podcast", "podcasts");
		alias("audiobook", "audiobook", "audiobooks", "sách nói", "sach noi", "sesli kitap");
		alias("web", "web", "browser", "trình duyệt", "trinh duyet", "tarayıcı", "tarayici");
		alias("chatgpt", "chatgpt", "chat gpt", "gpt", "assistant", "trợ lý", "tro ly");
	}

	private VoiceIntentParser() {
	}

	private static void alias(String canonical, String... values) {
		for (String value : values) ADDON_ALIASES.put(value, canonical);
	}

	@Nullable
	public static VoiceIntent parse(@Nullable String phrase, @Nullable Locale locale) {
		String text = normalize((phrase != null && locale != null && "tr".equals(locale.getLanguage())) ?
				phrase.toLowerCase(locale) : phrase);
		if (text.isEmpty()) return null;
		if (locale != null && "tr".equals(locale.getLanguage())) text = politeTurkish(text);

		if (isAny(text, "sesi aç", "sesi yükselt", "sesi artır", "sesi arttır", "daha yüksek"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.VOLUME_UP);
		if (isAny(text, "sesi kıs", "sesi azalt", "sesi alçalt", "daha kısık"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.VOLUME_DOWN);
		if (isAny(text, "yansıtmayı başlat", "yansıtmayı aç", "ekranı yansıt", "telefonu yansıt"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.MIRROR_START);
		if (isAny(text, "yansıtmayı bitir", "yansıtmayı durdur", "yansıtmayı kapat"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.MIRROR_STOP);

		if (isAny(text, "play", "phát", "phat", "resume", "tiếp tục", "tiep tuc", "oynat", "başlat", "devam et"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.PLAY);
		if (isAny(text, "pause", "tạm dừng", "tam dung", "duraklat"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.PAUSE);
		if (isAny(text, "stop", "dừng", "dung", "dur", "durdur", "müziği durdur", "radyoyu kapat", "sus"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.STOP);
		if (isAny(text, "next", "next track", "next item", "bài tiếp theo", "bai tiep theo",
				"kênh tiếp theo", "kenh tiep theo", "tập tiếp theo", "tap tiep theo", "sonraki", "sonraki kanal", "sonraki bölüm", "sonraki parça", "sıradaki", "bir sonraki", "sonrakine geç", "kanalı değiştir"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.NEXT);
		if (isAny(text, "previous", "previous track", "previous item", "bài trước",
				"bai truoc", "kênh trước", "kenh truoc", "tập trước", "tap truoc", "önceki", "önceki kanal", "önceki bölüm", "önceki parça", "bir önceki", "öncekine dön"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.PREVIOUS);
		if (isAny(text, "go back", "quay lại", "quay lai", "geri", "geri dön", "geri git"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.BACK);
		if (isAny(text, "what is playing", "now playing", "đang phát gì", "dang phat gi", "ne çalıyor", "şu an oynatılan"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.OPEN_CURRENT);
		if (isAny(text, "play favorites", "play my favorites", "phát mục yêu thích",
				"phat muc yeu thich", "favorileri oynat", "favorilerimi oynat", "oynat favoriler"))
			return VoiceIntent.playback(VoiceIntent.PlaybackAction.PLAY_FAVORITES);

		int selection = parseSelectionIndex(text);
		if (selection >= 0) return VoiceIntent.selection(selection);

		// Turkish commonly places the verb after the content: "YouTube aç", "TV TRT 1 oynat".
		// Keep an already explicit action prefix intact, including English queries ending in a Turkish verb.
		if (locale != null && "tr".equals(locale.getLanguage()) && parseSearchAction(text) == null && !text.startsWith("altyazı")) {
			for (String verb : new String[]{"aç", "oynat", "ara", "bul"}) {
				if (text.endsWith(" " + verb)) {
					text = verb + " " + text.substring(0, text.length() - verb.length()).trim();
					break;
				}
			}
		}
		VoiceIntent.SearchAction action = parseSearchAction(text);
		if (action == null) return null;
		String remainder = removeAction(text, action);
		if (remainder.isEmpty()) return null;

		String addon = null;
		for (Map.Entry<String, String> e : ADDON_ALIASES.entrySet()) {
			String alias = e.getKey();
			if (remainder.equals(alias) || remainder.startsWith(alias + " ")) {
				addon = e.getValue();
				remainder = remainder.substring(alias.length()).trim();
				break;
			}
		}

		if ((action == VoiceIntent.SearchAction.OPEN) && (addon != null) && remainder.isEmpty()) {
			return VoiceIntent.openAddon(addon);
		}
		remainder = removeContentQualifier(remainder);
		return remainder.isEmpty() ? null : VoiceIntent.search(action, addon, remainder);
	}

	/** Converts a MediaSession search query into the same deterministic in-app grammar. */
	@Nullable
	public static String mediaSearchCommand(@Nullable String query, @Nullable Locale locale) {
		if ((query == null) || query.isBlank()) return null;
		String command = query.trim();
		if (parse(command, locale) != null) return command;
		command = "play " + command;
		return (parse(command, locale) == null) ? null : command;
	}

	public static int parseSelectionIndex(@Nullable String phrase) {
		String text = normalize(phrase);
		if (text.isEmpty()) return -1;
		if (isAny(text, "1", "one", "first", "number one", "result one", "số một",
				"so mot", "kết quả một", "ket qua mot", "bir", "birinci", "birinci sonuç"))
			return 0;
		if (isAny(text, "2", "two", "second", "number two", "result two", "số hai",
				"so hai", "kết quả hai", "ket qua hai", "iki", "ikinci", "ikinci sonuç"))
			return 1;
		if (isAny(text, "3", "three", "third", "number three", "result three", "số ba",
				"so ba", "kết quả ba", "ket qua ba", "üç", "üçüncü", "üçüncü sonuç"))
			return 2;
		if (isAny(text, "4", "dört", "dördüncü")) return 3;
		if (isAny(text, "5", "beş", "beşinci")) return 4;
		if (isAny(text, "6", "altı", "altıncı")) return 5;
		if (isAny(text, "7", "yedi", "yedinci")) return 6;
		if (isAny(text, "8", "sekiz", "sekizinci")) return 7;
		if (isAny(text, "9", "dokuz", "dokuzuncu")) return 8;
		if (isAny(text, "10", "on", "onuncu")) return 9;
		return -1;
	}

	/** Drops "lütfen" and turns polite requests into the plain imperative. */
	private static String politeTurkish(String text) {
		return text.replaceAll("(^lütfen | lütfen$)", "")
				.replaceAll(" (açar mısın|açabilir misin)$", " aç")
				.replaceAll(" (kısar mısın|kısabilir misin)$", " kıs")
				.replaceAll(" (durdurur musun|durdurabilir misin)$", " durdur");
	}

	private static VoiceIntent.SearchAction parseSearchAction(String text) {
		if (startsWithAny(text, "play ", "phát ", "phat ", "oynat "))
			return VoiceIntent.SearchAction.PLAY;
		if (startsWithAny(text, "find ", "search ", "tìm ", "tim ", "tìm kiếm ", "tim kiem ", "ara ", "bul "))
			return VoiceIntent.SearchAction.FIND;
		if (startsWithAny(text, "open ", "mở ", "mo ", "aç "))
			return VoiceIntent.SearchAction.OPEN;
		return null;
	}

	private static String removeAction(String text, VoiceIntent.SearchAction action) {
		String[] prefixes = switch (action) {
			case PLAY -> new String[]{"play ", "phát ", "phat ", "oynat "};
			case FIND -> new String[]{"find ", "search ", "tìm kiếm ", "tim kiem ", "tìm ", "tim ", "ara ", "bul "};
			case OPEN -> new String[]{"open ", "mở ", "mo ", "aç "};
		};
		for (String prefix : prefixes) if (text.startsWith(prefix)) return text.substring(prefix.length()).trim();
		return text;
	}

	private static String removeContentQualifier(String text) {
		String[] qualifiers = {"video ", "channel ", "kênh ", "kenh ", "bài ", "bai ",
				"movie ", "film ", "phim ", "series ",
				"episode ", "tập ", "tap ", "book ", "sách ", "sach ", "kanal ", "bölüm ", "kitap "};
		for (String qualifier : qualifiers) if (text.startsWith(qualifier)) return text.substring(qualifier.length()).trim();
		return text;
	}

	private static boolean startsWithAny(String text, String... prefixes) {
		for (String prefix : prefixes) if (text.startsWith(prefix)) return true;
		return false;
	}

	private static boolean isAny(String text, String... values) {
		for (String value : values) if (text.equals(value)) return true;
		return false;
	}

	private static String normalize(String phrase) {
		if (phrase == null) return "";
		String text = Normalizer.normalize(phrase, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
		text = text.replaceAll("[,.!?;:]+", " ").replaceAll("\\s+", " ");
		return text;
	}
}

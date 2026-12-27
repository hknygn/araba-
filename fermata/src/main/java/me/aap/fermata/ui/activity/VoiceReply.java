package me.aap.fermata.ui.activity;

import android.content.Context;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/** Short spoken Turkish confirmations. */
final class VoiceReply {
	private static TextToSpeech tts;
	private static boolean ready;
	private static String pending;

	static void say(Context context, String text) {
		if (!"tr".equals(Locale.forLanguageTag(
				MainActivityDelegate.get(context).getPrefs()
						.getVoiceControlLang(MainActivityDelegate.get(context))).getLanguage())) return;
		if (tts == null) {
			pending = text;
			tts = new TextToSpeech(context.getApplicationContext(), status -> {
				ready = status == TextToSpeech.SUCCESS;
				if (!ready) {
					tts = null;
					return;
				}
				tts.setLanguage(Locale.forLanguageTag("tr-TR"));
				if (pending != null) speak(pending);
				pending = null;
			});
		} else if (ready) {
			speak(text);
		} else {
			pending = text;
		}
	}

	private static void speak(String text) {
		tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "yol");
	}
}

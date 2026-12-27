package me.aap.fermata.ui.view;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatImageButton;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;

/** One tap starts listening for a voice command. */
public final class MicButtonView extends AppCompatImageButton {
	public MicButtonView(Context context, AttributeSet attributes) {
		super(context, attributes);
		setImageResource(R.drawable.voice_microphone);
		setContentDescription(context.getString(R.string.voice_control));
		setImageTintList(ColorStateList.valueOf(0xFF070F1F));
		setBackground(MediaHubStyle.card(context, 0xFF2EE6E0, false));
		setBackgroundTintList(ColorStateList.valueOf(0xFF2EE6E0));
		int padding = Math.round(13 * getResources().getDisplayMetrics().density);
		setPadding(padding, padding, padding, padding);
		setFocusable(true);
		setOnClickListener(v -> MainActivityDelegate.get(getContext()).startGlobalVoiceControl());
	}
}

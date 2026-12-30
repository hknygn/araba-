package me.aap.fermata.engine.vlc;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.util.ArrayList;

/**
 * The camera picture inside the app's own screen, on the phone or on the car display.
 * The address and password are the ones saved by {@link CameraActivity}.
 */
public class CameraView extends FrameLayout {
	private final VLCVideoLayout video;
	private final TextView status;
	private final LinearLayout bar;
	private LinearLayout form;
	private LibVLC vlc;
	private MediaPlayer player;

	public CameraView(Context ctx) {
		super(ctx);
		setBackgroundColor(Color.BLACK);
		setClickable(true);
		video = new VLCVideoLayout(ctx);
		addView(video, new LayoutParams(-1, -1));
		status = new TextView(ctx);
		status.setTextColor(Color.WHITE);
		status.setTextSize(18);
		status.setGravity(Gravity.CENTER);
		status.setPadding(48, 48, 48, 48);
		addView(status, new LayoutParams(-1, -2, Gravity.CENTER));

		bar = new LinearLayout(ctx);
		bar.addView(button("Kapat", v -> close()));
		bar.addView(button("Yeniden dene", v -> play()));
		bar.addView(button("Ayar", v -> settings()));
		addView(bar, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
	}

	@Override
	protected void onWindowVisibilityChanged(int visibility) {
		super.onWindowVisibilityChanged(visibility);
		if (visibility == VISIBLE) post(this::play);
		else stop();
	}

	/** Keeps the buttons above the phone's back and home keys, which are drawn over this view. */
	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		if (!onPhone()) return;
		int min = Math.round(64 * getResources().getDisplayMetrics().density);
		WindowInsets insets = getRootWindowInsets();
		int bottom = (insets == null) ? 0 : insets.getSystemWindowInsetBottom();
		LayoutParams lp = (LayoutParams) bar.getLayoutParams();
		lp.bottomMargin = Math.max(min, bottom);
		bar.setLayoutParams(lp);
	}

	@Override
	protected void onDetachedFromWindow() {
		stop();
		super.onDetachedFromWindow();
	}

	private Button button(String text, OnClickListener listener) {
		Button b = new Button(getContext());
		b.setText(text);
		b.setOnClickListener(listener);
		return b;
	}

	private void close() {
		stop();
		if (getParent() instanceof ViewGroup g) g.removeView(this);
	}

	/** The form is part of this picture, so no other screen has to be opened for it. */
	private void settings() {
		if (!onPhone()) {
			status.setText("Şifre araç ekranından yazılamaz. Telefonda Yol'u açıp " +
					"Kameralar, İş kamerası, Ayar yolunu izle.");
			return;
		}
		if (form != null) return;
		stop();
		status.setText("");
		Context ctx = getContext();
		SharedPreferences prefs =
				ctx.getSharedPreferences(CameraActivity.PREFS, Context.MODE_PRIVATE);
		EditText ip = field("Kamera IP adresi", InputType.TYPE_TEXT_VARIATION_URI,
				prefs.getString(CameraActivity.IP, "192.168.1.100"));
		EditText password = field("RTSP şifresi", InputType.TYPE_TEXT_VARIATION_PASSWORD,
				prefs.getString(CameraActivity.PASSWORD, ""));

		form = new LinearLayout(ctx);
		form.setOrientation(LinearLayout.VERTICAL);
		form.setBackgroundColor(Color.BLACK);
		form.setClickable(true);
		form.setPadding(48, 144, 48, 48);
		form.addView(ip);
		form.addView(password);
		form.addView(button("Kaydet", v -> {
			prefs.edit().putString(CameraActivity.IP, ip.getText().toString().trim())
					.putString(CameraActivity.PASSWORD, password.getText().toString()).apply();
			closeForm();
			play();
		}));
		form.addView(button("Vazgeç", v -> {
			closeForm();
			play();
		}));
		addView(form, new LayoutParams(-1, -1));
	}

	private EditText field(String hint, int variation, String value) {
		EditText e = new EditText(getContext());
		e.setHint(hint);
		e.setHintTextColor(Color.GRAY);
		e.setTextColor(Color.WHITE);
		e.setSingleLine(true);
		e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
		e.setText(value);
		return e;
	}

	private void closeForm() {
		if (form == null) return;
		InputMethodManager keyboard =
				(InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
		if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
		removeView(form);
		form = null;
	}

	/** The car screen is not an Android activity and has no keyboard to type with. */
	private boolean onPhone() {
		Context ctx = getContext();
		while (ctx instanceof ContextWrapper wrapper) {
			if (ctx instanceof Activity) return true;
			ctx = wrapper.getBaseContext();
		}
		return false;
	}

	private void play() {
		if (!isAttachedToWindow() || (getWindowVisibility() != VISIBLE)) return;
		stop();
		if (form != null) return;
		SharedPreferences prefs =
				getContext().getSharedPreferences(CameraActivity.PREFS, Context.MODE_PRIVATE);
		String ip = prefs.getString(CameraActivity.IP, "");
		String password = prefs.getString(CameraActivity.PASSWORD, null);
		if (ip.isEmpty() || (password == null)) {
			status.setText("Kamera henüz ayarlanmadı. \"Ayar\" düğmesine dokunup telefonda gir, " +
					"sonra \"Yeniden dene\".");
			return;
		}
		status.setText("Kameraya bağlanılıyor…");

		ArrayList<String> options = new ArrayList<>();
		options.add("--network-caching=300");
		vlc = new LibVLC(getContext(), options);
		player = new MediaPlayer(vlc);
		player.setEventListener(event -> {
			if (event.type == MediaPlayer.Event.Vout) {
				if (event.getVoutCount() > 0) status.setText("");
			} else if ((event.type == MediaPlayer.Event.EncounteredError) ||
					(event.type == MediaPlayer.Event.EndReached)) {
				status.setText("Kameraya bağlanılamadı. İş yeri Wi-Fi'ında olduğunu ve " +
						"şifreyi kontrol et.");
			}
		});
		player.attachViews(video, null, false, false);
		String url = "rtsp://admin:" + Uri.encode(password) + "@" + ip + ":554/onvif1";
		Media media = new Media(vlc, Uri.parse(url));
		player.setMedia(media);
		media.release();
		player.play();
	}

	private void stop() {
		if (player != null) {
			player.setEventListener(null);
			player.stop();
			player.detachViews();
			player.release();
			player = null;
		}
		if (vlc != null) {
			vlc.release();
			vlc = null;
		}
	}
}

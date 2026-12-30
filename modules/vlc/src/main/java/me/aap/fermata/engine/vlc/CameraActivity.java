package me.aap.fermata.engine.vlc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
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
 * Shows the live picture of a Yoosee camera on the local network.
 * The address and password are typed on the phone and kept only in this app.
 */
public class CameraActivity extends Activity {
	private static final String PREFS = "yol_camera";
	private static final String IP = "ip";
	private static final String PASSWORD = "password";
	private VLCVideoLayout video;
	private TextView status;
	private LibVLC vlc;
	private MediaPlayer player;
	private AlertDialog dialog;
	private boolean started;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

		FrameLayout root = new FrameLayout(this);
		root.setBackgroundColor(Color.BLACK);
		root.setFitsSystemWindows(true);
		video = new VLCVideoLayout(this);
		root.addView(video, new FrameLayout.LayoutParams(-1, -1));
		status = new TextView(this);
		status.setTextColor(Color.WHITE);
		status.setTextSize(18);
		status.setGravity(Gravity.CENTER);
		status.setPadding(48, 48, 48, 48);
		root.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

		LinearLayout bar = new LinearLayout(this);
		bar.addView(button("Kapat", v -> finish()));
		bar.addView(button("Yeniden dene", v -> play()));
		bar.addView(button("Ayar", v -> askAddress()));
		root.addView(bar, new FrameLayout.LayoutParams(-2, -2,
				Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
		setContentView(root);
	}

	@Override
	protected void onStart() {
		super.onStart();
		started = true;
		if (prefs().getString(PASSWORD, null) == null) askAddress();
		else play();
	}

	@Override
	protected void onStop() {
		started = false;
		stop();
		super.onStop();
	}

	@Override
	protected void onDestroy() {
		if (dialog != null) dialog.dismiss();
		super.onDestroy();
	}

	private Button button(String text, View.OnClickListener listener) {
		Button b = new Button(this);
		b.setText(text);
		b.setOnClickListener(listener);
		return b;
	}

	private SharedPreferences prefs() {
		return getSharedPreferences(PREFS, MODE_PRIVATE);
	}

	private void askAddress() {
		if ((dialog != null) && dialog.isShowing()) return;
		stop();
		EditText ip = new EditText(this);
		ip.setHint("Kamera IP adresi");
		ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
		ip.setText(prefs().getString(IP, "192.168.1.100"));
		EditText password = new EditText(this);
		password.setHint("RTSP şifresi");
		password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		password.setText(prefs().getString(PASSWORD, ""));
		LinearLayout form = new LinearLayout(this);
		form.setOrientation(LinearLayout.VERTICAL);
		form.setPadding(48, 24, 48, 0);
		form.addView(ip);
		form.addView(password);
		dialog = new AlertDialog.Builder(this)
				.setTitle("Dükkan kamerası")
				.setView(form)
				.setPositiveButton("Kaydet", (d, w) -> {
					prefs().edit().putString(IP, ip.getText().toString().trim())
							.putString(PASSWORD, password.getText().toString()).apply();
					play();
				})
				.setNegativeButton("Vazgeç", null)
				.show();
	}

	private void play() {
		stop();
		String ip = prefs().getString(IP, "");
		String password = prefs().getString(PASSWORD, null);
		if (!started || ip.isEmpty() || (password == null)) {
			status.setText("Kamera ayarı eksik. \"Ayar\" düğmesine dokun.");
			return;
		}
		status.setText("Kameraya bağlanılıyor…");

		ArrayList<String> options = new ArrayList<>();
		options.add("--network-caching=300");
		vlc = new LibVLC(this, options);
		player = new MediaPlayer(vlc);
		player.setEventListener(event -> {
			if (event.type == MediaPlayer.Event.Vout) {
				if (event.getVoutCount() > 0) status.setText("");
			} else if ((event.type == MediaPlayer.Event.EncounteredError) ||
					(event.type == MediaPlayer.Event.EndReached)) {
				status.setText("Kameraya bağlanılamadı. Dükkan Wi-Fi'ında olduğunu ve " +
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

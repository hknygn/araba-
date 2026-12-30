package me.aap.fermata.ui.view;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.Socket;

/** The live picture of the car camera (Azdome M200) inside the app's own screen. */
public class CarCameraView extends FrameLayout {
	private static final String[] URLS = {
			"rtsp://192.168.1.1:554/avi_rt/front.sd",
			"rtsp://192.168.1.1:554/avi_pcm_rt/front.sd"};
	private final ImageView picture;
	private final TextView status;
	private final LinearLayout bar;
	private final TextView info;
	private String saved = "Örnek hazırlanıyor…";
	private volatile int generation;
	private MjpegRtsp stream;
	private Thread thread;

	public CarCameraView(Context ctx) {
		super(ctx);
		setBackgroundColor(Color.BLACK);
		setClickable(true);
		setKeepScreenOn(true);
		picture = new ImageView(ctx);
		picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
		addView(picture, new LayoutParams(-1, -1));
		status = new TextView(ctx);
		status.setTextColor(Color.WHITE);
		status.setTextSize(14);
		status.setGravity(Gravity.CENTER);
		status.setPadding(48, 48, 48, 48);
		addView(status, new LayoutParams(-1, -2, Gravity.CENTER));
		info = new TextView(ctx);
		info.setTextColor(Color.YELLOW);
		info.setTextSize(11);
		info.setBackgroundColor(0xA0000000);
		info.setPadding(24, 96, 24, 8);
		addView(info, new LayoutParams(-1, -2, Gravity.TOP));
		bar = new LinearLayout(ctx);
		bar.addView(button("Kapat", v -> {
			stop();
			if (getParent() instanceof ViewGroup g) g.removeView(this);
		}));
		bar.addView(button("Yeniden dene", v -> play()));
		addView(bar, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
	}

	private Button button(String text, OnClickListener listener) {
		Button b = new Button(getContext());
		b.setText(text);
		b.setOnClickListener(listener);
		return b;
	}

	/** Keeps the buttons above the phone's back and home keys. */
	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		WindowInsets insets = getRootWindowInsets();
		int bottom = (insets == null) ? 0 : insets.getSystemWindowInsetBottom();
		if (bottom == 0) return;
		LayoutParams lp = (LayoutParams) bar.getLayoutParams();
		lp.bottomMargin = bottom;
		bar.setLayoutParams(lp);
	}

	@Override
	protected void onWindowVisibilityChanged(int visibility) {
		super.onWindowVisibilityChanged(visibility);
		if (visibility == VISIBLE) post(this::play);
		else stop();
	}

	@Override
	protected void onDetachedFromWindow() {
		stop();
		super.onDetachedFromWindow();
	}

	private void play() {
		if (!isAttachedToWindow() || (getWindowVisibility() != VISIBLE)) return;
		stop();
		int current = generation;
		status.setText("Araç kamerasına bağlanılıyor…");
		thread = new Thread(() -> receive(current), "yol-car-camera");
		thread.start();
	}

	private void stop() {
		generation++;
		MjpegRtsp s = stream;
		stream = null;
		if (s != null) s.close();
		if (thread != null) thread.interrupt();
		thread = null;
	}

	/** Tries each address, first over the control connection and then over separate packets. */
	private void receive(int current) {
		String failure = "";
		for (String url : URLS) {
			for (boolean overTcp : new boolean[]{true, false}) {
				if (current != generation) return;
				MjpegRtsp s = new MjpegRtsp(url, sockets(), listener(current));
				post(() -> {
					if (current == generation) stream = s;
					else s.close();
				});
				try {
					s.run(overTcp);
					return;
				} catch (IOException | RuntimeException ex) {
					failure = ex.getMessage() + "\n" + s.report();
				}
				SystemClock.sleep(500);
			}
		}
		String text = "Araç kamerasından görüntü alınamadı. Telefonun kamera Wi-Fi'ına " +
				"(M200) bağlı olduğunu kontrol et.\n\n" + failure;
		post(() -> {
			if (current != generation) return;
			picture.setImageDrawable(null);
			status.setText(text);
		});
	}

	private MjpegRtsp.Listener listener(int current) {
		return new MjpegRtsp.Listener() {
			private volatile boolean drawing;
			private int bad;
			private int shown;

			@Override
			public void onSample(byte[] data) {
				String result = save(data);
				post(() -> {
					saved = result;
					info.setText(saved);
				});
			}

			@Override
			public void onFrame(byte[] jpeg) {
				// Frames that come while the last one is still being drawn are skipped
				if (drawing) return;
				Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
				if (bitmap == null) {
					if (++bad == 30) show("Resim çözülemedi (" + jpeg.length + " bayt)");
					return;
				}
				drawing = true;
				String details = (++shown % 10 == 1) ? "Resim " + bitmap.getWidth() + "x" +
						bitmap.getHeight() + ", " + jpeg.length + " bayt, orta nokta " +
						Integer.toHexString(bitmap.getPixel(bitmap.getWidth() / 2, bitmap.getHeight() / 2)) :
						null;
				MjpegRtsp source = stream;
				String report = ((details == null) || (source == null)) ? null : source.report();
				post(() -> {
					drawing = false;
					if (current != generation) return;
					picture.setImageBitmap(bitmap);
					status.setText("");
					if (details != null) info.setText(saved + "\n" + details + "\n" + report);
				});
			}

			@Override
			public void onStatus(String text) {
				show(text);
			}

			private void show(String text) {
				post(() -> {
					if (current == generation) status.setText(text);
				});
			}
		};
	}

	/** Puts the sample in the Downloads folder, so it can be sent for a look. */
	private String save(byte[] data) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Örnek kaydedilemedi";
		String name = "yol-kamera-ornek-" + System.currentTimeMillis() / 1000 + ".bin";
		ContentValues values = new ContentValues();
		values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
		values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
		ContentResolver resolver = getContext().getContentResolver();
		try {
			Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
			if (uri == null) return "Örnek kaydedilemedi";
			try (OutputStream out = resolver.openOutputStream(uri)) {
				if (out == null) return "Örnek kaydedilemedi";
				out.write(data);
			}
			return "Kaydedildi: İndirilenler/" + name;
		} catch (IOException | RuntimeException ex) {
			return "Örnek kaydedilemedi: " + ex.getMessage();
		}
	}

	/** The camera Wi-Fi has no internet, so Android would otherwise use mobile data. */
	private MjpegRtsp.Sockets sockets() {
		Network wifi = wifi();
		return new MjpegRtsp.Sockets() {
			@Override
			public void bind(Socket s) throws IOException {
				if (wifi != null) wifi.bindSocket(s);
			}

			@Override
			public void bind(DatagramSocket s) throws IOException {
				if (wifi != null) wifi.bindSocket(s);
			}
		};
	}

	@SuppressWarnings("deprecation")
	private Network wifi() {
		ConnectivityManager cm =
				(ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return null;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities c = cm.getNetworkCapabilities(n);
			if ((c != null) && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
		}
		return null;
	}
}

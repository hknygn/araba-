package me.aap.fermata.ui.view;

import android.content.Context;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;
import java.nio.ByteBuffer;

/** The live picture of the car camera (Azdome M200) inside the app's own screen. */
public class CarCameraView extends FrameLayout implements SurfaceHolder.Callback {
	private static final String[] URLS = {
			"rtsp://192.168.1.1:554/avi_rt/front.sd",
			"rtsp://192.168.1.1:554/avi_pcm_rt/front.sd"};
	private static final int WIDTH = 848;
	private static final int HEIGHT = 480;
	private final SurfaceView screen;
	private final TextView status;
	private final LinearLayout bar;
	private volatile int generation;
	private volatile MjpegRtsp stream;
	private Thread thread;
	private int videoWidth = WIDTH;
	private int videoHeight = HEIGHT;

	public CarCameraView(Context ctx) {
		super(ctx);
		setBackgroundColor(Color.BLACK);
		setClickable(true);
		setKeepScreenOn(true);
		screen = new SurfaceView(ctx);
		screen.getHolder().addCallback(this);
		addView(screen, new LayoutParams(-1, -1, Gravity.CENTER));
		status = new TextView(ctx);
		status.setTextColor(Color.WHITE);
		status.setTextSize(16);
		status.setGravity(Gravity.CENTER);
		status.setPadding(48, 48, 48, 48);
		addView(status, new LayoutParams(-1, -2, Gravity.CENTER));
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
	protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
		super.onSizeChanged(w, h, oldWidth, oldHeight);
		post(this::fit);
	}

	/** Gives the picture as much of the screen as its shape allows. */
	private void fit() {
		int w = getWidth();
		int h = getHeight();
		if ((w == 0) || (h == 0)) return;
		float scale = Math.min((float) w / videoWidth, (float) h / videoHeight);
		LayoutParams lp = (LayoutParams) screen.getLayoutParams();
		lp.width = Math.round(videoWidth * scale);
		lp.height = Math.round(videoHeight * scale);
		screen.setLayoutParams(lp);
	}

	@Override
	public void surfaceCreated(SurfaceHolder holder) {
		play();
	}

	@Override
	public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
	}

	@Override
	public void surfaceDestroyed(SurfaceHolder holder) {
		stop();
	}

	@Override
	protected void onDetachedFromWindow() {
		stop();
		super.onDetachedFromWindow();
	}

	private void play() {
		stop();
		Surface surface = screen.getHolder().getSurface();
		if (!surface.isValid()) return;
		int current = generation;
		status.setText("Araç kamerasına bağlanılıyor…");
		thread = new Thread(() -> receive(current, surface), "yol-car-camera");
		thread.start();
	}

	private void stop() {
		generation++;
		MjpegRtsp s = stream;
		stream = null;
		if (s != null) s.close();
		if (thread == null) return;
		thread.interrupt();
		try {
			// The decoder must let go of the surface before the surface goes away
			thread.join(500);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		thread = null;
	}

	/** Tries each address, first over the control connection and then over separate packets. */
	private void receive(int current, Surface surface) {
		String failure = "";
		for (String url : URLS) {
			for (boolean overTcp : new boolean[]{true, false}) {
				if (current != generation) return;
				try (Player player = new Player(current, surface)) {
					MjpegRtsp s = new MjpegRtsp(url, sockets(), player);
					stream = s;
					if (current != generation) return;
					try {
						s.run(overTcp);
						return;
					} catch (IOException | RuntimeException ex) {
						failure = ex.getMessage() + "\n" + s.report();
					}
				} catch (IOException | RuntimeException ex) {
					failure = "Görüntü çözücü açılamadı: " + ex.getMessage();
				}
				SystemClock.sleep(500);
			}
		}
		String text = "Araç kamerasından görüntü alınamadı. Telefonun kamera Wi-Fi'ına " +
				"(M200) bağlı olduğunu kontrol et.\n\n" + failure;
		show(current, text);
	}

	private void show(int current, String text) {
		post(() -> {
			if (current == generation) status.setText(text);
		});
	}

	/** Feeds the frames to the phone's video decoder, which draws them on the surface. */
	private final class Player implements MjpegRtsp.Listener, AutoCloseable {
		private final int current;
		private final MediaCodec codec;
		private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
		private long time;
		private boolean showing;

		Player(int current, Surface surface) throws IOException {
			this.current = current;
			MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
					WIDTH, HEIGHT);
			format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024);
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
			}
			codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
			try {
				codec.configure(format, surface, null, 0);
				codec.start();
			} catch (RuntimeException ex) {
				codec.release();
				throw ex;
			}
		}

		@Override
		public void onFrame(byte[] h264) {
			int in = -1;
			for (int i = 0; (in < 0) && (i < 50) && (current == generation); i++) {
				in = codec.dequeueInputBuffer(10000);
				draw();
			}
			if (in < 0) return;
			ByteBuffer buffer = codec.getInputBuffer(in);
			if (buffer == null) return;
			buffer.clear();
			int size = Math.min(h264.length, buffer.capacity());
			buffer.put(h264, 0, size);
			codec.queueInputBuffer(in, 0, size, time += 33333, 0);
			draw();
		}

		private void draw() {
			for (int out = codec.dequeueOutputBuffer(info, 0); out != MediaCodec.INFO_TRY_AGAIN_LATER;
					 out = codec.dequeueOutputBuffer(info, 0)) {
				if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
					resize(codec.getOutputFormat());
				} else if (out >= 0) {
					codec.releaseOutputBuffer(out, true);
					if (!showing) {
						showing = true;
						show(current, "");
					}
				}
			}
		}

		private void resize(MediaFormat format) {
			int width = format.getInteger(MediaFormat.KEY_WIDTH);
			int height = format.getInteger(MediaFormat.KEY_HEIGHT);
			if (format.containsKey("crop-right") && format.containsKey("crop-left")) {
				width = format.getInteger("crop-right") - format.getInteger("crop-left") + 1;
			}
			if (format.containsKey("crop-bottom") && format.containsKey("crop-top")) {
				height = format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1;
			}
			int w = width;
			int h = height;
			post(() -> {
				if ((w <= 0) || (h <= 0)) return;
				videoWidth = w;
				videoHeight = h;
				fit();
			});
		}

		@Override
		public void onStatus(String text) {
			show(current, text);
		}

		@Override
		public void close() {
			codec.release();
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

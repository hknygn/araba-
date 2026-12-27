package me.aap.fermata.ui.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Fire animation shown over the screen after a period without touches. Any touch closes it. */
public final class FireScreen {
	private static final long IDLE_MS = 30_000;
	private final Supplier<View> anchor;
	private final BooleanSupplier allowed;
	private long lastTouch;
	private FireView view;
	private ViewGroup root;
	private final Runnable check = this::check;

	public FireScreen(Supplier<View> anchor, BooleanSupplier allowed) {
		this.anchor = anchor;
		this.allowed = allowed;
	}

	public void start() {
		View a = anchor.get();
		if (a == null) return;
		lastTouch = SystemClock.uptimeMillis();
		a.removeCallbacks(check);
		a.postDelayed(check, 1000);
	}

	public void stop() {
		View a = anchor.get();
		if (a != null) a.removeCallbacks(check);
		hide();
	}

	/** Returns true if the touch only closed the animation. */
	public boolean onTouch(MotionEvent e) {
		lastTouch = SystemClock.uptimeMillis();
		if ((view == null) || (e.getAction() != MotionEvent.ACTION_DOWN)) return false;
		hide();
		return true;
	}

	private void check() {
		View a = anchor.get();
		if (a == null) return;
		View r = a.getRootView();
		if (!allowed.getAsBoolean() || isMirroring(r)) {
			hide();
			lastTouch = SystemClock.uptimeMillis();
		} else if ((view == null) && (r instanceof ViewGroup g)
				&& (SystemClock.uptimeMillis() - lastTouch >= IDLE_MS)) {
			root = g;
			view = new FireView(g.getContext());
			view.layout(0, 0, g.getWidth(), g.getHeight());
			g.getOverlay().add(view);
			view.listen();
		}
		a.postDelayed(check, 1000);
	}

	private void hide() {
		if (view == null) return;
		view.release();
		root.getOverlay().remove(view);
		view = null;
		root = null;
	}

	private static boolean isMirroring(View v) {
		if (v.getClass().getSimpleName().contains("Mirror")) return v.isShown();
		if (!(v instanceof ViewGroup g)) return false;
		for (int i = 0; i < g.getChildCount(); i++) {
			if (isMirroring(g.getChildAt(i))) return true;
		}
		return false;
	}

	private static final class FireView extends View {
		private static final int FLAMES = 26, BARS = 72;
		private final Paint flame = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final float[][] seed = new float[FLAMES][4];
		private final RectF rect = new RectF();
		private Visualizer visualizer;
		private byte[] wave;
		private float level;

		FireView(Context ctx) {
			super(ctx);
			Random rnd = new Random(7);
			for (float[] s : seed) {
				for (int i = 0; i < s.length; i++) s[i] = rnd.nextFloat();
			}
			flame.setShader(new RadialGradient(0, 0, 1,
					new int[]{0xD0FF8C00, 0x80FF3D00, 0x00FF2000}, null, Shader.TileMode.CLAMP));
			core.setShader(new RadialGradient(0, 0, 1,
					new int[]{0xFFFFF3B0, 0xFFFF7A00, 0x005A0D00}, new float[]{0, .45f, 1},
					Shader.TileMode.CLAMP));
			line.setStyle(Paint.Style.STROKE);
		}

		/** Follows the playing audio where the device allows it. */
		void listen() {
			try {
				visualizer = new Visualizer(0);
				wave = new byte[visualizer.getCaptureSize()];
				visualizer.setEnabled(true);
			} catch (RuntimeException ex) {
				release();
			}
		}

		void release() {
			if (visualizer == null) return;
			visualizer.release();
			visualizer = null;
		}

		private float audioLevel(float t) {
			AudioManager am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
			if ((am == null) || !am.isMusicActive()) return .12f;
			if ((visualizer != null) && (visualizer.getWaveForm(wave) == Visualizer.SUCCESS)) {
				long sum = 0;
				for (byte b : wave) sum += Math.abs((b & 0xFF) - 128);
				if (sum > 0) return Math.min(1f, sum / (float) wave.length / 40f);
			}
			return .45f + .25f * (float) Math.sin(t * 6);
		}

		@Override
		protected void onDraw(Canvas c) {
			float t = (SystemClock.uptimeMillis() % 3_600_000) / 1000f;
			level += (audioLevel(t) - level) * .25f;
			c.drawColor(0xFF0B0403);
			c.translate(getWidth() / 2f, getHeight() / 2f);
			float u = Math.min(getWidth(), getHeight()) / 480f;
			c.scale(u, u);

			for (int i = 0; i < FLAMES; i++) {
				float[] s = seed[i];
				float flicker = 1 + .25f * (float) Math.sin(t * (3 + 4 * s[0]) + i);
				c.save();
				c.rotate(i * 360f / FLAMES + 40 * s[1] - 20 + t * (i % 2 == 0 ? 18 : -26));
				c.translate(0, -(95 + 30 * s[2]));
				c.skew(s[3] - .5f, 0);
				c.scale((14 + 16 * s[1]) * flicker, (26 + 46 * s[2]) * flicker * (1 + level * .6f));
				c.drawCircle(0, 0, 1, flame);
				c.restore();
			}

			c.save();
			float pulse = 100 + 45 * level;
			c.scale(pulse, pulse);
			c.drawCircle(0, 0, 1, core);
			c.restore();

			line.setStrokeWidth(4);
			for (int i = 0; i < BARS; i++) {
				float h = 6 + 46 * level * (.35f + .65f * (float) Math.abs(Math.sin(t * 5 + i * 1.7)));
				line.setColor(i % 3 == 0 ? 0xFFFF4D00 : i % 3 == 1 ? 0xFFFF8C00 : 0xFFFFC233);
				c.drawLine(0, -148, 0, -148 - h, line);
				c.rotate(360f / BARS);
			}

			ring(c, 162, 7, 0xFFFF7A00, t * 20, 4, 55);
			ring(c, 208, 3, 0xFFD92D00, -t * 33, 3, 85);
			ring(c, 222, 1.5f, 0xFFFFB000, t * 6, 48, 2);
			postInvalidateDelayed(33);
		}

		private void ring(Canvas c, float r, float width, int color, float angle, int n, float sweep) {
			line.setStrokeWidth(width);
			line.setColor(color);
			rect.set(-r, -r, r, r);
			for (int i = 0; i < n; i++) c.drawArc(rect, angle + i * 360f / n, sweep, false, line);
		}
	}
}

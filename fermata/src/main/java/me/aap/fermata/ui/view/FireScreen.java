package me.aap.fermata.ui.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Matrix-style character rain shown over the screen after a period without touches. Any touch closes it. */
public final class FireScreen {
	private static final long IDLE_MS = 60_000;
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
		String name = v.getClass().getSimpleName();
		// Never cover a mirrored screen or a live camera picture.
		if (name.contains("Mirror") || name.equals("CameraView") ||
				name.equals("CarCameraView")) return v.isShown();
		if (!(v instanceof ViewGroup g)) return false;
		for (int i = 0; i < g.getChildCount(); i++) {
			if (isMirroring(g.getChildAt(i))) return true;
		}
		return false;
	}

	private static final class FireView extends View {
		private static final int TRAIL = 22;
		private static final String[] ALPHABETS = {
				"ABCDEFGHIJKLMNOPQRSTUVWXYZ", "ÇĞİÖŞÜ", "ΑΒΓΔΘΛΞΠΣΦΨΩ", "БГДЖИЛПФЦЧШЮЯ",
				"ابتجحخدرسشصطعغفقكلمنهوي", "אבגדהוזחטלמנצקרש", "アイウエオカキクケコサシスセソ",
				"山水火木金土日月天人中大", "가나다라마바사아자차카타파하", "अआइकखगघचजटडतनपमयरलवसह",
				"ԱԲԳԴԵԶԷԸԹԺ", "აბგდევზთიკლ", "กขคงจฉชซญดตถ",
				"0123456789", "0123456789", "0123456789"};
		private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Random rnd = new Random();
		private final float size;
		private Column[] columns = new Column[0];
		private Visualizer visualizer;
		private byte[] wave;
		private float level;

		private static final class Column {
			final char[] chars = new char[TRAIL];
			float head;
			float speed;
		}

		FireView(Context ctx) {
			super(ctx);
			size = 16 * ctx.getResources().getDisplayMetrics().density;
			glyph.setTextSize(size * .9f);
			glyph.setTextAlign(Paint.Align.CENTER);
			glyph.setTypeface(Typeface.MONOSPACE);
		}

		@Override
		protected void onSizeChanged(int w, int h, int oldw, int oldh) {
			super.onSizeChanged(w, h, oldw, oldh);
			columns = new Column[(int) Math.ceil(w / size)];
			int rows = (int) (h / size) + 1;
			for (int i = 0; i < columns.length; i++) {
				columns[i] = new Column();
				restart(columns[i]);
				columns[i].head = rnd.nextInt(rows * 2) - rows;
				for (int k = 0; k < TRAIL; k++) columns[i].chars[k] = randomChar();
			}
		}

		private void restart(Column c) {
			c.head = 0;
			c.speed = .25f + rnd.nextFloat() * .5f;
		}

		private char randomChar() {
			String a = ALPHABETS[rnd.nextInt(ALPHABETS.length)];
			return a.charAt(rnd.nextInt(a.length()));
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
			float boost = Math.max(0f, level - .12f);
			c.drawColor(0xFF000000);
			int rows = (int) (getHeight() / size) + 1;

			for (int i = 0; i < columns.length; i++) {
				Column col = columns[i];
				int before = (int) Math.floor(col.head);
				col.head += col.speed * (1 + boost * 3);
				int row = (int) Math.floor(col.head);
				for (int r = before + 1; r <= row; r++) col.chars[Math.floorMod(r, TRAIL)] = randomChar();

				float x = i * size + size / 2;
				for (int k = 0; k < TRAIL; k++) {
					int r = row - k;
					if ((r < 0) || (r > rows)) continue;
					if (k == 0) {
						glyph.setColor(boost > .35f ? 0xFFFFFFFF : 0xFFC8FFD4);
					} else {
						int alpha = 255 * (TRAIL - k) / TRAIL;
						glyph.setColor((alpha << 24) | 0x00FF41);
					}
					c.drawText(col.chars, Math.floorMod(r, TRAIL), 1, x, (r + 1) * size, glyph);
				}

				if ((row - TRAIL > rows) && (rnd.nextFloat() > .97f)) restart(col);
			}
			postInvalidateDelayed(33);
		}
	}
}

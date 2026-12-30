package me.aap.fermata.ui.view;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.Locale;

import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.fragment.DemTvActions;
import me.aap.utils.log.Log;

/** The camera menu and the work camera picture, over the app's own screen. */
public final class CameraOverlay {
	private static final String TAG = "yol_camera";
	private static final String CAR_TAG = "yol_car_camera";

	private CameraOverlay() {
	}

	/** Lets the person pick the work camera or the car camera. */
	public static void showMenu(MainActivityDelegate activity) {
		View anchor = activity.getBody();
		if (!(anchor.getRootView() instanceof ViewGroup root)) return;
		Context ctx = anchor.getContext();
		LinearLayout menu = new LinearLayout(ctx);
		menu.setOrientation(LinearLayout.VERTICAL);
		menu.setGravity(Gravity.CENTER);
		menu.setPadding(48, 48, 48, 48);
		menu.setBackgroundColor(Color.BLACK);
		menu.setClickable(true);
		add(menu, "İş kamerası", v -> {
			root.removeView(menu);
			show(anchor);
		});
		add(menu, "Araç kamerası", v -> {
			root.removeView(menu);
			showCarCamera(activity);
		});
		add(menu, "Araç kamerası (AZDOME ile yansıtma)", v -> {
			root.removeView(menu);
			mirrorCarCamera(activity);
		});
		add(menu, "Kapat", v -> root.removeView(menu));
		root.addView(menu, new ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
	}

	/** Shows the car camera's own picture, received by the app. */
	public static boolean showCarCamera(MainActivityDelegate activity) {
		View anchor = activity.getBody();
		if (!(anchor.getRootView() instanceof ViewGroup root)) return false;
		if (root.findViewWithTag(CAR_TAG) != null) return true;
		View camera = new CarCameraView(anchor.getContext());
		camera.setTag(CAR_TAG);
		root.addView(camera, new ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
		return true;
	}

	/**
	 * The other way to see the car camera is its app shared through screen mirroring: the phone asks
	 * what to share, and picking only the camera app keeps the rest of the phone private.
	 */
	public static boolean mirrorCarCamera(MainActivityDelegate activity) {
		if (!activity.isCarActivity()) return openCarCamera(activity.getContext());
		Toast.makeText(activity.getContext(), "Telefonda \"Tek uygulama\" ve AZDOME'u seçin",
				Toast.LENGTH_LONG).show();
		DemTvActions.mirror(activity);
		return true;
	}

	/** The car camera only serves its own app, so open that app. False if it is not installed. */
	public static boolean openCarCamera(Context ctx) {
		PackageManager pm = ctx.getPackageManager();
		Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
		for (ResolveInfo app : pm.queryIntentActivities(launcher, 0)) {
			String name = app.activityInfo.packageName + ' ' + app.loadLabel(pm);
			if (!name.toLowerCase(Locale.ROOT).contains("azdome")) continue;
			ctx.startActivity(new Intent(launcher)
					.setClassName(app.activityInfo.packageName, app.activityInfo.name)
					.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
			return true;
		}
		return false;
	}

	private static void add(LinearLayout menu, String text, View.OnClickListener listener) {
		Button b = new Button(menu.getContext());
		b.setText(text);
		b.setTextSize(20);
		b.setOnClickListener(listener);
		menu.addView(b, new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
	}

	/** Returns false if the camera could not be shown. */
	public static boolean show(View anchor) {
		if (!(anchor.getRootView() instanceof ViewGroup root)) return false;
		if (root.findViewWithTag(TAG) != null) return true;
		try {
			View camera = (View) Class.forName("me.aap.fermata.engine.vlc.CameraView")
					.getConstructor(Context.class).newInstance(anchor.getContext());
			camera.setTag(TAG);
			root.addView(camera, new ViewGroup.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
			return true;
		} catch (ReflectiveOperationException | RuntimeException ex) {
			Log.e(ex, "Failed to show the camera");
			return false;
		}
	}
}

package dev.scsp.subtitles;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int CAPTURE = 1;
    private static final int NOTIFICATIONS = 2;
    private static final int OVERLAY = 3;
    private Button start;
    private Button stop;
    private TextView status;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        int padding = Math.round(getResources().getDisplayMetrics().density * 24);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("闪耀色彩汉化");
        title.setTextSize(26);
        layout.addView(title);
        TextView instructions = new TextView(this);
        instructions.setText("启动汉化并允许共享屏幕，然后切回游戏。界面文字和剧情对白会从本地语料匹配译文。");
        instructions.setTextSize(16);
        instructions.setPadding(0, padding / 2, 0, padding / 2);
        layout.addView(instructions);
        status = new TextView(this);
        layout.addView(status);
        start = new Button(this);
        start.setOnClickListener(view -> begin());
        layout.addView(start);
        stop = new Button(this);
        stop.setText("停止汉化");
        stop.setOnClickListener(view -> {
            stopService(new Intent(this, CaptureService.class));
            updateButtons(false);
        });
        layout.addView(stop);
        setContentView(layout);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateButtons(CaptureService.isRunning());
    }

    private void updateButtons(boolean running) {
        boolean allowed = Settings.canDrawOverlays(this);
        start.setText(allowed ? "启动汉化" : "允许悬浮窗");
        start.setEnabled(!running);
        stop.setEnabled(running);
        status.setText(running ? "汉化服务运行中" : allowed
                ? "汉化服务已停止" : "请在悬浮窗权限列表中选择「闪耀色彩汉化」并允许。");
    }

    private void begin() {
        if (!Settings.canDrawOverlays(this)) {
            Intent settings = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
            if (Build.VERSION.SDK_INT < 30) {
                settings.setData(Uri.parse("package:" + getPackageName()));
            }
            startActivityForResult(settings, OVERLAY);
        } else {
            requestNotificationsAndCapture();
        }
    }

    private void requestNotificationsAndCapture() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            return;
        }
        requestCapture();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == NOTIFICATIONS) {
            requestCapture();
        }
    }

    private void requestCapture() {
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        Intent consent = Build.VERSION.SDK_INT >= 34
                ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : manager.createScreenCaptureIntent();
        startActivityForResult(consent, CAPTURE);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == OVERLAY) {
            if (Settings.canDrawOverlays(this)) {
                requestNotificationsAndCapture();
            }
        } else if (code == CAPTURE && result == RESULT_OK && data != null) {
            Intent service = new Intent(this, CaptureService.class)
                    .putExtra(CaptureService.EXTRA_CONSENT, data);
            try {
                startForegroundService(service);
                updateButtons(true);
                moveTaskToBack(true);
            } catch (IllegalStateException | SecurityException error) {
                Toast.makeText(this, "无法启动汉化服务", Toast.LENGTH_LONG).show();
            }
        }
    }
}

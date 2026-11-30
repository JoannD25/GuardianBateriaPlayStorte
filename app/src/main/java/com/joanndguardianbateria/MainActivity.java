package com.joanndguardianbateria;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Insets;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * Pantalla principal: muestra la interfaz HTML (assets/index.html) dentro de un WebView.
 * La vigilancia y la alarma las hace MonitorService; la página consulta el estado y envía
 * las órdenes a través del puente "Android".
 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATIONS = 10;
    private static final int REQ_SYS_SOUND = 20;
    private static final int REQ_SONG = 21;
    private static final String KEY_THEME = "theme";

    private SharedPreferences prefs;
    private FrameLayout root;
    private WebView webView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer testPlayer;
    private final Runnable stopTestRunnable = this::stopTest;
    private OnBackInvokedCallback backCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(MonitorService.PREFS, MODE_PRIVATE);

        root = new FrameLayout(this);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets s = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(s.left, s.top, s.right, s.bottom);
            return WindowInsets.CONSUMED;
        });

        webView = new WebView(this);
        webView.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setTextZoom(100);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true; // la página no navega a ningún sitio
            }
        });
        webView.addJavascriptInterface(new Bridge(), "Android");

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        applyTheme();

        // Desde Android 16 el botón Atrás solo llega por este callback.
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }

        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
        // Si la vigilancia estaba activa, se asegura de que el servicio siga corriendo.
        if (isWatching()) {
            sendToService(MonitorService.ACTION_START, true);
        }
    }

    @Override
    protected void onPause() {
        stopTest();
        webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopTest();
        handler.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        }
        if (webView != null) {
            ((ViewGroup) webView.getParent()).removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /* ---------- Botón Atrás ---------- */

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBack(); // Android 11 y 12; en 13+ llega por el callback de arriba
    }

    private void handleBack() {
        if (webView == null) {
            finish();
            return;
        }
        // La página decide si cierra el menú o vuelve de Configuración / Acerca de.
        webView.evaluateJavascript("(window.__back && window.__back()) === true", value -> {
            if (!"true".equals(value)) {
                finish();
            }
        });
    }

    /* ---------- Tema (claro / oscuro / automático) ---------- */

    private boolean isNight() {
        String t = prefs.getString(KEY_THEME, "auto");
        if ("dark".equals(t)) {
            return true;
        }
        if ("light".equals(t)) {
            return false;
        }
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Pinta el fondo nativo y elige iconos claros u oscuros en la barra de estado. */
    private void applyTheme() {
        boolean night = isNight();
        int bg = night ? 0xFF09110F : 0xFFEDF2F0; // mismo fondo que la página
        if (root != null) {
            root.setBackgroundColor(bg);
        }
        if (webView != null) {
            webView.setBackgroundColor(bg);
        }
        try {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(night ? 0 : mask, mask);
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------- Puente con la página ---------- */

    private class Bridge {

        @JavascriptInterface
        public String getState() {
            int level = -1;
            boolean charging = false;
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (l >= 0 && scale > 0) {
                    level = Math.round(l * 100f / scale);
                }
                charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
            long chargeMs = -1;
            try {
                chargeMs = getSystemService(BatteryManager.class).computeChargeTimeRemaining();
            } catch (Exception ignored) {
            }
            long beat = prefs.getLong(MonitorService.KEY_BEAT, 0);
            long beatAgo = beat == 0 ? -1 : System.currentTimeMillis() - beat;
            boolean exempt = false;
            try {
                exempt = getSystemService(PowerManager.class)
                        .isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception ignored) {
            }
            String version = "";
            long build = 0;
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                version = pi.versionName == null ? "" : pi.versionName;
                build = pi.getLongVersionCode();
            } catch (Exception ignored) {
            }
            return "{\"level\":" + level
                    + ",\"beatAgo\":" + beatAgo
                    + ",\"exempt\":" + exempt
                    + ",\"log\":" + org.json.JSONObject.quote(
                            prefs.getString(MonitorService.KEY_LOG, ""))
                    + ",\"charging\":" + charging
                    + ",\"watching\":" + isWatching()
                    + ",\"ringing\":" + prefs.getBoolean(MonitorService.KEY_RINGING, false)
                    + ",\"limit\":" + limit()
                    + ",\"repeat\":" + prefs.getBoolean(MonitorService.KEY_REPEAT, true)
                    + ",\"volume\":" + AlarmSound.volume(prefs)
                    + ",\"soundName\":" + org.json.JSONObject.quote(
                            prefs.getString(AlarmSound.KEY_NAME, ""))
                    + ",\"theme\":" + org.json.JSONObject.quote(
                            prefs.getString(KEY_THEME, "auto"))
                    + ",\"version\":" + org.json.JSONObject.quote(version)
                    + ",\"build\":" + build
                    + ",\"android\":" + org.json.JSONObject.quote(Build.VERSION.RELEASE)
                    + ",\"info\":" + BatteryInfo.toJson(MainActivity.this, b)
                    + ",\"chargeMs\":" + chargeMs + "}";
        }

        @JavascriptInterface
        public void setLimit(int value) {
            int v = Math.max(50, Math.min(100, value));
            prefs.edit().putInt(MonitorService.KEY_LIMIT, v).apply();
            if (isWatching()) {
                sendToService(MonitorService.ACTION_LIMIT_CHANGED, false);
            }
        }

        @JavascriptInterface
        public void setRepeat(boolean repeat) {
            prefs.edit().putBoolean(MonitorService.KEY_REPEAT, repeat).apply();
        }

        @JavascriptInterface
        public void setVolume(int value) {
            int v = Math.max(10, Math.min(100, value));
            prefs.edit().putInt(AlarmSound.KEY_VOLUME, v).apply();
        }

        @JavascriptInterface
        public void setTheme(String theme) {
            if (!"auto".equals(theme) && !"light".equals(theme) && !"dark".equals(theme)) {
                return;
            }
            prefs.edit().putString(KEY_THEME, theme).apply();
            runOnUiThread(MainActivity.this::applyTheme);
        }

        @JavascriptInterface
        public void pickSystemSound() {
            runOnUiThread(MainActivity.this::pickSystemSound);
        }

        @JavascriptInterface
        public void pickSong() {
            runOnUiThread(MainActivity.this::pickSong);
        }

        @JavascriptInterface
        public void resetSound() {
            prefs.edit().remove(AlarmSound.KEY_URI).remove(AlarmSound.KEY_NAME).apply();
        }

        @JavascriptInterface
        public void toggleWatching() {
            runOnUiThread(MainActivity.this::toggleWatching);
        }

        @JavascriptInterface
        public void dismiss() {
            sendToService(MonitorService.ACTION_DISMISS, false);
        }

        @JavascriptInterface
        public void testSound() {
            runOnUiThread(MainActivity.this::testAlarm);
        }

        @JavascriptInterface
        public void openBatterySettings() {
            runOnUiThread(MainActivity.this::openBatterySettings);
        }
    }

    /* ---------- Estado y servicio ---------- */

    private boolean isWatching() {
        return prefs.getBoolean(MonitorService.KEY_WATCHING, false);
    }

    private int limit() {
        return prefs.getInt(MonitorService.KEY_LIMIT, 100);
    }

    private void sendToService(String action, boolean foreground) {
        Intent i = new Intent(this, MonitorService.class).setAction(action);
        try {
            if (foreground) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this,
                    "No se pudo iniciar la vigilancia.", Toast.LENGTH_LONG).show());
        }
    }

    private void toggleWatching() {
        if (isWatching()) {
            sendToService(MonitorService.ACTION_STOP, false);
            prefs.edit().putBoolean(MonitorService.KEY_WATCHING, false)
                    .putBoolean(MonitorService.KEY_RINGING, false).apply();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATIONS);
            return;
        }
        startWatching();
    }

    private void startWatching() {
        prefs.edit().putBoolean(MonitorService.KEY_WATCHING, true).apply();
        sendToService(MonitorService.ACTION_START, true);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                Toast.makeText(this,
                        "Sin permiso de notificaciones no verás el botón para detener la alarma.",
                        Toast.LENGTH_LONG).show();
            }
            startWatching();
        }
    }

    /* ---------- Permiso para seguir en segundo plano ---------- */

    private void openBatterySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        }
    }

    /* ---------- Elegir el sonido de la alarma ---------- */

    private void pickSystemSound() {
        Intent i = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false);
        i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Sonido de la alarma");
        String current = prefs.getString(AlarmSound.KEY_URI, "");
        if (!current.isEmpty()) {
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(current));
        }
        try {
            startActivityForResult(i, REQ_SYS_SOUND);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir la lista de sonidos.", Toast.LENGTH_LONG).show();
        }
    }

    private void pickSong() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_SONG);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir el selector de archivos.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings({"deprecation", "unchecked"})
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = null;
        String name = null;

        if (requestCode == REQ_SYS_SOUND) {
            if (Build.VERSION.SDK_INT >= 33) {
                uri = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri.class);
            } else {
                uri = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            }
            if (uri != null) {
                try {
                    Ringtone r = RingtoneManager.getRingtone(this, uri);
                    if (r != null) {
                        name = r.getTitle(this);
                    }
                } catch (Exception ignored) {
                }
            }
        } else if (requestCode == REQ_SONG) {
            uri = data.getData();
            if (uri != null) {
                try {
                    // Conserva el permiso para leer la canción aunque se reinicie el teléfono.
                    getContentResolver().takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
                name = displayName(uri);
            }
        }

        if (uri != null) {
            if (name == null || name.isEmpty()) {
                name = "Sonido elegido";
            }
            prefs.edit()
                    .putString(AlarmSound.KEY_URI, uri.toString())
                    .putString(AlarmSound.KEY_NAME, name)
                    .apply();
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /* ---------- Prueba de sonido ---------- */

    private void testAlarm() {
        stopTest();
        try {
            testPlayer = AlarmSound.create(this, prefs, true);
            testPlayer.start();
            handler.postDelayed(stopTestRunnable, 4000);
        } catch (Exception e) {
            testPlayer = null;
            Toast.makeText(this, "No se pudo reproducir el sonido.", Toast.LENGTH_SHORT).show();
        }
    }

    private void stopTest() {
        handler.removeCallbacks(stopTestRunnable);
        if (testPlayer != null) {
            try {
                testPlayer.stop();
            } catch (Exception ignored) {
            }
            try {
                testPlayer.release();
            } catch (Exception ignored) {
            }
            testPlayer = null;
        }
    }
}

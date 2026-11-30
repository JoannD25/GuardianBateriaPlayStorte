package com.joanndguardianbateria;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/**
 * Servicio en primer plano que vigila la carga. Cuando el teléfono está
 * conectado y el nivel llega al límite elegido, suena la alarma hasta que
 * el usuario la detiene (o desconecta el cargador).
 */
public class MonitorService extends Service {

    public static final String PREFS = "guardian_bateria";
    public static final String KEY_LIMIT = "limit";
    public static final String KEY_REPEAT = "repeat";
    public static final String KEY_WATCHING = "watching";
    public static final String KEY_RINGING = "ringing";
    public static final String KEY_BEAT = "beat";
    public static final String KEY_LOG = "log";

    /** Registro corto (últimas 60 líneas) que la pantalla muestra en "Diagnóstico". */
    static void log(SharedPreferences p, String msg) {
        try {
            String t = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                    .format(new java.util.Date());
            String old = p.getString(KEY_LOG, "");
            String[] lines = old.isEmpty() ? new String[0] : old.split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, lines.length - 59); i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            sb.append(t).append(' ').append(msg);
            p.edit().putString(KEY_LOG, sb.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static final String ACTION_START = "com.guardianbateria.START";
    public static final String ACTION_STOP = "com.guardianbateria.STOP";
    public static final String ACTION_DISMISS = "com.guardianbateria.DISMISS";
    public static final String ACTION_RECHECK = "com.guardianbateria.RECHECK";
    public static final String ACTION_LIMIT_CHANGED = "com.guardianbateria.LIMIT_CHANGED";

    private static final String CH_MONITOR = "monitor2";
    private static final String CH_ALARM = "alarm2";
    private static final int ID_MONITOR = 1;
    private static final int ID_ALARM = 2;
    private static final long SNOOZE_MS = 2 * 60 * 1000L;
    private static final long TICK_MS = 30 * 1000L;
    private static final long RECHECK_MS = 60 * 1000L;
    private static final long NEAR_RECHECK_MS = 20 * 1000L;
    private static final int NEAR_MARGIN = 15; // puntos de batería antes del límite

    private SharedPreferences prefs;
    private NotificationManager nm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private Vibrator vibrator;
    private boolean ringing = false;
    private boolean inForeground = false;
    private boolean receiverRegistered = false;
    private long snoozeUntil = 0;
    private String lastMonitorText = "";
    private PowerManager.WakeLock cpuLock;
    private long lastTick = 0;
    private int lastPlug = -1;

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            check(intent);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (lastTick != 0 && now - lastTick > 45000L) {
                log(prefs, "revisión tardía: pasaron " + ((now - lastTick) / 1000) + " s");
            }
            lastTick = now;
            check(null);
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        nm = getSystemService(NotificationManager.class);
        prefs.edit().putBoolean(KEY_RINGING, false).apply();
        lastTick = System.currentTimeMillis();
        log(prefs, "servicio creado");
        createChannels();

        // ACTION_BATTERY_CHANGED es un broadcast protegido del sistema.
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(batteryReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(batteryReceiver, filter);
        }
        receiverRegistered = true;
        handler.postDelayed(tick, TICK_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        log(prefs, "orden: " + (intent == null ? "reinicio por el sistema"
                : (action == null ? "sin acción" : action.replace("com.guardianbateria.", ""))));

        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        if (intent == null && !prefs.getBoolean(KEY_WATCHING, false)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_START.equals(action)) {
            prefs.edit().putBoolean(KEY_WATCHING, true).apply();
        }
        if (ACTION_START.equals(action) || intent == null || !inForeground) {
            goForeground();
        }
        if (ACTION_DISMISS.equals(action)) {
            dismiss();
        }
        if (ACTION_LIMIT_CHANGED.equals(action)) {
            snoozeUntil = 0;
        }
        check(null);
        // Con la pantalla apagada el procesador puede dormir. Este temporizador del sistema
        // despierta el servicio cada minuto para revisar el límite aunque la batería no cambie.
        // Cerca del límite se usa una alarma de reloj (setAlarmClock): Android y los fabricantes
        // no la retrasan ni la congelan como a las demás, así que despierta la app a tiempo.
        boolean near = nearLimit();
        scheduleRecheck(System.currentTimeMillis() + (near ? NEAR_RECHECK_MS : RECHECK_MS), near);
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        log(prefs, "servicio destruido");
        handler.removeCallbacks(tick);
        if (receiverRegistered) {
            try {
                unregisterReceiver(batteryReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        stopAlarm();
        releaseCpu();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Al quitar la app de recientes algunos fabricantes cierran el proceso.
        // Se programa un reinicio por si ocurre.
        log(prefs, "app quitada de recientes");
        if (prefs.getBoolean(KEY_WATCHING, false)) {
            scheduleRecheck(System.currentTimeMillis() + 3000L, true);
        }
        super.onTaskRemoved(rootIntent);
    }

    /* ---------- CPU despierta mientras carga ---------- */

    // Con la pantalla apagada el procesador se duerme y el temporizador del servicio se congela.
    // Mientras vigila y el cargador está conectado se mantiene despierto. El bloqueo caduca en
    // 2 minutos y se renueva en cada revisión, así que no puede quedar colgado.
    private void holdCpu(boolean charging) {
        try {
            if (charging) {
                if (cpuLock == null) {
                    PowerManager pm = getSystemService(PowerManager.class);
                    cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "guardianbateria:carga");
                    cpuLock.setReferenceCounted(false);
                }
                cpuLock.acquire(2 * 60 * 1000L);
            } else {
                releaseCpu();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseCpu() {
        try {
            if (cpuLock != null && cpuLock.isHeld()) {
                cpuLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------- Lógica de vigilancia ---------- */

    private void check(Intent batteryIntent) {
        if (!prefs.getBoolean(KEY_WATCHING, false)) {
            releaseCpu();
            return;
        }
        // Latido: la pantalla lo usa para saber que el servicio sigue vivo.
        prefs.edit().putLong(KEY_BEAT, System.currentTimeMillis()).apply();
        Intent b = batteryIntent != null
                ? batteryIntent
                : registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) {
            return;
        }
        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level < 0 || scale <= 0) {
            return;
        }
        int pct = Math.round(level * 100f / scale);
        boolean charging = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        int limit = prefs.getInt(KEY_LIMIT, 100);
        boolean atLimit = charging && pct >= limit;
        holdCpu(charging);
        int plug = charging ? 1 : 0;
        if (plug != lastPlug) {
            lastPlug = plug;
            log(prefs, "cargador " + (charging ? "conectado" : "desconectado") + " al " + pct + "%");
        }

        if (atLimit) {
            if (!ringing && System.currentTimeMillis() >= snoozeUntil) {
                startAlarm(pct);
            }
        } else {
            snoozeUntil = 0;
            if (ringing) {
                stopAlarm();
            }
        }

        String text;
        if (!charging) {
            text = "Batería " + pct + "%. Esperando el cargador.";
        } else if (atLimit) {
            text = "Batería " + pct + "%. Desconecta el cargador.";
        } else {
            text = "Cargando " + pct + "%. Alarma al " + limit + "%.";
        }
        if (!text.equals(lastMonitorText)) {
            lastMonitorText = text;
            nm.notify(ID_MONITOR, buildMonitorNotification(text));
        }
    }

    private void dismiss() {
        boolean repeat = prefs.getBoolean(KEY_REPEAT, true);
        stopAlarm();
        if (repeat) {
            snoozeUntil = System.currentTimeMillis() + SNOOZE_MS;
            scheduleRecheck(snoozeUntil, true);
        } else {
            snoozeUntil = Long.MAX_VALUE;
        }
    }

    private void shutdown() {
        prefs.edit().putBoolean(KEY_WATCHING, false).apply();
        handler.removeCallbacks(tick);
        stopAlarm();
        releaseCpu();
        cancelRecheck();
        stopForeground(STOP_FOREGROUND_REMOVE);
        inForeground = false;
        stopSelf();
    }

    /* ---------- Alarma ---------- */

    private void startAlarm(int pct) {
        log(prefs, "ALARMA: suena al " + pct + "%");
        ringing = true;
        prefs.edit().putBoolean(KEY_RINGING, true).apply();
        try {
            // Sonido y volumen elegidos en Configuración (o los predeterminados si fallan).
            player = AlarmSound.create(this, prefs, true);
            player.start();
        } catch (Exception e) {
            log(prefs, "no se pudo reproducir el sonido: " + e.getClass().getSimpleName());
            releasePlayer();
        }
        startVibration();
        nm.notify(ID_ALARM, buildAlarmNotification(pct));
    }

    private void stopAlarm() {
        ringing = false;
        if (prefs != null) {
            prefs.edit().putBoolean(KEY_RINGING, false).apply();
        }
        releasePlayer();
        stopVibration();
        if (nm != null) {
            nm.cancel(ID_ALARM);
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private AudioAttributes alarmAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    private void startVibration() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                vibrator = getSystemService(VibratorManager.class).getDefaultVibrator();
            } else {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator != null) {
                vibrator.vibrate(
                        VibrationEffect.createWaveform(new long[]{0, 700, 500}, 0),
                        alarmAttributes());
            }
        } catch (Exception ignored) {
        }
    }

    private void stopVibration() {
        try {
            if (vibrator != null) {
                vibrator.cancel();
            }
        } catch (Exception ignored) {
        }
    }

    /* ---------- Reprogramación tras silenciar ---------- */

    private PendingIntent recheckIntent() {
        Intent i = new Intent(this, MonitorService.class).setAction(ACTION_RECHECK);
        return PendingIntent.getService(this, 2, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void scheduleRecheck(long whenMs) {
        scheduleRecheck(whenMs, false);
    }

    private void scheduleRecheck(long whenMs, boolean precise) {
        try {
            AlarmManager am = getSystemService(AlarmManager.class);
            if (precise) {
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(whenMs, openAppIntent()),
                        recheckIntent());
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, recheckIntent());
            }
        } catch (Exception ignored) {
        }
    }

    /** Cargando y a pocos puntos del límite (o ya en él): hace falta revisar con precisión. */
    private boolean nearLimit() {
        try {
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null || b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) {
                return false;
            }
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level < 0 || scale <= 0) {
                return false;
            }
            int pct = Math.round(level * 100f / scale);
            return pct >= prefs.getInt(KEY_LIMIT, 100) - NEAR_MARGIN;
        } catch (Exception e) {
            return false;
        }
    }

    private void cancelRecheck() {
        try {
            AlarmManager am = getSystemService(AlarmManager.class);
            am.cancel(recheckIntent());
        } catch (Exception ignored) {
        }
    }

    /* ---------- Notificaciones ---------- */

    private void createChannels() {
        NotificationChannel monitor = new NotificationChannel(
                CH_MONITOR, "Vigilancia de carga", NotificationManager.IMPORTANCE_LOW);
        monitor.setDescription("Aviso fijo mientras la app vigila la carga.");
        monitor.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(monitor);

        NotificationChannel alarm = new NotificationChannel(
                CH_ALARM, "Alarma de carga", NotificationManager.IMPORTANCE_HIGH);
        alarm.setDescription("Aviso cuando la batería llega a tu límite.");
        alarm.setSound(null, null);       // el sonido lo reproduce el servicio
        alarm.enableVibration(false);
        alarm.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        alarm.setBypassDnd(true);
        nm.createNotificationChannel(alarm);
        nm.deleteNotificationChannel("monitor");
        nm.deleteNotificationChannel("alarm");
    }

    private PendingIntent openAppIntent() {
        return PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildMonitorNotification(String text) {
        Intent stop = new Intent(this, MonitorService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Apagar", stopPi).build();
        return new Notification.Builder(this, CH_MONITOR)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle("Guardián de Batería activo")
                .setContentText(text)
                .setContentIntent(openAppIntent())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .addAction(stopAction)
                .build();
    }

    private Notification buildAlarmNotification(int pct) {
        Intent dismiss = new Intent(this, MonitorService.class).setAction(ACTION_DISMISS);
        PendingIntent dismissPi = PendingIntent.getService(this, 3, dismiss,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action dismissAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Detener alarma", dismissPi).build();
        return new Notification.Builder(this, CH_ALARM)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Batería al " + pct + "%")
                .setContentText("Llegó a tu límite. Desconecta el cargador.")
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(openAppIntent())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .addAction(dismissAction)
                .build();
    }

    private void goForeground() {
        lastMonitorText = "";
        Notification n = buildMonitorNotification("Vigilando la carga.");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID_MONITOR, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(ID_MONITOR, n);
            }
            inForeground = true;
        } catch (Exception e) {
            // Android rechazó el primer plano (por ejemplo, reinicio desde segundo plano).
            // Antes se apagaba el servicio aquí. Ahora sigue vigilando y deja un aviso para
            // que el usuario lo reanude con un toque.
            inForeground = false;
            log(prefs, "primer plano rechazado: " + e.getClass().getSimpleName());
            try {
                nm.notify(ID_MONITOR, buildMonitorNotification("Toca para reanudar la vigilancia."));
            } catch (Exception ignored) {
            }
        }
    }
}

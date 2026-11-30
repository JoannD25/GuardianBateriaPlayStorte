package com.joanndguardianbateria;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Crea el reproductor de la alarma con el sonido y el volumen elegidos en Configuración.
 * Lo usan el servicio (alarma real) y la pantalla (botón "Probar sonido"), así que lo que
 * se oye en la prueba es lo mismo que sonará de verdad.
 */
final class AlarmSound {

    static final String KEY_URI = "sound_uri";
    static final String KEY_NAME = "sound_name";
    static final String KEY_VOLUME = "volume";

    private AlarmSound() {
    }

    /** Volumen de la app entre 10 y 100. */
    static int volume(SharedPreferences p) {
        return Math.max(10, Math.min(100, p.getInt(KEY_VOLUME, 100)));
    }

    /**
     * Devuelve un reproductor listo para start(). Prueba primero el sonido elegido y, si no se
     * puede abrir (archivo borrado, permiso perdido), usa los sonidos predeterminados del teléfono.
     */
    static MediaPlayer create(Context c, SharedPreferences p, boolean loop) throws Exception {
        List<Uri> candidates = new ArrayList<>();
        String custom = p.getString(KEY_URI, "");
        if (!custom.isEmpty()) {
            candidates.add(Uri.parse(custom));
        }
        int[] types = {RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE,
                RingtoneManager.TYPE_NOTIFICATION};
        for (int type : types) {
            Uri u = RingtoneManager.getDefaultUri(type);
            if (u != null) {
                candidates.add(u);
            }
        }

        Exception last = null;
        for (Uri u : candidates) {
            MediaPlayer mp = new MediaPlayer();
            try {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());
                mp.setDataSource(c, u);
                mp.setLooping(loop);
                mp.setWakeMode(c, PowerManager.PARTIAL_WAKE_LOCK);
                float v = volume(p) / 100f;
                mp.setVolume(v, v);
                mp.prepare();
                return mp;
            } catch (Exception e) {
                last = e;
                try {
                    mp.release();
                } catch (Exception ignored) {
                }
            }
        }
        throw last != null ? last : new IllegalStateException("No hay sonido disponible");
    }
}

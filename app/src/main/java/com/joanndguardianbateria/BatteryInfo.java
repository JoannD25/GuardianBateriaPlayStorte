package com.joanndguardianbateria;

import android.content.Context;
import android.content.Intent;
import android.os.BatteryManager;

import org.json.JSONObject;

/**
 * Datos de la batería que Android entrega sin permisos especiales. Cada dato se lee por separado:
 * si uno falla en un teléfono, los demás se siguen mostrando. Los que no se pueden leer llegan
 * como -1 y la pantalla oculta su fila.
 */
final class BatteryInfo {

    // Constante de Android 14 o posterior. Se busca por nombre al arrancar para que el proyecto
    // compile con cualquier versión del SDK; si no existe, los ciclos simplemente no se muestran.
    private static final String EXTRA_CYCLES = stringConst("EXTRA_CYCLE_COUNT");

    private BatteryInfo() {
    }

    private static String stringConst(String name) {
        try {
            Object v = BatteryManager.class.getField(name).get(null);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static String toJson(Context c, Intent b) {
        JSONObject o = new JSONObject();

        // Datos que vienen en el aviso de batería del sistema.
        try {
            if (b != null) {
                o.put("voltage", b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1));          // mV
                o.put("temp", b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE)); // décimas de °C
                o.put("health", b.getIntExtra(BatteryManager.EXTRA_HEALTH,
                        BatteryManager.BATTERY_HEALTH_UNKNOWN));
                o.put("status", b.getIntExtra(BatteryManager.EXTRA_STATUS,
                        BatteryManager.BATTERY_STATUS_UNKNOWN));
                o.put("plugged", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0));
                String tech = b.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
                o.put("tech", tech == null ? "" : tech);
            }
        } catch (Exception ignored) {
        }

        // Ciclos de carga: solo algunos teléfonos con Android 14 o posterior lo informan.
        try {
            o.put("cycles", (b == null || EXTRA_CYCLES == null) ? -1 : b.getIntExtra(EXTRA_CYCLES, -1));
        } catch (Exception ignored) {
        }

        // Corriente instantánea. Android dice microamperios, pero algunos fabricantes
        // entregan miliamperios, así que se normaliza a mA con un umbral.
        try {
            long ma = -1;
            BatteryManager bm = c.getSystemService(BatteryManager.class);
            if (bm != null) {
                long raw = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (raw != Long.MIN_VALUE && raw != 0) {
                    long abs = Math.abs(raw);
                    ma = abs > 20000 ? abs / 1000 : abs;
                }
            }
            o.put("currentMa", ma);
        } catch (Exception ignored) {
        }

        return o.toString();
    }
}

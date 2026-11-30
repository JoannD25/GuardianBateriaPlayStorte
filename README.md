# Guardián de Batería

App Android que vigila la carga y suena una alarma cuando el teléfono, conectado al cargador,
llega al límite que elijas (50% a 100%). Funciona con la pantalla apagada.

## Cómo generar la APK (Windows)

1. Instala Android Studio: https://developer.android.com/studio
2. Descomprime este proyecto y, en Android Studio, elige File > Open y selecciona la carpeta `GuardianBateria`.
3. Espera a que termine la sincronización de Gradle. Si pide instalar "Android SDK Platform 36", acepta.
4. Menú Build > Build Bundle(s) / APK(s) > Build APK(s).
5. Cuando termine, pulsa "locate" en el aviso. El archivo es `app-debug.apk`
   (queda en `app/build/outputs/apk/debug/`).
6. Pásalo al teléfono, ábrelo y permite instalar apps de esta fuente.

También puedes conectar el teléfono por USB con la depuración USB activada y pulsar Run.

## Primer uso

1. Abre la app y pulsa "Activar vigilancia". Acepta el permiso de notificaciones.
2. Elige el límite (80%, 90%, 100% o el que prefieras).
3. Conecta el cargador. Al llegar al límite suena la alarma. Se detiene desde la notificación,
   desde la app o al desconectar el cargador.
4. Sube el volumen de alarmas. Si el sistema cierra la app, en Ajustes > Apps > Guardián de Batería >
   Batería elige "Sin restricciones".

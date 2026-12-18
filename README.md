# ALLAN UI — Apple TV-Inspired Launcher for Android TV

Launcher nativo ultra-liviano (~92 KB APK, ~30 MB RAM) diseñado para **Android TV y proyectores** (optimizado para dispositivos de 1.5–2 GB de RAM como XGIMI).

## Características
- **Efecto Glass Frost animado:** 4 orbes difuminados en movimiento orgánico que adaptan su paleta al color dominante de la app o serie enfocada, con velo translúcido y textura procedural de micro-grano esmerilado (`64 KB`, se pausa automáticamente al abrir apps -> **0% CPU** durante playback).
- **4 temas integrados:** *Glass Frost*, *Pure Cinema* (negro puro para máximo contraste en proyector), *Apple Midnight* y *Warm Studio*.
- **Sección superior Bento:**
  - **Tarjeta de Hora + Clima en vivo:** reloj minimalista, fecha y clima automático por ubicación (Open-Meteo, sin API keys) + telemetría sutil de Wi-Fi y RAM libre.
  - **Carrusel de Shows y Novedades:** *backdrops* 16:9 en tendencia desde Cinemeta (Stremio) con navegación manual (`◀` / `▶`) y apertura directa en Stremio (`OK`).
- **Tarjetas 16:9 estilo tvOS:** recorte redondeado por hardware (`ViewOutlineProvider`), física de foco con *overshoot*, elevación GPU (`setZ`) y grafo D-pad determinístico sin trabas.
- **Gestión de Favoritos:** mantené presionado `OK` (o tecla Menú) sobre cualquier app para fijarla/quitarla de Favoritos o abrir su información.

## Instalación rápida
Descargá `ALLAN-UI.apk` desde la sección **Releases** o desde `releases/ALLAN-UI.apk` e instalalo en tu Android TV (USB, Send Files to TV o `adb install -r ALLAN-UI.apk`).

Para dejarlo como launcher principal por ADB:
```bash
adb shell cmd package set-home-activity com.auratv.launcher/.HomeActivity
```

## Compilar desde el código fuente
Requiere JDK 17 (`JAVA_HOME`) y Android SDK con `platforms;android-34` y `build-tools;34.0.0` (`ANDROID_SDK_ROOT`):
```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1
```

# Limitaciones conocidas

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Limitaciones conocidas / posibles mejoras

- **Año/estado en el catálogo:** no es posible sin una petición de detalle por cada tarjeta (la API del
  catálogo no los trae). Solo se muestra el tipo. Una mejora sería carga perezosa por tarjeta visible.
  (El detalle de serie SÍ muestra "Estado · Año · Tipo" en el badge.)
- **Servidores con JS (Mega/UPNShare):** no reproducibles nativamente; reintroducir un WebView solo como
  fallback sería una opción.
- **URL de YourUpload de un solo uso + `streamCache`.** *(Mitigado: un fallo ya olvida la URL del
  embed —`markSourceFailed`— y las páginas de embed ya no pasan por la caché de disco, así que
  "Reintentar" vuelve a resolver con un token nuevo. Lo de abajo sigue valiendo cuando se vuelve a
  elegir YourUpload dentro de los 10 min tras haber SONADO —cambiar a otra y volver—: esa URL no ha
  fallado, así que sigue en `streamCache`.)* El `.mp4` que extrae YourUpload lleva un token
  que **cambia en cada scrape** (`vidcache.net:8161/a20260806<token>/video.mp4`) y redirige a
  `s410.vidcache.net:8166`. `extractStreamUrl` cachea la URL resuelta **10 min** (`STREAM_TTL`), así que
  volver a elegir YourUpload dentro de esa ventana puede entregarle a ExoPlayer un token ya muerto: no
  da error, simplemente no llegan bytes y a los 25 s salta el watchdog con "YourUpload no responde".
  Observado una vez en emulador; reproducirlo de nuevo en un episodio limpio funcionó a la primera.
  El arreglo sería no cachear los servidores con token de un solo uso (o cachear con un TTL mucho más
  corto que el del resto).
- **Estado en config-change (rotación):** los fragments no guardan `selectedDay`/scroll en
  `onSaveInstanceState`. Irrelevante en TV (no rota), pero presente.
- **Sin logging de red** (ningún `HttpLoggingInterceptor`). Los ViewModels propagan errores con
  `it.message ?: "Error de red"` — el fallback es OBLIGATORIO: un `message == null` dejaría skeleton/spinner
  infinito porque los colectores hacen `err ?: return@collectLatest`.
- **Parsing JSON manual** con `org.json` (no kotlinx.serialization).
- **kapt (no KSP):** la migración a KSP requiere bajar el plugin gradle (no está cacheado offline).
- **Release sin R8:** `isMinifyEnabled=false`. La firma sale de `keystore.properties` (en la raíz,
  fuera de git); ⚠️ sin ese fichero el release sale **sin firmar** (`app-release-unsigned.apk`) y no
  se puede ni instalar — `tools/release.sh` para antes de publicar algo así.
- **Cobertura de tests mínima:** solo hay tests JVM de `SvelteKitDecoder`, `StreamUrlParser`, `VoeParser`,
  `ByseParser`, `EmbedParser`, `BackupCodec`, `AiringSchedule`, `MediaType`, `UpdateManifest`,
  `PlaybackPolicy`, `ThroughputMeter`, `AnimeImages` y `SourceSelector`. Nada de Room (haría falta `androidTest` o Robolectric), ni de ViewModels, ni de UI —
  en particular, cómo `PlayerActivity` conecta `SourceSelector` con el reproductor y el agrupado de
  `ServerAdapter` solo están verificados a mano en el emulador.
- **Stack ~2 años sin actualizar:** media3 1.3.1 (vs 1.10.x), Room 2.6.1, Kotlin 1.9.24, kapt en vez de
  KSP, `enableJetifier` activo sin ninguna dependencia de support-library que lo justifique. `targetSdk 34`
  ya no cumple el mínimo de Play. Subirlo es una cascada (compileSdk, Kotlin 2.x, KSP).

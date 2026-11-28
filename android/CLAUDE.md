# AnimeAV1 — Android TV app (contexto para Claude)

App de **Android TV (Leanback)** que scrapea `animeav1.com` para ver anime: inicio (continuar viendo),
catálogo, horario de emisión, listas personales y reproductor nativo. Kotlin, MVVM, Coroutines/StateFlow,
Room, media3 (ExoPlayer), Coil. `applicationId = com.animeav1`, `minSdk 21`, `targetSdk/compileSdk 34`.

> Hay un `../scraper.py` (Python) en la carpeta de arriba — componente aparte y **fuera del repo**
> (está en `.gitignore`: lo que se publica es la app). Este doc cubre solo `android/`.

---

## Documentación por área (LÉELA antes de tocar esa parte)

El detalle —por qué cada cosa es como es, qué se midió, qué se rompió antes— vive en `docs/`. Este
fichero solo lleva lo que hace falta en cualquier sesión. **Antes de cambiar un área, lee su doc
entero**: casi todas las reglas de abajo existen porque alguien las rompió.

| Si tocas… | Lee |
|---|---|
| `AnimeRepository`, parsers, servidores, `EmbedParser`, `MediaType` | `docs/site-and-streams.md` |
| `PlayerActivity`, `SourceSelector`, `PlaybackPolicy`, panel de servidores | `docs/player.md` |
| `MainActivity`, barra lateral, Inicio/hero, foco, BACK, intro, salir | `docs/navigation.md` |
| Tarjetas, rejillas, ficha de serie, búsqueda, dimens/colores | `docs/ui-conventions.md` |
| Room, `LocalRepository`, perfiles, copias de seguridad, migraciones | `docs/data-and-profiles.md` |
| OTA, `tools/release.sh`, icono/banner, Watch Next | `docs/release-and-tv.md` |
| Qué falta o está mal a propósito | `docs/limitations.md` |

### Reglas que no se negocian (resumen; el porqué está en cada doc)

- **Estado local:** los DAOs son privados de `LocalRepository`; TODA consulta filtra por `profileId`;
  las reglas (promoción de listas, progreso) viven UNA vez en el repositorio, nunca en una Activity.
- **Migraciones Room:** reales y no destructivas en release (`fallbackToDestructiveMigration` solo en
  debug). Cambiar una PK = recrear la tabla y copiar con columnas explícitas.
- **Copias:** el fichero referencia perfiles por `uuid`, nunca por `id`; `decode` lee los formatos 1–3.
- **Firma:** release con `~/animeav1-release.jks` (cert `2fab1c96…e466`). Perderla = ninguna TV
  actualiza. Comprobar el certificado antes de publicar.
- **Streams:** Voe nunca por el scraper genérico (señuelo de Big Buck Bunny); el nombre del servidor
  NO identifica un embed (compara `EmbedServer` por identidad); `Sec-Fetch-Site: same-origin` en Zilla;
  todo lo que lleva a una URL de vídeo va por `streamClient` sin caché de disco y con tope total.
- **Preferencias de fuente:** solo se guardan con `fromUser` y al llegar a READY; el fallback nunca
  escribe preferencias.
- **Foco (D-pad):** un overlay visible NO aísla el foco (`FOCUS_BLOCK_DESCENDANTS`); nunca apuntar
  `nextFocus*` a una vista GONE; una lista vacía no puede ser focusable; `selectTab` con `commitNow`.
- **Abrir ficha:** siempre `startActivity(SeriesActivity)`, nunca `replace` en `fragment_container`.
- **Recortes:** no poner `clipChildren="false"` en contenedores de tarjetas; hueco propio con padding
  (+ márgenes negativos si hay que alinear).
- **Seguridad:** `WatchNextActivity` es la única exportada además de la de entrada y valida contra la
  base de datos lo que trae el intent.
- **Tests:** las mitades PURAS (`*Parser`, `SourceSelector`, `ServerLabel`, `SeriesCta`,
  `WatchNextPlan`, `Recommendations`, `ContinueText`…) llevan tests JVM; lo que es foco y UI se verifica
  en el emulador.
- **Docs:** al cambiar una regla de un área, actualiza su `docs/*.md` (no este fichero, salvo que sea
  una regla de esta lista).

## Build y prueba (entorno de este equipo)

- **macOS.** No hay JAVA_HOME global ni `java` en el PATH: usa el JBR de Android Studio.
  `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`. SDK en
  `~/Library/Android/sdk` (es lo que debe decir `sdk.dir` en `local.properties`, que **no** se
  commitea). `platform-tools` para `adb`.
- **Compilar:** `JAVA_HOME=... ./gradlew :app:assembleDebug`. **Sin `--offline`**: las dependencias
  no están cacheadas en este equipo (la primera build necesita red).
- **Tests:** `./gradlew :app:testDebugUnitTest` (JVM, sin emulador). **Lint:** `./gradlew :app:lintDebug`
  — `abortOnError = true`, así que un `NewApi` por encima de `minSdk` rompe la build en vez de crashear
  en el salón de alguien. `assembleRelease` ejecuta `lintVitalRelease`, así que también depende de esto.
- **Emulador:** AVD `Television_4K` (API 36, 3840×2160), imagen Play Store → no root. ⚠️ Si el reloj
  se queda desfasado (se vio 30 días atrás), TODA petición a animeav1 falla con **"Chain validation
  failed"** —su certificado aún no era válido en la fecha del emulador— y la app lo enseña tal cual.
  Sin root sí se puede fijar: `adb shell cmd time_detector suggest_network_time --elapsed_realtime
  <uptime ms> --unix_epoch_time <epoch ms del host> --uncertainty_millis 1000` (sin el último argumento
  esta imagen lo rechaza); `cmd time_detector clear_network_time` lo deshace.
- **⚠️ Gotcha de firma:** `adb install -r` suele fallar con `INSTALL_FAILED_UPDATE_INCOMPATIBLE`
  (la versión instalada por Android Studio se firma con otra clave). **Solución:** `adb uninstall com.animeav1`
  y luego `adb install ...`. Esto **borra los datos locales** (Room) del emulador — normal en pruebas.
- **⚠️ Vídeo "glitcheado" en el emulador:** los streams suelen ser **AV1**; el decoder AV1 *por software*
  del emulador produce artefactos. **No es un bug** — en una Android TV real con hardware AV1 se ve limpio.
- **Verificar UI:** `adb shell uiautomator dump` + `adb shell screencap`. El dump de foco a veces va
  desfasado por timing; confirma con screenshot. Los items de RecyclerView no tienen id (su raíz),
  así que en el dump aparecen sin `resource-id`.

---

## Arquitectura

```
data/
  AnimeRepository.kt    object singleton; OkHttp + scraping + cachés en memoria (LruCache(128) + TTL)
  SvelteKitDecoder.kt   resuelve el formato __data.json "aplanado" de SvelteKit
  StreamUrlParser.kt    mitad PURA de la resolución de stream (regex + transform Zilla +
                        secFetchSite + ¿es una playlist?), sin red ni Android
  VoeParser.kt          mitad PURA de Voe: stub → redirección JS → payload ofuscado; ver "Voe"
  ByseParser.kt         mitad PURA de Byse: URLs de su API, reto, token y descifrado AES-GCM;
                        ver "Byse"
  BysePow.kt            mitad PURA: la prueba de trabajo de Byse (su hash propio y la búsqueda
                        repartida entre hilos)
  EmbedParser.kt        mitad PURA de la lectura de servidores del episodio: resuelve el nodo
                        `embeds` a List<EmbedServer> con AMBAS pistas (SUB+DUB) etiquetadas
  BackupCodec.kt        mitad PURA del formato de copia de seguridad (JSON ⇄ las 3 tablas)
  AiringSchedule.kt     mitad PURA del cálculo del PRÓXIMO episodio (ancla + cadencia); ver abajo
  MediaType.kt          mitad PURA que DEDUCE el tipo (el sitio llama "TV Anime" hasta a las
                        películas); ver "El tipo que publica el sitio está mal"
  Recommendations.kt    mitad PURA del banner de recomendadas de Inicio: cómo se intercalan las
                        fuentes y los topes (ver "Banner de recomendadas")
  AnimeImages.kt        mitad PURA: las URLs del CDN (portada, backdrop y MINIATURA por episodio),
                        que son convenciones y no datos de la API
  UpdateManifest.kt     mitad PURA del OTA: leer update.json y decidir si hay algo que ofrecer
  UpdateRepository.kt   descarga del manifiesto y del APK, con verificación SHA-256
  ApkInstaller.kt       instalación vía PackageInstaller (+ InstallResultReceiver)
  UpdateChecker.kt      cuándo se mira (intervalos) y contra qué URL
  BackupStore.kt        dónde vive el fichero de copia: MediaStore + buzón (ver "No perder los datos")
  LocalRepository.kt    dueño ÚNICO del estado local (listas, vistos, puntos de reanudación)
  ProfileManager.kt     dueño del perfil ACTIVO (SharedPreferences + StateFlow); ver "Perfiles"
  local/ (Room)         Entities.kt, Daos.kt, AppDatabase.kt
  model/Models.kt       Anime, Series, EpisodeRef, AudioTrack, EmbedServer, ScheduleItem, etc.
viewmodel/              BrowseViewModel, ScheduleViewModel, LocalViewModel, SeriesViewModel, PlayerViewModel,
                        HomeViewModel (filas de descubrimiento del Inicio; ver "Navegación"),
                        BannerViewModel (el banner de recomendadas, por perfil)
ui/
  MainActivity.kt       4 tabs (Inicio/Catálogo/Horario/MiLista) + contenedor de fragments
  home/ browse/ schedule/ mylist/ series/ player/   (browse/ incluye SearchActivity a pantalla completa)
  player/PlaybackPolicy.kt  mitad PURA de lo que depende de la fuente: tiempos de espera, búfer y
                        paciencia del watchdog de MP4Upload, orden por defecto (ver "MP4Upload")
  player/Av1Support.kt  si el aparato decodifica AV1 Main10 por HARDWARE (se mira al arrancar)
  player/SourceSelector.kt  mitad PURA de la selección de fuentes de un episodio: con cuál se
                        arranca, cuál sigue si falla, quién la eligió y qué viaja al siguiente;
                        `PlayerActivity` solo le cuenta lo que pasa y ejecuta los efectos
  player/ThroughputMeter.kt  mitad PURA: caudal de un stream contando solo el tiempo con una
                        transferencia abierta (el veredicto de caudal de MP4Upload)
  profile/              ProfilesActivity (selector + gestión), ProfileSettingsActivity (ajustes del
                        perfil: perfiles + copia), ProfileAdapter, ProfileAvatars
  backup/               BackupActivity (exportar / importar)
  update/               UpdateActivity ("Hay una versión nueva" → descarga → instala)
AnimeApp.kt             Application; AnimeRepository.init(); appScope (ver más abajo)

app/src/test/            tests JVM puros (JUnit4), 234 en total. Fixtures REALES capturados del
                         sitio en test/resources/: catalogo__data.json, mp4upload-embed.html,
                         episodio__data.json (dandadan ep.1 — el único con SUB *y* DUB; captura
                         del 2026-09-24, ya con Voe y Byse) y las dos páginas de Voe
                         (voe-embed.html, el stub; voe-player.html, la real, recortada y con la
                         IP/ASN de quien la capturó sustituidos), y byse-playback.json (una
                         respuesta real de `playback` de Byse, descifrada, con el ASN quitado y
                         vuelta a cifrar con su misma clave: conserva los 30 trozos y señuelos).
                         Cubren SvelteKitDecoder, StreamUrlParser, EmbedParser, VoeParser,
                         ByseParser/BysePow (con vectores del JS original y dos retos reales), MediaType,
                         SourceSelector (la selección de fuentes, sin Activity),
                         UpdateManifest y BackupCodec (incluido
                         que un backup del FORMAT 1 se siga importando, y que un FORMAT 3 SIN el
                         campo aditivo `prefs` siga entrando entero) — las piezas que más
                         veces se han roto. `org.json:json` está como testImplementation porque
                         el org.json de android.jar es un stub que lanza excepción.
```

Nota: la UI usa **RecyclerView + adapters** (`*Adapter.kt`). Los restos de la versión Leanback anterior
(varios `*Presenter.kt`, `ScheduleActivity`, `LoginActivity`, `SearchDialogFragment` y sus layouts) se
**eliminaron**, junto con la dependencia `androidx.leanback`. El tema base pasó a `Theme.AppCompat.NoActionBar`
(antes `Theme.AppCompat.Leanback`). Se conservan `<uses-feature android.software.leanback>` y
`LEANBACK_LAUNCHER` en el manifest para que la TV liste la app.

---

## Flujos de prueba útiles (adb)

```
# Catálogo→serie→agregar a lista:  tap poster → tap "Agregar a lista" → CENTER → tap "Por Ver"
# Reproducir:  serie → tap episodio → CENTER (auto-reproduce 1er servidor: HLS si responde; con
#              Zilla caído, "HLS no responde. Probando Voe…" en ~8 s y luego Voe)
# Inspeccionar Room:  adb exec-out run-as com.animeav1 cat databases/animeav1.db > /tmp/x.db
#                     (sin sqlite3 en el device; abrir con python sqlite3 en el host; tirar también -wal)
```

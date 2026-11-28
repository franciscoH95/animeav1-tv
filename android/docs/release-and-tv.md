# Publicación, icono y launcher de TV

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Actualizaciones OTA

La app se actualiza sola: mira un `update.json` publicado junto al APK, y si hay versión nueva la
ofrece, la descarga, **comprueba su SHA-256** e instala. Verificado de punta a punta en el emulador
(8/1.4.1 → 9/1.5.0, con perfiles, listas y vistos intactos).

**Publicar una versión: `tools/release.sh -n "Novedades"`** (repo público
`franciscoH95/animeav1-tv`, releases desde la v1.4.2). Antes, subir `versionCode`/`versionName` en
`app/build.gradle.kts` (commit `chore: versión X (versionCode N)`) y dejar el árbol limpio y
empujado: el script compila el release FIRMADO, comprueba la firma y que el APK no lleve la URL de
ejemplo, calcula el sha256, escribe el `update.json`, crea y empuja el tag `vX` y publica el release
con `animeav1.apk` + `update.json`. Las notas son las que ve el usuario en la TV: en castellano
llano, qué cambia para él, no los commits.
⚠️ **El script comprueba el certificado** antes de publicar (`EXPECTED_CERT` en `tools/release.sh`,
con `apksigner verify --print-certs`) y para si no es el de siempre, `2fab1c96…e466` (ver "No perder
los datos" §3): con otra firma ninguna TV podría actualizar y el daño ya estaría publicado. Antes había
que hacerlo a mano. Si algún día se rota la clave a propósito, hay que cambiar esa constante.

**De dónde se lee.** `BuildConfig.UPDATE_MANIFEST_URL`, que `app/build.gradle.kts` compone con la
propiedad `githubRepo` de `gradle.properties`:
`https://github.com/<repo>/releases/latest/download/update.json`. ⚠️ Esa URL **no cambia al publicar
una versión nueva**: GitHub siempre resuelve `latest` al release más reciente, así que la app no
necesita saber qué versión existe para preguntar por ella. Sin `githubRepo` la URL lleva
`TU-USUARIO` y `UpdateChecker` no comprueba nada (el script se niega a publicar un APK así).

**El manifiesto** es pequeño y aditivo (`versionCode`, `versionName`, `apkUrl`, `sha256`,
`sizeBytes`, `notes`, `minSdk`). ⚠️ `UpdateManifest.parse` descarta el fichero ENTERO si algo no
cuadra —`versionCode` a 0, `apkUrl` que no sea http(s), un `sha256` que no sean 64 hex— en vez de
rellenar con valores por defecto: el resultado de creerse un dato a medias aquí es instalar un APK,
la operación menos reversible de la app. Se compara por `versionCode` y **nunca** por `versionName`
("1.10.0" es posterior a "1.9.0" pero menor alfabéticamente), y `minSdk` se mira ANTES de descargar
para no bajarse 9 MB que el aparato no puede instalar.

**Trampas que costaron una sesión, y que están resueltas:**

- ⚠️ **Los sellos de "ya he mirado" se escriben DESPUÉS de la petición, nunca antes.** Al arrancar,
  `MainActivity` se resume un instante antes de que el selector de perfiles se ponga encima, así que
  la primera comprobación se cancela a media petición. Sellando antes, esa comprobación fantasma se
  apuntaba el día entero y la de verdad —la de justo después de elegir perfil— se encontraba con que
  "ya se había mirado hoy": medido en el emulador, **el aviso no salía nunca**. Hay dos ventanas: 24 h
  tras leer el manifiesto y 30 min tras un fallo (la TV puede estar sin red justo entonces).
- ⚠️ Por lo mismo, `UpdateRepository` **relanza la `CancellationException`** en vez de convertirla en
  "no hay manifiesto": quien llama tiene que poder distinguir "he mirado y no hay nada" de "ni he
  llegado a mirar".
- ⚠️ La comprobación va en `repeatOnLifecycle(RESUMED)` y no en `onCreate`: resumido = el usuario
  está de verdad en la app, no detrás del selector de perfiles.
- ⚠️ **Cliente HTTP propio**, no el de `AnimeRepository`: aquel fuerza `max-age=300` sobre toda
  respuesta correcta, o sea que serviría un manifiesto rancio durante cinco minutos —justo el fichero
  cuyo trabajo es decir la verdad ahora— y guardaría cada APK de 9 MB en su caché de disco.
- ⚠️ Desde API 26 el permiso `REQUEST_INSTALL_PACKAGES` **no basta**: el usuario tiene que autorizar
  la app en "instalar apps desconocidas" (`canRequestPackageInstalls`), y se concede **por
  aplicación**. Se comprueba ANTES de descargar, porque si no la sesión se rechaza al final, tras
  bajarse el APK entero y sin decir por qué. En una TV se abre `ACTION_MANAGE_UNKNOWN_APP_SOURCES`
  (comprobado: sale la pantalla del sistema con la app en la lista).
  ⚠️ **Y el motivo se queda ESCRITO en la pantalla, con el botón cambiado a "Dar permiso".** Antes
  era un Toast y un `startActivity` dentro de `runCatching`: si el intent no lo resolvía nadie —pasa
  en TV de fabricante— el aviso se iba solo a los segundos y no ocurría nada más, así que desde el
  sofá la app "no hacía nada" al pulsar Actualizar. Si la pantalla de ajustes no existe se explica el
  camino a mano (Ajustes → Aplicaciones → Acceso especial) en vez de fingir que se abrió. Al volver,
  `onResume` vuelve a mirar: si ya está concedido, el aviso desaparece y el botón vuelve a
  "Actualizar" — sin eso, quien acaba de dar el permiso se encuentra la pantalla igual que la dejó.
- ⚠️ `STATUS_PENDING_USER_ACTION` **no es un error**, es el caso normal: `InstallResultReceiver`
  tiene que lanzar el intent de confirmación que devuelve el sistema. Sin eso la instalación se queda
  esperando y desde fuera parece que "Actualizar" no hizo nada.
- ⚠️ El `PendingIntent` de la sesión va con `FLAG_MUTABLE` desde API 31: el sistema RELLENA sus
  extras, e inmutable Android 12+ lanza al crearlo.
- Los botones de la pantalla se **esconden** mientras descarga, no se deshabilitan: deshabilitados
  dejan de ser focusables y el foco se escaparía (mismo motivo por el que el reproductor atenúa sus
  botones de episodio en vez de deshabilitarlos).

**Probarlo en local sin publicar nada** (es como se verificó):

```
# 1. APK "nuevo": sube versionCode/versionName, compila, y guárdalo con su sha256
#    (debe ir firmado con la MISMA clave que el instalado; en debug ya coincide)
# 2. update.json apuntando a http://10.0.2.2:8000/animeav1.apk  (10.0.2.2 = el host, desde el emulador)
cd /tmp/ota && python3 -m http.server 8000 &
./gradlew :app:assembleDebug -PupdateUrl=http://10.0.2.2:8000/update.json
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell run-as com.animeav1 rm -f shared_prefs/updates.xml   # olvida el "ya miré hoy"
```

**Apartado "Actualizaciones"** (`ui/update/UpdateSettingsActivity`, desde Ajustes del perfil): qué
versión hay instalada, botón para **buscar a mano** y las **novedades**. Existe porque el aviso
automático solo salta cuando hay algo nuevo y como mucho una vez al día: sin esta pantalla no había
forma de preguntar "¿hay actualización?" ni de leer qué traía la versión que ya está instalada — quien
acababa de actualizar se quedaba sin saber qué había cambiado.

- ⚠️ Aquí NO se respeta el intervalo de `UpdateChecker`: ese existe para no gastar red sola en cada
  vuelta a Inicio, no para hacer esperar a quien pregunta.
- Las notas se enseñan en los **dos** casos. El manifiesto describe siempre la última versión
  publicada, así que estando al día son las de la que ya tienes.
- Muestra también **la versión de Android del aparato**, y no es un adorno: qué se puede hacer con
  los permisos de almacenamiento y de instalación depende de esa cifra, y es lo primero que hay que
  saber cuando algo no aparece donde debería.


---

## Icono y banner de TV

Logo: una **«A» geométrica cuyo hueco interior es un botón de play** (AnimeAV1 + "ver"), en la
paleta de la app (A en degradado `#D6CCFF`→`#7B6CF6`, play blanco, fondo `#3A2A86`→`#141018`).

- `drawable-v26/ic_launcher.xml` es un **icono adaptativo** (`ic_launcher_background` +
  `ic_launcher_foreground`, vectores con degradado). El primer plano escala a 0,76 para que las
  puntas de la A queden dentro del círculo de 66 que recortan los launchers.
- `drawable/ic_launcher.xml` es la variante para API < 26, con colores **planos**: los degradados
  en un vector son de API 24 y por debajo la A no se pintaría.
- ⚠️ **El banner (`tv_banner`) es un PNG generado**, no un vector: un vector de Android no puede
  escribir texto y el banner de TV debe llevar el nombre de la app. Se rehace con
  `python3 tools/icon/render_banner.py` (Pillow + Avenir Next de macOS), que escribe
  `drawable-xhdpi` (640×360) y `drawable-xxxhdpi` (1280×720). La geometría del logo está
  duplicada en el script y en `ic_launcher_foreground.xml`: si cambia, en los dos.
- Al probar en el emulador, el launcher de TV **cachea el banner**: tras `adb install` sigue
  enseñando el viejo hasta `adb shell am force-stop com.google.android.tvlauncher`.

## "Seguir viendo" en el launcher de Android TV (Watch Next)

*Continuar viendo* se publica en la fila **Play Next / Seguir viendo** de la pantalla de inicio de la
tele, como Netflix: se reanuda sin abrir la app (verificado en el emulador: tarjeta con el fotograma y
la barra de progreso, y CENTRO abre el reproductor en el episodio con la app cerrada).

- `data/WatchNextPlan` (mitad PURA, con tests) decide qué insertar, actualizar y borrar; la clave de
  cada fila es `perfil/serie`. Como mucho `MAX` (10). ⚠️ Una fila que el **usuario quitó** del
  launcher (`browsable = 0`) no se vuelve a poner mientras la serie siga en la lista: lo contrario
  sería ignorar lo que acaba de pedir. Al cambiar de perfil se borran las del perfil anterior.
- `data/WatchNextPublisher` habla con el proveedor (`androidx.tvprovider`). Solo API 26+, sin
  permisos (una app escribe sus propias filas) y todo en `runCatching` con log `WatchNext`: la fila
  es un extra, nunca un motivo para que algo falle. ⚠️ `adb shell content query` sobre
  `watch_next_program` dice "No result found" aunque haya filas: el proveedor solo enseña a cada app
  las suyas. Para comprobarlo, el log o la pantalla de inicio.
- Lo arranca `AnimeApp.startWatchNextSync`, en su propio scope de IO (no en `appScope`, que es de un
  hilo y serializa el progreso). ⚠️ El progreso se guarda cada 5 s: solo se publica cuando cambia lo
  que el launcher enseña (serie, episodio, minuto) y con `debounce` de 3 s.
- ⚠️ **`ui/WatchNextActivity` es la única actividad EXPORTADA aparte de la de entrada** (el launcher
  es otra app). No se fía del intent: solo lleva `animeav1://watchnext/<perfil>/<serie>`, y lo que se
  reproduce sale de la BASE DE DATOS —el *Continuar viendo* de ese perfil—. Con una URI inventada,
  un perfil o una serie que no están, abre la app normal (verificado con cuatro URIs falsas).
- El intent del reproductor para reanudar es UNO (`ui/player/ContinueIntent.continueIntent`): lo usan
  la fila de Inicio y esta actividad.

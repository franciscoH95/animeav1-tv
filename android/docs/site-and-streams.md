# El sitio y la resolución de servidores

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## El sitio: formato de datos (clave)

`animeav1.com` es un sitio SvelteKit. Los datos se sacan de los endpoints `__data.json`:

- Catálogo:  `/catalogo/__data.json?page=N&search=&category=&genre=&status=&order=`
  (`order=score` = mejor valorados; verificado contra el sitio. `CatalogFilter.order` queda **fuera**
  de `isEmpty` a propósito: ordenar no es filtrar, así que no debe encender el chip "Quitar filtros")
- Serie:     `/media/<slug>/__data.json`
- Episodio:  `/media/<slug>/<number>/__data.json`  → de aquí salen los `embeds` (servidores)
- Horario:   (lo maneja `ScheduleViewModel`/repo)

El JSON es un **array aplanado con índices**: cada objeto referencia otros nodos por su posición en el
array. `SvelteKitDecoder.decode(json, rootKey)` lo resuelve a un `JSONObject` usable. User-Agent fijo
(Firefox) en todas las peticiones; `usesCleartextTraffic=true` por si algún stream va por HTTP.

**El catálogo NO trae año ni estado** — solo `id, title, slug, synopsis, category{name}`. El `category`
es el **tipo** ("TV Anime"/"Película"/"OVA"/"Especial"). Año/estado solo están en el detalle de la serie.

### ⚠️ El tipo que publica el sitio está mal, y el tipo se DEDUCE (`data/MediaType.kt`)

`category` dice "TV Anime" para **casi todo**: de las 1000 fichas del catálogo, exactamente **una**
está marcada como "Película", dos como OVA y una como Especial (medido con
`/catalogo/__data.json?category=pelicula|ova|especial`). Así que *One Piece Film: Red* o *Digimon
Adventure: Last Evolution Kizuna* —un solo episodio de 94 minutos— salían como serie. **No es un
fallo de la app**: la web del sitio también las enseña como "TV Anime" y su JSON trae
`category:{name:"TV Anime"}` junto a `runtime:94`.

`MediaType.refine` corrige el tipo, y **solo cuando la evidencia es inequívoca** — hoy el error de
origen es inofensivo (todo dice lo mismo), mientras que pasarse de listo afirmaría algo falso de una
obra concreta:

1. **Lo dice el título** (romaji o el `aka` español): "Movie", "Film", "Película". Verificado sobre
   los 1000 títulos del catálogo: casan 32 y las 32 son películas de verdad (*Chainsaw Man Movie:
   Reze-hen*, *Spy x Family Movie: Code: White*, *Versailles no Bara (Movie)*…), **cero falsos
   positivos**.
2. **Un ÚNICO episodio de ≥70 min** que no esté en emisión. Rescata a las que no lo dicen en el
   nombre (Kizuna 94', *Dragon Ball Super: Broly* 100', *Kingsglaive* 115').

⚠️ El umbral es 70 y no 60: por debajo empiezan los **especiales y OVAs** de un capítulo largo, que
no son películas (*Ensa no Edinburgh* 52', *Grisaia: Caprice no Mayu 0* 47', *Cocoon* 60'). Las
películas cortas de ese rango —las de Dragon Ball Z, 46'-51'— ya las caza la regla del título. Y se
exige no estar **en emisión** porque una serie recién estrenada tiene `episodesCount == 1` y puede
abrir con un episodio doble.

⚠️ **Si el sitio dice algo distinto de "TV Anime", se le cree** y no se toca: es su único dato
deliberado. Y ⚠️ **el catálogo solo puede aplicar la regla del título**, porque no trae `runtime` ni
`episodesCount` (la misma limitación que con el año y el estado): Kizuna sale como "TV Anime" en la
rejilla y como "Película" en su ficha. La ficha es la que manda, y es la que se guarda en
`favorite_series`, así que Mi Lista enseña el tipo bueno.

---

## Resolución de servidores/streams (lo más frágil)

`AnimeRepository.getEmbeds(slug, n)` devuelve `List<EmbedServer>` (server, url, **audio**).
`extractStreamUrl(embedUrl)` convierte la URL del embed en una URL **directa** `.mp4`/`.m3u8`
reproducible por ExoPlayer:

- **HLS (Zilla)** → transform directo: `player.zilla-networks.com/play/<id>` ⇒ `/m3u8/<id>` (id de 32 chars).
  Sin JS, sin token. Fue el más fiable hasta que se cayó (ver abajo). ⚠️ **Casi no hay priorización
  por proveedor en código**: el reproductor toma el **índice 0** de lo que devuelve el sitio (o el
  `preferredServer`/`preferredAudio` heredados del episodio anterior), saltándose lo que ha fallado
  hace poco, con DOS excepciones (`PlaybackPolicy.rank`): **Byse va primero en todos los aparatos**
  (ver "Byse") y MP4Upload va delante del resto en los que tienen AV1 por hardware (ver "MP4Upload").
  ⚠️⚠️ **La playlist NO basta: los segmentos exigen `Sec-Fetch-Site: same-origin`.** El Cloudflare que hay
  delante del CDN devuelve **403** a cada `/segs/<id>/NNN.html` cuyo request no traiga esa cabecera con ese
  valor **literal** (`same-site`, `cross-site`, `none` o cualquier otro → 403), mientras que `/m3u8/<id>` sí
  pasa sin ella. El síntoma NO es un error de red: media3 carga la playlist, no recibe ni un segmento y se
  queda en `STATE_BUFFERING` para siempre hasta que el watchdog lo mata con "HLS no responde". Se manda en
  `initPlayer()` vía `setDefaultRequestProperties`, con el valor calculado por
  `StreamUrlParser.secFetchSite(url, referer)` (se calcula de verdad en lugar de mentir: para Zilla los
  segmentos van al mismo host que el embed). Los segmentos son **fMP4 (AV1) con extensión `.html`** —
  disfrazados a propósito; media3 los reconoce por sniffing, no por extensión ni Content-Type.
  ⚠️⚠️ **Zilla está CAÍDO desde ~2026-09-21** (última captura buena en Wayback: 21-sep 05:52 UTC). Su
  origen no contesta: Cloudflare da **522** a los ~20 s a TODO (playlist, `/play`, la raíz, un id
  inventado), desde 25 nodos de 4 continentes y por dos colos distintos — no es un bloqueo nuestro. No
  cambió la URL: el JS de su propio reproductor (aún en la caché de Cloudflare) construye exactamente
  `/m3u8/<id>`, y la web de animeav1 incrusta el mismo iframe, así que allí tampoco funciona. Solo se
  sirven segmentos viejos que Cloudflare tenía en caché, y sin playlist no sirven de nada. El sitio
  sigue poniendo HLS el primero de cada pista. Si vuelve, funciona sin tocar nada.
  ⚠️ **Y desde ~2026-09-25 el sitio ya ni lo lista**: HLS (Zilla) y Mega han desaparecido de los 86
  episodios muestreados (diff de dandadan ep. 1 contra el fixture: solo faltan esas dos entradas), así
  que hoy el primer servidor reproducible de cada pista es Voe. El fixture `episodio__data.json` (del
  09-24) todavía los trae.
  ⚠️ **Por eso `resolveZilla` comprueba la playlist antes de darla por buena** (`playlistAnswers`: GET
  con las cabeceras del reproductor —`Accept: */*`; ⚠️ el interceptor global del cliente solo pone su
  `application/json,*/*` si la petición no trae `Accept`: antes lo REEMPLAZABA (`header()` pisa) y la
  comprobación nunca mandaba lo que pedía—, tope TOTAL de 8 s y exige 200 + `#EXTM3U`, `StreamUrlParser.looksLikePlaylist`). El tope es más
  estricto que media3 (8 s de conexión + 8 de lectura por intento, con reintentos) a propósito: un
  Zilla vivo pero lentísimo se daría por caído, y lo único que cuesta es el orden. Antes la "resolución" era un cambio de texto que no fallaba
  NUNCA: con Zilla caído media3 cortaba cada intento a los 8 s (timeout de lectura por defecto, sin
  llegar a ver el 522), reintentaba, y solo el watchdog lo mataba a los 25 s — en CADA episodio, porque
  HLS va el primero. Ahora falla al resolver, como cualquier otra fuente, y el fallback salta en ~8 s.
  Con Zilla vivo cuesta una petición pequeña más antes de reproducir.
- **Voe** (`voe.sx`, aparece en septiembre de 2026 en TODOS los episodios y en las dos pistas; en DUB
  a veces DOS entradas con URLs distintas que resuelven al MISMO fichero — el panel enseña dos filas
  "Voe" iguales, y `series_prefs` solo guarda el nombre, así que elegir la segunda reabre la primera) → **H.264 High de 8 bits** (720p, MPEG-TS) + AAC: el formato que mejor
  decodifica cualquier aparato de los que ofrece el sitio. Dos páginas (`VoeParser`, mitad pura, y
  `AnimeRepository.resolveVoe`, que sigue hasta 3 saltos):
  1. `voe.sx/e/<id>` es un **stub** que redirige por JavaScript (`window.location.href = '…'`) a un
     dominio **rotatorio** (`jamesbornmain.com` cuando se miró). No hay 3xx: OkHttp se queda en el stub.
  2. La página real lleva la config del reproductor en `<script type="application/json">["…"]</script>`:
     ROT13 → quitar el relleno (`@$ ^^ ~@ %? *~ !! #&`) → base64 → cada carácter −3 → invertir → base64
     → JSON. De ahí `source` (el `master.m3u8`), y si no, el mp4 de `fallback` y luego `direct_access_url`.
  ⚠️⚠️ **La página real trae un SEÑUELO**: `var source='https://test-videos.co.uk/…/Big_Buck_Bunny…mp4'`,
  un clip AV1 de 10 s que SÍ se reproduce, y `directUrlFrom` lo encuentra antes que nada. Por eso Voe
  **nunca** pasa por el scraper genérico (va en su propia rama de `extractStreamUrl`, ANTES del `else`):
  si alguien lo "simplifica" siguiendo la redirección y reutilizando `directUrlFrom`, la app pone otro
  vídeo sin ningún error y a los 10 s `STATE_ENDED` lo marca como visto. Hay un test para eso. Y por si
  el sitio enlazara un día el dominio rotatorio en vez de `voe.sx` (que es lo único que reconoce
  `VoeParser.handles`), el camino genérico tampoco se fía del host: `StreamUrlParser.streamFromEmbedPage`
  reconoce la página de Voe **por su contenido** (`VoeParser.isPlayerPage`) y entonces solo vale el
  payload. Si Voe cambia la ofuscación, `streamFrom` devuelve null y el fallback sigue en ~0,5 s.
  La URL va atada a la IP y al ASN de quien la pidió y caduca a las 4 h (`e=14400`): los 10 min de
  `STREAM_TTL` quedan por dentro. No exige `Referer` (se manda el de `voe.sx`, como a todos).
- **MP4Upload** → el `.mp4` está en texto plano en el HTML del embed. **Requiere `Referer: mp4upload.com`**
  (con otro referer el CDN da 403 HTML). ⚠️ El regex DEBE anclar la extensión al final
  (`...\.mp4(?=["'\s<>]|$)`); si no, `.mp4` casa con el **dominio** `mp4upload.com` y extrae el `.js` del player.
  Es indiferente a las cabeceras `Sec-Fetch-*` (verificado: 206 con y sin ellas). Es **AV1 Main de
  10 bits** 1080p24 (`av01.0.08M.10`, leído del `av1C`), ~1,3 Mbit/s de media, `moov` al principio
  (0,7-1,3 MB). (Los episodios de Kakkou no Iinazuke S2 medidos después: 0,72-1,04 Mbit/s de media.)
  **Cómo carga, medido (2026-09-24, 86 episodios):** cada fichero vive en UN nodo (`a3` o `a4`, ~mitad
  y mitad; el mismo camino en otro nodo da 404). `a4` contesta al TLS en ~0,8 s siempre y arranca en
  ~6 s de mediana. `a3` va a **rachas**: a ratos igual de rápido, y durante largos periodos tarda
  **8-42 s** en responder al handshake (mediana de 14,8 s en 40 min medidos) —el TCP entra en 0,26 s y
  un HTTP plano al mismo puerto también espera: es una cola del servidor, no criptografía; ni reanudar
  la sesión TLS, ni otro cifrado, ni abrir varias conexiones a la vez lo acortan—. Además `a3` **frena
  las transferencias ya en marcha** (80-100 kB/s a trompicones al principio), así que su `moov` puede
  tardar ~17 s aunque el handshake haya sido rápido. Todos responden `Connection: close`: cada
  petición (el `moov`, cada salto, cada reconexión) paga su propio handshake. Caudal en `a4` ~2,6
  Mbit/s, justo para los ficheros de más bitrate. Y 11 de 86 embeds de Voe estaban muertos (404): en 9
  de esos episodios la única copia que funciona es MP4Upload en `a3`.
  **Y cambian de un momento a otro** (misma noche, 2026-09-24): aparece un tercer nodo, **`a1`** (TLS
  0,8 s, ~3 Mbit/s); `a4` contestó en 0,8 s pero sirvió **0,9 Mbit/s** —menos que lo que piden los
  ficheros en sus escenas movidas— y media hora después 4 Mbit/s; `a3` tardó **39 s** en el handshake y
  luego sirvió 0,1-1,3 Mbit/s. Por eso nada de esto se decide una vez: se MIDE en cada stream (ver el
  veredicto de caudal abajo).
  ⚠️⚠️ **En Android el handshake TLS lo acota el tiempo de LECTURA**, no el de conexión (la okhttp de la
  plataforma pone `setSoTimeout(readTimeout)` antes de `startHandshake`), y media3 trae 8 s: en cada
  racha de `a3` todos los intentos morían a los 8 s y MP4Upload **no llegaba a sonar nunca** (el
  watchdog lo mataba a los 26 s). Lo que hace la app ahora, todo solo para `*.mp4upload.com`
  (`PlaybackPolicy`):
  - **Lectura de 45 s** (el peor handshake medido: 41,9 s). Verificado en el emulador con `a3` en racha
    (handshake de 21 s): elegido a mano, suena a los ~46 s; antes, fallo seguro.
  - **Búfer de 120 s** (mínimo = máximo, como los de media3: con hueco el cargador dejaría de leer la
    única respuesta larga y el servidor la cerraría), **tope de 32 MiB** y **30 s hacia atrás** desde
    el clave, para que una reconexión (hasta ~90 s en el peor caso) no llegue a vaciarlo y ⏪10 s no
    abra otra conexión.
  - ⚠️ **NO sirve poner `SeekParameters.PREVIOUS_SYNC` antes de `prepare()`** para que el salto
    inicial (reanudar, cambiar de servidor a mitad) caiga en el clave anterior: media3 1.3.1 solo los
    aplica en `seekToInternal` con el periodo ya preparado, y la posición inicial llega luego a
    `ProgressiveMediaPeriod.selectTracks` → `seekToUs` exacto. Se probó, se "midió" una mejora que
    resultó ser ruido, y la revisión lo desmontó leyendo el código; además hacía que un ⏩ durante la
    carga se pegara al clave anterior. Hacerlo bien exige retrasar el salto a `onTracksChanged` (y
    no borrar el punto de reanudación con un `saveProgress(0)` mientras tanto); con AV1 por hardware
    decodificar un GOP (≤10,4 s) es rápido, así que no se ha hecho.
  - Watchdog por **silencio de red**, con paciencia según quién lo puso (ver "Watchdog").
  - ⚠️ **Se castiga el NODO, no MP4Upload entero** (`noteSourceFailed(embed, streamUrl)` marca
    `aN.mp4upload.com`): marcando www.mp4upload.com, un tropiezo de `a3` mandaba al final también los
    ficheros de `a4`, que van bien. El nodo solo se sabe al resolver (~0,5 s), así que:
    - **`judgeMp4UploadNode`**: en el primer READY, si tardó más de 12 s en sonar, su nodo se apunta
      como lento aunque no haya fallado (el `moov` a trompicones de `a3`). Arrancar rápido ya NO le
      quita la marca: eso lo decide el caudal.
    - **Veredicto de CAUDAL (`judgeThroughput`; también para Byse, ver "Byse")**, una vez por stream: tras 5 s de transferencia
      ABIERTA (`ThroughputMeter`, que no cuenta lo que tarda cada conexión en abrirse: eso ya lo vigila
      el silencio de red), el nodo tiene que servir **1,5 × el bitrate medio del fichero** (tamaño de
      `Content-Range`/`Content-Length` ÷ la duración del player; mientras no se sabe, 1,6 Mbit/s fijos,
      `PlaybackPolicy.tooSlow`). ⚠️ Hacía falta porque un nodo que contesta rápido pero sirve poco (el
      `a4` de 0,9 Mbit/s) nunca se calla —el watchdog no lo ve— y corta a mitad de episodio. Si no
      llega: se marca el nodo y, salvo que el usuario lo haya pedido en este episodio o sea el último
      recurso, a la siguiente fuente **en el mismo punto** ("MP4Upload va muy lento ahora mismo.
      Probando Voe…"). Si llega (y no tardó en arrancar), se le quita la marca: así se nota cuando un
      nodo se recupera. Si lo pidió el usuario, sigue sonando y un aviso le dice que va lento y que
      puede elegir otra (⚠️ los toasts de Android 12+ se cortan en dos líneas: el texto está medido).
    - **`skipKnownSlowNode`**: un MP4Upload que resuelve a un nodo marcado se salta al instante —en
      ~1,3 s en vez de 8 s de silencio o 20-40 s de arranque—, salvo que el usuario lo haya pedido en
      ESTE episodio (`SourceSelector.insisted`) o sea el último recurso. ⚠️ **También si es la preferencia guardada
      de la serie**: la preferencia dice "MP4Upload cuando funcione", no "este fichero a cualquier
      precio". Con la regla anterior (no saltar lo que "eligió el usuario", preferencias incluidas) un
      episodio en `a3` dejaba "Cargando vídeo desde MP4Upload" **43 s** en pantalla (medido en la
      Philips de abajo). La preferencia no se toca: el fallback no la escribe.
    Los fallos al RESOLVER (la página del embed) siguen marcando www.mp4upload.com.
    Verificado en el emulador forzando AV1 por hardware (y, para la rama del caudal, inflando el
    margen): nodo bueno → suena en ~3 s y el veredicto lo da por bueno; `a3` en racha → "no responde"
    a los 9 s; otro episodio de `a3` → "va muy lento" a los 1,3 s, también tras cerrar la app; con
    MP4Upload como preferencia → igual, sin esperar; elegido en el panel → espera, se marca y avisa;
    único servidor del episodio → sigue; caudal insuficiente → a Voe en el mismo punto.
  Aun así, reanudar a mitad cuesta DOS conexiones (la del `moov` desde el byte 0 y la del salto): en
  un nodo rápido ~5-10 s en total, en una racha de `a3` bastante más.
  **Orden por defecto (`PlaybackPolicy.rank`):** detrás de Byse (que va primero en todos los aparatos),
  MP4Upload va PRIMERO solo si el aparato tiene
  decodificador **AV1 Main10 1080p por hardware** (`Av1Support`, que se mira en segundo plano al
  arrancar con `MediaCodecUtil` y el codec string explícito: media3 1.3.1 no deriva uno para AV1 al leer
  el MP4, así que por su cuenta no comprobaría los 10 bits). Sin hardware, el orden del sitio (Voe
  delante) y **las fuentes AV1 al FINAL** —MP4Upload y también Zilla, cuyos segmentos son AV1—: por
  software, 1080p de 10 bits va a tirones en una tele, o ni hay decodificador (solo audio). Con Zilla
  caído, esto además ahorra en esas teles los 8 s de probar HLS en el primer episodio.
  **Probado en un aparato real: Philips OLED706** (2021, `PH1M_EA_9970A`, MediaTek **MT5895**,
  Android 10 / API 29, heap 192 MB): declara `OMX.MTK.VIDEO.DECODER.AV1` (hasta 4096×2304 a 60), la
  detección da sí, MP4Upload sale primero y el vídeo se ve limpio. Lo que falló allí no fue el
  decodificador sino los nodos (ver arriba). Para leer una tele así: Opciones de desarrollador →
  Depuración USB y `adb connect <ip>:5555`. Según fuentes (sin probar) también tienen AV1 por
  hardware: Chromecast with Google TV HD (2022), Google TV Streamer, Fire TV 4K Max y 4K de 2ª gen;
  no: Chromecast with Google TV 4K (2020), ningún Nvidia Shield. El emulador solo tiene AV1 por
  software (`c2.android.av1-dav1d`), así que allí el orden no cambia. El fallo reciente sigue pesando
  más que el rango, y la preferencia guardada de la serie, más que todo.
- **Byse** (`byselapuix.com`) → **1080p en H.264 High de 8 bits** (`avc1.640028`), 3,4-4,9 Mbit/s de
  media (el `BANDWIDTH` de su playlist ES la media; algún segmento llega a ~11), TS de 10 s, UNA
  variante, sin cifrar. Es lo mejor del sitio: 2,25 veces los píxeles de Voe (que sale del mismo
  origen, a 720p y ~1 Mbit/s) y cualquier tele lo decodifica por hardware. Su CDN (SprintCDN, en
  Europa) sirvió 31-67 Mbit/s desde aquí. Está en todo lo subido desde julio de 2025 (55 de 86
  episodios muestreados, todos los que están en emisión), siempre junto a Voe. Estuvo **filtrado
  hasta la 1.5.10**; desde entonces va **primero en todos los aparatos**.
  El embed es el cascarón de una SPA; la URL sale de su API, en el MISMO host (`ByseParser` documenta
  el protocolo; `AnimeRepository.resolveByse` lo ejecuta):
  1. `POST …/api/videos/<code>/embed/captcha` → reto; 2. **prueba de trabajo** (`BysePow`); 3. `POST
  …/captcha/verify` → token; 4. `POST …/embed/playback` con `X-Captcha-Token` y `{"fingerprint":{}}` →
  `playback` cifrado AES-256-GCM; 5. descifrar → `sources[0].url` (un `master.m3u8`).
  - ⚠️ **La prueba de trabajo NO es SHA-256** aunque el servidor la llame `sha256-leading-zero-bits`:
    es una mezcla ARX propia (cuarto de ronda de ChaCha, búfer de 2 KiB). Vale CUALQUIER solución que
    cumpla, así que se reparte entre hilos (hasta 4). Si cambian la función, `verify` contesta **200**
    con `{"status":"error","reason":"pow_failed"}`, no un error HTTP.
  - ⚠️ **El token vale 30 min y para TODOS los vídeos** (su web lo guarda igual): la prueba de trabajo
    se hace dos veces por hora de maratón, no una por episodio. Con token guardado, resolver es UNA
    petición. Un 428 (token caducado) pide otro UNA vez.
  - ⚠️⚠️ **User-Agent: la URL del CDN va atada a la CLASE de UA** (escritorio frente a Android/iOS) con
    la que se pidió el `playback`; con la otra clase da **404**. Así que la API y el reproductor usan
    el MISMO (`AnimeRepository.userAgentFor(embed)`), y el interceptor global ya **no pisa** un UA que
    traiga la petición (antes hacía `header()`, que reemplaza). Es de clase **Android**, con la versión
    y el modelo reales: la app ES un aparato Android, y Byse le pone a esa clase una prueba **4 bits más
    fácil** (medido: 12 frente a 16 con el Firefox de escritorio del resto de la app).
  - **Medido en el emulador**: dificultad 12, 4 hilos, **83 ms**; resolver entero (reto + prueba +
    verificar + playback) **1,1 s**; con el token guardado el episodio siguiente arranca en <6 s
    contando la carga de la ficha. Estimado para una TV (MT5895, sin medir): a dificultad 16, ~0,4-2 s
    con 4 hilos.
  - ⚠️ **La dificultad sube por IP** si se piden muchos retos: en una hora de pruebas pasó de 16 a 20
    (16 veces más trabajo) y tardó en bajar. Por eso hay tope: `BYSE_BUDGET_MS` (12 s) para todo, de
    los que la prueba puede gastar hasta 9; si no llega, falla como cualquier fuente y el fallback pasa
    a Voe (y la marca de fallo deja a Byse detrás un rato).
  - ⚠️ **Se salta su atestación del aparato.** Su JS trae un cliente completo (reto, firma ECDSA,
    huella de canvas/WebGL/audio) cuyo resultado va en `fingerprint`; hoy el servidor solo exige que
    la clave exista. Mandarla vacía es aprovechar que aún no lo comprueban (decisión del dueño de la
    app). Si lo empiezan a exigir, el `playback` fallará y la app caerá a Voe sin más.
  - La clave AES son dos de 30 trozos (posiciones `v` y `31 − v`, `v` = `version`, aleatoria en cada
    respuesta; los otros 28 son señuelos de 24 bytes). Si cambian el reparto, la etiqueta GCM lo
    delata y se prueban los dos trozos de 16 bytes en ambos órdenes.
  - Caudal: pasa por el mismo veredicto que MP4Upload (lo que pide sale del `BANDWIDTH` × 1,5, que
    media3 1.3.1 sí copia a la pista de vídeo). En una conexión que no da para ~5-7 Mbit/s, Voe a
    720p se ve mejor que un 1080p que se para.
  - La URL del CDN caduca a las 3 h (`e=10800`): los 10 min de `STREAM_TTL` quedan dentro.
  - ⚠️ **A Byse no le quita la marca de fallo el READY** (`onSourceWorking`), solo su veredicto de
    caudal: el veredicto marca el mismo host (byselapuix.com) que READY limpiaba, y el primer READY
    llega antes que el veredicto (y hay otro tras cada rebuffer). En una conexión lenta, cada episodio
    volvía a empezar en Byse para cambiar a Voe a los 5 s y la racha no crecía nunca. MP4Upload no
    tiene el problema porque su veredicto marca el NODO. (Encontrado en la revisión adversarial.)
  - **Un solo reto a la vez** (`byseLock`): una resolución cancelada sigue en su hilo hasta que la
    prueba de trabajo se entera, y volver a elegir Byse entretanto pedía otro reto (cada uno cuenta
    para que suba la dificultad). Un 428 solo borra el token si sigue siendo el que falló.
- **YourUpload** → el `.mp4` está en texto plano en el HTML del embed, en `vidcache.net:8161`, y
  **redirige** (302) a `s410.vidcache.net:8166` — funciona porque `setAllowCrossProtocolRedirects(true)`.
  Requiere `Referer: yourupload.com` (sin él, HTTP 500). ⚠️ Es H.264 pero **High 10 (10 bits)**
  —medido con ffprobe—, un perfil que la mayoría de decoders H.264 por hardware de Android NO soporta:
  no es el "H.264 que se ve en todas partes" (ese es Voe). Y casi ha desaparecido: en septiembre de
  2026 solo lo traían las subidas antiguas (1 de 22 pistas). ⚠️ Su URL lleva token de un solo uso —
  ver "Limitaciones conocidas".
- **Servidores filtrados** (nunca llegan a la UI, lista en `EmbedParser.UNSUPPORTED_SERVERS`):
  - `Mega`, `UPNShare` (uns.bio) → cifran el stream y lo descifran con su JS de cliente.
  - `TeraBox`, `StreamTape`, `VidHide` → el HTML del embed no trae ninguna URL directa (0 coincidencias
    de `directUrlFrom` en todos los embeds probados del sitio real). VidHide sirve ahora desde
    `ryderjet.com` (respaldo por host): su JS empaquetado sí lleva playlists, pero todos sus segmentos
    daban 522/502 o no contestaban.
  - `DoodStream` → responde el reto JS de Cloudflare ("Just a moment…", HTTP 403); un GET plano no lo pasa.
  - `Netu` (hqq.ac) → sí deja un `.m3u8` en el HTML, pero es un **señuelo**: ruta de 2018, timestamp de
    2020 y la IP `94.25.170.26` incrustada en la propia URL. Ni siquiera conecta.

  ⚠️ Es una lista negra **a propósito**, no una lista blanca: un servidor nuevo que el sitio empiece a
  ofrecer sigue apareciendo y se le da la oportunidad de resolver. Y se compara por **nombre exacto** de
  servidor (+ un respaldo por host), no por subcadena: `"netu" in url` casaría por accidente con
  cualquier URL que contenga esa secuencia.
- **Todo lo que lleva a una URL de vídeo va por `streamClient`, SIN la caché de disco, y con tope
  TOTAL** (`execute`, que usa el `callTimeout` de OkHttp vía `call.timeout()`: un `withTimeout` de
  corrutinas no corta una llamada bloqueada). El cliente principal fuerza `max-age=300` a toda
  respuesta buena: habría servido cinco minutos una página de YourUpload con su token de un solo uso
  ya gastado, o una de Voe con la URL atada a una IP que ya no es la nuestra. Tope: 8 s la playlist de
  Zilla, `RESOLVE_BUDGET_MS` = 10 s para la resolución entera de una página (Voe son DOS saltos y
  comparten el tope). Sin él, un nodo que acepta la conexión y no contesta costaba 15-20 s por salto
  —y OkHttp reintenta con la otra IP— con "Probando Voe…" en pantalla y sin watchdog, que solo
  arranca con el player.
  ⚠️ **El `callTimeout` NO acota el DNS**: cancela cerrando sockets, y mientras `getaddrinfo` está
  bloqueado aún no hay ninguno (medido: tope de 1 s, fallo a los 4 s con un DNS de 4 s). Por eso
  `streamClient` lleva `BoundedDns` (4 s, en un pool de hilos daemon; el hilo colgado se abandona).
  Los topes y los plazos de fallo van con `SystemClock.elapsedRealtime()`, no con la hora de pared:
  una TV recién encendida corrige la hora por NTP y el salto dispararía topes falsos.
- El `Referer` para ExoPlayer se deriva del **host del embed** (`StreamUrlParser.refererOf`, que usan
  `PlayerViewModel` y la comprobación de la playlist de Zilla), no de animeav1.

### Pistas de audio (SUB / DUB)

El sitio publica cada episodio en dos bloques independientes, `embeds.SUB` y `embeds.DUB`, **cada uno con su
propia lista de servidores y sus propias URLs**. `EmbedParser.parse` devuelve las **dos** en una sola lista
(SUB primero, orden del sitio dentro de cada pista), etiquetadas con `AudioTrack`, y filtra los no
reproducibles de ambas. Solo si **ninguna** pista deja un servidor soportado la lista sale vacía
("No hay servidores") — es honesto.

> Antes `getEmbeds` se quedaba con la **primera pista que tuviera algo reproducible**, así que el doblaje
> era literalmente inalcanzable desde la app aunque el sitio lo ofreciera.

⚠️ **El nombre del servidor ya no identifica un embed**: "HLS" existe en las dos pistas. `PlayerActivity`
rastrea `selectedEmbed`/`playingEmbed` **por identidad de `EmbedServer`**, no por `String`, y `StreamState`
lleva el `EmbedServer` entero. Si añades comparaciones por nombre, vuelves a mezclar subtitulado y doblaje.

---

# Reproductor

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Reproductor (`ui/player/PlayerActivity.kt`)

- **ExoPlayer nativo** (se eliminó el WebView). `DefaultHttpDataSource` con UA + `Referer` (mapa de headers).
- **Pantalla y audio:** el `PlayerView` usa `surface_type="surface_view"` (overlay por HW/HDR en TV).
  Se mantiene `FLAG_KEEP_SCREEN_ON` **solo mientras reproduce** (no en pausa/`STATE_ENDED`), vía
  `updateKeepScreenOn()`. El `ExoPlayer.Builder` pide audio focus (`setAudioAttributes(.., handleAudioFocus=true)`)
  y `setHandleAudioBecomingNoisy(true)`.
- **⚠️ MIME para HLS sin extensión:** la URL de Zilla es `/m3u8/<id>` (sin `.m3u8`), así que media3 la trataría
  como progresiva y falla (`UnrecognizedInputFormatException`). **Se fuerza** `MimeTypes.APPLICATION_M3U8`
  cuando `"m3u8" in url`. El módulo `media3-exoplayer-hls` ya está en el build.
- **Controles propios (no los de media3):** el foco D-pad del controlador de media3 en TV con layout
  personalizado **no es fiable**. Por eso `use_controller="false"` y un `controls_overlay` propio en
  `activity_player.xml` con `ImageButton`s (iconos vectoriales `ic_*` + `icon_button_bg` circular).
  El **transporte se maneja por teclas** en `dispatchKeyEvent`. La `DefaultTimeBar` (`ctrl_timebar`) es
  **focusable = el scrubber**: al mostrar controles el foco aterriza ahí. Con el scrubber enfocado
  **IZQ/DER = seek ±10s** (`seekFromTimebar` refleja la posición al instante), CENTRO = play/pausa,
  ABAJO baja a la fila de botones; los botones tienen `nextFocusUp=@id/ctrl_timebar` para volver al scrubber.
  Con los controles **ocultos**, IZQ/DER también hacen seek (y muestran controles), **ARRIBA abre el panel
  de servidores** directamente; cualquier otra tecla solo muestra. Auto-oculta a los **3 s** (eran 5: tapan los subtítulos, que van incrustados); la barra se
  refresca además por un loop de 500ms. Las teclas **multimedia físicas** (`KEYCODE_MEDIA_*`) se manejan
  en una rama común ANTES de bifurcar por estado, así funcionan también con controles visibles y modales.
  Mientras los controles están visibles, el rótulo "EP N" del loading overlay se pone INVISIBLE
  (`ep_info_block`) para no solaparse con la timebar.
  ⚠️ Los botones de episodio anterior/siguiente en el límite (primer/último) **no se deshabilitan** (eso los
  haría no-focusables y rompería la cadena `nextFocus` hacia Servidores/Visto): se atenúan con `alpha` y el
  clic es no-op por el guard de rango de `goToEpisode` (que además consulta el **visto real** en Room antes
  de lanzar el intent del episodio destino).
- **Fuente preferida POR SERIE (no por episodio).** Al elegir servidor en el panel se guarda
  `(pista, servidor)` en `series_prefs` para ESE perfil (fire-and-forget en `appScope`), y al abrir
  el reproductor esa preferencia **manda sobre los extras del intent**: los extras solo saben del
  episodio anterior, la tabla sabe de todas las veces que se ha visto la serie. Así, volver a una
  serie que se veía doblada no la reabre en subtitulado.
  ⚠️ Y la preferencia **se lee incondicionalmente**: pisa a `preferredServer`/`preferredAudio` del
  intent, no al revés. Leerla solo "si el extra viene vacío" dejaba la otra mitad del agujero abierta:
  `goToEpisode` arrastra `selectedEmbed`, que tras un fallback NO es lo que el usuario eligió, así que
  un stall de 25 s en YourUpload dejaba el resto del maratón en HLS (AV1) aunque la tabla dijera otra
  cosa.
  ⚠️ **Con UNA excepción: la elección del usuario que la tabla aún no tiene.** Como se guarda al
  llegar a READY, elegir "Voe (Doblado)" y darle a ⏭ mientras cargaba abría el episodio siguiente con
  la preferencia vieja (subtitulado). Regla: **una elección sin guardar vale exactamente como una
  guardada**.
  - Qué viaja se decide AL CAMBIAR de episodio (`SourceSelector.unsavedChoice`), no apuntando "la última
    elección" al elegir: la que está resolviendo (`SourceSelector.pending`), la que suena sin haberse
    guardado (`SourceSelector.pickedStream`) o la traída de un episodio anterior (`SourceSelector.carried`). Así una
    elección sustituida por otra no viaja, una que falló tampoco (`noteSourceFailed` la quitó), y la
    que sigue sonando tras fallar la siguiente sí. Va en los extras con `preferredFromUser`.
  - El episodio que la recibe (`SourceSelector.carried`) la usa EN LUGAR de la tabla, y si tiene de verdad ese
    servidor Y esa pista, ponerla cuenta como elección del usuario (`SourceSelector.matchesCarried`, decidido en
    `onServerSelected`, así que vale igual por el pick por defecto, el fallback o "Reintentar"): se
    guarda al sonar. Al guardar cualquier elección, `SourceSelector.carried` pasa a ser ESA (no se borra): lo
    que viaja no depende de que la escritura fire-and-forget en Room termine antes de que el
    episodio siguiente la lea.
  - ⚠️ **Si se PRUEBA y falla, se queda solo la pista** (`server = null`): el doblaje elegido sigue,
    y el servidor sale de la tabla si es de esa misma pista (si no, ninguno). Sin eso, un toque en
    HLS con Zilla caído + ⏭ antes de que fallara lo fijaba para todo el maratón, esperándolo cada vez
    que caducaba su penalización — justo lo que guardar al sonar existe para evitar.
    Verificado: HLS (Doblado) + ⏭ → el siguiente lo prueba, falla y sigue en Voe (Doblado); el de
    después arranca ya en Voe (Doblado), sin esperar a HLS; la tabla no cambia.
  - ⚠️ **Sigue viajando aunque ese episodio no la pueda poner** —no tiene el servidor, su host acaba
    de fallar, o falla al probarla—, igual que una preferencia guardada no se borra porque un
    episodio no la tenga. Con un "vale un episodio" (la primera versión del arreglo), el ep. N+2
    volvía al subtitulado de la tabla: el mismo bug, un episodio más tarde. Por lo mismo no depende
    de `selectedEmbed`: ⏭⏭ antes de que el episodio intermedio cargue sus servidores la conserva.
  - ⚠️ **Sobrevive a la recreación por `onSaveInstanceState`, NO releyendo el intent**: los extras
    siguen diciendo "elección del usuario" aunque desde entonces se haya guardado otra más nueva, y
    releerlos la pisaba. Solo se lee del intent con `savedInstanceState == null`.
  - Lo que trajo un fallback o el pick por defecto no lleva la marca: ahí sigue mandando la tabla.
  - `goToEpisode` actúa una sola vez (`leavingEpisode`): un ⏭ mantenido lanzaba dos reproductores
    del mismo episodio, uno encima de otro.
  Verificado en el emulador: SUB/Voe guardado → elegir Voe (Doblado) + ⏭ → el siguiente abre en
  Voe (Doblado) y la tabla pasa a DUB/Voe; con ⏭⏭ rápido, el de dos más allá también; y con DUB
  traído y guardado, elegir SUB, guardarlo y forzar la recreación (`font_scale`) → sigue en SUB.
  ⚠️ **Solo se guarda con `fromUser = true`**, y por ahí pasa únicamente el clic del panel. Por
  `onServerSelected` entran también el pick automático del arranque y el fallback por fallo de CDN:
  persistir esos convertía un accidente en la preferencia permanente de la serie. Un episodio recién
  emitido que el sitio publica solo en SUB dejaba fijada en subtitulado una serie que se veía
  DOBLADA (y no se autorreparaba: al reabrir volvía a escribir SUB), y un stall de 25 s en YourUpload
  la dejaba fijada en HLS.
  ⚠️ **Y ni siquiera la del panel se guarda al pulsar: se guarda al llegar a `STATE_READY`**
  (`SourceSelector.pending` → `onSourceWorking`), y solo si lo que reproduce es lo que se eligió. Guardándola
  al pulsar, un solo toque en HLS con Zilla caído dejaba la serie fijada a un servidor muerto: el
  fallback nunca escribe preferencias, así que no se autorreparaba y cada episodio arrancaba esperándolo.
  ⚠️ **"Esto lo eligió el usuario" va CON el stream** (`SourceSelector.pickedStream`), no en un hueco suelto:
  `SourceSelector.pending` solo vive mientras la elección resuelve, y al llegar su URL (`playStream`) pasa
  al stream y se guarda en SU primer READY. La elección y los READY no llegan en orden: el player viejo
  sigue vivo mientras la nueva resuelve y puede salir de un rebuffer o recibir un seek (media3 pasa
  READY→BUFFERING→READY), y el usuario puede elegir otra encima antes de que la primera arranque. Con
  un hueco suelto se perdían las dos cosas: un READY del viejo descartaba la elección —justo el caso
  típico, cambiar porque el stream va a tirones—, y que fallara la segunda borraba la primera, que sí
  sonó.
  ⚠️ `playingEmbed` sale del embed de la URL (`currentStreamEmbed`, que va y se olvida SIEMPRE con
  `currentStreamUrl`, vía `forgetStream`), no de `selectedEmbed`: en API 21-23 el player se recrea en
  `onResume`, y con un cambio del panel aún resolviendo el stream viejo heredaba el nombre del nuevo.
  ⚠️ `pendingServerSwitch` lo decide **quien llama** (`switchInPlace`), no `player != null`: el
  fallback libera el player ANTES de llegar aquí, así que calcularlo dentro daba false y se perdía la
  posición — el episodio arrancaba de cero, o salía "¿Continuar viendo?" a mitad de reproducción. En
  el fallback en cadena el valor se lee de `pendingServerSwitch` **antes** de resetearlo.
  ⚠️ El pick por defecto **espera a `prefsReady`**: al recrearse la Activity el StateFlow retenido de
  embeds reemite al instante y corría con `preferredServer`/`preferredAudio` todavía a null.
- **Fallback automático de fuente.** `SourceSelector.tried` recuerda lo ya intentado y
  `SourceSelector.nextUntried(failed)` devuelve la siguiente fuente **de la misma pista de audio** (nunca
  salta de doblado a subtitulado por su cuenta). Cuando un stream falla —o el watchdog lo mata— se
  prueba sola la siguiente y solo se abre el panel cuando **se agotan todas**.
  ⚠️ Antes cualquier fallo eran 25 s de spinner y luego un panel de "servidores": una decisión
  técnica que un usuario final no puede tomar. Cubre los tres orígenes de fallo: resolución
  (`StreamState.Failed`), watchdog y **`PlaybackException` de media3** (`onPlaybackError`) — un error
  de reproducción es igual de poco accionable para el usuario que un CDN callado. Los tres pasan por
  `noteSourceFailed` + `fallBackFrom`.
  ⚠️ **El aviso "X no responde. Probando Y…" va en `loadingNote`**, no escrito a pelo en `statusText`:
  `onServerSelected` → `showLoading()` y luego `StreamState.Resolving` repintan el overlay, así que el
  aviso duraba un frame y el usuario solo veía cambiar el nombre del servidor tras 25 s de espera.
  ⚠️ **Antes que una desconocida, la que estaba sonando** (`SourceSelector.lastWorking`, la última que llegó a
  READY en este episodio). Si el usuario cambia desde el panel y la nueva no arranca, se vuelve a la de
  antes —UNA vez: si vuelve a fallar sin llegar a READY no se insiste—. Sin esto la cadena la saltaba
  (ya estaba en `SourceSelector.tried`) y podía acabar en "Ninguna fuente responde" con una fuente que
  funcionaba hacía un momento. Y deja de serlo en cuanto ELLA falla (`noteSourceFailed`): si no, tras
  caerse a mitad de episodio la cadena volvía a ella —25 s más de watchdog— antes de probar las que
  quedaban sin probar.
  ⚠️ **Lo que ha fallado hace poco va al final** (`AnimeRepository.markSourceFailed/failurePenalty`,
  por HOST): el pick por defecto y `SourceSelector.nextUntried` lo dejan para el final, así que con un
  proveedor caído el episodio siguiente ya no empieza esperándolo. Se ordena por lo que le QUEDA a la
  marca, no por sí/no: cuando fallan todas a la vez (un corte de red), la guardada sigue siendo la
  primera opción y la que lleva más tiempo muerta (Zilla, con su racha) la última — por sí/no, el
  orden volvía a ser el del sitio, que pone primero a Zilla. Solo ORDENA —no esconde nada del
  panel ni toca `series_prefs`— y llegar a READY lo borra (`markSourceWorking`). Va por host porque
  cuando Zilla se cae, se caen todos sus episodios y las dos pistas a la vez.
  - ⚠️ **El plazo crece con cada fallo seguido**: 10 min, 20, 40… hasta 2 h, y READY lo pone a cero.
    Con 10 min fijos —menos que un episodio— en un maratón la marca ya había caducado al llegar el
    siguiente, y una serie con "HLS" guardado (lo guardaba la versión anterior al pulsar, p. ej. al
    elegir la primera fila de DOBLADO para cambiar de idioma) pagaba 8 s en cada episodio. Un plazo
    fijo largo sería peor al revés: un corte de red de un momento dejaría a Voe al final durante horas.
    Por eso al caducar la entrada NO se borra: la racha tiene que sobrevivir.
  - ⚠️ **Las marcas sobreviven a cerrar la app** (SharedPreferences `source_failures`, `host →
    "horaDePared,racha"`). En una TV el proceso muere entre sesiones, y sin esto el primer episodio de
    cada tarde volvía a esperar a Zilla (caído desde hace días) y a un nodo de MP4Upload que la sesión
    anterior ya había descartado. Se guarda la hora de PARED —`elapsedRealtime` vuelve a cero al
    reiniciar la tele— y al leerla se convierte en edad; una marca de más de 24 h se olvida con racha
    y todo.
  - ⚠️ **La pista se decide ANTES de ordenar** (`SourceSelector.pickDefault`): la preferida si el episodio la
    trae; si no, la primera (SUB). Ordenando las dos pistas juntas, sin preferencia de audio (el caso
    normal al abrir desde la ficha o Inicio) y con los hosts de SUB marcados, el primer "vivo" podía
    ser de DOBLADO: pasa en episodios cuyo DUB tiene un host que su SUB no tiene (se encontró uno en
    319: FMA Brotherhood ep. 50, con YourUpload solo en DUB).
  - Marcar un fallo también **olvida las URLs ya resueltas de ese HOST** (`streamCache`, todos sus
    embeds, no solo el que falló): si no, durante 10 min "Reintentar", volver a elegirlo o elegir
    "HLS (Doblado)" tras caerse "HLS (Subtitulado)" entregaba una URL muerta sin volver a comprobar
    la playlist de Zilla — 25 s de watchdog en vez de 8.
  - Si lo que falla es volver a pedir la fuente que **está sonando** (el panel abre con el foco en
    ella y un CENTRO reflejo la vuelve a pedir), no se marca: el stream que suena demuestra que va.
  - Elegir en el panel **durante un fallback automático** conserva la posición: el player ya se
    liberó, pero `pendingServerSwitch` dice que hay un cambio en marcha. Sin eso salía "¿Continuar
    viendo?" a mitad de episodio.
- **La pantalla de error es un modal y el D-pad tiene que llegar a sus botones.** `dispatchKeyEvent`
  la trata como tal (rama propia antes de la de "controles ocultos"). ⚠️ Sin esa rama, la de controles
  ocultos consumía TODAS las teclas devolviendo `true` y sus dos acciones (`showControls`/`scrub`)
  hacen return inmediato con `player == null` — que es exactamente el estado del error: el mando
  quedaba **muerto** y no se podía pulsar ni "Reintentar" ni "Salir". Va después de ⏭/⏮ a propósito:
  cambiar de episodio es una salida legítima de un error. Y "Reintentar" cuando lo que falló fue la
  **lista** de servidores (no hay ningún embed que reintentar) vuelve a pedirla con `loadEmbeds`, no
  es un no-op; antes de eso hace `vm.clearError()` **y `vm.clearEmbeds()`**, porque los dos son
  StateFlow y conflatan valores iguales: sin `clearError` un segundo fallo con el mismo mensaje no
  reemitiría, y sin `clearEmbeds` —el caso que se escapó— repedir una lista que había llegado **vacía**
  vuelve a poner `emptyList()`, el mismo valor, así que el colector no se enteraba y `showLoading`
  dejaba la pantalla con el spinner para siempre, sin mensaje y **sin ningún botón**: un cuelgue del
  que solo se salía con BACK.
  ⚠️ Reintentar a mano limpia `SourceSelector.tried` (en la rama que SÍ tiene embed, no en la que no lo tiene):
  es "vuelve a intentarlo todo". Sin eso, tras agotar la cadena por un corte de red pasajero cada
  pulsación reintentaba SOLO la última fuente que falló, 25 s de watchdog por pulsación.
- **Scrub acelerado (mantener IZQ/DER).** El paso crece con las repeticiones: **10 s** las 3
  primeras, **30 s** hasta la 10ª, **60 s** después. Mientras hay scrub en curso la timebar y los
  rótulos muestran el **objetivo** (`scrubTargetMs`), no la posición real, y el `seekTo` se aplica
  **una sola vez al soltar** la tecla (`commitScrub` en el `ACTION_UP`): así se rebufferiza una vez
  en lugar de una por pulsación. El loop de 500 ms que refresca la barra se inhibe mientras
  `scrubTargetMs >= 0`, si no pisaría el objetivo con la posición vieja. ⚠️ **Todos** los caminos de seek llaman a
  `cancelNextIfAwayFromEnd()`, que mata la cuenta atrás del siguiente episodio si la posición queda a
  más de `NEXT_CARD_REMAINING_MS` del final: el card lo dispara `endMonitorJob` mirando la posición
  REAL, así que podía aparecer —y saltar de episodio— justo mientras el usuario rebobinaba. No basta
  ponerlo en `commitScrub`: con la tarjeta en pantalla `hideControls()` ya se ha llevado los botones de
  ±10 s y IZQ/DER navegan entre "Ver ahora"/"Cancelar", así que las teclas físicas ⏪/⏩ son el ÚNICO
  seek que queda en ese estado.
- **Watchdog de stream atascado:** algunos CDN aceptan la conexión y nunca envían segmentos (media3 queda
  en `STATE_BUFFERING` para siempre, sin error). `startStallWatchdog` (loop 1s) vigila `bufferedPosition`:
  si no avanza en **25s** de buffering → `onStallTimeout()` = release + error "X no responde" + panel de
  servidores. Se cancela en `releasePlayer`.
  ⚠️ **Para MP4Upload la regla es otra (`isStalled`)** (y además está el veredicto de caudal, ver
  "MP4Upload"): además del búfer parado tiene que haber **silencio de red** (`lastNetActivityAt`, que
  actualiza un `TransferListener` del data source) todo ese tiempo, porque un handshake de 40 s en una
  racha de `a3` no manda ni un byte y no está muerto; y mientras lleguen bytes (un `moov` de 1,3 MB en
  un nodo lento) se espera. La paciencia depende de quién lo puso (`PlaybackPolicy.quietBudgetMs`):
  **8 s si lo puso la app** (el orden por defecto, un fallback **o la preferencia guardada o traída**:
  el primer byte llega normalmente en 2-4 s, así que 8 s de silencio es una racha; a otra fuente ya, y
  su nodo queda marcado) y **50 s con paciencia** (más que los 45 s de lectura): si el usuario lo ha
  **pedido en ESTE episodio** (`SourceSelector.insisted`: lo pulsó en el panel —`SourceSelector.clicked`— o le dio a
  **"Reintentar"** —`SourceSelector.retried`, que no se guarda como preferencia—), si ya ha sonado y si es el
  **último recurso** —sin eso, en los episodios cuyo Voe está muerto la única copia buena (MP4Upload en `a3`)
  se cortaba a los 8 s y acababa en "ninguna fuente responde"—. El resto de fuentes siguen EXACTAMENTE
  con la regla de 25 s.
- **Solo audio = fallo.** Si el stream trae vídeo y NINGUNA pista de vídeo queda seleccionada (lo típico:
  el AV1 de MP4Upload en una tele sin decodificador AV1), media3 no da error: reproduce el audio sobre
  negro y llega a READY. `onTracksChanged` lo marca (`videoUnplayable`) antes del READY de la misma
  actualización —ese READY ya no cuenta como "funciona" ni se guarda como preferencia— y pasa a la
  siguiente fuente. Si la eligió el USUARIO, se respeta (sigue el audio) y se le dice por qué no hay
  imagen (`video_unsupported`), en vez de un "error de reproducción" que apunta a la red.
- ⚠️ **Un fallo automático del stream VIEJO no pisa una elección del panel que aún resuelve**
  (`deferToUserPick`). Mientras la nueva fuente resuelve, el player anterior sigue vivo, y si en ese
  rato salta su watchdog, un error de media3, el "solo audio" o los fotogramas perdidos de AV1, antes
  se hacía el fallback normal: `vm.clearStream()` cancelaba la resolución de lo que el usuario acababa
  de elegir y ponía otra fuente. Ahora se libera el viejo (guardando la posición) y se deja terminar
  la del usuario, que reanuda en el sitio.
- **Un AV1 "por hardware" que no da abasto** (hay un caso público en el Chromecast with Google TV HD) no
  da error: pierde fotogramas. Si en el primer minuto pierde más de 150 (`onDroppedVideoFrames`), se
  apunta en el aparato que AV1 no es de fiar (`Av1Support.markUnreliable`, SharedPreferences
  `playback`/`av1_unreliable`: MP4Upload deja de ir primero para siempre, y como el orden sin AV1 por
  hardware pone TODAS las fuentes AV1 al final, la huida cae en una H.264 y no en Zilla) y, si lo puso
  la app y queda otra fuente, se cambia a ella sin perder la posición; si lo eligió el usuario, sigue
  sonando. media3 avisa de los fotogramas perdidos en bloques de 50, así que el umbral (≥150) son
  tres bloques. ⚠️ No
  se ha podido provocar en el emulador: su decodificador AV1 por software va al ritmo (los artefactos
  que se ven son de cómo pinta las superficies de 10 bits), así que no pierde fotogramas.
- **Cambio de servidor fallido:** si `StreamState.Failed` llega con `player != null` (el stream viejo sigue
  reproduciéndose), NO se tapa con el overlay de error: se restaura la selección (`playingEmbed`),
  Toast y se reabre el panel. BACK desde el panel con player activo también hace `hideLoading()` (nunca
  dejar el overlay pegado sobre vídeo en reproducción).
- **No crear el player en background:** los collectors de stream no son lifecycle-aware a propósito, pero
  `initPlayer()` solo crea el player con `playbackAllowed` —true entre onStart y onStop (API > 23) o
  entre onResume y onPause (≤ 23), los mismos tramos en que se crea y se libera— además del guard
  `isAtLeast(STARTED)`. Si la resolución termina con la Activity parada (HOME a mitad de carga), no
  suena audio sobre el launcher; `onStart`/`onResume` lo crea al volver. ⚠️ El guard del Lifecycle
  solo no bastaba: en API ≤ 23 tras onPause el estado sigue en STARTED, y una URL que llegaba con la
  Activity pausada creaba un player que onStop no libera en esas versiones.
- **STATE_ENDED:** `togglePlay` hace `seekTo(0)+play` si el estado es ENDED, y el icono play/pausa
  considera ENDED como "no reproduciendo" (antes quedaba un callejón sin salida al acabar el contenido).
- **Rótulo de carga sin jerga:** "Cargando episodio N…" (`loadingText`). El nombre del servidor
  ("Cargando Voe (Doblado)…") solo sale si lo ha pedido el usuario (`SourceSelector.insisted`: panel
  o "Reintentar"); los avisos de fallback dicen "Este servidor no responde / va muy lento. Probando
  otro…" sin nombrar proveedores: "Byse" o "Voe" no le dicen nada a quien solo quiere ver el episodio.
- **Ajustes de reproducción del APARATO** (`data/PlaybackSettings`, SharedPreferences
  `playback_settings`; Ajustes → filas "Audio por defecto" y "Siguiente episodio automático"). Por
  aparato y no por perfil a propósito: por perfil haría falta tabla nueva en Room + migración + ampliar
  la copia. **Audio por defecto** = el ÚLTIMO recurso de `SourceSelector.pickDefault` (parámetro
  `defaultAudio`): cualquier preferencia de la serie, guardada o traída, manda; y se ignora si el
  episodio no trae esa pista. No escribe `series_prefs` (no es una elección del usuario EN la serie).
  Verificado en el emulador: sin `series_prefs` y con "Doblado", el episodio arrancó en DOBLADO y la
  tabla siguió vacía. **Sin siguiente automático**, la tarjeta "A continuación" sale igual pero sin
  cuenta atrás ni barra (`showNextEpisodeCard`): el siguiente solo empieza con "Ver ahora".
- **Nombre del botón enfocado** (`ctrl_focus_label`, `showFocusLabel`): los botones de la fila son
  solo iconos, y el de servidores o el ✓ no se entendían. El rótulo se centra bajo el botón y su
  hueco se reserva siempre (INVISIBLE) para que la fila no salte. Con el foco en la barra de
  progreso, su punto pasa al color de acento: antes no había forma de saber que el foco estaba ahí.
- ⚠️ **Los subtítulos van INCRUSTADOS en el vídeo** (hardsub) en los servidores del sitio: el panel
  de servidores y el degradado de los controles los tapan como al resto de la imagen (comprobado en
  el emulador con Byse). Por eso subir el `SubtitleView` mientras hay controles NO sirve de nada aquí
  (se probó y se quitó); los controles tapan la franja inferior del fotograma y no hay forma de
  apartar de ahí un texto que es parte de la imagen. Lo que se hizo: el bloque inferior es más
  compacto (botones de 46/58 dp, menos relleno), su degradado más suave (65 %) y se oculta a los 3 s.
- **Pantalla de carga:** fondo = el BACKDROP de la serie y solo si es nítido (si `backdropUrl` no es
  un backdrop —desde *Continuar viendo* llega la portada— se deduce con `AnimeImages.backdropFromCover`);
  si no, fondo oscuro. Encima, el **logo de título** de la serie (`ep_logo`, 96dp; ver TitleLogos en
  navigation.md; sale solo si carga), "EP N" y el título de la serie: la tarjeta con el fotograma del
  episodio se quitó a petición del usuario (2026-11-28). Antes estiraba la portada vertical a pantalla
  completa, borrosa.
- **Un solo loader:** `show_buffering="never"` (el spinner de media3 traspasaba el scrim y se veían dos);
  `loading_overlay` (carga inicial) y `buffering_spinner` (re-buffering) nunca coexisten.
- **⚠️ El reproductor NO toca los DAOs.** Todo el estado local pasa por `LocalRepository` (`private val
  local by lazy { LocalRepository(AppDatabase.get(applicationContext)) }`). Antes reimplementaba aquí la
  regla de promoción de listas y las dos copias ya podían divergir. Si añades una regla nueva, va al
  repositorio, no a la Activity.
- **Punto de reanudación:** tabla Room `episode_progress`; guarda cada 5s + al liberar el player. La
  **política** vive en `LocalRepository` (`RESUME_MIN_MS` 10s, `RESUME_END_FRACTION` 0.97, `isFinished()`):
  por debajo del mínimo o pasado el 97% no se guarda punto, se borra. `saveProgress` además **no reescribe
  el progreso de un episodio ya marcado visto** (si no, el saver de 5s resucitaba la fila que el
  auto-marcado acababa de borrar). Al reentrar muestra overlay "¿Continuar viendo?" (Reanudar / Desde el inicio).
  **Cambiar de servidor a mitad de reproducción reanuda en el sitio** (flag `pendingServerSwitch`), sin
  re-mostrar el overlay. La fila *Continuar viendo* del Inicio pasa el extra **`autoResume=true`**: el
  player reanuda directo en el punto guardado sin re-preguntar (el clic en esa tarjeta YA es la elección).
  `saveProgress` además hace `insertIfAbsent` de la serie en `favorite_series` con `listType="none"`
  (no aparece en ninguna sub-lista de Mi Lista) para que el JOIN de `getContinueWatching` tenga
  título/portada aunque la serie nunca se haya agregado a una lista.
- **Auto-marcar visto:** un `endMonitorJob` (loop de 1s, solo mientras reproduce) marca visto cuando quedan
  **≤2 min** (`WATCHED_REMAINING_MS`), además del `STATE_ENDED`. Guard: solo en la segunda mitad
  (`position >= duration/2`) para no marcar clips cortos al inicio. `autoMarkWatched` es idempotente
  (`isWatched`). Delega en `LocalRepository.markWatchedThrough`, que en **una sola transacción** marca el
  episodio + anteriores, **borra el `episode_progress` del rango** (un `clearRange`, no N deletes) y mueve
  la serie a Viendo/Completadas. Además `getContinueWatching` excluye con `NOT EXISTS` los
  episodios presentes en `watched_episodes` — un episodio visto nunca se ofrece para "continuar".
  ⚠️ **El ✓ manual marca el mismo rango**, no solo el episodio en curso: las tres entradas de "marcar
  visto" (auto del final, ✓ del reproductor y la ficha) arrastran los anteriores sin marcar. Dejar
  huecos detrás hace mentir al badge "vistos/total" de Mi Lista, al "NUEVO" y al botón *Continuar* de
  la ficha, que apuntaría al primer hueco en vez de a donde va el usuario. **Desmarcar sigue quitando
  solo uno** a propósito: marcar afirma algo que ya pasó, desmarcar en bloque borraría historial que
  nadie ha pedido borrar — a cambio, ✓ y ✓ otra vez no deja las cosas como estaban si había huecos.
- **Al acabar el último episodio disponible se vuelve a la ficha** (`returnToSeriesIfLastEpisode`, desde
  `STATE_ENDED`). Antes el reproductor se quedaba en negro sobre el frame final, ya marcado visto y sin
  nada que hacer salvo BACK. ⚠️ Se navega a `SeriesActivity` con `CLEAR_TOP | SINGLE_TOP` y no con un
  `finish()` pelado: el reproductor no siempre se abre desde la ficha —la fila *Continuar viendo* de
  Inicio lo lanza directo— y un finish devolvería al Inicio; con esos flags, si la ficha ya está en la
  pila se trae al frente **sin recrearla** (conserva scroll y bloque de episodios) y si no, se crea.
  ⚠️ La guarda es `maxEpisode > 0`: sin ese extra `maxEpisode` se deriva de `totalEpisodes`, que puede
  ser 0 en una fila cacheada de `favorite_series`, y `number >= 0` cerraría el reproductor al acabar
  **cualquier** episodio. Sin dato fiable, no se cierra.
- **Auto-reproducción del siguiente (estilo Netflix):** el mismo `endMonitorJob`, cuando quedan **≤30s** y
  hay episodio siguiente (`number < maxEpisode`), muestra `next_episode_card` (esquina inf-der) con miniatura,
  "Episodio N+1" y cuenta atrás de **10s** (`startNextCountdown`) → `goToNextEpisode`. Botones **Ver ahora**
  / **Cancelar** (BACK = cancelar). `nextCardHandled` evita re-mostrarla; `releasePlayer` cancela la cuenta
  atrás (no auto-avanza estando en background). En `dispatchKeyEvent` hay una rama de modal para el card.
- La **tarjeta de siguiente episodio** enseña el fotograma de ESE episodio
  (`AnimeImages.episodeThumbFromCover`, derivado de la portada porque el reproductor recibe la URL y
  no el id de la serie). Antes ponía el backdrop de la serie, o sea la misma imagen para los 1172
  episodios de One Piece. Si el CDN no lo tiene (403) se cae a la imagen de la serie, que es lo que
  había antes.
  **Cómo es:** ancho fijo (`next_card_width`, 280 dp), el fotograma a todo el ancho en 16:9 con las
  esquinas recortadas por el fondo (`clipToOutline` en código: el atributo XML es de API 31), la
  píldora "A CONTINUACIÓN", "Episodio N" y "Empieza en X s" sobre un degradado, una barra fina en el
  borde inferior de la imagen que se llena en los 10 s, y los botones debajo. Entra con un fundido
  y subiendo 16 dp.
  ⚠️ **Ancho FIJO a propósito:** con `wrap_content` medía lo que el texto de la cuenta atrás, que
  cambia de ancho cada segundo ("…en 10 s" / "…en 9 s"), y como va anclada a la derecha el borde
  izquierdo daba saltos. Dentro todo es `match_parent` o fijo, y la cifra lleva números tabulares
  (`fontFeatureSettings="tnum"`). Medido en el emulador con `dumpsys activity top`: la tarjeta,
  el texto y la barra conservan exactamente los mismos límites en todos los ticks.
  ⚠️ **El bloque de la imagen tiene ALTURA FIJA** (`next_card_image_height` = ancho × 9/16, van
  juntas), no un `RatioImageView` con `wrap_content`: encima va un degradado `match_parent`, y
  dentro de un `FrameLayout` `wrap_content` un `match_parent` se mide contra TODO el alto
  disponible (`View.getDefaultSize` con AT_MOST). La primera versión creció hasta ocupar la
  pantalla, con un bloque negro en medio y los botones fuera.
  La cuenta atrás (`startNextCountdown`) suma **tiempo reproduciendo** a pasos de 40 ms: la barra
  avanza suave, el texto solo se reescribe al cambiar el segundo, y con el vídeo en pausa las dos
  se paran (medido: pausada, dos capturas a 4 s de distancia son idénticas).
- **Cada fuente se presenta por lo que importa para elegir** (`ServerLabel`, mitad pura con tests),
  no por su tecnología ("HLS Stream", "MP4 directo" no ayudaban): arriba la calidad y si se verá
  bien en ESTA tele —"1080p · Mejor calidad" (Byse), "720p · Funciona en cualquier tele" (Voe),
  "1080p · Puede ir a tirones en esta tele" (MP4Upload/HLS sin AV1 por hardware, `Av1Support`),
  "Puede no verse en esta tele" (YourUpload, High 10)—; abajo el proveedor y "No respondió hace
  poco" si tiene marca de fallo (`failurePenalty`). ⚠️ Nada de "Rápido": la velocidad de un
  proveedor cambia de un momento a otro (ver MP4Upload) y prometerla sería mentir.
- **Panel de servidores** (DPAD-ARRIBA o botón ☰): lista lateral **agrupada por pista de audio**, con
  cabeceras `SUBTITULADO` / `DOBLADO` (`item_server_header.xml`); al elegir, re-resuelve y reproduce desde
  la misma posición. `ServerAdapter` tiene por eso **dos view types**: las cabeceras son
  `focusable="false"` para que el D-pad salte de servidor a servidor sin pararse en los rótulos, y la
  selección se guarda **por `EmbedServer`**, no por índice (los índices del adapter dejaron de coincidir
  con los de la lista de embeds en cuanto se intercalaron cabeceras).
  ⚠️ **Abrir el panel son dos cosas separadas y las dos importan:** el *scroll* va a
  `groupStartOf(seleccionado)` (no a `positionOf`, que pegaría el servidor al borde y empujaría su propio
  rótulo fuera de pantalla) y el *foco* se pide **explícitamente** al ViewHolder de
  `positionOf(seleccionado)`. Un `serverList.requestFocus()` pelado NO vale: aterriza en el primer hijo
  focusable adjunto, que con cabeceras ya no es el servidor en uso — y para el grupo DOBLADO (el último)
  el `LinearLayoutManager` ni siquiera puede subir su cabecera del todo, así que el foco caía en una
  tarjeta de SUBTITULADO. Con un mando eso es grave: ARRIBA + CENTRO por reflejo cambiaba de servidor
  **y de idioma** sin pedirlo.
  Cuando el episodio trae las dos pistas, los avisos nombran la pista ("No se pudo cargar HLS (Doblado)")
  vía `PlayerActivity.labelOf`; con una sola pista se omite para no meter ruido.
- **`maxEpisode` se refresca con el conteo vivo** (`refreshMaxEpisode`, `getSeries` cacheada). Los
  extras pueden traerlo de una fila cacheada de `favorite_series` —la fila *Continuar viendo* de
  Inicio no refresca totales, eso solo pasa al abrir la ficha—, y en una serie en emisión ese conteo
  va por detrás: cuando coincide con el episodio que se ve, el reproductor lo tomaba por el último
  (ni ofrecía el siguiente, ni dejaba avanzar con ⏭, y al marcar visto lo trataba como fin de serie).
- Extras del intent que necesita: `slug, number, title, coverUrl, backdropUrl, totalEpisodes, minEpisode,
  maxEpisode, seriesStatus, startDate, category, preferredServer, preferredAudio, preferredFromUser,
  isWatched`.
  `preferredAudio` (`"SUB"`/`"DUB"`) se arrastra SIEMPRE al pasar de episodio: si venías viendo el
  doblaje, el siguiente episodio no debe saltar al subtitulado solo porque SUB va primero.
  ⚠️ `preferredServer` solo viaja si es una elección del usuario (`SourceSelector.unsavedChoice`, con
  `preferredFromUser`). Antes viajaba también lo que sonaba por el pick por defecto o por un
  fallback, y UN fallback (Byse sin caudal un momento) dejaba el resto del maratón en Voe aunque Byse
  volviera: esquivar lo que ha fallado es cosa de las marcas de fallo, que caducan y crecen.
- Ciclo de vida: crea el player en `onStart` (API>23) / `onResume` (≤23), lo libera en `onStop`/`onPause`,
  preservando posición.

`AnimeApp.appScope` = `CoroutineScope(SupervisorJob + Executors.newSingleThreadExecutor().asCoroutineDispatcher())`:
scope de app **de un solo hilo** para escrituras fire-and-forget de progreso/visto que deben sobrevivir al
cierre de la Activity y **serializarse** (evita reordenar clear/upsert).

---

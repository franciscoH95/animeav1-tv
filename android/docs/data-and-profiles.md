# Datos locales, perfiles y copias

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Room (persistencia local)

**`AppDatabase` versión 10**, `exportSchema=false`, con migraciones reales (no destructivas) +
`fallbackToDestructiveMigration()` **solo en debug** (ver "No perder los datos del usuario"):

- `Profile` (PK id autogenerado, + `uuid` con índice ÚNICO): name, colorIndex, createdAt. Ver "Perfiles".
- `FavoriteSeries` (PK **profileId+slug**): title, coverUrl, listType, totalEpisodes, isFavorite, addedAt,
  **year, status, category** (con `@ColumnInfo(defaultValue=...)`). Getter `statusName` mapea status→texto.
- `WatchedEpisode` (PK **profileId**+slug+number)
- `EpisodeProgress` (PK **profileId**+slug+number): positionMs, durationMs, updatedAt
- `SeriesPrefs` (PK **profileId**+slug): audio (`"SUB"`/`"DUB"`), server, updatedAt. Cómo quiere el
  usuario ver ESA serie; ver "Fuente preferida POR SERIE" en el reproductor.

**Migraciones:** 4→5 añadió `episode_progress`; 5→6 añadió `year`/`status` a favorite_series; 6→7 añadió
`category`; **7→8 metió `profileId` en las claves primarias** (recreando las tablas — ver "Perfiles");
9→10 creó `series_prefs`
(tabla nueva: no toca ninguna de las tres de estado, así que no hay nada que recrear ni copiar);
8→9 añadió `profiles.uuid` (aquí sí basta un ADD COLUMN: no se toca ninguna PK, así que las tres tablas
de estado **no** se recrean). ⚠️ En la 8→9 el orden importa: el ADD COLUMN deja todas las filas con `''`,
así que el índice único va **después** del relleno. Los uuid se generan en SQL con `randomblob`, que
SQLite evalúa por fila, para que el relleno vaya dentro de la misma transacción que la migración.
**Patrón para añadir una columna:** `MIGRATION_x_y` con `ALTER TABLE ... ADD COLUMN ... DEFAULT ...` y el
mismo `@ColumnInfo(defaultValue=...)` en la entidad (Room valida que coincidan). **Para cambiar una clave
primaria no vale `ALTER`**: hay que recrear la tabla y copiar las filas, como hace la 7→8.

**⚠️ Promoción de listas — UNA sola implementación.** Marcar visto mueve la serie a Viendo (si no
estaba en ninguna lista o estaba en Por Ver) y a Completadas (último episodio + `status == 0`). Esa regla
vive SOLO en `LocalRepository.applyPromotion`, y la usan las dos entradas: `markWatchedThrough` (el
reproductor, marca el rango `minEpisode..ep`) y `setWatched` (el diálogo de la ficha, un episodio).
Antes había tres copias divergentes — la de la ficha nunca llegaba a Completadas y creaba la fila con
`totalEpisodes = 0`, lo que dejaba Mi Lista mostrando "▶ 3 ep" en vez de "▶ 3/12". Si tocas la regla,
tócala ahí.

**⚠️ Regla de acceso:** los DAOs son privados de `LocalRepository`; **nadie fuera de `data/` los usa**
(solo se construye el repositorio). Las operaciones multi-paso (`addToList`, `markWatched`,
`markWatchedThrough`, borrar una serie) van en `db.withTransaction { }`. No hay `@ForeignKey`/CASCADE:
al borrar la fila de una serie, `removeSeriesRow` borra también su `episode_progress` (si no, los puntos
de reanudación sobreviven de por vida y reaparecen como un "¿Continuar viendo?" rancio al re-agregarla).
`watched_episodes` **se conserva a propósito**: salir de una lista no es pedir borrar lo ya visto.
`setFavorite` tampoco borra una fila `listType="none"` si aún tiene progreso guardado — esa fila es lo
que da título/portada a la tarjeta de Inicio.

**Propagación de year/status/category:** se guardan al agregar a lista / marcar favorito / marcar visto,
desde `SeriesFragment` (tiene el `Series` completo: `startDate.take(4)`=año, `status`, `category`) y desde
el reproductor (vía extras del intent). `LocalRepository.updateMeta` hace **backfill** de year/status/category
**y refresca `totalEpisodes`** (conteo vivo `series.episodes.size`) al abrir el detalle de una serie ya
listada (no-op si no está en lista) — así el badge "vistos/total" de Mi Lista sigue a las series en emisión.
El catálogo no guarda nada (es solo lectura).

**Inicio / "Continuar viendo":** `FavoriteSeriesDao.getContinueWatching()` une `episode_progress` (solo
episodios sin terminar; el reproductor borra al ~97%) con `favorite_series`, agrupa por slug y toma el más
reciente (`MAX(updatedAt)`). **Badge "NUEVO" (Mi Lista):** `LocalViewModel.refreshAiringTotals` refresca en
segundo plano el conteo de las series en emisión (status==2) al abrir Mi Lista (una vez por sesión, `getSeries`
cacheado); el badge sale si `status==2 && 1 ≤ vistos < total`. ⚠️ Ese refresco actualiza también el
**estado** (con `updateMeta`, como la ficha), no solo el conteo: una serie que terminó de emitirse
seguía diciendo "En emisión" —con NUEVO— hasta que alguien abría su ficha.

---

## Perfiles

Varias personas comparten la TV: cada perfil tiene sus **propias** listas, episodios vistos y puntos
de reanudación. `profiles` (id autogenerado, name, colorIndex, createdAt) y `profileId` **dentro de la
clave primaria** de las tres tablas de estado local: `favorite_series(profileId, slug)`,
`watched_episodes(profileId, animeSlug, episodeNumber)`, `episode_progress(idem)`.

⚠️ **TODA consulta de estado local filtra por `profileId`.** Una que se olvide mezcla las listas de dos
personas, y el síntoma que ve el usuario es "en mi lista hay series que yo no puse". En
`getContinueWatching` va en las **tres** partes (el progreso, el `JOIN` de la serie y el `NOT EXISTS`
de vistos): sin filtrar el JOIN, el progreso de uno se emparejaría con la ficha del otro; sin filtrar
el NOT EXISTS, lo que uno ha visto ocultaría el "continuar" del otro.

**`ProfileManager`** (object, SharedPreferences) es el dueño del perfil activo y lo expone como
`activeId: StateFlow`. ⚠️ El **nombre y el color** también son StateFlow y van **emparejados**
(`updateActive(name, colorIndex)`, y los consumidores los `combine`): tenerlos en dos formas distintas
—el nombre observable y el color en un `var` que solo escribía `setActive`— dejaba el avatar con el
color anterior al editar el perfil activo, y sin repintar nada si solo cambiaba el color (el StateFlow
del nombre conflata el valor igual). Era el mismo perfil de dos colores distintos según la pantalla,
justo lo que `ProfileAvatars` existe para evitar. Vive fuera de Room porque es una preferencia del aparato, no un dato del
usuario, y hay que poder leerlo antes de la primera consulta. `AnimeApp.onCreate` llama a su `init()`
**antes** de `AppDatabase.get()`.

En `LocalRepository`:
- `private val pid get() = ProfileManager.requireActiveId()` — se lee **en cada llamada**, nunca se
  cachea en un campo. El repositorio se construye una vez (LocalViewModel, reproductor, pantalla de
  copias) y sobrevive al cambio de perfil; un id cacheado dejaría al reproductor escribiendo en el
  perfil anterior.
- Los `Flow` se encadenan con `ProfileManager.activeId.flatMapLatest { dao.getX(pid) }`. Eso es lo que
  hace que cambiar de perfil repueble Inicio y Mi Lista **sin reiniciar la app**; con el id resuelto
  una sola vez, el colector seguía mostrando las listas del perfil anterior.
- `deleteProfile` limpia las tres tablas de ese perfil **y** su fila, en una transacción (no hay
  `@ForeignKey`/CASCADE), y **no deja borrar el último**: quedarse sin ninguno deja la app sin dónde
  escribir.
- `ensureActiveProfile()` se llama al arrancar y cubre los dos huecos: una **instalación limpia** no
  pasa por la migración 7→8, así que nadie habría creado el perfil por defecto; y el id guardado puede
  apuntar a un perfil ya borrado.

**Migración 7→8 (la primera que mueve datos, no solo añade columnas).** SQLite **no puede cambiar una
clave primaria**, así que recrea las tres tablas: `CREATE ..._new` → `INSERT INTO ..._new SELECT` →
`DROP` → `RENAME`. Todo lo que ya existía se adopta en el perfil `Profile.DEFAULT_ID` (1, "Principal"),
así que quien venía usando la app encuentra sus listas donde estaban. Las columnas se enumeran
**explícitamente** en el `INSERT ... SELECT`: un `SELECT *` dependería del orden físico de las columnas,
que tras tres migraciones ya no es el del `data class`.

⚠️ **El foco del selector se pide desde el adapter** (`ProfileAdapter.pendingFocusId`), no con un
`post {}` desde la Activity. Los perfiles llegan de un Flow y `notifyDataSetChanged` solo *programa*
el layout: en ese momento el RecyclerView aún no tiene hijos, así que
`findViewHolderForAdapterPosition` devuelve null y `requestFocus()` falla en silencio — el selector se
quedaba **sin foco en ninguna tarjeta** y con un mando no había forma de elegir perfil. Se consume en
`onBindViewHolder`, que corre cuando la vista ya existe. Mismo problema en el foco inicial de Inicio,
resuelto ahí con un `OnGlobalLayoutListener` de un solo uso (`HomeFragment.focusWhenReady`).

⚠️ **"Añadir perfil" no se enseña hasta que llegan los perfiles** (`ProfileAdapter.loaded`). Estando
siempre, mientras cargaba la lista era lo ÚNICO enfocable del selector y se quedaba el foco; y como
`focusActiveProfile` solo actúa si nadie lo tiene, ya no se movía al perfil activo: CENTRO al
arrancar abría "Nuevo perfil" (visto en el emulador incluso esperando 9 s).

**UI** (`ui/profile/`): ⚠️ las **tres** pantallas de perfil resuelven el perfil por su cuenta
(`ensureActiveProfile`): `ProfileManager.init()` solo restaura el *id* de SharedPreferences, así que
tras una muerte de proceso el nombre arranca vacío y el color en 0 — y cualquiera de las tres puede ser
la primera en recrearse. El **avatar de la barra global** abre `ProfileSettingsActivity` —los ajustes
del perfil activo: su nombre, "Perfiles" y "Copia de seguridad"—, y desde ahí se llega a
`ProfilesActivity`, que sirve de selector y de gestión según el extra `EXTRA_PICKER`.

> El nombre del perfil y el botón "Copia" vivían en la cabecera de Mi Lista. Eran acciones de la
> **app** metidas en una fila cuyo trabajo es elegir sub-lista, y con un mando había que cruzarla
> entera para llegar a ellas; además dejaban esa cabecera distinta de las otras tres. Ahora el nombre
> se ve en la pantalla que habla del perfil, y el avatar (que ya decía "estás en Ana") es la puerta. Avatares = inicial sobre color (`ProfileAvatars`, que concentra la paleta **y** el
pintado, incluido el "+" de la tarjeta de añadir); sin imágenes, que en una TV se leen peor y habría
que meterlas en la copia de seguridad.

⚠️ **El rótulo "ACTIVO" de la tarjeta va `invisible`, nunca `gone`.** Con `gone` la tarjeta del perfil
activo medía 54 px más que las demás (medido en captura: 554 frente a 500) y la fila salía escalonada.
El hueco se reserva siempre y el adapter alterna VISIBLE/INVISIBLE. Lo mismo en la tarjeta "Añadir
perfil", que sin reservarlo volvía a descuadrar la fila.

**Cuándo sale el selector.** SIEMPRE al abrir la app, también con un solo perfil: es la puerta de
entrada.

- Se lanza desde `MainActivity.onCreate` de forma **síncrona**, no dentro de `resolveProfile()`: esa
  función espera a Room, y con el selector saliendo en cada arranque ese hueco se veía como un
  parpadeo de Inicio detrás. `ProfilesActivity` se encarga ella misma de que exista al menos un
  perfil (`ensureActiveProfile`), que hace falta en una instalación limpia — si no, la primera vez
  saldría un selector con solo "Añadir perfil".
- La condición es `savedInstanceState == null`, o sea **arranque de verdad**. Con estado guardado
  venimos de una rotación o de que el sistema mató el proceso y restauró la sesión donde estaba:
  preguntar ahí no es "entrar en la app", es interrumpir. Volver del reproductor o de la ficha
  tampoco pasa por aquí — `MainActivity` no se recrea, solo se reanuda.
- ⚠️ Como selector, **BACK sale de la app** — preguntando primero (ver "Confirmación de salida").
  Antes se tragaba el BACK para que nadie llegara a la app sin haber elegido, pero eso solo era
  aceptable cuando el selector aparecía en contadas ocasiones; saliendo en cada arranque dejaba al
  usuario **atrapado** en la puerta, sin más salida que HOME. Dejarlo pasar tampoco valdría: caería
  en la app con un perfil que no ha elegido, que es justo lo que se quiere evitar. Al confirmar usa
  `finishAffinity()`, no `finish()`: cerrar solo el selector devolvería al usuario a la app sin haber
  elegido perfil.
- ⚠️ La parte de *resolver* el perfil (`resolveProfile`) corre siempre, incluso al recrearse la
  Activity y aunque el selector vaya a preguntar por encima: el id está en preferencias pero el
  **nombre** solo se conoce tras un `setActive`, y sin eso el botón de perfil de Mi Lista salía vacío.

**Cambiar de perfil devuelve a Inicio.** Lo que se acaba de hacer es *entrar* como otra persona, y
las demás pestañas siguen enseñando lo de la anterior hasta que Room reemite — Mi Lista es
literalmente "la lista de otro". Son tres piezas y hacen falta las tres:

- En modo **gestión** ya no se sigue administrando: se entra en la app, y vale para las **dos**
  formas de cambiar de perfil desde ahí —elegirlo y **crear uno nuevo**, que también se activa—,
  las dos por el mismo `goToHome()`: navega a `MainActivity` con `CLEAR_TOP | SINGLE_TOP`.
  ⚠️ Un `finish()` pelado no vale: entre medias está
  `ProfileSettingsActivity`, así que devolvería al usuario a los ajustes del perfil que **acaba de
  abandonar**. Con esos flags se cierra todo lo que hay por encima y `MainActivity` se reutiliza sin
  recrearse (verificado: la pila queda solo con `MainActivity`), el mismo patrón que la vuelta a la
  ficha desde el reproductor. Si se pulsa el perfil que YA estaba activo no se navega: no ha
  cambiado nada. En modo **selector** el destino es el mismo, solo que ahí basta con cerrar:
  `MainActivity` está justo debajo.
- `MainActivity` observa `ProfileManager.activeId` y se pone en Inicio cuando cambia. Así queda
  cubierto **todo** camino, incluidos los que no navegan: **borrar el perfil activo**
  reapunta a otro (verificado: al volver, Inicio). ⚠️ Va con `repeatOnLifecycle(STARTED)` y no con
  un `collect` pelado: el cambio
  ocurre mientras `MainActivity` está PARADA (el usuario está en la pantalla de perfiles) y hacer
  ahí el `commit()` de la transacción de fragments revienta con `IllegalStateException` por llegar
  después de `onSaveInstanceState`.
- `HomeFragment.rearmInitialFocus()` recoloca el foco como en una entrada nueva. ⚠️ **Fuerza** la
  colocación aunque el foco ya esté dentro, que es justo lo que la colocación normal se prohíbe: al
  cambiar de perfil aparecen secciones ARRIBA (*Continuar viendo*, *Mi lista*) que empujan la
  tarjeta enfocada **fuera de la pantalla**. Sigue enfocada —el foco no se pierde— pero no se ve:
  medido en el emulador, el volcado de `uiautomator` no traía ni una vista con `focused="true"`
  porque no lista lo que no cabe en pantalla, y para el usuario Inicio aparecía sin ningún aro y sin
  saber dónde tenía el mando. Sale 1 de cada 3 veces según qué fila gane la carrera de carga, así
  que hay que probarlo varias veces seguidas. Respeta `keyTicks`: si el usuario pulsa cualquier
  tecla antes de que las filas estén listas, manda él.

⚠️ Y un agujero que esto destapó, general a toda la app: **el diff de `submitList` es asíncrono, así
que `rescuingFocus` puede no ver la expulsión**. Mira el foco alrededor del cambio de visibilidad,
pero la tarjeta enfocada no se retira ahí sino cuando el diff se aplica, un momento después: da el
rescate por innecesario y ya no vuelve a mirar nadie. Esconder la sección entera sí lo caza (ese
cambio es síncrono); lo que se escapa es la sección que sigue VISIBLE y pierde solo la tarjeta
enfocada —tres series en *Continuar viendo* y se termina una—. Por eso las tres filas locales de
Inicio pasan un `commitCallback` a `submitList` (`rescueAfterDiff`), que solo actúa si el foco
estaba DENTRO antes del cambio: si el usuario lo había subido a la barra de pestañas, una reemisión
de Room no tiene por qué bajárselo otra vez.

Un perfil nuevo arranca **vacío** a propósito, y se activa al crearlo.

⚠️ **El editor de perfil bloquea la rejilla mientras está abierto** (`setGridEnabled(false)`). Un
overlay VISIBLE encima no aísla nada: `FocusFinder` no sabe de oclusión, así que las tarjetas tapadas
seguían entrando en la búsqueda de foco y una pulsación IZQUIERDA desde el campo de texto saltaba a una
tarjeta invisible bajo el scrim — donde CENTRO cambiaba de perfil sin que se viera nada. Mismo motivo por
el que el panel de servidores del reproductor enfoca su fila explícitamente.

⚠️ **El "OK" del teclado cierra el teclado** (`setOnEditorActionListener` en `editor_name`, con
`imeOptions="actionDone"`). En una TV el teclado ocupa media pantalla y **se come las pulsaciones
del D-pad**: mientras está puesto, ABAJO recorre sus teclas y no baja ni a los colores ni a Guardar,
así que la única salida era BACK, que no se anuncia en ninguna parte. El foco se queda en el campo a
propósito y no salta a Guardar: lo siguiente puede ser elegir color, que está entre medias.

⚠️ **Al borrar el perfil activo se reapunta el activo ANTES de borrarlo.** Al revés queda una ventana en
la que `requireActiveId()` devuelve un perfil que ya no existe; si la corrutina muere ahí (salir de la
pantalla cancela `lifecycleScope`), la app pasa el resto de la sesión escribiendo progreso y listas en un
perfil fantasma. `ensureActiveProfile()` lo repara, pero solo en el arranque siguiente.

**Dos identificadores, y cada uno tiene su sitio.** `Profile` lleva los dos:

- **`id: Long`** (`AUTOINCREMENT`, la PK) — clave **local**. Es lo que llevan las tres tablas de estado
  en su clave primaria: un entero es más barato de indexar y dentro del aparato basta.
- **`uuid: String`** (índice ÚNICO) — identidad **estable entre aparatos**, y lo único que viaja en la
  copia de seguridad. Se genera al crear el perfil y no se reasigna nunca.

⚠️ **El fichero de copia NO referencia perfiles por `id`.** El `id` es un ordinal del aparato que
escribió el fichero: el "perfil 2" de una TV no es el "perfil 2" de otra, así que un backup keyed por
`id` **fusionaba personas distintas** al importarlo en otro aparato. Con el uuid, `importAll` resuelve
cada referencia contra `profiles.uuid`: si está, es el mismo perfil; si no, crea uno nuevo. Y por eso
importar dos veces el mismo fichero es idempotente en vez de duplicar perfiles.

---

## No perder los datos del usuario

Tres mecanismos distintos, y hacen falta los tres porque cada uno cubre un fallo diferente.

### 1. Auto Backup del sistema (automático)

`allowBackup=true` + `backup_rules.xml` (API ≤30) + `data_extraction_rules.xml` (API 31+). **Verificado
de punta a punta** en un Android TV (API 36): `bmgr backupnow` → `adb uninstall` → `adb install` y los
tres ficheros de Room volvieron solos, con listas, vistos y punto de reanudación intactos.

⚠️ **Las reglas usan SOLO `<exclude>`, nunca `<include>`.** En cuanto hay un `<include>` el backup se
reduce a lo listado, y eso dejaría fuera `animeav1.db-wal`. No es teórico: en una captura real justo
después de importar, el `.db` eran **4 KB sin ninguna tabla legible** y todo estaba en un `-wal` de
78 KB. Un backup que copie solo el `.db` puede llevarse una base de datos vacía. Solo se excluye el
`-shm`, que SQLite reconstruye al abrir.

⚠️ **No se puede dar por hecho.** En la imagen de Android TV el **Backup Manager viene desactivado**
(`bmgr enabled` → "currently disabled") y el único transport disponible es `LocalTransport`, el de
pruebas: el de Google (`com.google.android.gms/.backup.BackupTransportService`) está en la whitelist
pero no disponible sin cuenta. Para probar en emulador: `adb shell bmgr enable true` +
`adb shell bmgr transport com.android.localtransport/.LocalTransport`.

### 2. Exportar / importar a fichero (`ui/backup/BackupActivity`, en Ajustes del perfil)

Serializa las tres tablas **y los perfiles** a JSON. Tres formatos escritos hasta hoy, y `decode` lee
los tres — se escribieron backups con todos ellos, y dejar de leer uno convertiría un respaldo válido y
ya guardado por el usuario en basura:

| v | perfiles | referencia de cada fila | portable entre aparatos |
|---|----------|-------------------------|--------------------------|
| 1 | ninguno | (implícita) | trivialmente: todo a un perfil |
| 2 | con `id` local | `profileId` numérico | **no** — ver "Perfiles" |
| 3 | con `uuid` | `profileUuid` | sí |

Solo se **escribe** el formato 3. Cada fila del fichero llega con un `ProfileRef` (`Active` para el
formato 1, `LegacyId` para el 2, `Uuid` para el 3) y quien lo traduce a ids locales —creando los
perfiles que falten— es `LocalRepository.importAll`. ⚠️ Por eso `BackupData` **no** son las `@Entity`
de Room: cuando lo eran, las filas llegaban ya con un `profileId` que solo tenía sentido en el aparato
que las escribió. El formato vive en `BackupCodec` (mitad **pura**, con tests) y sus
claves están **congeladas y son distintas de los nombres de columna de Room** a propósito: renombrar un
campo de una `@Entity` no debe invalidar los backups ya escritos. `BackupCodec.FORMAT` se versiona
aparte de la versión de Room — y no cambia por añadir un campo: `prefs` (las preferencias de
pista/fuente) entró **sin subir FORMAT** porque es puramente aditivo, así que un lector viejo lo
ignora y uno nuevo lo da por vacío si el fichero no lo trae; un backup con `format` mayor se rechaza entero en vez de importarse a
medias, y a uno más viejo le faltan campos que caen en sus valores por defecto.

⚠️ Al resolver un perfil del **formato 2** se prueba `getById` → `getByName` → crear. El paso por
nombre es lo que hace que importar dos veces el mismo fichero no duplique: el perfil que crea
`createFromBackup` recibe un id nuevo de `AUTOINCREMENT`, nunca el que traía el fichero, así que el
segundo import volvía a fallar el `getById` y creaba otro perfil —y otro juego completo de listas,
vistos y progreso— cada vez. Casar por nombre puede fusionar dos homónimos, pero el formato 2 ya es
inherentemente no portable y duplicar sin límite es peor.

La copia incluye **todos** los perfiles, no solo el activo: dejar los demás fuera perdería los
perfiles de casa justo cuando el usuario cree estar a salvo. Los perfiles se resuelven **antes** que las
filas (una fila de un perfil que no exista en `profiles` quedaría invisible) y nunca se borran, ni con
`replace`: borrar el perfil activo dejaría la app apuntando a uno que ya no está. ⚠️ **"Sustituir" con
una copia sin elementos se rechaza** (`BackupData.isEmpty`): vaciaría las tres tablas de todos los
perfiles sin restaurar nada, y se anunciaría como "Restaurados 0 elementos". `LocalRepository.exportAll/importAll` hacen todo en `withTransaction`. Importar ofrece **Fusionar**
(por defecto, no destruye) o **Sustituir**, y ⚠️ **no pasa por `applyPromotion`**: un backup es un
estado ya decidido, reaplicar las reglas movería series de lista al restaurarlas.

**Las restricciones de almacenamiento de Android TV mandan en este diseño** (todo comprobado, API 36):

- **No hay DocumentsUI.** `ACTION_CREATE_DOCUMENT`/`OPEN_DOCUMENT` solo los resuelve
  `com.android.tv.frameworkpackagestubs.Stubs$DocumentsStub`, que únicamente avisa de que no se
  soporta. **Nada de selector de ficheros**: la app escribe en un sitio fijo y ofrece ella la lista.
- **La app no puede leer `/sdcard/Download` ajeno** (`Permission denied`) ni escribir ahí por ruta
  directa. La copia pública se escribe por **MediaStore**, que sí funciona sin permisos.
- **MediaStore solo devuelve lo que escribió ESTA instalación.** Comprobado: tras
  `uninstall`+`install`, la consulta a `MediaStore.Downloads` devuelve las exportaciones de esta
  instalación pero **no** las de antes de desinstalar, aunque los ficheros sigan en Descargas. Es el
  agujero más feo del sistema de copias, porque justo entonces es cuando hace falta restaurar — y el
  buzón no salva la papeleta: `Android/data/<paquete>` **lo borra Android al desinstalar**
  (comprobado: la carpeta ya no existe tras reinstalar).
  ⚠️ **Se arregla con acceso a todos los archivos** (`MANAGE_EXTERNAL_STORAGE`): con él,
  `BackupStore` lee `Download/AnimeAV1/` **por ruta** y aparecen todas, sean de quien sean. En una TV
  esa pantalla de ajustes existe —`com.android.tv.settings…AllFilesAccessActivity`, resuelta con
  `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION` **y el `package:` en los datos**; sin datos no la
  resuelve nadie— y la pantalla de copias ofrece el botón "VER TODAS LAS COPIAS" mientras falte.
  Verificado de punta a punta: 6 copias de una instalación anterior invisibles → conceder → salen
  listadas → restaurar una devuelve las 5 series, 10 vistos y 2 puntos de reanudación al perfil
  original. Sin el permiso la app sigue funcionando: solo ve las suyas, y lo dice.

Por eso se escribe en **dos** sitios y se listan **dos** fuentes:

| Destino | Sobrevive a desinstalar | La app lo puede leer |
|---|---|---|
| `Download/AnimeAV1/` (MediaStore) | **Sí** — es el respaldo de verdad | Las suyas siempre; las de otra instalación **solo con acceso a todos los archivos** |
| `Android/data/com.animeav1/files/backups/` (buzón) | No | **Siempre** |

⚠️ **El buzón lo tiene que crear la APP.** `BackupStore.list()` hace `mkdirs()` justo por esto: si el
directorio lo crea `adb push` u otro proceso, queda a nombre de ese usuario y la app se come un
`Permission denied` al leer dentro. Con el directorio ya creado por la app, un `adb push` dentro **sí**
se lee (el fichero queda a nombre de shell, pero eso no importa). Ojo al depurar: `adb shell run-as`
da un **falso negativo** aquí — su vista de `/storage` no es la del proceso real de la app.

**Borrar una copia: mantener pulsado** sobre su fila (mismo gesto que la rejilla de episodios y las
tarjetas de *Continuar viendo*; la pulsación corta sigue siendo restaurar). Ninguno de los dos gestos
toca el disco por su cuenta: los dos abren el mismo overlay, con distinto título y **distinto número
de botones**, para que el reflejo "CENTRO otra vez" no caiga donde caía en el otro.

⚠️ **Se borra por NOMBRE, nunca por una `Source` suelta**, y por eso `Entry` lleva `sources` (una
lista) en vez de una sola procedencia. `write` escribe el MISMO nombre en los dos destinos; cuando
`list` deduplicaba con `distinctBy`, la fila que el usuario veía era siempre la del buzón y **la Uri
de su gemela en Descargas no llegaba a existir**. Borrando solo esa Entry se iba media copia: en el
refresco siguiente la otra mitad reaparecía —con una fecha ligeramente distinta, porque
`DATE_MODIFIED` va en segundos y `File.lastModified()` en milisegundos— y parecía que había que
borrar dos veces. Al revés era peor: borrar solo la de Descargas destruye el único respaldo que
sobrevive a desinstalar mientras la lista sigue enseñando una copia perfectamente restaurable.

⚠️ **El desenlace no es un booleano** (`DeleteResult(inbox, downloads)`): los dos destinos son
independientes y el caso interesante es el del medio. Con un booleano la pantalla diría "Copia
borrada" y la fila reaparecería acto seguido; ahora dice cuál de las dos quedó viva. Y cada destino
se decide **volviendo a mirar** (`mediaEntries().none { … }`, `!file.exists()`), no por el valor que
devolvió `delete()`: es lo único que puede afirmar "ahí ya no queda nada con ese nombre".

⚠️ **La copia pública se lista por ruta directa** (`Entry.Source.Public`) en API ≤ 28 **y** en API 30+
con acceso a todos los archivos —ahí es el ÚNICO camino que ve las copias de instalaciones
anteriores—. ⚠️ Y en **API 29 también**, gracias a `requestLegacyExternalStorage` en el manifiesto
—Android 10 es la última versión que lo honra— y a que `WRITE_EXTERNAL_STORAGE` llega hasta
`maxSdkVersion="29"`. Con el 28 de antes la app ni lo pedía: en un Android TV 10 la pantalla de
copias no ofrecía nada y la lista salía vacía tras reinstalar, que es justo el aparato donde se
reportó. Y eso no es un adorno: `mediaEntries` devuelve vacío por debajo de Q, así que antes **toda** copia salía etiquetada
"solo en la app · se pierde al desinstalar" y el modal prometía no tocar Descargas… mientras el
borrado sí la borraba. Etiqueta, aviso y efecto decían tres cosas distintas y se cumplía la
destructiva. Va detrás de `WRITE_EXTERNAL_STORAGE`, igual que exportar: **lo que no se puede listar
no se borra**, y sin permiso se devuelve `false` en vez de deducir el desenlace de un `exists()` que
tampoco puede ver el fichero. (Comprobado en API 36; la rama ≤28 está razonada pero no probada en
aparato.)

⚠️ Un fichero de **otra instalación** en Descargas no se lista (scoped storage lo esconde) y por
tanto tampoco se borra: no hay forma de llegar a él desde esta pantalla, y pedir consentimiento con
`MediaStore.createDeleteRequest` para algo que el usuario no ve no tendría sentido.

La fila dice **dónde vive** cada copia ("En Descargas y en la app" / "Solo en la app · se pierde al
desinstalar"). Es la diferencia entre un respaldo de verdad y uno que se evapora al desinstalar, y
antes las dos se veían igual. La decisión la toma `Entry.location`; la UI solo elige el texto.

⚠️ El overlay de esta pantalla **saca el contenido de la búsqueda de foco**
(`FOCUS_BLOCK_DESCENDANTS`, como `ExitConfirm`). No lo hacía, y con la confirmación de importar
abierta el D-pad alcanzaba las filas **por detrás del scrim**. Y `hideConfirm` devuelve el foco a
donde estaba, no con un `list.requestFocus()` pelado: eso aterrizaba en la PRIMERA fila, y con la
lista vacía —ruta que el borrado sí hace alcanzable— fallaba en silencio sobre una vista invisible y
la pantalla se quedaba sin ningún aro. Al borrar, `focusBefore` se anula **antes** de cerrar el
modal: `RecyclerView` recicla esa misma `View` para otra entrada, así que restaurarla habría puesto
el foco sobre un fichero distinto del que el usuario tenía.

⚠️ **Se busca en TODA la carpeta de Descargas, no solo en `Download/AnimeAV1/`.** Mirar únicamente
la subcarpeta de la app daba por inexistente cualquier copia que el usuario hubiera dejado suelta
—bajada de un correo, traída de un USB o de otro aparato— y en una TV **no hay explorador de
ficheros** con el que ir a buscarla: la copia estaba ahí y no había forma de llegar a ella. Se
recorren hasta 2 niveles de subcarpetas y como mucho 400 `.json` (la pantalla no puede tardar en
abrir).

⚠️ Y se acepta por **contenido**, no solo por nombre: si el nombre no es `animeav1-…json`, se leen
los primeros 512 bytes y se busca la marca `com.animeav1` —el formato empieza por
`{"format":N,"app":"com.animeav1",…}`, así que está en la cabecera—. Sin eso, una copia renombrada
quedaba fuera; aceptando cualquier `.json` se ofrecería para restaurar un fichero que no lo es. Mismo
criterio en el buzón, que es donde caen los ficheros traídos a mano.

⚠️ Lo ajeno **se importa pero no se borra**: la app no destruye ficheros que no ha escrito ella, y
con nombres libres "borrar por nombre" podría llevarse el que no era. El mantenido pulsado sobre una
copia ajena lo dice y no abre el modal. Por lo mismo, `list()` agrupa por nombre **y tamaño**: dos
copias distintas de dos carpetas pueden llamarse igual y se fundirían en una fila que al restaurar
abriría cualquiera de las dos. La fila dice la carpeta cuando no es la de la app ("Solo en
Descargas/Telegram").

Flujo real para restaurar tras reinstalar: abrir Copia de seguridad → **VER TODAS LAS COPIAS** →
conceder el acceso en Ajustes → BACK → la copia aparece en la lista → Fusionar. (Antes de tener ese
permiso el único camino era `adb push` del JSON al buzón, que en una TV no es un camino.)

⚠️ **Restaurar tras reinstalar deja un perfil DUPLICADO, y hay que saberlo.** Ensayado entero en el
emulador con el APK publicado (exportar → desinstalar → instalar → restaurar): los datos vuelven
completos —5 series, 10 vistos y 2 puntos de reanudación, con su uuid original— pero **no** al perfil
con el que arranca la app. Una instalación limpia crea su propio "Principal" con un uuid nuevo, así
que el "Principal" de la copia no casa con él y `importAll` lo crea al lado: quedan dos perfiles con
el mismo nombre, el vacío activo y el restaurado con todo. Hay que **elegir el restaurado en el
selector** (y borrar el vacío). No es pérdida de datos, pero visto desde el sofá parece exactamente
eso. Si algún día molesta, el arreglo con menos riesgo es adoptar en el import un perfil existente
del mismo nombre **solo si está completamente vacío**: sin filas no hay nada que se pueda fusionar
mal, que es lo que el uuid existe para evitar.

### 3. Que la reinstalación no haga falta

- **`fallbackToDestructiveMigration()` solo en debug** (`isDebuggable(context)`). En release, si falta
  una `MIGRATION_x_y`, Room **lanza**: el fallo se nota pero los datos siguen en disco y se recuperan
  publicando la migración. Borrar en silencio convertía un despiste en pérdida definitiva.
- **`android:hasFragileUserData="true"`**: al desinstalar desde la UI (API 29+), el sistema ofrece
  conservar los datos.
- ⚠️ **La firma es lo que más datos puede costar.** Los releases van firmados con la clave de
  release `~/animeav1-release.jks` (alias `animeav1`, certificado SHA-256 `2fab1c96…e466`, fuera del
  repo; `keystore.properties` la apunta y está en `.gitignore`). **Perder ese fichero es perder las
  actualizaciones para siempre**: un APK firmado con otra clave no se instala encima y cada usuario
  tendría que desinstalar → adiós listas e historial. Tiene que haber copia fuera de este equipo. Las
  builds de **debug** van con el `~/.android/debug.keystore` de la máquina, que es otra clave: por
  eso un debug no se instala encima de un release ni al revés (el gotcha
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE` de arriba).

---

# Convenciones de UI

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Color y mayúsculas (coherencia)

- **Un solo acento**: violeta (`accent` / `accent_light`) para lo interactivo y lo destacado
  (puntuación, ✓ de visto, spinners); blanco y grises para los datos. Se quitaron el dorado de la
  puntuación (`score_gold`), el verde del ✓ y el turquesa del spinner del reproductor (su tema no
  heredaba de `Theme.AnimeAV1`; ahora sí). Un dato que FALTA no se pinta: sin puntuación no hay
  "Sin calificación", como en Inicio.
- **Fondo y superficies teñidos de violeta**, no grises neutros: `bg_dark` < `surface_low` <
  `surface` < `surface_focused` < `surface_high` (+ `surface_stroke`), en `colors.xml`. Antes había
  ~18 grises sueltos (#1E1E1E, #2A2A2A…) repartidos por los drawables; un color de fondo nuevo va a
  esa escala, no a un hex suelto. Los textos sí van en gris neutro.
- **Botones y pestañas en minúscula normal** ("Agregar a lista", "Lunes"). El `Button` de AppCompat
  pasa el texto a MAYÚSCULAS por defecto: lo apaga `Widget.AnimeAV1.Button` (en `buttonStyle` del
  tema). Las **etiquetas** cortas (NUEVO, ACTIVO, SIGUIENTE, SERVIDORES, SUBTITULADO/DOBLADO) sí van
  en mayúscula, escritas así en `strings.xml`.

## Convenciones de UI (las 3 grillas son iguales)

Catálogo, Horario, Mi Lista y Búsqueda comparten la **grilla de pósters verticales, `GRID_COLUMNS`
(6) columnas** — la constante vive en `ui/Grids.kt` y los skeletons usan la misma (si no, se ve un
salto al cargar). ⚠️ **`GRID_COLUMNS` y `@dimen/poster_card_height` van de la mano**: la altura está
en dp, así que cambiar de columnas rompe la proporción del arte. Las portadas son **2:3**; con 5
columnas y 165dp la celda salía casi cuadrada y `centerCrop` se comía ~21 % del alto (medido), justo
la franja del logotipo. Con 6 columnas y 186dp el recorte queda en 2,7 %.
⚠️ **Los títulos de tarjeta llevan `maxLines=2` + `minLines=2`**: sin el mínimo, un título largo hacía
5 líneas y el de al lado 1, y la fila salía escalonada (mismo criterio que el rótulo ACTIVO de las
tarjetas de perfil — el hueco se reserva siempre).

Cada tarjeta: `card_focus_bg`, portada `@dimen/poster_card_height` (186dp) con esquinas redondeadas
(Coil `RoundedCornersTransformation(8f)` — ⚠️ ese valor está en **píxeles**, no dp, así que redondea
mucho menos de lo que parece), título a 2 líneas y línea(s) meta en `text_secondary`.
Márgenes de zona segura TV: `@dimen/tv_safe_h` (48dp) / `tv_safe_v` (24dp) en grillas y cabeceras (también
en los bordes exteriores del detalle de serie). Tipografía de tarjeta a tamaños TV (título 14sp, meta 12sp,
cabeceras de sección 20sp). Carga: **skeleton** con pulso (`item_skeleton_card`) — también en el Horario;
vacíos con icono `ic_empty` centrados en un FrameLayout. **La ficha va en TRES secciones apiladas** (`fragment_series`): portada+info, episodios y
relacionadas, dentro de un `SectionScrollView` — el mismo scroll de Inicio, que **ancla arriba la
sección enfocada** en vez de desplazar lo mínimo. Sustituye al diseño de dos columnas (panel
izquierdo + rejilla derecha).
- **Hero a pantalla completa** (al estilo Netflix): banner de `series_banner_height` (300dp) con
  `banner_scrim` a la izquierda, y el título (32sp), los metadatos y los botones van ENCIMA de la
  imagen. ⚠️ **Sin portada cuando hay backdrop nítido** (`showPoster`, decidido en el listener de
  Coil): la imagen ya identifica la serie. Sin backdrop (muchas series recientes) la portada vuelve
  y el bloque de texto recupera sus márgenes, para que sobre el degradado se sepa qué serie es.
- ⚠️ **Los tiles de episodio se recortan a su contorno** (`clipToOutline = true` en
  `EpisodeGridAdapter.VH`, el setter; el atributo XML es de API 31): sin eso el fotograma, el
  degradado y la franja de progreso —rectángulos— asomaban por las esquinas redondeadas del aro de foco.
- **Logo de título** encima del título (`bindTitleLogo`, 80dp; ver "Logo de título" en
  navigation.md): al cargar, el título del sitio pasa a una línea pequeña debajo. Sin logo, nada cambia.
- **Botón principal** (`SeriesCta`, mitad pura con tests): dice exactamente qué pasa al pulsarlo —
  "Reproducir", "Continuar · Ep 5", **"Reanudar · Ep 5 · quedan 12 min"** si ese episodio está a
  medias, o "Volver a ver"—. Los minutos salen de `progressMs` (posición y duración en ms del
  `episode_progress` de la serie), y el botón se recalcula cuando cambia el progreso.
- **Sección 1**: banner a lo ancho con degradado hacia el fondo, la **portada montada sobre su borde
  inferior** (`series_poster_overlap` es un margen NEGATIVO, emparejado con `series_banner_height` y
  `series_info_top`), y al lado título, puntuación+estado+géneros **en una sola fila**, próximo
  episodio, las acciones y la sinopsis.
  ⚠️ Las acciones (Reproducir / lista / favorito) van **antes** de la sinopsis, no al final del
  bloque: puestas detrás de un texto de varias líneas se caían por debajo del borde de la pantalla
  (medido en la primera versión: no se veían sin hacer scroll). **Ya no hay botón "← Volver"**: en
  una TV para eso está BACK, y era la primera parada del foco. Estado · año · tipo van con el MISMO
  estilo que los géneros (gris, una sola línea de metadatos); el estado iba en una caja morada.
  ⚠️ La sección se queda **por debajo de la altura de pantalla a propósito**, para que asome la
  cabecera "Episodios N": si la primera pantalla se llena entera, en una TV nadie sabe que ABAJO
  lleva a alguna parte.
  ⚠️ Si la serie no tiene un backdrop de buena resolución, el fondo del banner es la **portada
  DESENFOCADA** (`showBlurredCover`, como Apple TV): decodificada a 18×27 px y ampliada por el
  `ImageView` con filtrado bilineal —`RenderEffect` es API 31 y Coil 2 no trae blur—, atenuada
  (`BLUR_ALPHA`). Sin portada, `banner_fallback`. Antes caía a la portada recortada NÍTIDA, que es
  estrecha y a lo ancho de una TV salía pixelada: desenfocada eso deja de importar. Muchas series recientes no tienen backdrop (el CDN da 403); los que hay
  miden 1900×400 (alguno 1522×320), y uno de menos de `AnimeImages.MIN_BANNER_WIDTH_PX` (1200) se
  descarta igual. El `placeholder_backdrop` con su "play" gigante tampoco vale: se leía como un
  fallo de carga.
- **Sección 2**: la rejilla de episodios, **5 columnas fijas** (`EPISODE_COLUMNS`). 5 × 10 filas son
  los 50 de un bloque exactos, así que un bloque es una cuadrícula completa y no una última fila
  coja. Hubo una etapa de columnas responsivas (a partir de un ancho objetivo por tile) que en una
  TV 4K daba 8: con el fotograma del capítulo dentro, tiles de ese tamaño se quedaban pequeños para
  reconocer la escena de un vistazo. ⚠️ El precio es real: a 5 columnas el tile mide ~690 px en 4K y
  la miniatura del CDN tiene 220, así que se estira unas 3 veces y se ve suave — y no hay versión
  mayor de esas imágenes.
  ⚠️ **Se ven TODOS los episodios**: la rejilla es `wrap_content` y quien scrollea es la página, no
  ella (`isNestedScrollingEnabled = false`, o se pelean por el desplazamiento). Hubo una versión con
  tope de 4 filas para tener *Series relacionadas* cerca, pero eso dejaba una serie de 64 episodios
  **cortada**. El coste está acotado por los **bloques**: por encima de `EPISODES_PER_BLOCK` (50) se
  enseña un bloque cada vez, así que el máximo son 10 filas aunque la serie tenga 1175 episodios.
  ⚠️ Ya **no** se hace `scrollToPosition` al primer episodio sin ver: la rejilla no scrollea por su
  cuenta y la ficha debe abrirse por arriba, en la portada. El episodio que toca sigue señalado y
  "Continuar" lleva a él.
  ⚠️ **Sin `setHasFixedSize(true)`**: el alto de la rejilla depende de cuántos episodios haya, que es
  justo lo que esa bandera promete que no pasa. El lint `InvalidSetHasFixedSize` lo caza y rompe la
  build, y hace bien.
- **Sección 3**: relacionadas, escondida entera (`relations_section`) cuando no las hay — no sus
  piezas sueltas, o queda un divisor y un rótulo colgando al final de la página.
- ⚠️ **La cabecera de episodios está DENTRO de la cadena de foco**, y eso hay que decirlo a mano. Lo
  primero que hay debajo de la portada no es la rejilla: es la fila de controles (selector de rango,
  buscador y orden). Apuntando la portada directamente a `episodes_recycler`, esa fila queda
  **inalcanzable por arriba y por abajo** — es exactamente lo que pasó con los chips de bloque en su
  día: no había forma de llegar al episodio 101 en adelante (reproducido con One Piece). Se resuelve
  en tiempo de ejecución (`isVisible` de `btn_ep_block`), porque el selector solo existe por encima
  de `EPISODES_PER_BLOCK`.
- ⚠️ **La cadena de foco es vertical y va cableada**: ARRIBA desde la primera fila de tiles va a
  "Reproducir" (`EpisodeGridAdapter.upFocusId`, como el `upFocusId` del Horario) porque entre medias
  hay una sección entera y `FocusFinder` decide por distancia; ABAJO desde la fila de acciones va al
  botón de sinopsis si está y a la rejilla si no. Al cambiar de dos columnas a tres secciones hubo
  que rehacerla entera: heredada del diseño viejo, ARRIBA desde "Reproducir" bajaba a "Leer más",
  que ahora está debajo.

**Sinopsis completa.** El panel la recorta a 2 líneas —sin límite, una sinopsis larga empuja
las secciones de abajo fuera de la pantalla, y como el texto no es enfocable tampoco se puede recorrer con el
mando—, y debajo aparece **"Leer sinopsis completa"**, que abre un panel propio con el texto entero.
⚠️ El botón sale **solo si el texto se ha cortado de verdad**, y eso se le pregunta al `Layout` del
TextView (`getEllipsisCount` de la última línea) en un `post`, no contando caracteres: lo que cabe
depende del ancho, del cuerpo de letra y de dónde parta cada palabra.
⚠️ Por eso el `nextFocus` de las acciones se **recablea en código** según esté o no:
dejarlo fijo en el XML apuntando a una vista `gone` deja la tecla muerta (`requestFocus` falla en lo
invisible), el mismo error que ya costó caro en la rejilla.
⚠️ El panel es un overlay propio y **saca la ficha de la búsqueda de foco**
(`FOCUS_BLOCK_DESCENDANTS`, igual que `ExitConfirm`): un overlay visible no aísla nada, y sin eso
ABAJO desde el texto se iba a "Reproducir" **por detrás del panel** (comprobado en el emulador).
⚠️ El tope de altura lo pone el fragment, **no el XML**: `android:maxHeight` es un atributo que solo
implementan algunas vistas y un `NestedScrollView` **lo ignora** —comprobado: el panel crecía con el
texto hasta salirse de la pantalla, que es justo lo que viene a arreglar—. Si el texto cabe, el foco
va a "Cerrar" (un ScrollView enfocado no dibuja ningún indicador y el panel parecería sin foco); si
no cabe, va al texto, y ARRIBA/ABAJO lo recorren.

**La rejilla ocupa lo que necesita, no todo lo que hay** (`fitGridHeight`). Con `layout_weight="1"`
reservaba **siempre** la misma altura, tuviera 6 episodios o 1172: en una serie corta los tiles
llenaban una o dos filas y debajo quedaba un socavón hasta *Series relacionadas*, anclada al fondo.
Ahora se le da la altura de su contenido cuando cabe —y las relacionadas suben justo debajo de los
tiles, que además es lo que las hace visibles— y se le devuelve el peso cuando no cabe. Medido:
Bleach (4 ep) 864 → **352 px** y su rótulo de relacionadas de 1386 a **650**; Nige (6 ep) 864 →
**704**; Frieren (28 ep) se queda en 864, igual que antes.
⚠️ Se restaura el peso **antes** de medir y se mide en un `post`: leyendo la altura cuando ya tiene
una altura fija de un bloque anterior se estaría midiendo contra sí misma, y la rejilla se iría
encogiendo bloque a bloque.
⚠️ La altura de fila se saca de `getDecoratedBoundsWithMargins`, no de `child.height`: ese no incluye
márgenes ni lo que añaden las `ItemDecoration`, y quedarse corto por esos pocos píxeles deja un pelín
de scroll — suficiente para que el `scrollToPosition` del primer episodio sin ver desplace la rejilla
y **corte la primera fila** (medido: 66 px comidos de la fila de arriba).

**Próximo episodio (ficha, solo series en emisión).** La línea "Nuevo episodio el viernes 28" sale de
`AiringSchedule.nextAirDate`, que lo **calcula**; no hay ningún campo que lo diga.
⚠️ El sitio publica `nextDate`, pero **no es la fecha del próximo episodio**: cruzado con
`/horario/__data.json`, en las tres series en emisión que se miraron valía exactamente lo mismo que
`startDate` mientras el último episodio publicado era de esa misma semana. Sirve solo como **ancla**
de la cadencia (`waitDays`, 7 en la práctica) y se cuenta desde ahí.
⚠️ **Si la serie va atrasada más de un episodio respecto de su propia cadencia, no se promete
nada** y la línea se esconde: es lo que distingue una serie viva de una parada, y sin eso la ficha de
una serie abandonada anunciaría un episodio nuevo cada semana para siempre. Se tolera UNO de retraso
(una semana de descanso o un recap es normal). Tampoco se muestra si `status != 2`: en una serie
terminada la cadencia seguiría dando fechas futuras alegremente.
⚠️ La mitad pura no lee el reloj —"hoy" entra por parámetro—, que es lo que permite probarla; los
tests incluyen los tres casos reales capturados del sitio con su respuesta cruzada contra el horario.
El formato de día usa `Locale("es")` fijo, no el del aparato: el resto de la UI está en español a
pelo, y un "Friday 28" dentro de "Nuevo episodio el…" quedaría a medias.
El detalle de serie tiene botón **"Continuar"**
(foco por defecto) que salta al primer episodio no visto. El diálogo de un episodio ofrece **"Marcar
como visto (y anteriores)"** —`markWatchedThrough`, la opción por defecto— y **"Marcar solo este
episodio"** como escape para quien quiera dejar un hueco a propósito (un especial suelto).
La **rejilla de episodios** se parte en bloques de `EPISODES_PER_BLOCK` (**50**) y se elige el rango
con un **selector** (`btn_ep_block` → diálogo de una sola elección), que solo aparece si hay más de un
bloque — One Piece son 1175 tiles, ~235 pulsaciones de ABAJO para llegar al final. ⚠️ Antes era una
**fila de chips**: con 24 bloques eran 24 paradas de D-pad en horizontal para llegar al último, y al
volver arriba desde la rejilla el foco caía en un chip cualquiera (el `RecyclerView` se lo da al
primer hijo adjunto, no al seleccionado). El selector es una sola parada, la lista se recorre como
los filtros del catálogo y al elegir se le devuelve el foco a mano — si no, se queda en la ventana
del diálogo que acaba de morir. Al abrir la ficha se muestra el bloque que contiene el
**primer episodio no visto**, no el primero. Cada tile lleva una barra de progreso
(`episode_progress` de ese perfil, vía `LocalRepository.progressForSeries`) y el siguiente a ver va
marcado.
**Visto y siguiente, que se lean de un vistazo:** lo visto atenúa su MINIATURA al 0,4 (no el tile
entero) y lleva un ✓ grande sobre un círculo oscuro; el siguiente a ver lleva el rótulo
"SIGUIENTE". ⚠️ La miniatura vuelve a 1 **con el foco** (`dimIfWatched`): atenuando el tile entero y
siempre, no podía bajar de 0,8 —casi imperceptible— porque el episodio enfocado era el que menos se
veía si además estaba visto.
⚠️ **El aro de foco del tile va de FOREGROUND** (`tile_focus_ring`): en `card_background` (el fondo)
el fotograma lo tapaba entero y el tile enfocado solo se distinguía por la escala.
⚠️ **Cada tile enseña el fotograma de SU episodio**, y esa imagen no la publica la API: se arma por
convención con el id de la serie y el **número** del episodio (`AnimeImages.episodeThumb`), igual que
las portadas. Va por número y **no por el id del episodio**, que es el error fácil porque el resto
del CDN va por id: para la película de Digimon (serie 1280, episodio id 20309, número 1),
`/screenshots/1280/1.jpg` devuelve la imagen y `/screenshots/1280/20309.jpg` devuelve **403**.
Lo medido antes de fiarse: son **220×124** y pesan 3-8 KB (no hay versión mayor: `?w=640`, `_large`,
`@2x` y `.webp` no existen), la cobertura fue de 36/36 en 6 series —incluidos los episodios 1, 500 y
1175 de One Piece— y un ~8% son fotogramas **casi negros**, que cargan bien y se ven como un
rectángulo oscuro. ⚠️ Cuando falta, el CDN responde **403 con HTML**, no un 404 de imagen, así que el
tile se limpia (`dispose()` + `setImageDrawable(null)`) ANTES de pedir la nueva: sin eso el tile
reciclado se quedaba enseñando el fotograma del episodio anterior, que no se lee como "falta una
imagen" sino como "la rejilla miente". El número va sobre un degradado y con sombra porque tiene que
leerse igual en un fotograma blanco y en uno negro.

**Un solo episodio (películas, especiales):** la cabecera dice "Episodio", sin botón de orden ni
contador "✓ 0 / 1" (el tile ya dice si está visto). La sección NO se esconde entera: los botones de
la portada bajan a `episodes_recycler`, y `firstEpisodeControl(view, fallback)` devuelve la rejilla
(bajando) o "Reproducir" (subiendo) cuando no queda ningún control en la cabecera.

**Cabecera de la sección: buscador de episodios y orden.** En una serie de 1175 capítulos, llegar al
847 a saltos de bloque son muchas pulsaciones; escribirlo son tres. Y quien abre One Piece para ver
lo último no quiere empezar por el episodio 1.

- ⚠️ **Los bloques son trozos de la lista YA ORDENADA, no rangos fijos de números.** En descendente
  el primer chip es `1175-1126`, que es justo a lo que va quien pide ese orden; con rangos fijos,
  pedir "descendente" te dejaba igualmente en el 1-50, solo que del revés. Por eso
  las etiquetas se arman con el primero y el último de cada trozo y **no** con un `IntRange`: uno con
  `first > last` está **vacío** en Kotlin, así que ni etiquetaba ni casaba con ningún episodio.
- ⚠️ `allNumbers` del `EpisodeGridAdapter` va **siempre ascendente**, aunque la rejilla se enseñe del
  revés: de ahí sale "el siguiente a ver", que es el primer episodio SIN VER de la serie. Pasándolo
  en el orden de pantalla, en descendente la marca caía en el último episodio.
- **Buscar manda sobre los bloques**: se filtra por prefijo sobre TODA la serie (escribir `84` saca
  849, 848, 847…), no dentro del bloque visible, que es lo que espera quien escribe un número. Por
  eso el selector de rango se esconde mientras hay filtro: seguiría anunciando un bloque que no es
  lo que hay debajo. Sin coincidencias sale un rótulo propio: una rejilla vacía y muda parece la app rota.
- ⚠️ El **OK del teclado lo cierra** (misma lección que el editor de perfil): mientras está puesto se
  come el D-pad y no se llega ni a los chips ni a la rejilla.
- ⚠️ **La cadena de foco cambió**: lo primero que hay debajo de la portada ya no es la rejilla ni los
  chips, es la cabecera (`firstEpisodeControl`: el selector de rango si lo hay, si no el buscador,
  si no el botón de orden), y de ahí se baja a la rejilla — se recablea en `renderEpisodes`.
  ⚠️ **El buscador solo existe por encima de `EPISODES_PER_BLOCK` (50)**: con 12 episodios a la
  vista, escribir un número es más trabajo que bajar a él. Por eso IZQ/DER de la cabecera también
  se recablean en código, saltándose lo que no esté. El botón de orden dice el orden actual con
  palabras ("Más antiguos primero" / "Más recientes primero"; "↑1 → N" no se entendía). Apuntando la portada directamente a los tiles, el
  buscador y el botón de orden serían inalcanzables bajando, que es exactamente lo que ya pasó una
  vez con los chips.
- Un único `renderEpisodes` decide qué se ve a partir del estado (orden, filtro, bloque), en vez de
  tres caminos que se pisan.

⚠️ **El tile enseña el fotograma ENTERO**: su alto sale del ancho a 16:9 (`ui/RatioImageView`), que
es la proporción de las miniaturas del CDN, así que no hay nada que recortar. No vale
`adjustViewBounds`, que sería lo obvio: ese calcula el alto a partir del drawable **ya cargado**, así
que mientras las imágenes viajan los tiles miden 0 y la rejilla pega un salto cuando llegan las
respuestas — y los episodios sin miniatura (403) se quedarían planos para siempre.

⚠️ Tres cosas que el bloque **no** puede decidir por su cuenta, porque son de la SERIE: el "siguiente
a ver" (`EpisodeGridAdapter.allNumbers`, si no cada bloque pintaba su propio primer-no-visto como si
fuera el siguiente), el denominador de "✓ vistos/total" (`episodesTotal`, si no One Piece con 700
vistos mostraba "✓ 700 / 100") y el índice al que se hace scroll (el del bloque mostrado; con el
índice global el scroll caía fuera de rango en los bloques 2..N y se descartaba en silencio).
⚠️ El **progreso vive en el fragment** (`progressMap`), no solo dentro del adapter: cambiar de bloque
crea un adapter nuevo y el Flow de Room no reemite mientras nadie escriba, así que las barras
desaparecían para el resto de la sesión al cambiar de rango.
**Series relacionadas** (`item_relation_card`): sigue la misma convención que el resto de tarjetas
—póster arriba, distintivos SOBRE el póster, título debajo sobre el fondo de la tarjeta,
`card_focus_bg`—. Antes tenía un lenguaje propio: el texto en una caja oscura pegada al póster y a
10sp/9sp, ilegible desde el sofá. ⚠️ `relation_card_width` y `relation_poster_height` **van juntas**
(el arte es 2:3, así que la altura es el ancho × 1,5) y el póster tiene altura FIJA: cuando se
llevaba "lo que sobrara" de una altura fija de tarjeta (`layout_weight="1"`) salía casi cuadrado
—`centerCrop` se comía un tercio del alto, justo la franja del logotipo— y además cambiaba de tamaño
con la longitud del título, así que las tarjetas de una fila no coincidían. El año va de distintivo
sobre el póster y no en una línea propia: la fila compite por alto con la rejilla de episodios.
⚠️ **A esta fila no se llegaba con el mando.** La rejilla de episodios tiene `layout_weight="1"`, así
que en una serie corta los tiles se quedan arriba y queda un palmo de vacío hasta las relacionadas.
`FocusFinder` prefiere el candidato alineado con el foco **pero solo hasta cierta distancia**: si el
que está en el haz queda más lejos que el borde lejano de otro candidato, decide por distancia
ponderada — y ganaba el botón *Continuar* del panel izquierdo (medido con 4 episodios: 954 px contra
714 px). Por eso el foco de esta zona va cableado a mano: `EpisodeGridAdapter.downFocusId` en la
ÚLTIMA fila de tiles, `nextFocusUp` de la tarjeta a la rejilla, y `nextFocusDown` de la tarjeta **a sí
misma** para que ABAJO —donde no hay nada— no se cuele en el panel izquierdo.
⚠️ Cuando la serie **no tiene relacionadas**, `downFocusId` apunta al **propio tile** (`episode_tile`)
en vez de a `View.NO_ID`: sin destino explícito, ABAJO desde la última fila cruzaba la pantalla hasta
"Agregar a lista" del panel izquierdo, por la misma regla de distancia de `FocusFinder`. Apuntar al
RecyclerView de relacionadas cuando está `gone` tampoco vale: `requestFocus` falla en una vista
invisible y la tecla se quedaría muerta de otra manera.
⚠️ La fila usa `RowLayoutManager` con **`blockStartEdge = false`**: DERECHA en la última tarjeta se
queda dentro (si no, saltaba hacia arriba a un tile de la rejilla), pero IZQUIERDA sí sale, porque a
la izquierda está el panel de la serie y ese paso es legítimo. Es la misma clase que usan las filas
de Inicio; vive en `ui/` por eso.
**Animación de foco unificada en los 7 adapters de tarjeta:** `animate().scaleX/Y(1.10).translationZ(8f)` a 120ms
(nunca `elevation` en seco, y siempre con lift de Z — sin él la tarjeta escalada se dibuja DEBAJO de sus
vecinas). ⚠️ `ServerAdapter` y `FilterChipAdapter` **quedan fuera** de esa convención (usan su propio
resaltado); `SkeletonAdapter` no es focusable. Clicks de adapter SIEMPRE con guard:
`val pos = bindingAdapterPosition; if (pos != NO_POSITION)`.
Espaciados de grilla SIEMPRE en dp convertidos con `displayMetrics.density` (nunca px crudos).
El ancho de las tarjetas de las filas horizontales del Inicio vive en `@dimen/home_card_width`, que
comparten `item_home_poster` y el skeleton de `view_home_row` (si divergen, los huecos no caen donde
caerán las tarjetas). ⚠️ Su título lleva **`minLines="2"`** además de `maxLines="2"`: sin reservar la
segunda línea, las tarjetas de título corto medían menos y la fila salía escalonada — el mismo
problema que el rótulo "ACTIVO" de los perfiles.
Las grillas usan `setHasFixedSize(true)`; los adapters son `ListAdapter`/DiffUtil y el badge de vistos en
Mi Lista se actualiza con **bind parcial por payload** (no recarga la portada). ⚠️ **No pongas
`clipChildren="false"` en estos RecyclerView** (ni en su root): la animación de foco escala 1.10 +
`translationZ`, y sin clip la tarjeta de la fila superior se dibuja **sobre la cabecera/pestañas**. Con
`clipToPadding="false"` + el padding del RV basta para que la escala se vea bien recortada en el borde
(las filas horizontales del Inicio llevan `paddingVertical="12dp"` para absorber la escala).
⚠️ **La fila de *Series relacionadas* necesitaba ese hueco y no podía tenerlo con padding a secas**:
sus tarjetas tienen que empezar exactamente donde empieza el rótulo de la sección, así que un padding
horizontal descuadraba la fila entera, y sin hueco la PRIMERA tarjeta se cortaba por la izquierda al
escalarse (medido: 19 px). Se resuelve con **padding horizontal + márgenes NEGATIVOS del mismo
valor** (8dp): la fila se ensancha hacia el margen vacío de la columna, pero sus tarjetas siguen
alineadas con el rótulo. La columna lleva `clipToPadding="false"` para no recortar esa fila más
ancha.
⚠️ **La regla, en una línea:** todo contenedor con tarjetas que escalan necesita **hueco propio**
(padding con `clipToPadding="false"`, y márgenes negativos del mismo valor si las tarjetas tienen que
seguir alineadas con algo de fuera), nunca quitar el recorte de un contenedor que además guarda otra
cosa. Revisado contenedor a contenedor midiendo en el emulador (la pista es que
`uiautomator` da los límites YA recortados: si la tarjeta enfocada no mide exactamente 1,10 × la de
al lado, se está recortando). Catálogo, Búsqueda, Mi Lista, Horario, Perfiles, las filas de Inicio y
la rejilla de episodios pasan; la **lista de ficheros de Copia de seguridad NO pasaba** —la fila
enfocada se quedaba sin los lados del aro de foco, solo con el trazo de arriba y el de abajo— y se
arregló con la misma pareja padding/margen negativo, puesta en el **contenedor** de la lista (un hijo
lo recorta su padre, así que ensanchar solo la lista dentro de un FrameLayout normal no servía de
nada). ⚠️ Las filas de Inicio pasan **por 1 px** (47 px de escala contra 12dp de padding): si crece
la tarjeta —otra línea de título, un póster más alto— hay que subir ese padding a la vez.
⚠️ **Lo que NO vale es `clipChildren="false"` en la columna**, aunque parezca el camino corto (fue el
primer intento y hubo que deshacerlo). `clipChildren` de un padre recorta a cada hijo **a los límites
del hijo**, así que es justo lo que mantiene los tiles de la rejilla de episodios dentro de la
rejilla: al quitarlo, los tiles a medio scroll se dibujaban **sobre la cabecera "Episodios"**
(comprobado en el emulador: las cajas del 11 al 15 tapaban el rótulo). Es también la razón de que un
`clipChildren="false"` en el propio RecyclerView de relacionadas no bastara: la columna lo volvía a
recortar por el borde del RecyclerView.

- **Catálogo y Búsqueda** (`item_catalog_anime`): título, y el **tipo como distintivo sobre el
  póster SOLO si no es "TV Anime"** (`MediaType.badgeFor`). Casi todo el catálogo es "TV Anime", así
  que una línea de tipo en cada tarjeta era ruido; Película / OVA / Especial sí se marcan.
- **Mi Lista** (`item_mylist_card`): título + **año · estado** en UNA línea (el tipo solo si no es
  "TV Anime", `MediaType.badgeFor`: con él siempre se partía en tres líneas) + badge "▶ vistos/total".
- **Horario** (`item_schedule_card`): título + **tipo** + fecha relativa + badge "▶ Ep N". "Hoy" NO se
  escribe (`RelativeDate.isToday`; la pestaña del día ya lo dice) y la línea queda INVISIBLE, no
  GONE: en un mismo día conviven las de hoy y las que aún no han salido ("hace 7 días").

Iconos: vectoriales Material en `res/drawable/ic_*.xml` — reproductor (play/pause/skip/replay_10/forward_10/
dns/check_circle) sobre `icon_button_bg`, tabs y cabeceras (`ic_catalog`/`ic_schedule`/`ic_list`) y el corazón
de favorito (`ic_favorite`/`ic_favorite_border`). El indicador de **foco** está unificado en `@color/accent`
vía `@color/focus_stroke` (grillas, tabs, chips y barra de búsqueda; antes mezclaba rojo/oro/morado).
Tamaños compartidos en `res/values/dimens.xml`; strings de UI en `strings.xml`. ⚠️ La regla de "sin
literales" **no se cumple del todo**: quedan ~10 `android:text` literales (placeholders y símbolos como
`"0:00"`, `"EP 1"`, `"▶"`, `"✓"`, más `"Tipo:"` y `"Todos"`) y 9 `contentDescription` en castellano
directamente en los layouts del reproductor y la búsqueda. Paleta: `accent #7B6CF6`, `accent_light #B09CF8`, `bg_dark #121212` (fondo
único de todas las pantallas), más variantes translúcidas derivadas en colors.xml (`accent_line #CC...`,
`accent_badge_bg #55...`) — al cambiar el acento hay que actualizarlas juntas.

---

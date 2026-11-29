# Navegación, Inicio y arranque

> Detalle movido desde `android/CLAUDE.md`. Léelo antes de tocar esta parte de la app.

## Navegación entre secciones (`MainActivity`)

**Barra lateral** con 4 secciones (Inicio/Catálogo/Horario/MiLista; **Inicio es el aterrizaje**, `activeTab=0`) +
`R.id.fragment_container`. Catálogo/Horario/MiLista son **coherentes** (menú + grilla); el **Inicio**
(`ui/home/HomeFragment`) son **filas horizontales**, en este orden: *Continuar viendo* (reanuda directo
en el reproductor con los extras derivados de `favorite_series` + `autoResume=true`), *Mi lista · Viendo*,
*Mi lista · Por ver*, y tres filas de **descubrimiento** del catálogo (*En emisión*, *Mejor valorados*,
*Películas*). Las locales salen de Room; las de descubrimiento de `HomeViewModel`.

- **HERO de Inicio** (`ui/home/HomeBannerView` + `BannerViewModel` + `data/Recommendations`), FIJO
  arriba (`home_hero_height`, 320dp, ~60 % de la pantalla, al estilo Stremio): las filas se desplazan
  por debajo, y el backdrop va a TODO el ancho —también por debajo de la barra lateral, que plegada
  es transparente— fundiéndose con el fondo. El texto va pegado abajo y alineado con las filas
  (`home_hero_text_start`). Las filas se MONTAN `home_hero_overlap` (72dp) sobre su fundido inferior:
  el rótulo de la fila enfocada queda sobre la imagen, con 40dp de aire bajo el texto del hero. ⚠️ Los dimens van emparejados (no se pueden
  restar en XML; ver `dimens.xml`), y el alto está medido: con el hero a 340dp la fila de pósters
  (~300dp) ya no cabía entera y se cortaba por abajo. ⚠️ Lo que asoma por encima de la fila anclada
  se desvanece en el `paddingTop` del scroll (`home_rows_fade`): Android pinta el difuminado DEBAJO
  del padding, encima del rótulo, y `SectionScrollView` lo sube al padding (`getTopPaddingOffset`);
  abajo no difumina (se comía el título de las tarjetas). Dos modos:
  - **Vista previa** (`showPreview`, desde `HomeFragment.onFocusMoved`, un listener de foco global):
    con el foco en una tarjeta de cualquier fila, enseña ESA serie — backdrop (deducido de la
    portada con `AnimeImages.backdropFromCover` y solo si es nítido), título completo, metadatos y
    sinopsis. Primero lo que trae la tarjeta, al instante; luego su ficha (`getSeries`, cacheada) con
    puntuación y sinopsis. ⚠️ La ficha se pide tras 350 ms y cancelando la anterior —recorrer una
    fila no puede lanzar una petición por tarjeta— y solo se aplica si el foco SIGUE en la misma
    tarjeta. Es el "fondo que sigue al foco" de Netflix / Apple TV, y arregla los títulos cortados.
  - **Recomendadas** (`setSlides`): con el foco EN el hero (ARRIBA desde la primera fila), el
    carrusel. IZQ/DER cambian de diapositiva, CENTRO abre la ficha ("Ver ficha" se enciende con el
    foco), y sin vista previa avanza solo cada 8 s, también con el foco en él (IZQ/DER reinician la
    cuenta). ⚠️ ABAJO vuelve a la tarjeta de la que
    se subió (`onExitDown` + `lastCard`), no a la que `FocusFinder` vea más cerca bajo un hero que
    ocupa todo el ancho.
  - **Degradados y animaciones**: el oscurecido de la izquierda y el fundido de abajo NO son
    `<gradient>` de XML (tres colores unidos con rectas: un codo visible y un borde donde llega a
    transparente) sino `ui/SoftGradient` (curva smoothstep en 16 paradas; su curva lleva test JVM).
    Al cambiar de serie el texto sale y entra deslizándose (`swapText`; el último `render` gana si
    llega otro a mitad del fundido), el backdrop funde en `CROSSFADE_MS` y el punto activo se estira
    animado.
  - **Logo de título** (como Stremio): `data/TitleLogos` resuelve `malId` (del sitio) → IMDb (ARM,
    arm.haglund.dev) → PNG transparente de metahub (la infraestructura de imágenes de Stremio).
    Medido el 2026-11-28 con el catálogo real: 18/20 de Recientes y 19/20 de Mejor valorados lo
    tienen. El título del sitio se queda DEBAJO en pequeño: el logo es el nombre internacional y a
    veces el de la franquicia ("JoJo's Bizarre Adventure" para *Steel Ball Run*), sin temporada. El
    hero solo pasa a modo logo cuando el logo CARGA (sin logo o sin red: el título grande de
    siempre). Las diapositivas se resuelven en `BannerViewModel` antes de publicarse (así salen de
    caché, sin saltar del texto al logo); la vista previa, en el `previewJob` junto a la ficha. Una
    petición a ARM por serie: el resultado se guarda en SharedPreferences `title_logos` (encontrado
    30 días; "no tiene" 3 días; un fallo del servicio no se guarda). ⚠️ Servicios de terceros no
    oficiales, y ven qué series se miran (solo el id público, sin datos del usuario).
  - ⚠️ **El texto tiene que caber en el alto FIJO del hero** (`fitLines`): el carrusel lleva además
    "Ver ficha" y los puntos, y con un título de dos líneas ("Steel Ball Run: JoJo no Kimyou na
    Bouken") el bloque se salía por abajo. En el carrusel: título a 1 línea y sinopsis a 2; en la
    vista previa (sin controles): 2 y 3. Medido en las 8 diapositivas: mismo margen inferior en todas.
    Con LOGO el título es una línea pequeña y, en el carrusel, la sinopsis baja a 1 línea y los
    controles se acercan (10dp): con el logo a 72dp el bloque medía 225dp en un hueco de 184 y "Ver
    ficha" desaparecía; con 56dp acaba justo en el límite (medido con uiautomator).
  - **El foco inicial va al banner** si ya tiene recomendadas; si no (tardan unos segundos la primera
    vez), a *Continuar viendo* > listas > descubrir, y SUBE al banner cuando llegan solo si el usuario
    no ha pulsado nada desde entonces (`bannerFocusPendingAt` contra `keyTicks`). No cuenta para
    "Inicio vacío"; sin recomendadas deja de ser enfocable.
  - **De dónde salen:** se intercalan de una en una las *Series relacionadas* de hasta 3 series de
    Viendo/Favoritos (intercaladas a su vez entre sí, para que una franquicia larga no se coma la
    cuota; **sin las precuelas**, `Recommendations.relatedSlugs`: quien ve la 2.ª temporada ya ha
    visto o se ha saltado la 1.ª, y se la ofrecía como descubrimiento), *En emisión* y *Mejor valorados*. Fuera lo que el perfil ya tiene (`getFavorites`, que
    incluye las filas `none` de *Continuar viendo*): recomendar es descubrir. También EN VIVO: añadir
    una serie del banner a una lista la quita de él.
  - ⚠️ **Solo entran las que tienen backdrop nítido** (`AnimeImages.isSharpBanner`), y eso cuesta
    pedir su ficha y descargar el backdrop: el catálogo no trae ni backdrop ni puntuación. Se miran
    como mucho 16 candidatas en tandas de 4 y se para en 8. La comprobación usa la MISMA petición de
    Coil que el pintado (`BannerViewModel.bannerRequest`), así que al mostrarlo sale de caché.
  - Con menos de 3 (calculando, sin red, o el perfil se las ha ido añadiendo) se esconde entero.
    Se recalcula al cambiar de perfil.
  - ⚠️ **DERECHA se consume también en la última diapositiva** (si no, `FocusFinder` bajaría a una
    fila); IZQUIERDA en la primera NO, para que `MainActivity` la lleve a la barra lateral.
- **"Ver todo"** al final de cada fila de descubrimiento (En emisión, Mejor valorados, Películas):
  abre el Catálogo con el filtro de esa fila (`HomeViewModel.Kind.filter` →
  `MainActivity.openCatalogWith` → `BrowseFragment.showFiltered`), con los chips marcados y el foco
  en el primero. ⚠️ Es un ítem MÁS de `CatalogRowAdapter` (`Item.SeeAll`), no un `ConcatAdapter`: el
  hero reconoce la fila por el tipo de su adaptador (`onFocusMoved`), y un pie fuera de la lista
  descuadra el `itemCount` que notifica `ListAdapter`. Si el Catálogo aún no existía, el filtro
  espera en `pendingFilter` a que se cree su vista.
- ***Continuar viendo* en tarjetas HORIZONTALES** (`item_continue_card`, Netflix / Apple TV
  "Siguiente"): el fotograma del episodio que toca en 16:9 (`AnimeImages.episodeThumbFromCover`; si
  el CDN da 403, la portada recortada), la barra de lo visto sobre la imagen y debajo "Episodio N ·
  quedan X min" (`ContinueText`, mitad pura con tests: redondea hacia arriba y no dice nada sin
  duración). `continue_card_width`/`continue_thumb_height` van juntas (16:9). La miniatura del CDN
  mide 220×124, así que se ve suave: no hay versión mayor. Hueco de 20dp entre tarjetas (no 10):
  al crecer con el foco una tarjeta tan ancha pisaba a la vecina.
- **Quitar de *Continuar viendo*: mantener pulsado** sobre la tarjeta (mismo gesto que la rejilla de
  episodios de la ficha, que es donde la app ya esconde la acción secundaria de una tarjeta).
  Pregunta antes, porque **borra el punto de reanudación** y el gesto es hermano del que abre la
  ficha: un mantenido accidental no puede tirar media hora de episodio sin avisar.
  ⚠️ `LocalRepository.removeFromContinue` borra el progreso de la serie **entera**, no solo el del
  episodio de la tarjeta: la fila muestra un episodio por serie (el más reciente sin terminar), así
  que quitando solo ese la serie reaparecería al instante con el anterior. Y si la fila de
  `favorite_series` existía SOLO para dar título y portada a la tarjeta (`listType="none"` sin
  favorito, que es como la crea `saveProgress`), se va con ella — la misma regla que aplica
  `setFavorite` por el otro lado. Lo visto **no** se toca.
  ⚠️ El foco del diálogo se pide **a mano** (`getButton(BUTTON_POSITIVE).requestFocus()` en un
  `setOnShowListener`): un `AlertDialog` con botones aterriza el foco en el `buttonPanel` que los
  contiene, no en un botón, así que no se ve ningún indicador y CENTRO no hace nada — con un mando
  el diálogo parece colgado (comprobado en el emulador). El de la ficha no lo necesita porque usa
  `setItems`, y ahí la lista sí selecciona su primer elemento.
  Quitar la última tarjeta esconde la sección entera, y de que el foco no se pierda ya se encarga
  `rescuingFocus` (verificado: salta a *Mi lista · Viendo*).
- ⚠️ **`HomeViewModel` es propio y no se reutiliza `BrowseViewModel`**: ese acumula páginas para el
  scroll infinito del catálogo, y aquí cada fila es una única página que no crece — compartirlo haría
  que Inicio y Catálogo se pisaran la paginación. Carga **una vez por sesión** (`started`).
- Cada fila **carga y falla por separado** (`Row(items, loading, failed)`): su propio skeleton
  (`row_skeleton`, con el mismo pulso de alpha que el catálogo) y su propio botón Reintentar
  (`vm.retry(kind)`). Una fila que no responde no puede dejar Inicio en blanco. Una fila que acaba
  vacía y sin error se esconde entera: un rótulo sin tarjetas debajo parece un fallo de la app.
- **El foco de las filas está alineado, no "lo mínimo".** Dos piezas propias, las dos solo de Inicio:
  `ui/SectionScrollView` ancla **arriba** la sección que recibe el foco (lo comparte la ficha de serie) (su rótulo queda justo bajo la barra
  de pestañas) y `ui/RowLayoutManager` ancla la tarjeta enfocada al **inicio** de su fila (lo comparte
  la fila de *Series relacionadas* de la ficha). El
  desplazamiento mínimo de serie dejaba la fila recién enfocada pegada al borde inferior —con el
  título de sus tarjetas cortado por el borde de la pantalla y sin asomar la fila siguiente— y la
  tarjeta pegada al borde derecho, sin ver nada de lo que venía después.
  ⚠️ Alinear la tarjeta **también arregla el movimiento vertical**, que era de donde venía la
  sensación de foco caprichoso: `FocusFinder` elige por geometría, así que bajar de una fila ya
  desplazada a otra sin desplazar aterrizaba en una tarjeta distinta cada vez. Con todas las filas
  alineando en la misma X, ARRIBA/ABAJO cae siempre en la tarjeta que la fila destino tenía
  seleccionada — y volver a una fila recupera la que dejaste, sin guardar ningún índice.
  ⚠️ **Solo se ancla la sección que CABE en la pantalla** (`anchorable`). Una más alta —la rejilla de
  episodios de una serie larga— se queda con el desplazamiento normal: anclada, el scroll se quedaría
  clavado en su borde superior y al bajar dentro de ella el foco se saldría por debajo del borde y
  desaparecería. Y a ese desplazamiento normal, que es el MÍNIMO para que quepa lo enfocado, se le
  "engorda" el rectángulo (`FOCUS_MARGIN_DP`) para que el tile no quede pegado al borde de abajo y se
  vea que hay otra fila detrás.
  ⚠️ `SectionScrollView` **no deduce** las secciones de la jerarquía: se las registra `HomeFragment`
  (`registerRow`). Las locales cuelgan del contenido y las de descubrimiento de `discovery_rows`, así
  que cualquier regla estructural trataría *todas* las de descubrimiento como una sola fila. Y anula
  su propio desplazamiento (devolviendo 0 en `computeScrollDeltaToGetChildRectOnScreen`) **solo**
  cuando el foco está dentro de una fila registrada: el botón del estado vacío sigue con el
  comportamiento normal.
- ⚠️ **En el extremo de una fila, IZQ/DER no salen de ella** (`RowLayoutManager.onInterceptFocusSearch`).
  Cuando el `RecyclerView` no encuentra a dónde ir delega en el padre, y `FocusFinder` se lleva el foco
  a la tarjeta más cercana de OTRA fila: en *Películas*, con una sola tarjeta, DERECHA saltaba a *Mejor
  valorados* y arrastraba el scroll. Va en `onInterceptFocusSearch` y **no** en `onFocusSearchFailed`,
  que es donde parecía tocar: lo que devuelve esa otra pasa por `isPreferredNextFocus`, que descarta
  explícitamente `next == focused` y cae en el `super.focusSearch` del padre — o sea, el salto seguía
  ocurriendo (comprobado en el emulador). Solo se interceptan LEFT/RIGHT **y solo en el extremo**:
  interceptar ARRIBA/ABAJO dejaría Inicio con una sola fila alcanzable.
- ⚠️ **Ninguna rejilla vacía debe ser focusable**, y vale para las cuatro: con `afterDescendants` y
  cero hijos el propio RecyclerView acepta el foco y no dibuja nada, así que el foco "desaparece" de la
  pantalla. Catálogo (`animeGrid.isFocusable = prev.isNotEmpty()`, y false en el error) y la rejilla de
  episodios (`recycler.isFocusable = shown.isNotEmpty()`) lo hacen en código; Mi Lista y Horario
  esconden el recycler. En el Catálogo se volvió urgente al quitar la barra de búsqueda: ABAJO desde un
  chip pasó a ser la pulsación que cae en el hueco.
- ⚠️ Sin tarjetas, la fila **no debe ser focusable**: con `descendantFocusability=afterDescendants` y
  ningún hijo focusable el foco se para en el RecyclerView vacío y el D-pad se queda ahí sin nada que
  hacer. (Las filas locales resuelven lo mismo escondiendo la sección.)
- ⚠️ **El foco inicial se recalcula en cada intento, no se fija al primer destino.** Prioridad:
  reanudar > mis listas > descubrir. Las filas se llenan en el orden en que responden Room y la red,
  no en el orden en que se ven: fijando el destino la primera vez que una fila no estaba vacía, el
  foco aterrizaba en *Mi lista · Viendo* cuando su consulta ganaba la carrera a *Continuar viendo*
  (medido en el emulador). La comprobación buena es `childCount > 0`, no "la lista no está vacía":
  una fila recién poblada tarda un layout en tener hijos y un `requestFocus()` sin hijos falla en
  silencio — por eso hay un único `OnGlobalLayoutListener` en la raíz que reintenta y se quita solo.
  Ese listener se **desregistra al ocultarse el tab** (el ViewTreeObserver es el de la ventana, así que
  seguía disparando desde Catálogo y al volver a Inicio se llevaba el foco de la pestaña a una fila) y
  también **en cuanto el usuario pulsa una tecla**, vía `MainActivity.keyTicks`: colocar el foco inicial
  vale solo mientras NADIE lo ha puesto. Sin eso, el usuario que subía a la barra y caminaba hasta otra
  pestaña se encontraba con que la fila recién cargada le arrancaba el foco, y el CENTRO que ya tenía en
  el dedo abría una ficha en vez de cambiar de sección.
- ⚠️ **El foco inicial espera a las filas LOCALES del perfil activo** (`localLoadedFor`,
  `initialFocusTarget`). Al elegir en el selector un perfil con algo que reanudar viniendo de otro
  vacío, el foco caía en *En emisión* —la red ya había respondido y Room aún no— y *Continuar
  viendo* aparecía encima un instante después, empujándolo fuera de la pantalla: Inicio sin ningún
  aro (pasaba siempre, también en la 1.5.13). Hacen falta las dos esperas: a que Room haya emitido
  las tres filas PARA ESE PERFIL, y a que la fila con datos tenga tarjetas dibujadas (`childCount`
  sigue a 0 hasta el layout, y saltarla cedía el foco a la siguiente). El rescate de foco sigue con
  `bestFocusTarget`, que no espera: ahí lo urgente es no perderlo. Y `placeInitialFocus` ya no da
  por bueno el foco que hay dentro cuando se ha pedido recolocarlo (`forceFocusPlacement`).
- ⚠️ **El foco por defecto de la ventana se da a la BARRA lateral** (`MainActivity.onCreate`): la
  barra va después del contenido en el layout, y sin eso el sistema daba el foco a lo primero que
  cargara en Inicio (una fila de descubrimiento); Inicio, al verlo ya dentro, entendía que el
  usuario navegaba y no lo llevaba a *Continuar viendo*.
- ⚠️ **Esconder una vista que tiene el foco lo expulsa de la sección**, y por eso existe
  `ui/FocusRescue.kt` (`rescuingFocus`), la ÚNICA implementación de la regla — la usan Inicio y Mi
  Lista, cada una con su política de destino:
  Android no deja el foco en null, hace `clearFocus()` y lo reasigna al primer focusable de la ventana
  —la pestaña INICIO—, y `focusPlaced` impedía recolocarlo. Pasa al pulsar "Reintentar" (el propio
  botón se esconde al pasar a cargando) y cuando un colector de Room vacía una sección teniendo el
  foco dentro (marcar visto el último pendiente, quitar la serie de la lista, cambiar de perfil).
  ⚠️ El destino tiene que estar **mostrado** (`isShown`), no solo tener hijos: una sección que acaba
  de pasar a GONE conserva sus hijos (el diff de `submitList` es asíncrono y un contenedor GONE ya no
  se dispone, así que el RecyclerView no recicla nada) y `requestFocus()` NO mira la visibilidad de
  los ancestros — el rescate metía el foco justo en la fila que lo había provocado, invisible y sobre
  una tarjeta que ya no existe (o, al cambiar de perfil, sobre los pósters del perfil anterior).
  ⚠️ Los botones "Reintentar" son destinos de primera: cuando las filas de descubrimiento fallan son
  lo único focusable de Inicio, y además el que se pulsó recupera el foco al reaparecer — si no, había
  que volver a bajar toda la página en CADA intento.
- El **estado vacío accionable** (botón "Explorar el catálogo") sale solo si están vacías las tres
  filas locales **y** las tres de catálogo; mientras una carga, no. Antes alguien que solo hubiera
  guardado series en *Por ver* leía "Aún no has empezado a ver nada" con su lista llena. ⚠️ Al añadir/mover una
sección hay que actualizar **todos** los arrays/índices: `tabTags`, `lastFocus[]`, `navSections`
(su orden ES el índice de la sección), `newFragment`.

**Jerarquía de navegación**: la barra lateral es el primer nivel (foco = píldora de acento, sección
activa = icono en acento); el segundo nivel (días del Horario, sub-listas de Mi Lista,
`subtab_background`) es más ligero —foco con aro fino, activa con texto en acento y subrayado
fino—. `tab_background` ya solo lo usa el botón Reintentar del Horario. El subrayado es un trazo con los otros lados fuera (insets negativos):
`gravity` en layer-list es de API 23.

**Título completo al enfocar** (`ui/CardTitle.kt`, `showFullTitleWhileFocused`, en los 7 adapters de
tarjeta con título): si el título se cortó, pasa a una línea que se desplaza y vuelve al perder el
foco. ⚠️ Se fija la ALTURA antes de pasar a una línea, o la tarjeta encogería y la fila saltaría.
El catálogo no trae el título en español (`aka` solo está en la ficha), por eso no se usa ese.

**La barra está en TODAS las pantallas de navegación**, no solo en `MainActivity`: también en la
ficha (`SeriesActivity`), la búsqueda (`SearchActivity`) y los ajustes (`ProfileSettingsActivity`).
Sin ella, entrar en una ficha se sentía como cambiar de app. ⚠️ La ficha sigue siendo una Activity
aparte (regla de abajo): la barra va a las Activities, no las Activities a `fragment_container`. Lo
común (elementos, abrir/plegar, avatar del perfil) vive en `ui/NavRail`; cada pantalla pone:
- **Secciones** → `NavRail.openMainSection`: vuelve a la `MainActivity` de debajo
  (`CLEAR_TOP|SINGLE_TOP`, así conserva pestañas, filtros y scroll; `onNewIntent` abre la sección).
  Sin una debajo (p. ej. desde Watch Next), la arranca en esa sección (`EXTRA_SECTION` en `onCreate`).
- **Su propio elemento** va marcado (Buscar en la búsqueda, Ajustes en los ajustes; ninguna sección
  en la ficha) y pulsarlo devuelve el foco a la pantalla en vez de apilar otra igual.
- **Punto de entrada** (`entryItem`): IZQUIERDA desde el contenido entra SIEMPRE por el mismo
  elemento (la ficha por Inicio, la búsqueda por Buscar, los ajustes por Ajustes). Por geometría caía
  en el que estuviera a la misma altura —Ajustes, bajando por los episodios—. `MainActivity` no lo
  usa: ya entra por la sección activa en su `dispatchKeyEvent`.
- ⚠️ **ARRIBA/ABAJO dentro de la barra están encadenados a mano** (perfil → Buscar → secciones →
  Ajustes; los extremos apuntan a sí mismos). Por geometría, con la barra ABIERTA las tarjetas del
  contenido caen dentro de su columna, y el hueco entre Buscar e Inicio las hacía más cercanas: ABAJO
  desde Buscar se iba a los resultados (comprobado en el emulador).
- En la ficha el backdrop pasa por debajo de la barra (contenedor a todo el ancho) y los bloques de
  texto se apartan con `rail_content_start`; la búsqueda y los ajustes, de fondo liso, llevan solo
  `layout_marginStart="@dimen/nav_rail_width"`.

**Barra lateral de navegación** (`view_nav_rail` + `ui/NavRail`, como Netflix / Disney+ / Apple TV;
sustituye a la barra de pestañas de arriba, que se comía 52dp de alto en todas las pantallas).
De arriba abajo: **perfil** (avatar + nombre; abre los ajustes del perfil), **Buscar**, las cuatro
**secciones**, **Ajustes** y el **reloj**.
- **Plegada** (`nav_rail_width`, 72dp) solo enseña iconos; la sección activa va en acento
  (`isSelected`, `color/nav_item_color`). Con el foco dentro se **abre** (`nav_rail_width_open`) con
  los nombres, POR ENCIMA del contenido —no lo empuja: re-maquetar las rejillas en cada pulsación
  sería caro— y `nav_scrim` oscurece lo de debajo. La abre/pliega `NavRail.setOpen` desde un listener de
  foco global. ⚠️ Solo tras la primera pulsación (`keyTicks > 0`): al arrancar, antes de que Inicio
  tenga nada enfocable, el sistema da el foco al primer elemento de la barra y abrirla ahí era un
  parpadeo que nadie había pedido.
- **Transparente plegada** (degradado de `SoftGradient` desde el borde, `RAIL_ALPHA`), como Stremio:
  `fragment_container` va a todo el ancho y cada sección deja su hueco con
  `layout_marginStart="@dimen/nav_rail_width"` en su raíz (Catálogo, Horario, Mi Lista; en Inicio, el
  scroll y el estado vacío), salvo el hero de Inicio, que pasa por debajo. ⚠️ Una sección nueva
  tiene que llevar ese margen o se pintará debajo de los iconos. **Abierta** va casi opaca y solo
  se difumina su borde (`NavRail.setOpen` cambia el fondo): transparente, los nombres se leían encima del
  texto del hero.
- El foco va con una píldora de acento (`nav_item_bg`). Los extremos (perfil arriba, Ajustes abajo)
  apuntan su `nextFocusUp/Down` a sí mismos: sin eso `FocusFinder` se escapaba al contenido.
- **El reloj** es un `TextClock` (una TV no tiene barra de estado): se suscribe solo al tick del
  sistema mientras está en la ventana, sin segundos. ⚠️ No focusable: sería una parada muerta.
- El avatar se pinta con `ProfileAvatars` combinando nombre y color del perfil activo.

La búsqueda es una pantalla aparte:
`ui/browse/SearchActivity` (campo grande + búsqueda en vivo con debounce; **con la búsqueda vacía
enseña "Populares ahora"** —`order=popular`, pedido aparte del `vm` para no mezclarse con la
paginación— en vez de una pantalla en blanco; ⚠️ la tecla 🔍/ENTER del teclado lo CIERRA y lleva el
foco al primer resultado: el teclado tapa media pantalla y se come el D-pad; reutiliza
`CatalogAnimeAdapter`/`BrowseViewModel`), y se llega **solo desde la barra global** (botón BUSCAR,
junto al avatar). El Catálogo ya **no** tiene barra de búsqueda propia: era un lanzador duplicado de
lo que ya se puede hacer desde cualquier pestaña, y su cabecera ahora es como la del resto de
secciones (título + controles). En `SearchActivity` la grilla tiene **espaciado** (decoración
local 8dp), **skeleton** de carga (reutiliza `SkeletonAdapter`, pulso alpha), cabecera **"N resultados"**
(`CatalogPage.total`), **scroll infinito** (mismo patrón de paginación que BrowseFragment, con
`pendingPage`/`lastQuery`) y una hairline bajo la barra. Al borrar la query bajo 2 caracteres se llama
`vm.cancelSearch()` y el colector descarta páginas obsoletas (`lastQuery.length < 2`).
⚠️ **Las respuestas del catálogo van numeradas (`BrowseViewModel.CatalogResult`), y no es
decoración.** `CatalogPage` es un `data class` y `_catalog` un StateFlow, que **conflata valores
iguales**: dos consultas DISTINTAS devuelven muy a menudo exactamente la misma página —comprobado
contra el sitio: `digim`, `digimo` y `digimon` dan los mismos 15 resultados y el mismo `total`—, así
que la segunda no llegaba nunca al colector. Reproducido en el emulador: al escribir el nombre letra
a letra, la pantalla mostraba los 15 resultados con `digim` y al añadir la **o** se quedaba con el
esqueleto pulsando **para siempre**, sin resultados y sin mensaje. Con el contador cada respuesta es
un valor distinto y siempre se emite. Cubre también dos búsquedas seguidas **sin resultados** (las dos
son `CatalogPage(emptyList(), 0)`) y repetir la MISMA consulta tras borrarla. Es el mismo fallo que
`_error` ya tenía documentado —y que allí se tapa poniendo `null` antes de cada petición—, pero con el
contador no depende de que el colector llegue a ver el valor intermedio.
⚠️ **Un fallo de red se distingue de un fallo de paginación por la PÁGINA pedida** (`pendingPage > 1`),
no por que el adaptador tenga tarjetas: al empezar una búsqueda nueva se enseña el esqueleto pero la
lista sigue guardando los resultados de la búsqueda anterior, así que un fallo de la primera página
salía como un Toast de "no se pudieron cargar más" —que se va solo— y dejaba otra vez el esqueleto
puesto para siempre.
⚠️ **Teclado por
foco:** `windowSoftInputMode=stateUnchanged` + listener de foco del input (`showIme` al enfocar, `hideIme`
al perder foco/bajar a resultados) **+ reintento en `onWindowFocusChanged(true)`** (el `showSoftInput` de
onCreate se ignora porque la ventana aún no tiene foco), para que el teclado salga al entrar y BACK no se
"coma" un toque.

- **Estado y foco persistentes:** los fragments **no se destruyen** — se usa `add()/show()/hide()` (no
  `replace()`). Así se conservan filtros, búsqueda, sub-lista, páginas cargadas y scroll. Un
  `OnGlobalFocusChangeListener` recuerda el último foco por tab (`lastFocus[]` guarda `FocusMemory`:
  la View **y su posición de adapter** si era item de RecyclerView; al restaurar se prefiere
  `findViewHolderForAdapterPosition` porque la View puede haberse re-bindeado a otro ítem).
- **BACK sube un nivel** (`MainActivity.dispatchKeyEvent`): rejilla → menú de la sección → barra
  lateral (la sección activa) → y solo entonces pregunta si cerrar. El "menú" es la fila de controles de la cabecera, marcada en
  cada layout con **`@id/section_menu`** (filtros del Catálogo, días del Horario, sub-listas de Mi
  Lista); Inicio no la tiene, así que va derecho a la barra.
  ⚠️ Marcado explícito y no heurística. Antes era "el primer focusable que no vive dentro de un
  RecyclerView", que funcionaba **solo** porque el Catálogo tenía un `EditText` de búsqueda: al
  quitarlo, su primer focusable pasó a ser un chip de filtro —que sí vive en un RecyclerView— y BACK
  se saltaba el nivel del menú de golpe. Por lo mismo, la condición de "subir al menú" es *no estar
  ya dentro de él* (`section_menu` entre los ancestros) y no "estar dentro de un RecyclerView": con
  el menú siendo una fila de chips, esa condición lo re-enfocaba a sí mismo y BACK dejaba de subir.
  ⚠️ `sectionMenu()` filtra igual que `firstFocusable` (`canHostFocus`): un `HorizontalScrollView` es
  focusable por su constructor y un RecyclerView vacío también acepta el foco, así que en el Horario
  sin red —sin botones de día todavía— BACK dejaba el foco en el scroll de la cabecera, sin ningún
  indicador en pantalla y sin nada que hacer con CENTRO.
  ⚠️ `sectionMenu()` parte de `addFocusables` y **no** de `container.findViewById`: los fragments de
  los tabs se ocultan con `hide()`, no se destruyen, así que un findViewById encontraría el menú de
  otra sección. ⚠️ Salta de golpe: NO recorre el scroll (antes preguntaba cerrar desde
  cualquier punto, y desde la fila 15 del catálogo la única salida era pulsar ARRIBA una vez por fila).
- **Navegación con la barra lateral** (`dispatchKeyEvent`):
  - **DERECHA desde la barra** entra en la sección: donde se dejó (`lastFocus[]`) o, la primera vez,
    por la opción ACTIVA de su menú (`entryPoint`: el día de hoy en el Horario, la sub-lista en Mi
    Lista; sin menú, el primer elemento). Si el elemento es OTRA sección, primero la abre: llegar a
    "Catálogo" y pulsar DERECHA no puede meterte en Inicio. CENTRO hace lo mismo.
  - **IZQUIERDA en el borde izquierdo del contenido** va a la barra, a la sección activa. Primero se
    deja actuar a las vistas (el banner cambia de diapositiva con IZQUIERDA; en la PRIMERA no la
    consume, para que salga a la barra) y solo sale lo que nadie consume y no tiene a dónde ir.
    ⚠️ "No tiene a dónde ir" incluye que `focusSearch` devuelva la MISMA vista: es lo que hace
    `RowLayoutManager` en el extremo de una fila de Inicio.
  - **ARRIBA/ABAJO no salen del contenido a la barra** por geometría (la barra es una columna a la
    izquierda y `FocusFinder` la elegía a veces): si el destino está fuera, se consume la tecla.
  - ⚠️ `selectTab` usa **`commitNow`**, no `commit`: tras cambiar de sección se busca en el acto qué
    enfocar, y con `commit` (asíncrono) se enfocaba algo de la sección VIEJA, que se escondía un
    instante después expulsando el foco al primer elemento de la ventana (el perfil de la barra).
  - Si la sección no tiene nada enfocable (Inicio vacío, cargando), el foco **se queda en la barra**
    (`firstFocusable` ignora scroll-containers pelados y RecyclerViews vacíos; `fragment_container`
    NO es focusable).
- **⚠️ Abrir detalle de serie:** SIEMPRE con `startActivity(SeriesActivity)`. **Nunca** `replace(R.id.fragment_container, ...)`
  desde un fragment de tab — reemplazaría el contenedor de los fragments vivos y rompería el show/hide.
  (Catálogo, Horario y Mi Lista ya lo hacen con SeriesActivity.) El contenedor de `SeriesActivity` se llama
  **`series_container`** (id propio) para que sea estructuralmente imposible apuntar al de los tabs.
- **Paginación del catálogo:** `currentPage` solo avanza cuando la página **llega** (`pendingPage` →
  éxito); un fallo de paginación muestra Toast y el siguiente scroll reintenta la MISMA página (antes
  saltaba páginas en silencio).
- **Horario:** carga con el mismo skeleton que el catálogo; si la carga falla hay botón **Reintentar** y
  además se reintenta solo al re-mostrar el tab (`onHiddenChanged` + `vm.schedule.value == null`). UP desde
  la fila superior de la grilla aterriza en el **día seleccionado** (los items de la primera fila llevan
  `nextFocusUpId` = id del botón del día activo, vía `ScheduleListAdapter.upFocusId`).
- **Lifecycle de colectores:** Home y Mi Lista coleccionan Room con `viewLifecycleOwner` +
  `repeatOnLifecycle(STARTED)` / `flowWithLifecycle` — sin diffs en background durante la reproducción.
  ⚠️ BrowseFragment NO puede migrar tal cual: su colector **acumula** páginas (`prev.addAll`), y la
  re-emisión sticky al volver a STARTED duplicaría la última página.
- **SeriesFragment:** `bindSeries` corre **una vez por instancia de Series** (`lastBound`, identidad) —
  el StateFlow sticky re-emite al volver del player y un re-bind completo robaría el foco a "Continuar"
  y resetearía el scroll de la grilla de episodios.

---

## Confirmación de salida

BACK cierra la app en **dos** pantallas —`MainActivity` y el selector de perfiles— y en las dos
pregunta antes. La implementación es **una sola**: `view_exit_confirm.xml` (incluido con `<include>`
en los dos layouts) + `ui/ExitConfirm.kt`. Dos overlays iguales acabarían divergiendo, que es la clase
de duplicación que este proyecto ya ha pagado antes.

- Overlay propio y no un `AlertDialog`, como el resto de modales de la app: el foco por D-pad es
  predecible. Debe ser el **último hijo de un FrameLayout**; por eso `activity_main.xml` lleva un
  FrameLayout exterior envolviendo su LinearLayout (no cambia nada de la disposición).
- ⚠️ `show()` saca el contenido de debajo de la búsqueda de foco
  (`descendantFocusability = FOCUS_BLOCK_DESCENDANTS`). Un overlay VISIBLE no aísla nada: FocusFinder
  no sabe de oclusión, así que las pestañas y las tarjetas seguirían siendo alcanzables con el D-pad
  por detrás del scrim — el mismo fallo que tuvo el editor de perfil.
- **El foco arranca en "Salir"**: quien pulsa BACK quiere irse, así que la salida deliberada son dos
  pulsaciones (BACK + CENTRO).
- ⚠️ **BACK con la pregunta abierta la cancela**, no confirma. Es lo que hacen todos los modales de
  esta app, y aquí además es lo que hace que machacar BACK —el accidente que esta pantalla existe
  para evitar— no acabe cerrando nada. Si BACK confirmara, machacar BACK cerraría la app igual y la
  pregunta no serviría para nada.
- Al cancelar se devuelve el foco a donde estaba (`focusBefore`), no al primer focusable.

---

## Presentación de arranque (`ui/IntroActivity`)

Cortinilla de bienvenida: el rótulo **DON FAK / PRESENTS** con su locución, y de ahí al selector de
perfiles. Es la **actividad de entrada** (lleva el `LEANBACK_LAUNCHER`, que se le quitó a
`MainActivity`) y **se cierra a sí misma** al lanzar `MainActivity`, así que no queda en la pila:
BACK desde el selector sigue saliendo de la app y no vuelve a la cortinilla (verificado: la pila
queda `MainActivity → ProfilesActivity`). Al volver de recientes tampoco se ve, porque ya no existe.

- ⚠️ **Cualquier tecla la salta**, menos dos casos. **BACK sale de la app** en vez de saltar hacia
  adelante: detrás de esta pantalla no hay nada, así que BACK aquí es "no quería abrir esto", y
  llevar al usuario hacia dentro sería lo contrario de lo que ha pedido (no pregunta como el BACK de
  `MainActivity`: en dos segundos no ha entrado a ninguna parte). Y las teclas de **volumen** se
  dejan pasar: consumirlas impediría subir o bajar el volumen justo cuando suena algo.
- ⚠️ **El audio nunca puede impedir entrar en la app**: todo el `MediaPlayer` va en `runCatching` y
  quien decide el paso al selector es el reloj de la animación, no el final del sonido.
- ⚠️ Los atributos de audio se pasan **en la propia llamada a `MediaPlayer.create`**, no con
  `setAudioAttributes` después: `create` devuelve el reproductor ya PREPARADO y los atributos hay que
  fijarlos antes de preparar, así que puesto después lanza `IllegalStateException` y —dentro del
  mismo `apply`— se lleva por delante el `start()`, dejando la cortinilla muda sin que nadie se
  entere. Sin ellos el sistema la registra como `USAGE_UNKNOWN` (visto en `dumpsys audio`), que no es
  lo que debe ver el mezclador de una TV.
- El sonido es una **sintonía de dos golpes** (`res/raw/intro_sting.m4a`, 15 KB, 2,0 s), no una voz:
  sintetizada con un script de numpy —bombo con barrido de frecuencia de 190→62 Hz para el primero
  y 240→92 Hz para el segundo, más fuerte y con cola larga— y convertida con `afconvert`. La
  envolvente buscada son dos golpes con caída limpia hasta el silencio. ⚠️ Pero el fichero quedó
  masterizado **a tope**: medido sobre el `.m4a`, pica a **−1,0 dBFS** (rms −11,5), así que sonaba
  tan alto como el aparato dejara. Por eso el reproductor lo atenúa con
  `setVolume(INTRO_VOLUME)` —0,35, o sea −9,1 dB— en vez de regenerar el audio: una constante se lee
  y se ajusta, un fichero rehecho no dice a qué nivel se hizo. Si algún día se cambia el sonido, hay
  que volver a medir: el nivel de la constante está calculado para ESTE fichero. Para cambiarlo basta dejar otro fichero con ese nombre;
  si dura distinto, ajustar `HOLD_MS`.
  **Hay una segunda sintonía** (`res/raw/intro_sting_fah.m4a`, 29 KB, 2,3 s) y en cada apertura suena
  una al azar (`IntroActivity.STINGS`). ⚠️ El original estaba a −26,8 LUFS, 13,9 dB por debajo de la
  primera (−12,9), y `setVolume` no puede subir de 1,0: se normalizó **en el fichero** (`volume=13.9dB`
  con ffmpeg; queda en −13,0 LUFS y pico −1,7 dBFS) para que las dos compartan `INTRO_VOLUME`. Una
  tercera tiene que entrar normalizada a ese mismo nivel.
- ⚠️ **La animación NO se lanza en `onCreate`**: ahí la ventana todavía no se dibuja —el sistema está
  reproduciendo su propia animación de apertura— así que los primeros fotogramas se perdían y la
  cortinilla aparecía ya empezada, "cortada". Arranca en `onEnterAnimationComplete`, con el primer
  `onPreDraw` (+220 ms) como red de seguridad, porque ese aviso **no llega** si el lanzamiento no
  trae animación. Medido con capturas seguidas: el brillo de la banda del rótulo sube 24 → 32 → 44 →
  46, o sea que el fundido ocurre EN pantalla.
- ⚠️ **El contenedor del rótulo ocupa la pantalla entera, no `wrap_content`.** Envolviendo justo al
  texto, sus límites eran los del rótulo, y como un ViewGroup recorta a cada hijo a los suyos, la
  entrada —que empieza al 1,10 de escala— se cortaba por los lados: la "D" y la "K" salían con un
  corte recto hasta que la escala llegaba a 1. Medido a media animación: **1482 px de ancho cuando
  tocaban ~1546**, y el borde izquierdo saltando de 18 a 71 de brillo en un píxel en vez de
  degradar; después del arreglo se capta un fotograma de **1528 px** (escala 1,033) con el borde ya
  suavizado. Es el mismo error que la fila de relacionadas y la lista de copias, en su tercera
  variante: aquí ni siquiera hacía falta tocar `clipChildren`, bastaba con que el contenedor tuviera
  sitio.
- ⚠️ Todas las animaciones llevan **`withLayer()`**: promueve el texto a una capa de hardware
  mientras dura la animación. Sin eso, escalar 72sp con `letterSpacing` obliga a re-rasterizar las
  letras en cada fotograma, que es de donde venían los tirones.
- El sonido se **prepara** en `onCreate` pero no suena hasta que empieza la animación, para que el
  coste de abrir y decodificar el recurso caiga durante la animación de apertura de la ventana y no
  en el primer fotograma del rótulo. La animación no depende del sonido: rótulo entrando 900 ms,
  "PRESENTS" a los 420 ms (cae con el segundo golpe), deriva lentísima del conjunto, y a los 2,2 s
  se desvanece en 500 ms. Los tiempos van con `lifecycleScope`, que se cancela solo si la Activity
  muere antes — nada de `Handler` sueltos.

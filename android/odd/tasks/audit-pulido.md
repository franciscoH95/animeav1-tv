Objetivo: puntos 9–17 de la auditoría UI/UX (pulido). Rama `feat/audit-pulido`.
Entrega: commits por bloque en la rama; merge/push/release los decide el usuario. Tests: `./gradlew :app:testDebugUnitTest` + lint + verificación en emulador.

## Specs
- S1 (9) "Las tarjetas de Mi Lista ocupan 3 líneas ("2026 · Finalizado · TV" y "Anime" solo debajo). Bastaría con una línea: año y estado."
- S2 (10) "El Horario repite "Hoy" en cada tarjeta cuando el día ya está seleccionado arriba. Sobra."
- S3 (11) "Hay dos barras de pestañas con el mismo peso visual: las principales y, debajo, los días o las sub-listas, todas como píldoras moradas. El segundo nivel debería ser más ligero, con un subrayado o texto en color de acento."
- S4 (12) "La pestaña activa siempre va rellena de morado, y eso compite con el foco. Propuesta: la pestaña activa se marca con subrayado y el relleno o el aro quedan solo para el foco."
- S5 (13) "Detalles de la ficha: "← VOLVER" sobra en una TV (para eso está BACK) y es la primera parada del foco. "↑1 → N" no se entiende; mejor "Más antiguos / Más recientes". El buscador "Nº de episodio" debería aparecer solo en series largas (más de 50 episodios). El bloque morado de estado y los géneros en gris deberían ir en una sola línea de metadatos con el mismo estilo."
- S6 (14) "La búsqueda vacía es una pantalla en blanco. Faltan búsquedas recientes o populares. Además, el teclado tapa los resultados"
- S7 (15) "La pantalla de carga estira la portada vertical a pantalla completa y se ve borrosa. Mejor el backdrop, o un fondo oscuro con la miniatura del episodio."
- S8 (16) "Los ajustes están escondidos tras el avatar, así que Copia de seguridad y Actualizaciones no las descubre nadie. Un engranaje visible lo resolvería."
- S9 (17) "Los títulos en romaji salen cortados ("Re:Zero kara Haji…"). Se podría mostrar el título completo al enfocar, con texto desplazándose, o el título en español cuando exista." — el catálogo no trae `aka`: se hace el desplazamiento al enfocar.

## Tasks
- T1 S1 inline — hecho: Mi Lista "2026 · Finalizado" en una línea (emulador)
- T2 S2 inline — hecho: RelativeDate.isToday (3 tests RED→GREEN), "Hoy" INVISIBLE (emulador)
- T3 S3+S4 inline — hecho: tab_background foco=relleno/activa=subrayado; subtab_background (emulador)
- T4 S5 inline — hecho: sin VOLVER, orden con palabras, buscador >50, metadatos en una línea; cadena de foco comprobada (emulador)
- T5 S6 inline — hecho: "Populares ahora" con búsqueda vacía; ENTER/🔍 cierra el teclado y enfoca el primer resultado (emulador)
- T6 S7 inline — hecho: AnimeImages.backdropFromCover (2 tests RED→GREEN); fondo oscuro o backdrop nítido + fotograma del episodio (emulador)
- T7 S8 inline — hecho: engranaje action_settings en la barra (emulador)
- T8 S9 inline — hecho: ui/CardTitle.kt en 7 adapters; desplazamiento sin cambiar altura (emulador)

## Log
- L1 (2026-11-28) "sigue con los puntos 9 al 17 de la auditoría"
- L2 Rutas: todo inline (cambios pequeños e independientes de UI, ninguno con razón de writer). Sin tests unitarios posibles salvo lógica pura; verificación en emulador.
- L3 T1–T4 verificados en el emulador; commit del bloque 1.
- L4 T5–T8 verificados en el emulador; commit del bloque 2. Suite: 208 tests, lint y build OK. Feature cerrada a falta de merge/push/release (decisión del usuario).

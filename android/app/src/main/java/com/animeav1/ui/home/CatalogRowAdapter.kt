package com.animeav1.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation
import com.animeav1.R
import com.animeav1.ui.showFullTitleWhileFocused
import com.animeav1.ui.resetFullTitle
import com.animeav1.data.model.Anime

/**
 * Tarjetas de las filas de descubrimiento de Inicio, con una tarjeta **"Ver todo"** al final.
 *
 * Es el gemelo de [HomePosterAdapter] para ítems del **catálogo** (`Anime`) en vez de series
 * guardadas (`FavoriteSeries`): comparten `item_home_poster` para que las filas se vean iguales, pero
 * el tipo de dato es distinto y forzar uno solo obligaría a inventar `FavoriteSeries` falsas.
 *
 * "Ver todo" es un ítem MÁS de la lista ([Item.SeeAll]) y no un `ConcatAdapter`: `HomeFragment`
 * reconoce la fila por el tipo de su adaptador para enseñar la serie enfocada en el hero, y con un
 * `ConcatAdapter` delante esas filas dejaban de reconocerse. Tampoco un pie fuera de la lista: un
 * `getItemCount` que no cuadra con lo que `ListAdapter` notifica tumba el RecyclerView.
 */
class CatalogRowAdapter(
    private val onClick: (Anime) -> Unit,
    private val onSeeAll: () -> Unit
) : ListAdapter<CatalogRowAdapter.Item, RecyclerView.ViewHolder>(DIFF) {

    sealed class Item {
        data class Card(val anime: Anime) : Item()
        object SeeAll : Item()
    }

    /** La fila: sus series y, si hay alguna, "Ver todo" detrás. */
    fun submitAnime(list: List<Anime>) {
        submitList(if (list.isEmpty()) emptyList() else list.map { Item.Card(it) } + Item.SeeAll)
    }

    /** La serie de la posición [pos], o null si es "Ver todo" (o no existe). */
    fun animeAt(pos: Int): Anime? = (currentList.getOrNull(pos) as? Item.Card)?.anime

    inner class CardVH(val root: View) : RecyclerView.ViewHolder(root) {
        val poster: ImageView = root.findViewById(R.id.home_poster)
        val title:  TextView  = root.findViewById(R.id.home_title)

        init {
            root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) animeAt(pos)?.let(onClick)
            }
            root.setOnFocusChangeListener { v, focused ->
                title.showFullTitleWhileFocused(focused)
                focusAnimation(v, focused)
            }
        }
    }

    inner class SeeAllVH(root: View) : RecyclerView.ViewHolder(root) {
        init {
            root.setOnClickListener { onSeeAll() }
            root.setOnFocusChangeListener { v, focused -> focusAnimation(v, focused) }
        }
    }

    override fun getItemViewType(position: Int) =
        if (getItem(position) is Item.SeeAll) TYPE_SEE_ALL else TYPE_CARD

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_SEE_ALL) SeeAllVH(inflater.inflate(R.layout.item_home_see_all, parent, false))
        else CardVH(inflater.inflate(R.layout.item_home_poster, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val card = holder as? CardVH ?: return
        val item = animeAt(position) ?: return
        card.title.resetFullTitle()
        card.title.text = item.title
        card.poster.load(item.coverUrl) {
            crossfade(true)
            placeholder(R.drawable.placeholder_poster)
            error(R.drawable.placeholder_poster)
            transformations(RoundedCornersTransformation(8f))
        }
    }

    private companion object {
        const val TYPE_CARD = 0
        const val TYPE_SEE_ALL = 1

        /** Misma animación de foco que los demás adapters de tarjeta (escala + lift de Z). */
        fun focusAnimation(v: View, focused: Boolean) {
            v.animate().scaleX(if (focused) 1.10f else 1f)
                       .scaleY(if (focused) 1.10f else 1f)
                       .translationZ(if (focused) 8f else 0f)
                       .setDuration(120).start()
        }

        val DIFF = object : DiffUtil.ItemCallback<Item>() {
            override fun areItemsTheSame(a: Item, b: Item) = when {
                a is Item.Card && b is Item.Card -> a.anime.slug == b.anime.slug
                else -> a === b
            }
            override fun areContentsTheSame(a: Item, b: Item) = a == b
        }
    }
}

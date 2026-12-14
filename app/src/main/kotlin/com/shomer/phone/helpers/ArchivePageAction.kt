package com.shomer.phone.helpers

/** Failed reads can be retried in place; only a confirmed extra row advances pagination. */
internal sealed interface ArchivePageAction {
    val offset: Int
    data class Retry(override val offset: Int) : ArchivePageAction
    data class LoadMore(override val offset: Int) : ArchivePageAction

    companion object {
        fun afterLoad(offset: Int, count: Int?, readable: Boolean, pageSize: Int): ArchivePageAction? = when {
            !readable -> null
            count == null -> Retry(offset)
            count > pageSize -> LoadMore(offset + pageSize)
            else -> null
        }
    }
}

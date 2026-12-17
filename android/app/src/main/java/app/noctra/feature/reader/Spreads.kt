package app.noctra.feature.reader

/**
 * Groups a chapter's pages into what two-page mode shows at once.
 *
 * Pages pair up in reading order. A page that is already a two-page spread
 * (wider than tall) stays on its own, as does the cover when [coverAlone] is
 * set, so the pages after it pair up the way the printed book does. A page
 * left without a partner, before a wide page or at the end, is shown alone.
 *
 * @param wide indices of pages known to be wider than tall.
 * @return each spread's page indices, in reading order (one or two pages).
 */
fun spreadsOf(count: Int, wide: Set<Int>, coverAlone: Boolean): List<List<Int>> {
    val spreads = ArrayList<List<Int>>((count + 1) / 2 + 1)
    var i = 0
    if (coverAlone && count > 0) {
        spreads += listOf(0)
        i = 1
    }
    while (i < count) {
        val next = i + 1
        if (i in wide || next >= count || next in wide) {
            spreads += listOf(i)
            i += 1
        } else {
            spreads += listOf(i, next)
            i += 2
        }
    }
    return spreads
}

/** The index of the spread that shows [page], or the last spread when it is past the end. */
fun spreadIndexOf(spreads: List<List<Int>>, page: Int): Int {
    val found = spreads.indexOfFirst { page in it }
    return if (found >= 0) found else (spreads.size - 1).coerceAtLeast(0)
}

package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class FavouritesSizeTest {
    @Test
    fun `favourites size clamps to bounds and falls back on non-finite values`() {
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(FAVOURITES_SIZE_DEFAULT_DP))
        assertEquals(FAVOURITES_SIZE_MIN_DP, clampFavouritesSizeDp(0f))
        assertEquals(FAVOURITES_SIZE_MIN_DP, clampFavouritesSizeDp(-10f))
        assertEquals(FAVOURITES_SIZE_MAX_DP, clampFavouritesSizeDp(200f))
        assertEquals(64.25f, clampFavouritesSizeDp(64.25f))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.NaN))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.POSITIVE_INFINITY))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `normalizeFavouritesSizeDp rounds to whole dp and clamps`() {
        assertEquals(63f, normalizeFavouritesSizeDp(63.333336f))
        assertEquals(64f, normalizeFavouritesSizeDp(63.6f))
        assertEquals(FAVOURITES_SIZE_MIN_DP, normalizeFavouritesSizeDp(12.2f))
        assertEquals(FAVOURITES_SIZE_MAX_DP, normalizeFavouritesSizeDp(120.8f))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, normalizeFavouritesSizeDp(Float.NaN))
    }
}

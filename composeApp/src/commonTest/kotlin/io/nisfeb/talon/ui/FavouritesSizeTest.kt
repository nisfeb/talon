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
        assertEquals(64f, clampFavouritesSizeDp(64f))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.NaN))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.POSITIVE_INFINITY))
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, clampFavouritesSizeDp(Float.NEGATIVE_INFINITY))
    }
}

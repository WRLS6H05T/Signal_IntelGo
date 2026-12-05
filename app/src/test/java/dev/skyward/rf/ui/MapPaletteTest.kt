package dev.skyward.rf.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The coloured basemap: which source pixel becomes land, water, road or vegetation.
 *
 * The colours below are OpenStreetMap Carto's own fills, because the recolour has to work from
 * the tiles the app actually downloads - there is no vector data behind any of this, so the
 * separation is what the cartography happens to look like.
 */
class MapPaletteTest {

    /** The atlas constants carry a solid alpha; a pixel is compared on its colour alone. */
    private fun rgb(colour: Int) = colour and 0x00FFFFFF

    @Test
    fun `water is the only blue fill, and it becomes blue`() {
        assertEquals(rgb(Atlas.WATER), rgb(atlasPixel(0xFFAAD3DF.toInt())))
        // A deeper sea tone reads as water too.
        assertEquals(rgb(Atlas.WATER), rgb(atlasPixel(0xFF8FC9DA.toInt())))
    }

    @Test
    fun `the land base becomes green rather than grey`() {
        assertEquals(rgb(Atlas.LAND), rgb(atlasPixel(0xFFF2EFE9.toInt())))
    }

    @Test
    fun `residential streets are the near-white fill and become road grey`() {
        assertEquals(rgb(Atlas.ROAD), rgb(atlasPixel(0xFFFFFFFF.toInt())))
    }

    @Test
    fun `the warm pastels of the major roads are road too`() {
        // Primary (amber), motorway (pink), secondary (yellow).
        assertEquals(rgb(Atlas.ROAD), rgb(atlasPixel(0xFFFCD6A4.toInt())))
        assertEquals(rgb(Atlas.ROAD), rgb(atlasPixel(0xFFE892A2.toInt())))
        assertEquals(rgb(Atlas.ROAD), rgb(atlasPixel(0xFFF7FABF.toInt())))
    }

    @Test
    fun `buildings are their own tone, not road`() {
        assertEquals(rgb(Atlas.BUILT), rgb(atlasPixel(0xFFD9D0C9.toInt())))
    }

    @Test
    fun `carto ink is toned into the land instead of drawn as grey`() {
        // A railway's dashes and a road's casing are neutral darks. They used to be painted as
        // near-black greys, which read as stray grey lines on the green; the atlas has one grey
        // and it is the roads. Label text is the exception, and it is the one below.
        assertEquals(rgb(Atlas.FAINT), rgb(atlasPixel(0xFF707070.toInt())))
        assertEquals(rgb(Atlas.BUILT), rgb(atlasPixel(0xFFB5B5B5.toInt())))
        assertEquals(0x56, (Atlas.ROAD shr 16) and 0xFF)
    }

    @Test
    fun `vegetation is green, and a shade apart from bare land`() {
        assertEquals(rgb(Atlas.GREEN), rgb(atlasPixel(0xFFC8FACC.toInt())))
        assertEquals(rgb(Atlas.GREEN), rgb(atlasPixel(0xFFADD19E.toInt())))
        assertNotEquals(Atlas.LAND, Atlas.GREEN)
    }

    @Test
    fun `label text is black, so a street name reads over the grey road`() {
        // Carto's street names, route shields and exit numbers are all #333; some names are #666.
        // Both have to come out as ink rather than as a land tone, or the words disappear into
        // the road they are written on.
        assertEquals(rgb(Atlas.INK), rgb(atlasPixel(0xFF333333.toInt())))
        assertEquals(rgb(Atlas.INK), rgb(atlasPixel(0xFF666666.toInt())))
        assertEquals(rgb(Atlas.INK), rgb(atlasPixel(0xFF000000.toInt())))
        // And the ink must not be within a hair of the road under it.
        val ink = (Atlas.INK shr 16) and 0xFF
        val road = (Atlas.ROAD shr 16) and 0xFF
        assertNotEquals(ink, road)
    }

    @Test
    fun `a transparent pixel is left exactly as it was`() {
        assertEquals(0, atlasPixel(0))
    }

    @Test
    fun `alpha is carried through the recolour`() {
        val toned = atlasPixel(0x80AAD3DF.toInt())
        assertEquals(0x80, (toned ushr 24) and 0xFF)
        assertEquals(rgb(Atlas.WATER), rgb(toned))
    }
}

package dev.skyward.rf

import dev.skyward.rf.core.Layer
import dev.skyward.rf.core.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The map's layer set when Setup changes the feed behind a layer.
 *
 * MESH is owned by the two mesh switches and TRAFFIC by the TomTom key. Both were read once,
 * when the container was built, so switching the feed on afterwards started it and drew
 * nothing: the map showed a live table with the layer still off. That is what "the mesh does
 * not show" and "TomTom does not show" looked like from the map.
 */
class MapLayersTest {

    private val base = setOf(Layer.SATELLITE, Layer.AIRCRAFT, Layer.WRECK, Layer.MEDIC)

    @Test
    fun `switching the mesh feed on puts the mesh layer on the map`() {
        val on = layersAfterSettingsChange(base, Settings(), Settings(meshMqttEnabled = true))

        assertTrue(Layer.MESH in on)
    }

    @Test
    fun `the observer bridge alone also opens the mesh layer`() {
        val on = layersAfterSettingsChange(base, Settings(), Settings(meshCoreEnabled = true))

        assertTrue(Layer.MESH in on)
    }

    @Test
    fun `the direct WADAMESH radio link alone also opens the mesh layer`() {
        val on = layersAfterSettingsChange(base, Settings(), Settings(wadaLinkEnabled = true))

        assertTrue(Layer.MESH in on)
    }

    @Test
    fun `switching the mesh feed off takes its layer away`() {
        val off = layersAfterSettingsChange(
            base + Layer.MESH,
            Settings(meshMqttEnabled = true),
            Settings(),
        )

        assertFalse(Layer.MESH in off)
    }

    @Test
    fun `one mesh feed left on keeps the layer`() {
        val both = Settings(meshMqttEnabled = true, meshCoreEnabled = true)
        val one = Settings(meshMqttEnabled = true)

        assertTrue(Layer.MESH in layersAfterSettingsChange(setOf(Layer.MESH), both, one))
        // A partial change is not a switch-on either: a layer nobody turned on is not invented
        // by the other feed staying up.
        assertFalse(Layer.MESH in layersAfterSettingsChange(setOf(), both, one))
    }

    @Test
    fun `a typed-in provider key opens the traffic layer`() {
        val keyed = layersAfterSettingsChange(base, Settings(), Settings(tomtomKey = "abc123"))

        assertTrue(Layer.TRAFFIC in keyed)
    }

    @Test
    fun `clearing the key takes the traffic layer away`() {
        val cleared = layersAfterSettingsChange(
            base + Layer.TRAFFIC,
            Settings(tomtomKey = "abc123"),
            Settings(tomtomKey = "   "),
        )

        assertFalse(Layer.TRAFFIC in cleared)
    }

    @Test
    fun `an unrelated setting does not switch a layer back on`() {
        // A layer tapped off in the INTEL table must stay off through a unit or palette change:
        // the rule reads the before/after of the two facts it owns, not the current setting.
        val tappedOff = base - Layer.MESH - Layer.TRAFFIC
        val before = Settings(meshMqttEnabled = true, tomtomKey = "abc")
        val after = before.copy(distanceUnit = "mi", mapPalette = "colour", tileSource = "dark")

        assertEquals(tappedOff, layersAfterSettingsChange(tappedOff, before, after))
    }

    @Test
    fun `the other layers are never touched`() {
        val on = layersAfterSettingsChange(
            base,
            Settings(),
            Settings(meshMqttEnabled = true, tomtomKey = "k"),
        )

        assertTrue(on.containsAll(base))
        assertEquals(base.size + 2, on.size)
    }
}

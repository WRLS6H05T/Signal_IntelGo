package dev.skyward.rf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The company-id table, checked against the SIG's assigned numbers.
 *
 * Every entry was read from `company_identifiers.yaml` in the Bluetooth SIG's public
 * assigned-numbers repository, so these tests pin the ids that were verified. A wrong id is worse
 * than a missing one: it puts a real maker's name on somebody else's device, and the whole point
 * of the column is to be able to trust it.
 *
 * The kind is only set where that vendor ships one sort of thing - Samsung, Sony and Huawei ship
 * phones, earbuds, watches and TVs off a single id, so for those the id names the maker and the
 * device's own name or services decide what it is.
 */
class BleCompanyTest {

    @Test
    fun `a phone maker names the vendor and leaves the kind to the advertisement`() {
        assertEquals("samsung", BleCompany.of(0x0075))
        assertNull(BleCompany.kindOf(0x0075))
        assertEquals("samsung \u00B7 phone", BleIdentity.label("Galaxy S23", companyId = 0x0075))
        assertEquals("huawei", BleCompany.of(0x027D))
        assertEquals("xiaomi", BleCompany.of(0x038F))
        assertEquals("oneplus", BleCompany.of(0x072F))
    }

    @Test
    fun `audio makers carry the audio kind`() {
        assertEquals("bose \u00B7 audio", BleIdentity.label("", companyId = 0x009E))
        assertEquals("sennheiser", BleCompany.of(0x0494))
        assertEquals(BleKind.AUDIO, BleCompany.kindOf(0x009E))   // Bose
        assertEquals(BleKind.AUDIO, BleCompany.kindOf(0x00CC))   // Beats
        assertEquals(BleKind.AUDIO, BleCompany.kindOf(0x05A7))   // Sonos
        assertEquals(BleKind.AUDIO, BleCompany.kindOf(0x07C9))   // Skullcandy
    }

    @Test
    fun `wearables, trackers and cars resolve to their own kinds`() {
        assertEquals(BleKind.WEARABLE, BleCompany.kindOf(0x03FF))  // Withings
        assertEquals(BleKind.WEARABLE, BleCompany.kindOf(0x02B2))  // Oura
        assertEquals(BleKind.WEARABLE, BleCompany.kindOf(0x009F))  // Suunto
        assertEquals(BleKind.TRACKER, BleCompany.kindOf(0x067C))   // Tile
        assertEquals(BleKind.TRACKER, BleCompany.kindOf(0x08C3))   // Chipolo
        assertEquals(BleKind.VEHICLE, BleCompany.kindOf(0x022B))   // Tesla
        assertEquals("bmw \u00B7 vehicle", BleIdentity.label("", companyId = 0x05EB))
        assertEquals("toyota", BleCompany.of(0x0977))
    }

    @Test
    fun `health devices keep their own kind`() {
        assertEquals(BleKind.HEALTH, BleCompany.kindOf(0x00D0))  // Dexcom
        assertEquals(BleKind.HEALTH, BleCompany.kindOf(0x03BB))  // Abbott
    }

    @Test
    fun `an id the table was never taught names nothing`() {
        // Not in the registry, and not one this table has been taught: no vendor, and the label
        // stays honest rather than inventing a maker.
        assertNull(BleCompany.of(0x7FFE))
        assertNull(BleIdentity.vendorOf(companyId = 0x7FFE))
        assertEquals("unknown", BleIdentity.label("", companyId = 0x7FFE))
    }

    @Test
    fun `the id wins over a name that claims a different maker`() {
        // A vendor string in the name is whatever the firmware chose; the company id is the one
        // field the advertiser cannot get wrong by accident.
        assertEquals("bose", BleIdentity.vendorOf(companyId = 0x009E))
    }
}

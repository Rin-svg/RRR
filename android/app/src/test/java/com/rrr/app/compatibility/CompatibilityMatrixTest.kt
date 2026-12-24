package com.rrr.app.compatibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityMatrixTest {

    private val matrix = CompatibilityMatrix()
    private val directHid = PhoneCapabilities(bluetoothHidDevice = true)
    private val noDirectHid = PhoneCapabilities(bluetoothHidDevice = false)

    @Test
    fun ps3_is_incompatible_in_every_mode() {
        Mode.entries.forEach { mode ->
            val result = matrix.check(Device.PS3, mode, directHid)
            assertTrue("PS3 doit être refusée en $mode", result is CompatibilityResult.Incompatible)
            result as CompatibilityResult.Incompatible
            assertEquals(IncompatibilityCode.PS3_UNSUPPORTED, result.code)
            assertEquals(
                "La manette PS3 n'est pas prise en charge. Choisissez PS4 ou PS5.",
                result.message,
            )
        }
    }

    @Test
    fun keyboard_and_mouse_bluetooth_direct_need_hid_device() {
        listOf(Device.KEYBOARD, Device.MOUSE).forEach { device ->
            assertEquals(CompatibilityResult.Compatible, matrix.check(device, Mode.BLUETOOTH, directHid))
            val result = matrix.check(device, Mode.BLUETOOTH, noDirectHid)
            assertTrue(result is CompatibilityResult.Incompatible)
            result as CompatibilityResult.Incompatible
            assertEquals(IncompatibilityCode.BT_HID_UNAVAILABLE, result.code)
            assertEquals(
                "Ce téléphone ne permet pas le clavier/souris Bluetooth direct. Utilisez le Wi-Fi ou l'USB.",
                result.message,
            )
        }
    }

    @Test
    fun keyboard_and_mouse_wifi_and_usb_are_always_compatible() {
        listOf(Device.KEYBOARD, Device.MOUSE).forEach { device ->
            assertEquals(CompatibilityResult.Compatible, matrix.check(device, Mode.WIFI, noDirectHid))
            assertEquals(CompatibilityResult.Compatible, matrix.check(device, Mode.USB, noDirectHid))
        }
    }

    @Test
    fun supported_gamepads_are_compatible_in_every_mode() {
        listOf(Device.XBOX, Device.PS4, Device.PS5).forEach { device ->
            Mode.entries.forEach { mode ->
                assertEquals(
                    "device=$device mode=$mode",
                    CompatibilityResult.Compatible,
                    matrix.check(device, mode, noDirectHid),
                )
            }
        }
    }

    @Test
    fun companion_is_required_for_gamepads_and_network_modes() {
        assertFalse(matrix.requiresCompanion(Device.KEYBOARD, Mode.BLUETOOTH))
        assertFalse(matrix.requiresCompanion(Device.MOUSE, Mode.BLUETOOTH))
        assertTrue(matrix.requiresCompanion(Device.KEYBOARD, Mode.WIFI))
        assertTrue(matrix.requiresCompanion(Device.MOUSE, Mode.USB))
        assertTrue(matrix.requiresCompanion(Device.XBOX, Mode.BLUETOOTH))
        assertTrue(matrix.requiresCompanion(Device.PS4, Mode.BLUETOOTH))
        assertTrue(matrix.requiresCompanion(Device.PS5, Mode.BLUETOOTH))
    }

    @Test
    fun gamepads_are_detected() {
        assertTrue(matrix.isGamepad(Device.XBOX))
        assertTrue(matrix.isGamepad(Device.PS3))
        assertTrue(matrix.isGamepad(Device.PS4))
        assertTrue(matrix.isGamepad(Device.PS5))
        assertFalse(matrix.isGamepad(Device.KEYBOARD))
        assertFalse(matrix.isGamepad(Device.MOUSE))
    }

    @Test
    fun all_messages_match_the_readme() {
        assertEquals(
            "La manette PS3 n'est pas prise en charge. Choisissez PS4 ou PS5.",
            CompatibilityMessages.messageFor(IncompatibilityCode.PS3_UNSUPPORTED),
        )
        assertEquals(
            "Ce téléphone ne permet pas le clavier/souris Bluetooth direct. Utilisez le Wi-Fi ou l'USB.",
            CompatibilityMessages.messageFor(IncompatibilityCode.BT_HID_UNAVAILABLE),
        )
        assertEquals(
            "Compagnon introuvable. Vérifiez qu'il est lancé sur le PC.",
            CompatibilityMessages.messageFor(IncompatibilityCode.COMPANION_UNREACHABLE),
        )
        assertEquals(
            "Activez le partage de connexion USB dans les réglages du téléphone.",
            CompatibilityMessages.messageFor(IncompatibilityCode.USB_TETHERING_OFF),
        )
        assertEquals(
            "Le pilote de manette virtuelle est absent sur le PC.",
            CompatibilityMessages.messageFor(IncompatibilityCode.DRIVER_MISSING),
        )
    }
}

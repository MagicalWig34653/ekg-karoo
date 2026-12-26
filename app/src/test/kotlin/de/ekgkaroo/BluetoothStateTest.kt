package de.ekgkaroo

import kotlin.test.Test
import kotlin.test.assertEquals

class BluetoothStateTest {
    @Test fun permissionMissingAndBluetoothOffSaysPermission() {
        for (switchingOn in listOf(true, false))
            assertEquals(BluetoothState.NO_PERMISSION, bluetoothState(permitted = false, radioOn = false, switchingOn = switchingOn))
        assertEquals(BluetoothState.NO_PERMISSION, bluetoothState(permitted = false, radioOn = true, switchingOn = false))
    }

    @Test fun withThePermissionTheRadioDecides() {
        assertEquals(BluetoothState.READY, bluetoothState(permitted = true, radioOn = true, switchingOn = true))
        assertEquals(BluetoothState.SWITCHING_ON, bluetoothState(permitted = true, radioOn = false, switchingOn = true))
        assertEquals(BluetoothState.OFF, bluetoothState(permitted = true, radioOn = false, switchingOn = false))
    }
}

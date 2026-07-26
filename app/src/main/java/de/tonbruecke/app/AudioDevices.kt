package de.tonbruecke.app

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** Ein auswaehlbares Ein- oder Ausgabegeraet. */
data class AudioDeviceItem(
    val id: Int,
    val name: String,
    val kind: String,
    val type: Int,
    val info: AudioDeviceInfo?
) {
    val isSystemDefault: Boolean get() = id == -1
    val isBluetoothA2dp: Boolean get() = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    val isBluetoothSco: Boolean get() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    val isUsb: Boolean
        get() = type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                type == AudioDeviceInfo.TYPE_USB_ACCESSORY
}

object AudioDevices {

    val systemDefaultInput = AudioDeviceItem(-1, "Automatisch (System)", "Standard", -1, null)
    val systemDefaultOutput = AudioDeviceItem(-1, "Automatisch (System)", "Standard", -1, null)

    fun inputs(am: AudioManager): List<AudioDeviceItem> =
        listOf(systemDefaultInput) + am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.isSource }
            .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY }
            .map { it.toItem() }
            .distinctBy { it.id }

    fun outputs(am: AudioManager): List<AudioDeviceItem> =
        listOf(systemDefaultOutput) + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.isSink }
            .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY }
            .map { it.toItem() }
            .distinctBy { it.id }

    /** Meldet Aenderungen, wenn ein USB-Interface oder Bluetooth-Lautsprecher dazukommt oder geht. */
    fun observe(am: AudioManager, onChange: () -> Unit): AudioDeviceCallback {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = onChange()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = onChange()
        }
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
        return cb
    }

    private fun AudioDeviceInfo.toItem(): AudioDeviceItem {
        val kind = typeLabel(type)
        val product = productName?.toString()?.trim().orEmpty()
        val name = when {
            product.isEmpty() -> kind
            product.equals(kind, ignoreCase = true) -> kind
            else -> "$product – $kind"
        }
        return AudioDeviceItem(id, name, kind, type, this)
    }

    private fun typeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Internes Mikrofon"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Lautsprecher"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Hörmuschel"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headset (Klinke)"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Kopfhörer (Klinke)"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-Audio"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-Headset"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB-Zubehör"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (Musik)"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (Freisprech)"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_DOCK -> "Dock"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line-Eingang"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital-Eingang"
        AudioDeviceInfo.TYPE_FM_TUNER -> "FM-Tuner"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Remote Submix"
        else -> "Gerät $type"
    }
}

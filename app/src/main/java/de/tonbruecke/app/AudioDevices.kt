package de.tonbruecke.app

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Ein auswaehlbares Ein- oder Ausgabegeraet.
 *
 * [key] bleibt ueber Trennen und Wiederverbinden hinweg gleich; die ID, die
 * Android vergibt, tut das nicht. [online] ist falsch bei einem gemerkten
 * Geraet, das gerade nicht angeschlossen ist - [info] ist dann null.
 */
data class AudioDeviceItem(
    val key: String,
    val name: String,
    val kind: String,
    val type: Int,
    val online: Boolean,
    val info: AudioDeviceInfo?
) {
    val isSystemDefault: Boolean get() = key == KEY_SYSTEM
    val isBluetoothA2dp: Boolean get() = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    val isBluetoothSco: Boolean get() = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    val isUsb: Boolean
        get() = type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    companion object {
        const val KEY_SYSTEM = "system"
    }
}

object AudioDevices {

    val systemDefaultInput = AudioDeviceItem(
        AudioDeviceItem.KEY_SYSTEM, "Automatisch (System)", "Standard", -1, true, null
    )
    val systemDefaultOutput = AudioDeviceItem(
        AudioDeviceItem.KEY_SYSTEM, "Automatisch (System)", "Standard", -1, true, null
    )

    fun inputs(context: Context, am: AudioManager): List<AudioDeviceItem> =
        merge(context, am, true)

    fun outputs(context: Context, am: AudioManager): List<AudioDeviceItem> =
        merge(context, am, false)

    /** Nur die gerade angeschlossenen Geraete, ohne die gemerkten. */
    fun live(am: AudioManager, input: Boolean): List<AudioDeviceItem> {
        val flag = if (input) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
        return am.getDevices(flag)
            .filter { if (input) it.isSource else it.isSink }
            .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY }
            .map { it.toItem() }
            .distinctBy { it.key }
    }

    /** Findet ein angeschlossenes Geraet zu einem gemerkten Schluessel. */
    fun find(am: AudioManager, key: String, input: Boolean): AudioDeviceInfo? {
        if (key == AudioDeviceItem.KEY_SYSTEM) return null
        val flag = if (input) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
        return am.getDevices(flag)
            .filter { if (input) it.isSource else it.isSink }
            .firstOrNull { it.stableKey() == key }
    }

    private fun merge(context: Context, am: AudioManager, input: Boolean): List<AudioDeviceItem> {
        val online = live(am, input)
        KnownDevices.remember(context, input, online)

        val onlineKeys = online.map { it.key }.toSet()
        val offline = KnownDevices.all(context, input)
            .filterNot { onlineKeys.contains(it.key) }
            .map { AudioDeviceItem(it.key, it.name, it.kind, it.type, false, null) }

        val head = if (input) systemDefaultInput else systemDefaultOutput
        return listOf(head) + online + offline
    }

    /** Meldet Aenderungen, wenn ein USB-Interface oder Bluetooth-Lautsprecher dazukommt oder geht. */
    fun observe(am: AudioManager, onChange: () -> Unit): AudioDeviceCallback {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = onChange()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = onChange()
        }
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
        return cb
    }

    private fun AudioDeviceInfo.stableKey(): String {
        val product = productName?.toString()?.trim().orEmpty()
        return "$type|$product"
    }

    private fun AudioDeviceInfo.toItem(): AudioDeviceItem {
        val kind = typeLabel(type)
        val product = productName?.toString()?.trim().orEmpty()
        val name = when {
            product.isEmpty() -> kind
            product.equals(kind, ignoreCase = true) -> kind
            else -> "$product – $kind"
        }
        return AudioDeviceItem(stableKey(), name, kind, type, true, this)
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

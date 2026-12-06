package com.earguard.app.audio

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.earguard.app.data.EarGuardPrefs
import java.util.Locale

data class AudioOutputDevice(
    val key: String,
    val name: String,
    val typeLabel: String,
    val isHeadphoneCandidate: Boolean,
    val isInEarCounted: Boolean,
    val isManualOverride: Boolean,
    val isConnectedNow: Boolean
)

class DeviceClassifier(
    private val context: Context,
    private val prefs: EarGuardPrefs
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun getCurrentActiveOutput(): AudioOutputDevice {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bondedMap = getBondedBluetoothAudioDevices()

        // Priority: BLE headset / Bluetooth A2DP / USB headset / Wired headset / Wired headphones / Bluetooth SCO
        val prioritizedTypes = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        )

        for (targetType in prioritizedTypes) {
            val matched = outputs.firstOrNull { it.type == targetType }
            if (matched != null) {
                val device = buildFromAudioDeviceInfo(matched, bondedMap)
                prefs.rememberSeenDevice(device.key, device.name, device.typeLabel)
                return device
            }
        }

        // Fallback: Built-in speaker or other non-headphone output
        val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val other = speaker ?: outputs.firstOrNull()
        val label = when (other?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "手机扬声器"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "手机听筒"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI 外接音频"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 外接音频"
            else -> "手机外放"
        }
        return AudioOutputDevice(
            key = "builtin_speaker",
            name = label,
            typeLabel = "非耳机通道",
            isHeadphoneCandidate = false,
            isInEarCounted = false,
            isManualOverride = false,
            isConnectedNow = true
        )
    }

    /**
     * Returns all configurable headphone/audio devices:
     * 1) Currently connected external audio output (if any)
     * 2) Paired Bluetooth audio devices (when BLUETOOTH_CONNECT is granted)
     * 3) Previously seen audio devices
     */
    fun getAllManageableDevices(): List<AudioOutputDevice> {
        val result = LinkedHashMap<String, AudioOutputDevice>()
        val bondedMap = getBondedBluetoothAudioDevices()

        // 1. Currently connected external audio devices
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (info in outputs) {
            if (isExternalHeadphoneType(info.type)) {
                val dev = buildFromAudioDeviceInfo(info, bondedMap)
                prefs.rememberSeenDevice(dev.key, dev.name, dev.typeLabel)
                result[dev.key] = dev
            }
        }

        // 2. Paired Bluetooth audio devices
        for (bt in bondedMap.values) {
            val name = safeBtName(bt) ?: continue
            val key = makeDeviceKey("bt", name)
            if (!result.containsKey(key)) {
                val btClass = safeBtDeviceClass(bt)
                val override = prefs.getDeviceOverride(key)
                val autoInEar = heuristicIsInEarBluetooth(name, btClass)
                val isInEar = override ?: autoInEar
                val typeLabel = btClassLabel(btClass)
                result[key] = AudioOutputDevice(
                    key = key,
                    name = name,
                    typeLabel = typeLabel,
                    isHeadphoneCandidate = true,
                    isInEarCounted = isInEar,
                    isManualOverride = override != null,
                    isConnectedNow = false
                )
            }
        }

        // 3. Previously seen devices
        for (seen in prefs.getSeenDevices()) {
            if (!result.containsKey(seen.key)) {
                val override = prefs.getDeviceOverride(seen.key)
                val autoInEar = if (seen.key.startsWith("wired_")) true else heuristicIsInEarBluetooth(seen.name, null)
                result[seen.key] = AudioOutputDevice(
                    key = seen.key,
                    name = seen.name,
                    typeLabel = seen.typeLabel,
                    isHeadphoneCandidate = true,
                    isInEarCounted = override ?: autoInEar,
                    isManualOverride = override != null,
                    isConnectedNow = false
                )
            }
        }

        return result.values.sortedWith(
            compareByDescending<AudioOutputDevice> { it.isConnectedNow }
                .thenByDescending { it.isInEarCounted }
                .thenBy { it.name.lowercase(Locale.getDefault()) }
        )
    }

    private fun buildFromAudioDeviceInfo(
        info: AudioDeviceInfo,
        bondedMap: Map<String, BluetoothDevice>
    ): AudioOutputDevice {
        val rawName = info.productName?.toString()?.trim().orEmpty()
        val isBt = info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO

        if (isBt) {
            val displayName = rawName.ifBlank { "蓝牙音频设备" }
            val key = makeDeviceKey("bt", displayName)
            val matchedBt = bondedMap[displayName.lowercase(Locale.getDefault())]
            val btClass = matchedBt?.let { safeBtDeviceClass(it) }
            val override = prefs.getDeviceOverride(key)
            val autoInEar = heuristicIsInEarBluetooth(displayName, btClass)
            val typeLabel = when (info.type) {
                AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE 蓝牙耳机"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙通话通道"
                else -> btClassLabel(btClass)
            }
            return AudioOutputDevice(
                key = key,
                name = displayName,
                typeLabel = typeLabel,
                isHeadphoneCandidate = true,
                isInEarCounted = override ?: autoInEar,
                isManualOverride = override != null,
                isConnectedNow = true
            )
        }

        // Wired / Type-C USB headset
        val displayName = when {
            rawName.isNotBlank() && !rawName.equals(Build.MODEL, ignoreCase = true) -> rawName
            info.type == AudioDeviceInfo.TYPE_USB_HEADSET -> "Type-C / USB 有线耳机"
            else -> "3.5mm 有线耳机"
        }
        val key = makeDeviceKey("wired", displayName)
        val override = prefs.getDeviceOverride(key)
        val typeLabel = if (info.type == AudioDeviceInfo.TYPE_USB_HEADSET) "USB 有线耳机" else "有线耳机"
        return AudioOutputDevice(
            key = key,
            name = displayName,
            typeLabel = typeLabel,
            isHeadphoneCandidate = true,
            isInEarCounted = override ?: true,
            isManualOverride = override != null,
            isConnectedNow = true
        )
    }

    private fun isExternalHeadphoneType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
    }

    private fun heuristicIsInEarBluetooth(name: String, deviceClass: Int?): Boolean {
        val lower = name.lowercase(Locale.getDefault())

        // Strong exclusion keywords (car audio, speakers, open-ear / bone-conduction, TVs, watches)
        val excludedKeywords = listOf(
            "car", "auto", "carplay", "hicar", "carlife", "byd", "tesla", "bmw", "benz",
            "audi", "honda", "toyota", "volvo", "geely", "nio", "xpeng", "lixiang", "zeekr",
            "车载", "汽车", "车机", "音箱", "音响", "喇叭", "电视", "手表", "手环",
            "speaker", "soundbar", "boombox", "homepod", "jbl", "marshall", "b&o",
            "xiaoai", "小爱", "小度", "天猫精灵", "tv", "watch", "band",
            "shokz", "韶音", "openrun", "openfit", "openswim", "cleer", "骨传导", "气传导", "头戴",
            "wh-1000", "airpods max", "studio3", "solo"
        )
        if (excludedKeywords.any { lower.contains(it) }) {
            return false
        }

        // Check Bluetooth Class of Device when available
        if (deviceClass != null) {
            when (deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX -> return false
            }
        }

        // Strong inclusion keywords (TWS / in-ear earbuds)
        val inEarKeywords = listOf(
            "tws", "buds", "pods", "earbud", "earphone", "enco", "freebuds", "airpods",
            "wf-", "qc ", "vivo", "iqoo", "oppo", "huawei", "xiaomi", "redmi", "oneplus",
            "realme", "honor", "samsung", "sony", "bose", "sennheiser", "edifier", "漫步者",
            "耳机", "in-ear", "pro"
        )
        if (inEarKeywords.any { lower.contains(it) }) {
            return true
        }

        if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET ||
            deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES
        ) {
            return true
        }

        // Default to true for unknown Bluetooth audio headset routes so users don't miss reminders;
        // they can toggle it off with one tap in the device list.
        return true
    }

    private fun btClassLabel(deviceClass: Int?): String {
        return when (deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> "车载蓝牙"
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> "蓝牙音箱"
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> "蓝牙耳机"
            else -> "蓝牙音频"
        }
    }

    private fun getBondedBluetoothAudioDevices(): Map<String, BluetoothDevice> {
        if (!hasBluetoothConnectPermission()) return emptyMap()
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return emptyMap()
        val adapter = btManager.adapter ?: return emptyMap()
        return try {
            val map = LinkedHashMap<String, BluetoothDevice>()
            val bonded = adapter.bondedDevices ?: emptySet()
            for (device in bonded) {
                val major = device.bluetoothClass?.majorDeviceClass
                val name = safeBtName(device) ?: continue
                val looksLikeAudio = major == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    major == BluetoothClass.Device.Major.UNCATEGORIZED ||
                    name.contains("TWS", ignoreCase = true) ||
                    name.contains("Buds", ignoreCase = true) ||
                    name.contains("Pods", ignoreCase = true) ||
                    name.contains("耳机")
                if (looksLikeAudio) {
                    map[name.lowercase(Locale.getDefault())] = device
                }
            }
            map
        } catch (_: SecurityException) {
            emptyMap()
        }
    }

    fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun safeBtName(device: BluetoothDevice): String? {
        return try {
            device.name?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun safeBtDeviceClass(device: BluetoothDevice): Int? {
        return try {
            device.bluetoothClass?.deviceClass
        } catch (_: SecurityException) {
            null
        }
    }

    companion object {
        fun makeDeviceKey(prefix: String, name: String): String {
            val normalized = name.trim().lowercase(Locale.getDefault()).replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]+"), "_")
            return "${prefix}_${normalized.ifBlank { "unknown" }}"
        }
    }
}

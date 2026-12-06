package com.earguard.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.earguard.app.R
import com.earguard.app.audio.AudioOutputDevice
import com.earguard.app.audio.DeviceClassifier
import com.earguard.app.data.EarGuardPrefs
import com.earguard.app.databinding.ActivityMainBinding
import com.earguard.app.databinding.DialogSettingsBinding
import com.earguard.app.databinding.ItemDeviceBinding
import com.earguard.app.service.EarGuardService
import com.earguard.app.service.EarGuardStateBus
import com.earguard.app.service.EarGuardUiState
import com.earguard.app.service.MonitorMode
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: EarGuardPrefs
    private lateinit var classifier: DeviceClassifier

    private var suppressMonitorSwitchCallback = false
    private var lastRenderedDeviceSignature: String = ""

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updatePermissionRows()
        if (granted && prefs.monitoringEnabled) {
            EarGuardService.start(this)
        }
    }

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        updatePermissionRows()
        renderDeviceList(force = true)
        if (prefs.monitoringEnabled) {
            EarGuardService.sendAction(this, EarGuardService.ACTION_REFRESH)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = EarGuardPrefs(this)
        classifier = DeviceClassifier(this, prefs)

        setupListeners()
        updateRuleSummary()
        updatePermissionRows()
        renderDeviceList(force = true)

        if (prefs.monitoringEnabled) {
            EarGuardService.start(this)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                EarGuardStateBus.state.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        EarGuardStateBus.isUiVisible = true
        if (prefs.monitoringEnabled) {
            EarGuardService.sendAction(this, EarGuardService.ACTION_UI_VISIBILITY)
        }
    }

    override fun onStop() {
        EarGuardStateBus.isUiVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionRows()
        renderDeviceList(force = false)
        if (prefs.monitoringEnabled) {
            EarGuardService.sendAction(this, EarGuardService.ACTION_REFRESH)
        }
    }

    private fun setupListeners() {
        binding.switchMonitor.isChecked = prefs.monitoringEnabled
        binding.switchMonitor.setOnCheckedChangeListener { _, isChecked ->
            if (suppressMonitorSwitchCallback) return@setOnCheckedChangeListener
            prefs.monitoringEnabled = isChecked
            if (isChecked) {
                EarGuardService.start(this)
                Toast.makeText(this, "已开启后台护耳监测", Toast.LENGTH_SHORT).show()
            } else {
                EarGuardService.sendAction(this, EarGuardService.ACTION_STOP)
                Toast.makeText(this, "已停止后台护耳监测", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }

        binding.btnResetTimer.setOnClickListener {
            if (prefs.monitoringEnabled) {
                EarGuardService.sendAction(this, EarGuardService.ACTION_RESET)
                Toast.makeText(this, "已重置本次计时", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTestAlert.setOnClickListener {
            if (!hasNotificationPermission()) {
                requestNotificationPermission()
                Toast.makeText(this, "请先授予通知权限后再测试提醒", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.monitoringEnabled = true
            suppressMonitorSwitchCallback = true
            binding.switchMonitor.isChecked = true
            suppressMonitorSwitchCallback = false
            EarGuardService.sendAction(this, EarGuardService.ACTION_TEST_ALERT)
        }

        binding.btnRefreshDevices.setOnClickListener {
            renderDeviceList(force = true)
            if (prefs.monitoringEnabled) {
                EarGuardService.sendAction(this, EarGuardService.ACTION_REFRESH)
            }
            Toast.makeText(this, "已刷新音频设备列表", Toast.LENGTH_SHORT).show()
        }

        binding.rowPermNotification.setOnClickListener {
            requestNotificationPermission()
        }

        binding.rowPermBluetooth.setOnClickListener {
            requestBluetoothPermission()
        }

        binding.rowPermBattery.setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }
    }

    private fun renderState(state: EarGuardUiState) {
        suppressMonitorSwitchCallback = true
        binding.switchMonitor.isChecked = state.serviceRunning
        suppressMonitorSwitchCallback = false

        binding.tvElapsedTime.text = EarGuardService.formatMinSec(state.elapsedSeconds)
        binding.tvTargetTime.text = "目标上限 ${EarGuardService.formatMinSec(state.targetSeconds)}"

        val fraction = if (state.targetSeconds > 0) {
            state.elapsedSeconds.toFloat() / state.targetSeconds.toFloat()
        } else {
            0f
        }

        val ringColorRes: Int
        val dotColorRes: Int
        when (state.mode) {
            MonitorMode.COUNTING -> {
                ringColorRes = if (fraction >= 0.8f) R.color.brand_amber else R.color.brand_teal
                dotColorRes = ringColorRes
                binding.tvStatusBadge.text = if (prefs.onlyCountWhenPlaying) {
                    "正在计时 · 音频播放中"
                } else {
                    "正在计时 · 入耳式耳机已连接"
                }
                binding.tvSubHint.visibility = View.GONE
            }
            MonitorMode.ALERTED -> {
                ringColorRes = R.color.brand_coral
                dotColorRes = R.color.brand_coral
                binding.tvStatusBadge.text = "已满 ${prefs.reminderMinutes} 分钟 · 请摘下休息"
                binding.tvSubHint.text = "暂停或摘下满 ${prefs.resetMinutes} 分钟自动清零"
                binding.tvSubHint.setTextColor(ContextCompat.getColor(this, R.color.brand_coral))
                binding.tvSubHint.visibility = View.VISIBLE
            }
            MonitorMode.RESTING -> {
                ringColorRes = R.color.brand_amber
                dotColorRes = R.color.brand_amber
                val remain = (state.resetThresholdSeconds - state.restingSeconds).coerceAtLeast(0)
                binding.tvStatusBadge.text = "休息倒计时中"
                binding.tvSubHint.text = "再休 ${EarGuardService.formatMinSec(remain)} 自动清零"
                binding.tvSubHint.setTextColor(ContextCompat.getColor(this, R.color.brand_amber))
                binding.tvSubHint.visibility = View.VISIBLE
            }
            MonitorMode.STOPPED -> {
                ringColorRes = R.color.text_muted
                dotColorRes = R.color.text_muted
                binding.tvStatusBadge.text = "监测已暂停"
                binding.tvSubHint.visibility = View.GONE
            }
            MonitorMode.IDLE -> {
                ringColorRes = R.color.brand_teal
                dotColorRes = R.color.text_muted
                val dev = state.activeDevice
                binding.tvStatusBadge.text = if (dev?.isInEarCounted == true) {
                    "已连接耳机 · 等待播放音频"
                } else {
                    "待机中 · 等待入耳式耳机"
                }
                binding.tvSubHint.visibility = View.GONE
            }
        }

        binding.timerRing.setState(fraction, ringColorRes)
        binding.viewStatusDot.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))

        val dev = state.activeDevice
        if (dev != null) {
            val suffix = when {
                dev.isInEarCounted -> "入耳式 · 计入计时"
                dev.isHeadphoneCandidate -> "已忽略（非入耳）"
                else -> "未计入"
            }
            binding.tvCurrentOutput.text = "${dev.name}（$suffix）"
        } else {
            binding.tvCurrentOutput.text = "识别中…"
        }

        binding.tvPlaybackState.text = if (state.isAudioPlaying) "播放中" else "未播放"
        binding.tvPlaybackState.setTextColor(
            ContextCompat.getColor(
                this,
                if (state.isAudioPlaying) R.color.brand_teal else R.color.text_muted
            )
        )

        val todayMinutes = state.todayTotalSeconds / 60
        binding.tvTodayTotal.text = if (todayMinutes >= 60) {
            "${todayMinutes / 60}小时 ${todayMinutes % 60}分"
        } else {
            "$todayMinutes 分钟"
        }
        binding.tvTodayReminders.text = "${state.todayReminderCount} 次"
        binding.weeklyChart.setStats(state.weeklyStats)

        // Update device list when connected device changes
        renderDeviceList(force = false)
    }

    private fun renderDeviceList(force: Boolean) {
        val devices = classifier.getAllManageableDevices()
        val signature = devices.joinToString(";") {
            "${it.key}|${it.name}|${it.isInEarCounted}|${it.isConnectedNow}|${it.isManualOverride}"
        }
        if (!force && signature == lastRenderedDeviceSignature) return
        lastRenderedDeviceSignature = signature

        val container = binding.layoutDeviceList
        container.removeAllViews()

        if (devices.isEmpty()) {
            binding.tvEmptyDevices.visibility = View.VISIBLE
            return
        }
        binding.tvEmptyDevices.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        for (device in devices) {
            val itemBinding = ItemDeviceBinding.inflate(inflater, container, false)
            bindDeviceItem(itemBinding, device)
            container.addView(itemBinding.root)
        }
    }

    private fun bindDeviceItem(itemBinding: ItemDeviceBinding, device: AudioOutputDevice) {
        itemBinding.tvDeviceName.text = device.name
        val connTag = if (device.isConnectedNow) "当前输出" else "已记录/已配对"
        val ruleTag = when {
            device.isManualOverride && device.isInEarCounted -> "手动设为入耳式"
            device.isManualOverride && !device.isInEarCounted -> "手动忽略"
            device.isInEarCounted -> "自动识别为入耳式"
            else -> "自动识别为非入耳"
        }
        itemBinding.tvDeviceMeta.text = "$connTag · ${device.typeLabel} · $ruleTag"

        itemBinding.switchDeviceEnabled.setOnCheckedChangeListener(null)
        itemBinding.switchDeviceEnabled.isChecked = device.isInEarCounted
        itemBinding.switchDeviceEnabled.setOnCheckedChangeListener { _, isChecked ->
            prefs.setDeviceOverride(device.key, isChecked)
            lastRenderedDeviceSignature = ""
            renderDeviceList(force = true)
            if (prefs.monitoringEnabled) {
                EarGuardService.sendAction(this, EarGuardService.ACTION_REFRESH)
            }
            val msg = if (isChecked) {
                "已将「${device.name}」设为入耳式耳机（计入计时）"
            } else {
                "已忽略「${device.name}」（不计入计时）"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSettingsDialog() {
        val dialogBinding = DialogSettingsBinding.inflate(layoutInflater)

        dialogBinding.sliderReminderMinutes.value = prefs.reminderMinutes.toFloat()
        dialogBinding.tvSettingReminderVal.text = "${prefs.reminderMinutes} 分钟"
        dialogBinding.sliderReminderMinutes.addOnChangeListener { _, value, _ ->
            dialogBinding.tvSettingReminderVal.text = "${value.toInt()} 分钟"
        }

        dialogBinding.sliderResetMinutes.value = prefs.resetMinutes.toFloat()
        dialogBinding.tvSettingResetVal.text = "${prefs.resetMinutes} 分钟"
        dialogBinding.sliderResetMinutes.addOnChangeListener { _, value, _ ->
            dialogBinding.tvSettingResetVal.text = "${value.toInt()} 分钟"
        }

        dialogBinding.sliderRepeatMinutes.value = prefs.repeatMinutes.toFloat()
        dialogBinding.tvSettingRepeatVal.text = formatRepeatLabel(prefs.repeatMinutes)
        dialogBinding.sliderRepeatMinutes.addOnChangeListener { _, value, _ ->
            dialogBinding.tvSettingRepeatVal.text = formatRepeatLabel(value.toInt())
        }

        dialogBinding.switchOnlyPlaying.isChecked = prefs.onlyCountWhenPlaying
        dialogBinding.switchAutoBoot.isChecked = prefs.autoStartOnBoot

        MaterialAlertDialogBuilder(this)
            .setTitle("计时与提醒设置")
            .setView(dialogBinding.root)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                prefs.reminderMinutes = dialogBinding.sliderReminderMinutes.value.toInt()
                prefs.resetMinutes = dialogBinding.sliderResetMinutes.value.toInt()
                prefs.repeatMinutes = dialogBinding.sliderRepeatMinutes.value.toInt()
                prefs.onlyCountWhenPlaying = dialogBinding.switchOnlyPlaying.isChecked
                prefs.autoStartOnBoot = dialogBinding.switchAutoBoot.isChecked

                updateRuleSummary()
                if (prefs.monitoringEnabled) {
                    EarGuardService.sendAction(this, EarGuardService.ACTION_REFRESH)
                }
                Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun formatRepeatLabel(minutes: Int): String {
        return if (minutes <= 0) "仅提醒一次" else "每 $minutes 分钟"
    }

    private fun updateRuleSummary() {
        val modeText = if (prefs.onlyCountWhenPlaying) "播放音频时计时" else "连接即计时"
        binding.tvRuleSummary.text =
            "$modeText · ${prefs.reminderMinutes}分钟提醒 · 休${prefs.resetMinutes}分钟清零"
    }

    private fun updatePermissionRows() {
        val notifOk = hasNotificationPermission()
        binding.tvPermNotifState.text = if (notifOk) "已开启 ✓" else "去开启"
        binding.tvPermNotifState.setTextColor(
            ContextCompat.getColor(this, if (notifOk) R.color.brand_teal else R.color.brand_coral)
        )

        val btOk = classifier.hasBluetoothConnectPermission()
        binding.tvPermBtState.text = if (btOk) "已开启 ✓" else "去开启"
        binding.tvPermBtState.setTextColor(
            ContextCompat.getColor(this, if (btOk) R.color.brand_teal else R.color.brand_amber)
        )

        val batteryOk = isIgnoringBatteryOptimizations()
        binding.tvPermBatteryState.text = if (batteryOk) "已白名单 ✓" else "去设置"
        binding.tvPermBatteryState.setTextColor(
            ContextCompat.getColor(this, if (batteryOk) R.color.brand_teal else R.color.brand_amber)
        )
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (hasNotificationPermission()) {
                openAppNotificationSettings()
            } else {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            openAppNotificationSettings()
        }
    }

    private fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            openAppDetailsSettings()
        }
    }

    private fun requestBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (classifier.hasBluetoothConnectPermission()) {
                Toast.makeText(this, "附近蓝牙设备权限已开启", Toast.LENGTH_SHORT).show()
            } else {
                btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
        } else {
            Toast.makeText(this, "当前系统版本无需额外申请蓝牙权限", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                openAppDetailsSettings()
            }
        }
    }

    private fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }
}

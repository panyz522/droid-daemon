package com.example.droiddaemon.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.example.droiddaemon.data.MessageRepository
import com.example.droiddaemon.databinding.ActivitySettingsBinding
import com.example.droiddaemon.discord.DiscordClient
import com.example.droiddaemon.discord.DiscordResult
import com.example.droiddaemon.service.MonitorService
import com.example.droiddaemon.work.ForwardWorker
import com.example.droiddaemon.work.WatchdogWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var store: SettingsStore
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        store = SettingsStore(this)

        applyWindowInsets()
        loadSettings()
        wireListeners()

        // Make sure the background machinery is running once configured.
        MonitorService.start(this)
        WatchdogWorker.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun applyWindowInsets() {
        // targetSdk 35+ draws edge-to-edge, so pad the content out from under the
        // status/navigation bars (and the action bar) to keep all text visible.
        val initialTop = binding.scrollRoot.paddingTop
        val initialBottom = binding.scrollRoot.paddingBottom
        val actionBarHeight = resolveActionBarHeight()
        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = bars.left,
                right = bars.right,
                top = initialTop + bars.top + actionBarHeight,
                bottom = initialBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.scrollRoot)
    }

    private fun resolveActionBarHeight(): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(android.R.attr.actionBarSize, tv, true)) {
            android.util.TypedValue.complexToDimensionPixelSize(tv.data, resources.displayMetrics)
        } else {
            0
        }
    }

    private fun loadSettings() {
        lifecycleScope.launch {
            val s = store.current()
            binding.inputBotToken.setText(s.botToken)
            binding.inputChannelId.setText(s.channelId)
            binding.switchSim1.isChecked = s.forwardSim1
            binding.switchSim2.isChecked = s.forwardSim2
            binding.inputSim1Alias.setText(s.sim1Alias)
            binding.inputSim2Alias.setText(s.sim2Alias)
            binding.switchSender.isChecked = s.includeSender
            binding.switchTimestamp.isChecked = s.includeTimestamp
            binding.switchStatusHeartbeat.isChecked = s.statusHeartbeat
        }
    }

    private fun wireListeners() {
        binding.buttonSave.setOnClickListener { save() }
        binding.buttonTest.setOnClickListener { sendTest() }
        binding.switchSim1.setOnCheckedChangeListener { _, v -> persist { store.setForwardSim1(v) } }
        binding.switchSim2.setOnCheckedChangeListener { _, v -> persist { store.setForwardSim2(v) } }
        binding.switchSender.setOnCheckedChangeListener { _, v -> persist { store.setIncludeSender(v) } }
        binding.switchTimestamp.setOnCheckedChangeListener { _, v -> persist { store.setIncludeTimestamp(v) } }
        binding.switchStatusHeartbeat.setOnCheckedChangeListener { _, v -> persist { store.setStatusHeartbeat(v) } }
        binding.buttonPermissions.setOnClickListener { requestPermissions() }
        binding.buttonBattery.setOnClickListener { requestIgnoreBatteryOptimizations() }
        binding.buttonNeverSleep.setOnClickListener { openAppDetailsSettings() }
    }

    private fun persist(block: suspend () -> Unit) {
        lifecycleScope.launch { block() }
    }

    private fun save() {
        val token = binding.inputBotToken.text?.toString().orEmpty()
        val channel = binding.inputChannelId.text?.toString().orEmpty()
        val sim1Alias = binding.inputSim1Alias.text?.toString().orEmpty()
        val sim2Alias = binding.inputSim2Alias.text?.toString().orEmpty()
        lifecycleScope.launch {
            store.setBotToken(token)
            store.setChannelId(channel)
            store.setSim1Alias(sim1Alias)
            store.setSim2Alias(sim2Alias)
            MonitorService.start(this@SettingsActivity)
            ForwardWorker.enqueue(this@SettingsActivity)
            toast(getString(com.example.droiddaemon.R.string.saved))
            refreshStatus()
        }
    }

    private fun sendTest() {
        lifecycleScope.launch {
            val s = store.current()
            if (!s.isConfigured) {
                toast(getString(com.example.droiddaemon.R.string.error_not_configured))
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                DiscordClient().sendContent(
                    s.botToken,
                    s.channelId,
                    "\u2705 Droid Daemon test message"
                )
            }
            when (result) {
                is DiscordResult.Success -> toast(getString(com.example.droiddaemon.R.string.test_ok))
                is DiscordResult.RateLimited -> toast(getString(com.example.droiddaemon.R.string.test_rate_limited))
                is DiscordResult.Retryable -> toast(getString(com.example.droiddaemon.R.string.test_failed, result.reason))
                is DiscordResult.Fatal -> toast(getString(com.example.droiddaemon.R.string.test_failed, result.reason))
            }
        }
    }

    private fun requestPermissions() {
        val needed = buildList {
            add(Manifest.permission.RECEIVE_SMS)
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(needed)
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:$packageName"))
            runCatching { startActivity(intent) }
                .onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        } else {
            toast(getString(com.example.droiddaemon.R.string.battery_already_exempt))
        }
    }

    private fun openAppDetailsSettings() {
        // Samsung "Never sleeping apps" lives under app battery settings; deep-link to
        // the app details page where the user can adjust battery behavior.
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }
        toast(getString(com.example.droiddaemon.R.string.never_sleep_hint))
    }

    private fun refreshStatus() {
        lifecycleScope.launch {
            val s = store.current()
            val pending = withContext(Dispatchers.IO) {
                MessageRepository.from(this@SettingsActivity).pendingCount()
            }
            val lastSent = withContext(Dispatchers.IO) {
                MessageRepository.from(this@SettingsActivity).lastSentAt()
            }
            val pm = getSystemService(PowerManager::class.java)
            val exempt = pm?.isIgnoringBatteryOptimizations(packageName) == true
            val lastSentText = lastSent?.let { timeFormat.format(Date(it)) } ?: "\u2014"
            binding.textStatus.text = getString(
                com.example.droiddaemon.R.string.status_template,
                if (s.isConfigured) "yes" else "no",
                if (exempt) "yes" else "no",
                pending,
                lastSentText
            )
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

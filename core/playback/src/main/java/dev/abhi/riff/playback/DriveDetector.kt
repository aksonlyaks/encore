package dev.abhi.riff.playback

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Am I in the car?" — true while Android Auto is connected to Riff, or while the phone is linked
 * to a Bluetooth device the user marked as their car. No location or speed is used.
 */
object DriveDetector {

    data class BtDevice(val address: String, val name: String)

    private lateinit var app: Context
    private val autoConnected = MutableStateFlow(false)
    private val carBtConnected = MutableStateFlow(false)

    private val _driving = MutableStateFlow(false)
    val driving: StateFlow<Boolean> = _driving.asStateFlow()

    private val _cars = MutableStateFlow<Set<String>>(emptySet())
    /** Bluetooth addresses the user marked as "my car". */
    val cars: StateFlow<Set<String>> = _cars.asStateFlow()

    private fun prefs() = app.getSharedPreferences("drive", Context.MODE_PRIVATE)

    fun init(context: Context) {
        app = context.applicationContext
        _cars.value = prefs().getStringSet("cars", emptySet()).orEmpty()
        carBtConnected.value = prefs().getBoolean("bt_connected", false)
        recompute()
        refreshBluetooth()
    }

    fun setAutoConnected(on: Boolean) {
        autoConnected.value = on
        recompute()
    }

    fun setCar(address: String, isCar: Boolean) {
        val next = if (isCar) _cars.value + address else _cars.value - address
        _cars.value = next
        prefs().edit().putStringSet("cars", next).apply()
        refreshBluetooth()
    }

    fun hasBluetoothPermission(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Paired devices, for picking the car in Settings. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(ctx: Context): List<BtDevice> {
        if (!hasBluetoothPermission(ctx)) return emptyList()
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty().map { BtDevice(it.address, it.name ?: it.address) }.sortedBy { it.name.lowercase() }
        }.getOrDefault(emptyList())
    }

    /** Checks which audio devices are connected right now (covers app start while already in the car). */
    @SuppressLint("MissingPermission")
    fun refreshBluetooth() {
        if (_cars.value.isEmpty() || !hasBluetoothPermission(app)) { setBt(false); return }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val profiles = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        val pending = java.util.concurrent.atomic.AtomicInteger(profiles.size)
        val found = java.util.concurrent.atomic.AtomicBoolean(false)
        fun done() { if (pending.decrementAndGet() == 0) setBt(found.get()) }
        for (profile in profiles) {
            val asked = runCatching {
                adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                        if (runCatching { proxy.connectedDevices.any { it.address in _cars.value } }.getOrDefault(false)) found.set(true)
                        runCatching { adapter.closeProfileProxy(p, proxy) }
                        done()
                    }
                    override fun onServiceDisconnected(p: Int) {}
                }, profile)
            }.getOrDefault(false)
            if (!asked) done()
        }
    }

    internal fun setBt(on: Boolean) {
        carBtConnected.value = on
        if (::app.isInitialized) prefs().edit().putBoolean("bt_connected", on).apply()
        recompute()
    }

    private fun recompute() {
        _driving.value = autoConnected.value || carBtConnected.value
    }

    /** Bluetooth ACL broadcasts are allowed for manifest receivers, so this works with Riff closed. */
    class BtReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!::app.isInitialized) init(context)
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            val address = runCatching { device?.address }.getOrNull() ?: return
            if (address !in _cars.value) return
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> setBt(true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> setBt(false)
                BluetoothAdapter.ACTION_STATE_CHANGED -> refreshBluetooth()
            }
        }
    }
}

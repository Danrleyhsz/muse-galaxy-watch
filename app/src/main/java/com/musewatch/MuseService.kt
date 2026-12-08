package com.musewatch

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.AdvertiseData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.CancellationSignal
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Keeps the watch registered with Muse as a gadget (Python SDK on its own thread)
 * and, on ACTION_PAIR, opens the BLE setup service the Muse app pairs through.
 */
@SuppressLint("MissingPermission") // MainActivity starts this only after the permissions are granted.
class MuseService : Service() {

    companion object {
        const val ACTION_PAIR = "com.musewatch.PAIR"
        /** Sent while the screen is up: only then may the service add the microphone type. */
        const val ACTION_PROMOTE = "com.musewatch.PROMOTE"
        private const val TAG = "MuseWatch"
        private const val PAIR_WINDOW_MS = 10 * 60 * 1000L
        private const val NOTIFY_TIMEOUT_MS = 1000L
        private const val ALERT_MS = 10_000L

        // GATT layout from the SDK's ble_server.py (what the Muse app looks for).
        private val SETUP_SERVICE = UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c")
        private val RX = UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01")
        private val TX = UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val PAIRED_FLAG_COMPANY_ID = 0xFFFF

        @Volatile var status: String = "Iniciando…"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var py: PyObject
    private lateinit var wakeLock: PowerManager.WakeLock
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val btManager by lazy { getSystemService(BluetoothManager::class.java) }

    // -- Lifecycle ------------------------------------------------------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        running = true
        // Only held while a timer or alert is pending: the link's socket wakes the CPU on its own.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "musewatch:timer").apply { setReferenceCounted(false) }

        py = Python.getInstance().getModule("watch_main")
        py.callAttr("setup", File(filesDir, "musegadget").absolutePath)
        startStepCounter()
        startHotword()
        thread(name = "muse-link") {
            try {
                py.callAttr("run_service", bridge)
                status = "Parado"
            } catch (e: Exception) {
                Log.e(TAG, "service failed", e)
                status = "Erro: ${e.message?.lineSequence()?.lastOrNull { it.isNotBlank() }}"
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAIR) startPairing()
        if (intent?.action == ACTION_PROMOTE) startInForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        stopPairing()
        py.callAttr("stop_service")
        stepListener?.let { sensors.unregisterListener(it) }
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("muse", "Muse", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "muse")
            .setContentTitle("Muse")
            .setContentText("Conectado à Muse")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (hasHeartRatePermission()) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        var full = types
        if (granted("android.permission.ACCESS_FINE_LOCATION")) full = full or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (granted("android.permission.RECORD_AUDIO")) full = full or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            // Location (watch.location) and microphone (Hey Muse) work with the screen off, but Android
            // refuses them when the service restarts in the background: fall back, and MainActivity
            // sends ACTION_PROMOTE to add them back once the screen is up.
            ServiceCompat.startForeground(this, 1, notification, full)
        } catch (e: Exception) {
            ServiceCompat.startForeground(this, 1, notification, types)
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun hasHeartRatePermission() =
        listOf("android.permission.BODY_SENSORS", "android.permission.health.READ_HEART_RATE")
            .any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    // -- What Python calls (watch_main.py) ------------------------------------

    /** Public methods are called from Python by name; keep them in sync with watch_main.py. */
    inner class Bridge {
        // While pairing, keep the "choose MuseGadget…" hint instead of the service's "not paired" polls.
        fun status(text: String) { if (pairing == null) status = text }

        fun isOnline(): Boolean {
            val cm = getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        fun mtu(): Int = mtu

        fun notify(packet: ByteArray): Boolean = notifyPacket(packet)

        fun disconnect(delayMs: Int) {
            main.postDelayed({ client?.let { gattServer?.cancelConnection(it) } }, delayMs.toLong())
        }

        fun pairingDone() {
            status = "Pareado! Conectando…"
            main.postDelayed({ stopPairing() }, 1500) // let the last status reach the phone
        }

        /** bpm, 0 if no reading within [timeoutMs], -1 if there is no sensor or permission. */
        fun heartRate(timeoutMs: Int): Int {
            if (!hasHeartRatePermission()) return -1
            val sensor = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE) ?: return -1
            val got = CountDownLatch(1)
            var bpm = 0
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val v = e.values[0].toInt()
                    if (v > 0) { bpm = v; got.countDown() } // the first events are 0 while it locks on
                }
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            }
            sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST, main)
            got.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            sensors.unregisterListener(listener)
            return bpm
        }

        fun steps(): Int = stepsToday

        fun battery(): Int =
            getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        fun charging(): Boolean {
            val sticky = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val s = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
        }

        /** Ring and vibrate for [seconds] so the wearer can find the watch. */
        fun ring(seconds: Int) { main.post { alert(seconds * 1000L) } }

        /** Alarm in [seconds]; returns the timer's id. */
        fun setTimer(seconds: Int, label: String): Int {
            val id = timerIds.incrementAndGet()
            val fire = Runnable {
                timers.remove(id)
                showAlert(label.ifBlank { "Timer" }, "Acabou o tempo")
                alert(ALERT_MS)
            }
            timers[id] = fire
            stayAwake(seconds * 1000L + ALERT_MS + 5_000)
            main.postDelayed(fire, seconds * 1000L)
            return id
        }

        /** Cancels every pending timer; returns how many there were. */
        fun cancelTimers(): Int {
            val n = timers.size
            timers.values.forEach { main.removeCallbacks(it) }
            timers.clear()
            if (ringing == null) releaseAwake()
            return n
        }

        /** "lat,lon,accuracy_m,age_s", or "" with no fix or permission. */
        fun location(timeoutMs: Int): String {
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission("android.permission.ACCESS_COARSE_LOCATION") != PackageManager.PERMISSION_GRANTED) return ""
            val lm = getSystemService(LocationManager::class.java)
            val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { lm.isProviderEnabled(it) } ?: return ""
            val got = CountDownLatch(1)
            var fix: Location? = null
            val cancel = CancellationSignal()
            lm.getCurrentLocation(provider, cancel, mainExecutor) { fix = it; got.countDown() }
            if (!got.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)) cancel.cancel()
            val l = fix ?: lm.getLastKnownLocation(provider) ?: return ""
            val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000
            return "${l.latitude},${l.longitude},${l.accuracy.toInt()},$age"
        }

        /** A message on the wrist: notification with vibration. */
        fun showMessage(title: String, text: String) = showAlert(title.ifBlank { "Muse" }, text)

        /** A picture from Muse, full screen for [ms] (0: until a tap). "WxH", or "" if [data] isn't an image. */
        fun showImage(data: ByteArray, ms: Int): String = ImageActivity.open(this@MuseService, data, ms)
    }

    // -- Hey Muse ---------------------------------------------------------------

    /** Listens for "Hey Muse" while the screen isn't using the mic, then opens it listening. */
    private fun startHotword() = thread(name = "hey-muse", isDaemon = true) {
        try {
            py.callAttr("hotword_start", File(applicationInfo.nativeLibraryDir, "libmuse_wakeword.so").absolutePath)
        } catch (e: Exception) {
            Log.w(TAG, "Hey Muse unavailable: ${e.message}")
            return@thread
        }
        val chunk = ByteArray(16000) // 500 ms at 16 kHz: each Python call costs more than the detector itself
        var rec: AudioRecord? = null
        var quietUntil = 0L
        while (running) {
            if (MainActivity.micBusy || SystemClock.elapsedRealtime() < quietUntil || !granted("android.permission.RECORD_AUDIO")) {
                rec?.release(); rec = null
                SystemClock.sleep(300)
                continue
            }
            if (rec == null) {
                rec = try {
                    AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, 32000).apply { startRecording() }
                } catch (e: Exception) { null }
                if (rec?.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    rec?.release(); rec = null
                    quietUntil = SystemClock.elapsedRealtime() + 5_000 // mic taken or not allowed yet
                    continue
                }
                py.callAttr("hotword_reset")
            }
            val n = rec.read(chunk, 0, chunk.size)
            if (n <= 0) { rec.release(); rec = null; continue }
            if (py.callAttr("hotword_feed", chunk.copyOf(n)).toBoolean()) {
                Log.i(TAG, "Hey Muse")
                rec.release(); rec = null
                quietUntil = SystemClock.elapsedRealtime() + 3_000 // the screen takes the mic meanwhile
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_LISTEN, true))
            }
        }
        rec?.release()
    }

    // -- Alerts (find, timers, messages) ----------------------------------------

    private val timers = java.util.concurrent.ConcurrentHashMap<Int, Runnable>() // Python and main thread
    private val timerIds = java.util.concurrent.atomic.AtomicInteger()
    private var ringing: android.media.Ringtone? = null
    private val stopAlert = Runnable {
        ringing?.stop()
        ringing = null
        getSystemService(VibratorManager::class.java).defaultVibrator.cancel()
    }

    private var awakeUntil = 0L

    /** Handler delays count uptime, which stops in deep sleep, so pending timers keep the CPU up. */
    @Synchronized private fun stayAwake(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        if (until > awakeUntil) { awakeUntil = until; wakeLock.acquire(ms) }
    }

    @Synchronized private fun releaseAwake() {
        awakeUntil = 0
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun alert(ms: Long) {
        stayAwake(ms + 1_000)
        main.removeCallbacks(stopAlert)
        stopAlert.run()
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        getSystemService(VibratorManager::class.java).defaultVibrator
            .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0), alarm)
        ringing = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.apply {
            audioAttributes = alarm
            isLooping = true
            play()
        }
        main.postDelayed(stopAlert, ms)
    }

    private fun showAlert(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("alerts", "Avisos da Muse", NotificationManager.IMPORTANCE_HIGH)
            .apply { enableVibration(true) })
        nm.notify((SystemClock.uptimeMillis() % Int.MAX_VALUE).toInt(), Notification.Builder(this, "alerts")
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setAutoCancel(true)
            .build())
    }

    private val bridge = Bridge()

    // -- Steps ----------------------------------------------------------------

    @Volatile private var stepsToday = -1
    private var stepListener: SensorEventListener? = null

    private fun startStepCounter() {
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val prefs = getSharedPreferences("steps", Context.MODE_PRIVATE)
        stepListener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                // shortcut: the counter runs since boot, so today's steps start at the first
                // reading seen today; switch to Health Services DAILY_STEPS for exact totals.
                val counter = e.values[0].toLong()
                val today = LocalDate.now().toString()
                var base = prefs.getLong("base", -1)
                if (prefs.getString("day", "") != today || counter < base) { // new day or reboot
                    base = counter
                    prefs.edit().putString("day", today).putLong("base", base).apply()
                }
                stepsToday = (counter - base).toInt()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sensors.registerListener(stepListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    // -- BLE setup (pairing with the Muse app) --------------------------------

    private var pairing: PyObject? = null
    private var gattServer: BluetoothGattServer? = null
    private var txChar: BluetoothGattCharacteristic? = null
    @Volatile private var client: BluetoothDevice? = null
    @Volatile private var mtu = 23 // ATT default until the phone negotiates
    private val notifySent = Semaphore(0)
    private val closeWindow = Runnable { status = "Pareamento expirou"; stopPairing() }

    private val advertiseCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, result: Int) {
            if (result != ADVERTISE_SUCCESS) status = "Falha ao anunciar Bluetooth ($result)"
        }
    }

    private fun startAdvertising(data: AdvertiseData, scanResponse: AdvertiseData) {
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true) // phones scan legacy advertising; extended may be missed
            .setConnectable(true)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        btManager.adapter.bluetoothLeAdvertiser.startAdvertisingSet(
            params, data, scanResponse, null, null, advertiseCallback)
    }

    private fun startPairing() {
        if (pairing != null) return
        val session = try {
            py.callAttr("start_pairing", bridge)
        } catch (e: Exception) {
            Log.e(TAG, "pairing failed to start", e)
            status = "Erro: ${e.message?.lineSequence()?.lastOrNull { it.isNotBlank() }}"
            return
        }
        pairing = session
        val bleName = session["ble_name"].toString()

        val adapter = btManager.adapter
        // The Muse app matches the advertised name against the node id's last 6 hex digits.
        // Saved on disk, so a crash or reinstall mid-pairing can't lose the watch's real name.
        val prefs = getSharedPreferences("bt", Context.MODE_PRIVATE)
        if (!adapter.name.startsWith("MuseGadget")) prefs.edit().putString("name", adapter.name).commit()
        adapter.name = bleName

        val rx = BluetoothGattCharacteristic(
            RX,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val tx = BluetoothGattCharacteristic(
            TX,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        ).apply {
            addDescriptor(BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        txChar = tx
        gattServer = btManager.openGattServer(this, gattCallback).apply {
            addService(BluetoothGattService(SETUP_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                addCharacteristic(rx)
                addCharacteristic(tx)
            })
        }

        // 31-byte budget: the 128-bit UUID and paired flag here, the name in the scan response.
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(SETUP_SERVICE))
            .addManufacturerData(PAIRED_FLAG_COMPANY_ID, byteArrayOf(0))
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(true).build()
        startAdvertising(data, scanResponse)

        main.postDelayed(closeWindow, PAIR_WINDOW_MS)
        status = if (session["has_sdk_token"]!!.toBoolean())
            "Abra o app da Muse e escolha $bleName"
        else
            "Sem token do SDK! Escolha $bleName no app da Muse"
    }

    private fun stopPairing() {
        main.removeCallbacks(closeWindow)
        val session = pairing ?: return
        pairing = null
        btManager.adapter.bluetoothLeAdvertiser?.let {
            it.stopAdvertisingSet(advertiseCallback)
        }
        gattServer?.close()
        gattServer = null
        client = null
        restoreName()
        session.callAttr("stop")
    }

    private fun restoreName() {
        val adapter = btManager.adapter
        if (!adapter.name.startsWith("MuseGadget")) return
        val saved = getSharedPreferences("bt", Context.MODE_PRIVATE).getString("name", null)
        adapter.name = saved ?: android.provider.Settings.Global.getString(contentResolver, "device_name") ?: "Galaxy Watch"
    }

    private fun notifyPacket(packet: ByteArray): Boolean {
        val device = client ?: return false
        val server = gattServer ?: return false
        val tx = txChar ?: return false
        synchronized(this) {
            notifySent.drainPermits()
            val rc = server.notifyCharacteristicChanged(device, tx, false, packet)
            if (rc != BluetoothGatt.GATT_SUCCESS) return false
            return notifySent.tryAcquire(NOTIFY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                client = device
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED && device == client) {
                client = null
                mtu = 23
                pairing?.callAttr("on_disconnect")
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            this@MuseService.mtu = mtu
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (characteristic.uuid == RX && !preparedWrite) pairing?.callAttr("on_write", value)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            if (responseNeeded) gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic,
        ) {
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            notifySent.release()
        }
    }
}

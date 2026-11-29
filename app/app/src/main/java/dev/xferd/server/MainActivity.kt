package dev.xferd.server

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Main screen (SPEC §2 + §7): server URL (tap to copy), start/stop FAB,
 * settings (port), share-URL, version line + donation line with QR.
 * Built programmatically; no external UI dependencies.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var storageGrant: StorageGrant

    private lateinit var urlText: TextView
    private lateinit var httpsText: TextView
    private lateinit var statusText: TextView
    private lateinit var fab: Button
    private lateinit var versionText: TextView
    private lateinit var statsText: TextView
    private lateinit var addrText: TextView
    private lateinit var qrView: ImageView

    private var lastFetchOk = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        storageGrant = StorageGrant(this)
        setContentView(buildLayout())
        qrView.setImageBitmap(Qr.bitmap(Donation.ADDRESS, 480))
    }

    private fun buildLayout(): View {
        val accent = getColor(R.color.xferd_accent)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(32))
        }

        col.addView(text("xferd", 30f, bold = true, color = accent))
        col.addView(text("LAN file & media server", 13f, color = Color.DKGRAY))

        urlText = text("", 21f, mono = true)
        urlText.setOnClickListener {
            copyToClipboard("xferd URL", urlText.text.toString())
            toast("URL copied")
        }
        col.addView(marginTop(urlText, dp(18)))
        col.addView(text("Tap the address to copy it", 12f, color = Color.GRAY))

        httpsText = text("", 15f, mono = true, color = accent)
        httpsText.setOnClickListener {
            copyToClipboard("xferd HTTPS URL", httpsText.text.toString())
            toast("URL copied")
        }
        col.addView(marginTop(httpsText, dp(8)))
        col.addView(text("HTTPS: Chrome-friendly (self-signed: choose “Advanced → Continue” once)", 12f, color = Color.GRAY))

        statusText = text("", 14f)
        col.addView(marginTop(statusText, dp(10)))

        fab = Button(this).apply {
            text = "Start"
            textSize = 17f
            setTextColor(Color.WHITE)
            stateListAnimator = null
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
            elevation = dp(10).toFloat()
            val size = dp(150)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(26)
            }
            setOnClickListener { onFabClick() }
        }
        col.addView(fab)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) }
        }
        val btnSettings = Button(this).apply {
            text = "Settings"
            setOnClickListener { showSettingsDialog() }
        }
        val btnShare = Button(this).apply {
            text = "Share URL"
            setOnClickListener { shareUrl() }
        }
        row.addView(btnSettings, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btnShare, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row)

        versionText = text("", 13f, color = Color.DKGRAY)
        col.addView(marginTop(versionText, dp(22)))
        statsText = text("", 13f, color = Color.DKGRAY)
        col.addView(statsText)

        col.addView(marginTop(text("Donate BTC — tap the address to copy", 14f, bold = true), dp(24)))
        addrText = text(Donation.ADDRESS, 13f, mono = true)
        addrText.setTextIsSelectable(true)
        addrText.setOnClickListener {
            copyToClipboard("BTC address", Donation.ADDRESS)
            toast("Address copied")
        }
        col.addView(marginTop(addrText, dp(6)))

        qrView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(200), dp(200)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        }
        col.addView(qrView)

        val btnRefresh = Button(this).apply {
            text = "Refresh donation stats"
            setOnClickListener { fetchStats() }
            visibility = View.GONE
        }
        btnRefresh.id = View.generateViewId()
        col.addView(marginTop(btnRefresh, dp(10)))
        refreshBtn = btnRefresh

        return ScrollView(this).apply { addView(col) }
    }

    private lateinit var refreshBtn: Button

    private fun text(
        s: String, size: Float, bold: Boolean = false,
        mono: Boolean = false, color: Int = Color.BLACK,
    ): TextView = TextView(this).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (mono) typeface = Typeface.MONOSPACE
        setTextColor(color)
    }

    private fun <V : View> marginTop(v: V, topPx: Int): V {
        val lp = v.layoutParams as LinearLayout.LayoutParams?
            ?: LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = topPx
        v.layoutParams = lp
        return v
    }

    // ------------------------------------------------------------------ run

    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshChrome()
            tickHandler.postDelayed(this, 1000)
        }
    }

    private fun refreshChrome() {
        val running = XferdService.running.get()
        val port = prefs.port
        urlText.text = NetInfo.baseUrl(port)
        val ip = NetInfo.localIpv4() ?: "localhost"
        val sp = if (port < 65535) port + 1 else port - 1
        httpsText.text = if (running) "https://$ip:$sp" else ""
        httpsText.visibility = if (running) android.view.View.VISIBLE else android.view.View.GONE
        statusText.text = if (running) {
            "Running — open ${NetInfo.baseUrl(port)} on any browser on your Wi-Fi"
        } else {
            "Stopped. Files are not reachable from the network."
        }
        fab.text = if (running) "Stop" else "Start"
        fab.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(getColor(if (running) R.color.xferd_stop else R.color.xferd_accent))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshChrome()
        versionText.text =
            "xferd ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · Android ${Build.VERSION.SDK_INT}"
        renderStats()
        if (prefs.showStats) fetchStats()
        tickHandler.removeCallbacks(ticker)
        tickHandler.postDelayed(ticker, 1000)
    }

    override fun onPause() {
        super.onPause()
        tickHandler.removeCallbacks(ticker)
    }

    private fun onFabClick() {
        if (XferdService.running.get()) {
            stopService(Intent(this, XferdService::class.java))
            return
        }
        proceedChain()
    }

    private fun startServerService() {
        val i = Intent(this, XferdService::class.java)
            .setAction(XferdService.ACTION_START)
            .putExtra(XferdService.EXTRA_PORT, prefs.port)
        startForegroundService(i)
    }

    // -------------------------------------------------- permissions (§4 chain)

    /** storage → media → notification → start */
    private fun proceedChain() {
        if (!storageGrant.granted()) {
            showStorageExplain()
            return
        }
        val mediaPerms = mediaPermissions()
        val missing = mediaPerms.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_MEDIA)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        startServerService()
    }

    private fun mediaPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= 33) listOf(
            android.Manifest.permission.READ_MEDIA_AUDIO,
            android.Manifest.permission.READ_MEDIA_IMAGES,
            android.Manifest.permission.READ_MEDIA_VIDEO,
        ) else listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)

    /**
     * F-Droid requires the in-app explanation BEFORE the system grant screen
     * (SPEC §4): show why, then open the "All files access" settings page.
     */
    private fun showStorageExplain() {
        AlertDialog.Builder(this)
            .setTitle("Full file access")
            .setMessage(
                "xferd is a file browser for your local network: to list and " +
                    "stream every folder on this device it needs the system's " +
                    "\"All files access\" grant.\n\n" +
                    "xferd only serves files to your own local network — there is " +
                    "no cloud, no account and no tracking. The grant is optional: " +
                    "if you skip it, media tabs still work.")
            .setCancelable(false)
            .setPositiveButton("Open system settings") { _, _ ->
                storageGrant.openSettings(REQ_MANAGE)
            }
            .setNegativeButton("Skip for now") { _, _ ->
                proceedChain()
            }
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MANAGE) proceedChain()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val allGranted = grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (requestCode == REQ_MEDIA && !allGranted) {
            toast("Media access skipped — media tabs will be empty")
        }
        if (requestCode == REQ_NOTIF && !allGranted) {
            toast("Notifications off — the server runs without its notification")
        }
        // Media and notification are non-fatal; continue to the next chain step.
        proceedChain()
    }

    // ---------------------------------------------------------------- share

    private fun shareUrl() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, NetInfo.baseUrl(prefs.port))
        }
        startActivity(Intent.createChooser(send, "Share xferd URL"))
    }

    // -------------------------------------------------------------- settings

    private fun showSettingsDialog() {
        val pad = dp(22)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val portLabel = text("Server port", 14f)
        col.addView(portLabel)
        val portInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.port.toString())
            selectAll()
        }
        col.addView(portInput)

        val statsSwitch = Switch(this).apply {
            text = "Show donation stats (fetches mempool.space; reveals this IP to a public block explorer)"
            isChecked = prefs.showStats
            setPadding(0, dp(18), 0, dp(4))
        }
        col.addView(statsSwitch)

        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(col)
            .setPositiveButton("Save") { _, _ ->
                val p = portInput.text.toString().toIntOrNull()
                if (p == null || p !in 1..65535) {
                    toast("Port must be between 1 and 65535")
                } else {
                    prefs.port = p
                }
                prefs.showStats = statsSwitch.isChecked
                if (XferdService.running.get()) {
                    // Rebind on the new port.
                    startServerService()
                }
                onResume()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------- donation stats

    private fun fetchStats() {
        if (!prefs.showStats) return
        Thread {
            try {
                val s = Donation.fetch()
                prefs.saveStats(Donation.toJson(s), System.currentTimeMillis())
                lastFetchOk = true
            } catch (t: Throwable) {
                lastFetchOk = false
            }
            runOnUiThread { renderStats() }
        }.start()
    }

    private fun renderStats() {
        if (!prefs.showStats) {
            statsText.visibility = View.GONE
            refreshBtn.visibility = View.GONE
            return
        }
        refreshBtn.visibility = View.VISIBLE
        val cached = prefs.statsJson()?.let { Donation.fromJson(it) }
        if (cached == null) {
            statsText.text = "BTC stats unavailable (mempool.space)"
            return
        }
        val bal = String.format(Locale.US, "%.4f", cached.balanceBtc)
        statsText.text = "☕ $bal BTC (${cached.txCount} tx)" +
            if (!lastFetchOk) " · cached (stale)" else ""
    }

    // ---------------------------------------------------------------- utils

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val REQ_MANAGE = 10
        const val REQ_MEDIA = 11
        const val REQ_NOTIF = 12
    }
}

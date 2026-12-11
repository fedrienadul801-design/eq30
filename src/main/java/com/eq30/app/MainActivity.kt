package com.eq30.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.media.audiofx.DynamicsProcessing
import android.os.*
import android.view.Gravity
import android.widget.*
import kotlin.math.*

fun fmt(f: Float): String =
    if (f >= 1000f) f.div(1000f).toString().removeSuffix(".0") + " kHz"
    else f.toString().removeSuffix(".0") + " Hz"

fun bass(f: Float): Float = 8f * (1f - log2(f / 25f) / 3.5f).coerceIn(0f, 1f)
fun treb(f: Float): Float = 8f * (log2(f / 2000f) / 2.7f).coerceIn(0f, 1f)
fun vocal(f: Float): Float {
    val x = log2(f / 2000f) / 1.2f
    return 5f * exp(-(x * x)) - (if (f < 100f) 3f else 0f)
}

class EqService : Service() {
    companion object {
        val F = floatArrayOf(25f, 31.5f, 40f, 50f, 63f, 80f, 100f, 125f, 160f, 200f, 250f, 315f, 400f, 500f, 630f, 800f, 1000f, 1250f, 1600f, 2000f, 2500f, 3150f, 4000f, 5000f, 6300f, 8000f, 10000f, 12500f, 16000f, 20000f)
        val gains = FloatArray(30)
        var preDb = 0f
        var dp: DynamicsProcessing? = null
        var status = "Off"
        fun cut(i: Int): Float = min(F[i] * 1.1225f, 22000f)
        fun setBand(i: Int, g: Float) {
            gains[i] = g
            val d = dp ?: return
            try {
                for (ch in 0..1) d.setPreEqBandByChannelIndex(ch, i, DynamicsProcessing.EqBand(true, cut(i), g))
            } catch (e: Throwable) {
            }
        }
        fun setPreamp(g: Float) {
            preDb = g
            try {
                dp?.setInputGainAllChannelsTo(g)
            } catch (e: Throwable) {
            }
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val p = getSharedPreferences("eq", Context.MODE_PRIVATE)
        for (k in 0 until 30) gains[k] = p.getFloat("g$k", 0f)
        preDb = p.getFloat("pre", 0f)
        startFg()
        startEq()
        return START_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("eq", "Equalizer", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "eq") else Notification.Builder(this)
        nb.setContentTitle("EQ-30 running")
        nb.setContentText("Equalizing all audio")
        nb.setSmallIcon(android.R.drawable.ic_media_play)
        nb.setContentIntent(pi)
        startForeground(1, nb.build())
    }

    private fun startEq() {
        try {
            dp?.release()
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, 30, false, 0, false, 0, true
            ).build()
            val d = DynamicsProcessing(0, 0, cfg)
            for (ch in 0..1) {
                for (b in 0 until 30) {
                    d.setPreEqBandByChannelIndex(ch, b, DynamicsProcessing.EqBand(true, cut(b), gains[b]))
                }
                d.setLimiterByChannelIndex(ch, DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -2f, 0f))
            }
            d.setInputGainAllChannelsTo(preDb)
            d.setEnabled(true)
            dp = d
            status = "Running on all audio output"
        } catch (t: Throwable) {
            status = "Failed: " + (t.message ?: t.javaClass.simpleName) + " (this phone may block global effects)"
        }
    }

    override fun onDestroy() {
        try {
            dp?.release()
        } catch (e: Throwable) {
        }
        dp = null
        status = "Off"
        super.onDestroy()
    }
}

class MainActivity : Activity() {
    private lateinit var status: TextView
    private val bars = ArrayList<SeekBar>()
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val p = getSharedPreferences("eq", Context.MODE_PRIVATE)
        val dens = resources.displayMetrics.density
        fun px(v: Int): Int = (v * dens).toInt()

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(px(16), px(16), px(16), px(32))

        val sw = Switch(this)
        sw.text = "Equalizer ON (all apps)"
        sw.textSize = 18f
        sw.isChecked = EqService.dp != null
        status = TextView(this)
        status.text = EqService.status
        status.setPadding(0, px(8), 0, px(8))

        sw.setOnCheckedChangeListener { _, on ->
            if (on) {
                val i = Intent(this, EqService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            } else {
                stopService(Intent(this, EqService::class.java))
            }
            h.postDelayed({ status.text = EqService.status }, 700)
        }
        col.addView(sw)
        col.addView(status)

        fun clampG(v: Float): Float = round(v.coerceIn(-12f, 12f) * 2f) / 2f

        val names = listOf("Flat", "Bass", "Treble", "Vocal", "Loudness")
        fun preset(n: String, f: Float): Float = when (n) {
            "Bass" -> bass(f)
            "Treble" -> treb(f)
            "Vocal" -> vocal(f)
            "Loudness" -> bass(f) * 0.9f + treb(f) * 0.8f
            else -> 0f
        }

        val hs = HorizontalScrollView(this)
        val br = LinearLayout(this)
        hs.addView(br)
        for (n in names) {
            val btn = Button(this)
            btn.text = n
            btn.setOnClickListener {
                for (i in 0 until 30) {
                    bars[i].progress = (clampG(preset(n, EqService.F[i])) * 2f + 24f).roundToInt()
                }
            }
            br.addView(btn)
        }
        col.addView(hs)

        fun row(label: String, init: Float, onChange: (Float) -> Unit): SeekBar {
            val r = LinearLayout(this)
            r.gravity = Gravity.CENTER_VERTICAL
            val l = TextView(this)
            l.text = label
            l.setWidth(px(72))
            val v = TextView(this)
            v.setWidth(px(52))
            v.gravity = Gravity.END
            val s = SeekBar(this)
            s.max = 48
            s.progress = (init * 2f + 24f).roundToInt()
            v.text = "%+.1f".format(init)
            s.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, pr: Int, user: Boolean) {
                    val g = (pr - 24) / 2f
                    v.text = "%+.1f".format(g)
                    onChange(g)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            r.addView(l)
            r.addView(s, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(v)
            col.addView(r)
            return s
        }

        row("Preamp", p.getFloat("pre", 0f)) { g ->
            EqService.setPreamp(g)
            p.edit().putFloat("pre", g).apply()
        }
        for (i in 0 until 30) {
            val s = row(fmt(EqService.F[i]), p.getFloat("g$i", 0f)) { g ->
                EqService.setBand(i, g)
                p.edit().putFloat("g$i", g).apply()
            }
            bars.add(s)
        }

        val sc = ScrollView(this)
        sc.addView(col)
        setContentView(sc)
    }
}

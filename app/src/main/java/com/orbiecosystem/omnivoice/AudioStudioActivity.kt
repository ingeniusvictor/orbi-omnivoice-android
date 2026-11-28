package com.orbiecosystem.omnivoice

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** A private player and local history; preview/export use the same rendered file. */
class AudioStudioActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var selected: File? = null
    private var preview: File? = null
    private var exportSource: File? = null
    private var rendering = false
    private var chosenSpeed = 1f
    private var dragging = false
    private var changingSelection = false
    private lateinit var history: LinearLayout
    private lateinit var heading: TextView
    private lateinit var detail: TextView
    private lateinit var speedLabel: TextView
    private lateinit var tempo: Spinner
    private lateinit var seek: SeekBar
    private lateinit var clock: TextView
    private lateinit var wave: Wave
    private lateinit var play: Button
    private lateinit var save: Button
    private val speeds = listOf("0.75", "0.80", "0.85", "0.90", "0.95", "1.00", "1.05", "1.10", "1.15", "1.20", "1.25")
    private val bg = 0xFF10151E.toInt()
    private val panel = 0xFF192330.toInt()
    private val accent = 0xFF65D5D1.toInt()
    private val ink = 0xFFE9EFF8.toInt()
    private val muted = 0xFFA5B3C5.toInt()
    private val tick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                try {
                    if (!dragging) seek.progress = p.currentPosition
                    clock.text = "${time(p.currentPosition)} / ${time(p.duration)}"
                    wave.fraction = p.currentPosition.toFloat() / max(1, p.duration)
                    wave.invalidate()
                } catch (_: Exception) {}
            }
            handler.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        root.setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        scroll.addView(content)
        root.addView(scroll)
        content.addView(button("‹ Volver al estudio") { finish() })
        content.addView(label("ORBI  /  AUDIO STUDIO", 12f, accent))
        content.addView(label("Mis audios", 29f, ink))
        content.addView(label("Escucha, ajusta y guarda tus generaciones sin volver a clonar.", 13f, muted))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(panel)
        }
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16); bottomMargin = dp(16) })
        heading = label("Selecciona un audio", 18f, ink)
        detail = label("Tus resultados se conservan en el dispositivo.", 12f, muted)
        card.addView(heading); card.addView(detail)
        wave = Wave()
        card.addView(wave, LinearLayout.LayoutParams(-1, dp(100)))
        seek = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            isEnabled = false
        }
        card.addView(seek)
        clock = label("0:00 / 0:00", 13f, muted)
        card.addView(clock)
        play = button("Reproducir", true) { togglePlay() }.apply { isEnabled = false }
        card.addView(play)
        speedLabel = label("Velocidad de reproducción · 1.00×", 14f, ink)
        card.addView(speedLabel)
        tempo = Spinner(this).apply {
            adapter = ArrayAdapter(this@AudioStudioActivity, android.R.layout.simple_spinner_dropdown_item, speeds)
            setSelection(5)
            minimumHeight = dp(48)
            isEnabled = false
        }
        card.addView(tempo)
        card.addView(label("Ajuste de tempo sin cambiar intencionadamente el tono. La vista previa es el mismo WAV que se guarda.", 12f, muted))
        save = button("Guardar audio a esta velocidad", true) { chooseDestination() }.apply { isEnabled = false }
        card.addView(save)
        content.addView(label("Historial local", 21f, ink))
        history = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(history)
        setContentView(root)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                try { player?.seekTo(bar.progress) } catch (_: Exception) {}
                dragging = false
            }
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) clock.text = "${time(value)} / ${time(bar.max)}"
            }
        })
        tempo.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (changingSelection || rendering || selected == null) return
                val value = speeds[position].toFloat()
                if (abs(value - chosenSpeed) > 0.0001f) render(value)
            }
        }
        val files = outputs()
        refreshHistory()
        val requested = intent.getStringExtra("output_path")
        val initial = files.firstOrNull { it.absolutePath == requested } ?: files.firstOrNull()
        if (initial != null) select(initial)
    }

    private fun outputs(): List<File> = File(filesDir, "outputs").listFiles()?.filter {
        it.isFile && it.length() > 44 && it.extension == "wav" &&
            (it.name.startsWith("orbi_omnivoice_") || it.name.startsWith("auto_voice_") || it.name.startsWith("edited_voice_"))
    }?.sortedByDescending { it.lastModified() }.orEmpty()

    private fun refreshHistory() {
        history.removeAllViews()
        val files = outputs()
        if (files.isEmpty()) history.addView(label("Todavía no hay audios generados.", 14f, muted))
        files.take(100).forEach { f ->
            val kind = when {
                f.name.startsWith("orbi_omnivoice_") -> "Voz clonada"
                f.name.startsWith("edited_voice_") -> "Audio ajustado"
                else -> "Síntesis libre"
            }
            val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(f.lastModified()))
            history.addView(button("$kind · $date") { if (!rendering && exportSource == null) select(f) })
        }
    }

    private fun select(file: File) {
        selected = file
        changingSelection = true
        tempo.setSelection(5)
        changingSelection = false
        render(1f)
    }

    private fun render(value: Float) {
        val file = selected ?: return
        if (rendering) return
        releasePlayer()
        rendering = true
        play.isEnabled = false; save.isEnabled = false; tempo.isEnabled = false; seek.isEnabled = false
        heading.text = if (file.name.startsWith("auto_voice_")) "Síntesis libre" else "Audio seleccionado"
        speedLabel.text = "Velocidad · ${String.format(Locale.US, "%.2f", value)}×"
        detail.text = "Preparando audio…"
        worker.execute {
            var created: File? = null
            try {
                val original = WavIO.readPcm16(file)
                val samples = VoiceTempo.render(original.samples, original.sampleRate, value)
                val ready = if (value == 1f) file else File(cacheDir, "tempo_${UUID.randomUUID()}.wav").also {
                    created = it
                    WavIO.writePcm16(it, samples, original.sampleRate)
                }
                val peaks = FloatArray(100)
                for (i in samples.indices) {
                    val index = (i.toLong() * peaks.size / samples.size).toInt().coerceAtMost(peaks.lastIndex)
                    peaks[index] = max(peaks[index], abs(samples[i]))
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) { created?.delete(); return@runOnUiThread }
                    val previous = preview
                    preview = ready
                    chosenSpeed = value
                    if (previous != null && previous.parentFile == cacheDir && previous != ready) previous.delete()
                    wave.peaks = peaks; wave.fraction = 0f; wave.invalidate()
                    detail.text = "${String.format(Locale.US, "%.2f", samples.size.toDouble()/original.sampleRate)} s · WAV mono · ${original.sampleRate} Hz"
                    rendering = false
                    preparePlayer(ready)
                    tempo.isEnabled = true; save.isEnabled = true
                }
            } catch (t: Throwable) {
                created?.delete()
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    rendering = false
                    preview?.takeIf { it.parentFile == cacheDir }?.delete()
                    preview = null
                    detail.text = "No se pudo preparar: ${t.message}"
                    tempo.isEnabled = true
                    // Reset the selection so a failed variant cannot be saved accidentally.
                    selected = null
                    Toast.makeText(this, "Selecciona el audio de nuevo.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun preparePlayer(file: File) {
        try {
            val p = MediaPlayer()
            player = p
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener {
                play.text = "Reproducir"
                try { it.seekTo(0) } catch (_: Exception) {}
            }
            p.prepare()
            seek.max = p.duration; seek.progress = 0; seek.isEnabled = true
            clock.text = "0:00 / ${time(p.duration)}"
            play.isEnabled = true; play.text = "Reproducir"
        } catch (t: Throwable) {
            releasePlayer()
            detail.text = "Error de reproducción: ${t.message}"
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        try {
            if (p.isPlaying) { p.pause(); play.text = "Continuar" }
            else { p.start(); play.text = "Pausar" }
        } catch (t: Throwable) { Toast.makeText(this, "Error: ${t.message}", Toast.LENGTH_LONG).show() }
    }

    private fun chooseDestination() {
        val file = preview ?: return
        if (rendering || exportSource != null) return
        exportSource = file
        save.isEnabled = false; tempo.isEnabled = false
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            val label = String.format(Locale.US, "%.2f", chosenSpeed).replace('.', '_')
            putExtra(Intent.EXTRA_TITLE, "ORBI_Voz_${label}x_${System.currentTimeMillis()}.wav")
        }, 8001)
    }

    @Deprecated("legacy result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 8001) return
        val src = exportSource
        val uri = data?.data
        if (resultCode != RESULT_OK || src == null || uri == null) {
            exportSource = null; save.isEnabled = preview != null; tempo.isEnabled = selected != null
            return
        }
        worker.execute {
            var local: File? = null
            try {
                contentResolver.openOutputStream(uri, "w")?.use { out -> src.inputStream().use { it.copyTo(out) } }
                    ?: error("No se pudo escribir el destino.")
                if (chosenSpeed != 1f) {
                    val dest = File(filesDir, "outputs/edited_voice_${System.currentTimeMillis()}.wav")
                    local = dest
                    src.copyTo(dest, overwrite = false)
                }
                runOnUiThread {
                    exportSource = null; save.isEnabled = true; tempo.isEnabled = true
                    refreshHistory()
                    Toast.makeText(this, "Audio guardado a la velocidad elegida.", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                local?.delete()
                runOnUiThread {
                    exportSource = null; save.isEnabled = true; tempo.isEnabled = true
                    Toast.makeText(this, "No se completó el guardado: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onResume() { super.onResume(); handler.removeCallbacks(tick); handler.post(tick) }
    override fun onPause() {
        handler.removeCallbacks(tick)
        try { player?.takeIf { it.isPlaying }?.pause(); if (::play.isInitialized) play.text = "Continuar" } catch (_: Exception) {}
        super.onPause()
    }
    private fun releasePlayer() { try { player?.release() } catch (_: Exception) {}; player = null }
    override fun onDestroy() {
        handler.removeCallbacks(tick); releasePlayer()
        val temp = preview?.takeIf { it.parentFile == cacheDir }
        worker.execute { temp?.delete() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun label(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setPadding(0, dp(5), 0, dp(5))
    }
    private fun button(s: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; minHeight = dp(48); setTextColor(if (primary) bg else ink)
        backgroundTintList = android.content.res.ColorStateList.valueOf(if (primary) accent else panel)
        setOnClickListener { click() }
    }
    private fun rounded(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = dp(18).toFloat()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun time(ms: Int): String = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
    private inner class Wave : View(this@AudioStudioActivity) {
        var peaks = FloatArray(0)
        var fraction = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = "Forma de onda del audio generado" }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val step = width.toFloat() / max(1, peaks.size)
            paint.strokeWidth = max(1f, step * 0.62f); paint.strokeCap = Paint.Cap.ROUND
            for (i in peaks.indices) {
                paint.color = if (i < peaks.size * fraction) accent else muted
                val h = max(1f, peaks[i] * height * 0.44f)
                val x = (i + 0.5f) * step
                canvas.drawLine(x, height/2f-h, x, height/2f+h, paint)
            }
        }
    }
}

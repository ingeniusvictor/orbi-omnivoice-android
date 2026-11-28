package com.orbiecosystem.omnivoice

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File

class MainActivity : Activity() {

    private val work get() = OrbiApp.work
    private val recorder = ReferenceRecorder()
    private val prefs by lazy { getSharedPreferences("orbi_omnivoice_session", MODE_PRIVATE) }

    private var referenceFile: File? = null
    private var outputFile: File? = null
    private var autoVoiceFile: File? = null
    private var roundTripFile: File? = null
    private var downloader: ModelDownloader? = null
    private var player: MediaPlayer? = null
    private var isRecording = false
    private var importingReference = false
    private lateinit var openVoicePage: () -> Unit
    private var asrController: ReferenceAsrController? = null
    private var lastInferenceMessage: String? = null

    private val inferencePollHandler = Handler(Looper.getMainLooper())
    private val inferencePoll = object : Runnable {
        override fun run() {
            syncInferenceState()
            if (!isFinishing && !isDestroyed) {
                inferencePollHandler.postDelayed(this, INFERENCE_POLL_MS)
            }
        }
    }

    private lateinit var modelBadge: TextView
    private lateinit var activityText: TextView
    private lateinit var inferenceProgress: ProgressBar
    private lateinit var status: TextView
    private lateinit var deviceText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var refText: EditText
    private lateinit var asrStatus: TextView
    private lateinit var targetText: EditText
    private lateinit var backend: Spinner
    private lateinit var steps: Spinner
    private lateinit var duration: Spinner
    private lateinit var speed: Spinner
    private lateinit var consent: CheckBox
    private lateinit var refLabel: TextView
    private lateinit var generate: Button
    private lateinit var play: Button
    private lateinit var generateAuto: Button
    private lateinit var playAuto: Button
    private lateinit var recButton: Button
    private lateinit var stopButton: Button
    private lateinit var playReference: Button
    private lateinit var roundTrip: Button
    private lateinit var playRoundTrip: Button

    private val pickWavCode = 7001
    private val recordPermissionCode = 7002
    private val exportReferenceCode = 7003
    private var exportReferenceFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "ORBI Voice"
        setContentView(buildUi())
        showDevice()
        refreshModelState()

        asrController = ReferenceAsrController(
            context = this,
            onStatus = { message -> ui { updateAsrStatus(message) } },
            onTranscript = { text, finalResult ->
                ui {
                    if (!finalResult && refText.hasFocus()) return@ui
                    refText.setText(text)
                    refText.setSelection(refText.text.length)
                    prefs.edit().putString(KEY_REF_TEXT, text).apply()
                    if (finalResult) {
                        updateAsrStatus("ASR: transcripción automática lista · revisa y corrige solo si hace falta")
                    }
                }
            }
        )

        restoreSession()
        syncInferenceState()
        if (savedInstanceState == null) handleSharedAudio(intent)
    }

    override fun onResume() {
        super.onResume()
        inferencePollHandler.removeCallbacks(inferencePoll)
        syncInferenceState()
        inferencePollHandler.postDelayed(inferencePoll, INFERENCE_POLL_MS)
    }

    override fun onPause() {
        inferencePollHandler.removeCallbacks(inferencePoll)
        persistUiState()
        super.onPause()
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun buildUi(): View {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        shell.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(12))
        }
        header.addView(text("ORBI  /  ECOSYSTEM", 11f, true).apply {
            setTextColor(ACCENT)
            letterSpacing = 0.16f
        })
        header.addView(text("Voice Studio", 30f, true))
        header.addView(text("IA LOCAL  ·  ESPAÑOL  ·  ANDROID", 11f, false).apply { letterSpacing = 0.09f })
        modelBadge = text("Comprobando motor…", 12f, true).apply {
            setTextColor(ACCENT)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(PANEL, 12, BORDER)
        }
        header.addView(space(8))
        header.addView(modelBadge)
        shell.addView(header)

        val viewport = FrameLayout(this)
        shell.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        val pages = mutableListOf<ScrollView>()
        fun page(): LinearLayout {
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(6), dp(20), dp(24))
            }
            val scroll = ScrollView(this).apply {
                isFillViewport = true
                clipToPadding = false
                addView(content)
                visibility = View.GONE
            }
            viewport.addView(scroll, FrameLayout.LayoutParams(-1, -1))
            pages.add(scroll)
            return content
        }
        val studio = page()
        val voice = page()
        val tools = page()

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(6), dp(12), dp(8))
            background = rounded(PANEL, 0, BORDER)
        }
        val navButtons = mutableListOf<Button>()
        fun selectPage(index: Int) {
            currentFocus?.let { focused ->
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(focused.windowToken, 0)
                focused.clearFocus()
            }
            pages.forEachIndexed { i, scroll -> scroll.visibility = if (i == index) View.VISIBLE else View.GONE }
            navButtons.forEachIndexed { i, b ->
                b.isSelected = i == index
                b.setTextColor(if (i == index) ACCENT else MUTED)
                b.background = rounded(if (i == index) SELECTED else PANEL, 12)
            }
        }
        listOf("Estudio", "Mi voz", "Ajustes").forEachIndexed { i, label ->
            val b = action(label) { selectPage(i) }.apply {
                textSize = 13f
                minHeight = dp(48)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            navButtons.add(b)
            nav.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        shell.addView(nav)
        selectPage(0)
        openVoicePage = { selectPage(1) }

        studio.addView(text("Tu estudio, en tu teléfono.", 21f, true))
        studio.addView(text("Crea audio local sin enviar tu voz a la nube.", 13f, false))
        studio.addView(action("Mis audios · Reproductor e historial", true) { openAudioStudio(null) })
        studio.addView(space(14))
        val composer = card(studio, "01  ·  Crear audio", "Escribe lo que quieres escuchar.")
        targetText = edit("Texto a sintetizar", 5)
        composer.addView(targetText)
        composer.addView(space(10))
        steps = spinner(listOf("4", "8", "16", "32")).apply { setSelection(3) }
        composer.addView(labelled("Pasos de calidad  ·  32 = mayor refinamiento", steps))
        composer.addView(text("Más pasos pueden mejorar la voz, pero tardan más.", 12f, false))
        speed = spinner(listOf("0.75", "0.90", "1.00", "1.10", "1.25")).apply { setSelection(2) }
        composer.addView(labelled("Velocidad de habla", speed))
        composer.addView(space(10))

        val cloneCard = card(studio, "02  ·  Clonar mi voz", "Selecciona o graba una referencia desde Mi voz.")
        val openVoice = action("Preparar voz de referencia") { selectPage(1) }
        cloneCard.addView(openVoice)
        consent = CheckBox(this).apply {
            text = "Tengo autorización para utilizar esta voz. Uso I+D no comercial."
            textSize = 13f
            setTextColor(INK)
            buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            minHeight = dp(48)
        }
        cloneCard.addView(consent)
        generate = action("Generar voz clonada", true) { generateClone() }
        cloneCard.addView(generate)
        play = action("Abrir audio clonado · Escuchar y editar") { openAudioStudio(outputFile) }.apply { isEnabled = false }
        cloneCard.addView(play)

        val ttsCard = card(studio, "03  ·  Síntesis libre", "Genera una voz sin referencia.")
        generateAuto = action("Generar voz sin referencia") { generateAutoVoice() }
        playAuto = action("Abrir síntesis · Escuchar y editar") { openAudioStudio(autoVoiceFile) }.apply { isEnabled = false }
        ttsCard.addView(generateAuto)
        ttsCard.addView(playAuto)

        val activityCard = card(studio, "Actividad", "Las salidas se exportan a Descargas / ORBI Voice.")
        activityText = text("Listo para crear audio", 14f, true)
        activityCard.addView(activityText)
        inferenceProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            visibility = View.GONE
        }
        activityCard.addView(inferenceProgress, LinearLayout.LayoutParams(-1, dp(6)))
        activityCard.addView(action("Ver registro técnico") { selectPage(2) })

        voice.addView(text("Mi voz de referencia", 21f, true))
        voice.addView(text("Graba, escucha y revisa la transcripción automática.", 13f, false))
        voice.addView(space(14))
        val referenceCard = card(voice, "Referencia actual", "Muestra recomendada: 5–12 s. Referencia completa hasta 20 s en prueba.")
        refLabel = text("Referencia: no seleccionada", 14f, true)
        referenceCard.addView(refLabel)
        recButton = action("Grabar referencia", true) { startRecording() }
        stopButton = action("Detener grabación") { stopRecording() }.apply { isEnabled = false }
        referenceCard.addView(recButton)
        referenceCard.addView(stopButton)
        referenceCard.addView(action("Importar audio · WhatsApp / archivos", true) { pickWav() })
        playReference = action("Escuchar referencia") { referenceFile?.let { playFile(it, "referencia") } }.apply { isEnabled = false }
        referenceCard.addView(playReference)
        referenceCard.addView(action("Exportar referencia WAV") { exportReference() })
        referenceCard.addView(text("WAV, OGG/OPUS, MP3, M4A y otros formatos que Android pueda decodificar. También puedes compartir un audio desde WhatsApp a ORBI Voice.", 12f, false))
        val transcriptCard = card(voice, "Transcripción", "Whisper local · Corrige solo si hace falta.")
        refText = edit("La transcripción aparecerá aquí…", 4)
        transcriptCard.addView(refText)
        asrStatus = text("La transcripción se inicia después de grabar o importar.", 12f, false)
        transcriptCard.addView(asrStatus)
        transcriptCard.addView(action("Volver al estudio", true) { persistUiState(); selectPage(0) })

        tools.addView(text("Ajustes y motor", 21f, true))
        tools.addView(text("Configuración, modelos y diagnóstico avanzado.", 13f, false))
        tools.addView(space(14))
        val modelsCard = card(tools, "Motor local", "Los modelos se guardan en el teléfono.")
        modelsCard.addView(action("Descargar / reanudar modelos") { startDownload() })
        modelsCard.addView(action("Verificar modelos") { refreshModelState() })
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            visibility = View.GONE
        }
        modelsCard.addView(progress, LinearLayout.LayoutParams(-1, dp(8)))
        val advanced = card(tools, "Ajustes avanzados", "Conserva CPU y AUTO si no estás realizando pruebas.")
        backend = spinner(listOf("CPU", "XNNPACK", "NNAPI")).apply { setSelection(0) }
        advanced.addView(labelled("Motor de ejecución", backend))
        duration = spinner(listOf("AUTO", "1.0", "1.5", "2.0", "3.0", "5.0")).apply { setSelection(0) }
        advanced.addView(labelled("Duración de salida", duration))
        val device = card(tools, "Dispositivo", "Inferencia en segundo plano.")
        deviceText = text("", 13f, false)
        device.addView(deviceText)
        device.addView(action("Batería y segundo plano") {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })
        val diagnostic = card(tools, "Diagnóstico técnico", "Herramientas de desarrollo · no necesarias para clonar.")
        roundTrip = action("Comprobar codec Higgs") { runRoundTrip() }.apply { isEnabled = false }
        playRoundTrip = action("Escuchar codec reconstruido") { roundTripFile?.let { playFile(it, "round-trip") } }.apply { isEnabled = false }
        diagnostic.addView(roundTrip)
        diagnostic.addView(playRoundTrip)
        status = text("READY", 12f, false).apply {
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(BG, 10)
        }
        diagnostic.addView(status)
        tools.addView(text("ORBI Voice · ${versionName()} · Edición I+D\nOmniVoice · Whisper / Sherpa-ONNX", 11f, false))
        return shell
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun action(label: String, primary: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(MUTED, if (primary) BG else INK)
            ))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(-android.R.attr.state_enabled), rounded(SELECTED, 12))
                addState(intArrayOf(android.R.attr.state_pressed), rounded(if (primary) 0xFF49B9B6.toInt() else SELECTED, 12))
                addState(intArrayOf(), rounded(if (primary) ACCENT else SELECTED, 12, if (primary) null else BORDER))
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) }
            setOnClickListener { onClick() }
        }

    private fun card(parent: LinearLayout, title: String, subtitle: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(PANEL, 20, BORDER)
        }
        box.addView(text(title, 17f, true))
        box.addView(text(subtitle, 12f, false))
        box.addView(space(10))
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        return box
    }

    private fun showDevice() {
        val d = DeviceInfo.read(this)
        deviceText.text = d.pretty() +
            "\nPerfil: POCO X7 Pro / Dimensity 8400-Ultra. Inferencia de voz: proceso dedicado :inference."
    }

    private fun refreshModelState() {
        val ok = ModelCatalog.isComplete(filesDir)
        val missing = ModelCatalog.describeMissing(filesDir)
        modelBadge.text = if (ok) "● Motor local listo" else "○ Modelos pendientes · ${missing.size} archivos"
        modelBadge.setTextColor(if (ok) ACCENT else 0xFFFFC078.toInt())
        progress.visibility = View.GONE
        appendStatus(
            if (ok) "MODEL PACK: READY"
            else "MODEL PACK: faltan ${missing.size} archivos\n" + missing.take(4).joinToString("\n")
        )
    }

    private fun setInferenceButtons(enabled: Boolean) {
        generate.isEnabled = enabled
        generateAuto.isEnabled = enabled
        inferenceProgress.visibility = if (enabled) View.GONE else View.VISIBLE
    }

    private fun updateAsrStatus(message: String) {
        asrStatus.text = message
        appendStatus(message)
    }

    private fun startDownload() {
        if (ModelCatalog.isComplete(filesDir)) {
            progress.visibility = View.GONE
            appendStatus("MODEL PACK: READY · no es necesario descargar nuevamente")
            return
        }
        setInferenceButtons(false)
        progress.progress = 0
        progress.visibility = View.VISIBLE
        downloader = ModelDownloader(
            ModelCatalog.modelRoot(filesDir),
            onStatus = { s -> ui { appendStatus(s) } },
            onProgress = { p -> ui { progress.progress = p } }
        )
        work.execute {
            try {
                downloader!!.downloadAll()
                ui {
                    setInferenceButtons(true)
                    progress.visibility = View.GONE
                    refreshModelState()
                }
            } catch (t: Throwable) {
                ui {
                    setInferenceButtons(true)
                    progress.visibility = View.GONE
                    appendStatus("DOWNLOAD ERROR: ${t.message}")
                }
            }
        }
    }

    private fun startRecording() {
        if (importingReference || InferenceJobStore.read(this)?.state == InferenceJobStore.STATE_RUNNING) { toast("Espera a que termine el proceso actual."); return }
        if (isRecording) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), recordPermissionCode)
            return
        }
        try {
            asrController?.cancel()
            refText.setText("")
            recorder.start()
            isRecording = true
            recButton.isEnabled = false
            stopButton.isEnabled = true
            playReference.isEnabled = false
            roundTrip.isEnabled = false
            appendStatus("Grabando referencia… habla 5–8 segundos.")
            refLabel.text = "Referencia: GRABANDO…"
            updateAsrStatus("ASR: esperando a que termines la grabación para transcribir el WAV…")
        } catch (t: Throwable) {
            isRecording = false
            recButton.isEnabled = true
            stopButton.isEnabled = false
            appendStatus("REC ERROR: ${t.message}")
        }
    }

    private fun stopRecording() {
        if (!isRecording) {
            toast("No hay una grabación activa.")
            return
        }
        try {
            val f = File(filesDir, "references/reference_${System.currentTimeMillis()}.wav")
            f.parentFile?.mkdirs()
            val saved = recorder.stopToWav(f)
            require(saved.isFile && saved.length() > 44) { "La grabación WAV no se creó correctamente" }
            setReference(saved, "Referencia guardada")
            prefs.edit().putString(KEY_REFERENCE, saved.absolutePath).apply()
            updateAsrStatus("ASR: transcribiendo la referencia guardada…")
            asrController?.transcribeFile(saved)
        } catch (t: Throwable) {
            appendStatus("STOP REC ERROR: ${t.message}")
        } finally {
            isRecording = false
            recButton.isEnabled = true
            stopButton.isEnabled = false
        }
    }

    private fun setReference(file: File, message: String) {
        referenceFile = file
        val w = WavIO.readPcm16(file)
        val sec = w.samples.size.toFloat() / w.sampleRate
        refLabel.text = "Referencia: ${file.name} · %.1f s".format(sec)
        playReference.isEnabled = true
        roundTrip.isEnabled = ModelCatalog.isComplete(filesDir)
        appendStatus("$message · %.1f s · ${w.sampleRate} Hz".format(sec))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == recordPermissionCode && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        }
    }

    private fun canImport(): Boolean {
        if (importingReference || isRecording || InferenceJobStore.read(this)?.state == InferenceJobStore.STATE_RUNNING) {
            toast("Espera a que termine el proceso actual.")
            return false
        }
        return true
    }

    private fun pickWav() {
        if (!canImport()) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/ogg", "application/octet-stream"))
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(i, pickWavCode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedAudio(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleSharedAudio(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_SEND) return
        val uri = incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ?: incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            ?: return
        if (uri.scheme != "content") { toast("Selecciona un archivo de audio válido."); return }
        copyReference(uri)
    }

    private fun exportReference() {
        val ref = referenceFile ?: run { toast("Primero prepara una referencia."); return }
        if (importingReference || isRecording) { toast("Termina de preparar la referencia."); return }
        exportReferenceFile = ref
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, "ORBI_referencia.wav")
        }, exportReferenceCode)
    }

    @Deprecated("legacy result API kept for min-dependency spike")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == exportReferenceCode) {
            val ref = exportReferenceFile
            exportReferenceFile = null
            val uri = data?.data
            if (resultCode == RESULT_OK && ref != null && uri != null) {
                work.execute {
                    try {
                        contentResolver.openOutputStream(uri, "w")?.use { out ->
                            ref.inputStream().use { input -> input.copyTo(out) }
                        } ?: error("No se pudo abrir el destino.")
                        ui { toast("Referencia WAV exportada.") }
                    } catch (t: Throwable) { ui { toast("Error al exportar: ${t.message}") } }
                }
            }
            return
        }
        if (requestCode == pickWavCode && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            copyReference(uri)
        }
    }

    private fun copyReference(uri: Uri) {
        if (!canImport()) return
        importingReference = true
        openVoicePage()
        updateAsrStatus("Importando audio localmente…")
        work.execute {
            try {
                val audio = ReferenceAudioImport.read(this, uri)
                ui {
                    val seconds = audio.samples.size.toDouble() / audio.sampleRate
                    if (seconds <= ReferenceAudioImport.ENGINE_SECONDS) {
                        saveImportedReference(audio, 0, audio.samples.size)
                    } else {
                        chooseReferenceExcerpt(audio, seconds)
                    }
                }
            } catch (t: Throwable) {
                ui {
                    importingReference = false
                    updateAsrStatus("No se pudo importar: ${t.message}")
                    toast("No se pudo importar: ${t.message}")
                }
            }
        }
    }

    private fun chooseReferenceExcerpt(audio: WavData, seconds: Double) {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fields.addView(text("El audio tiene %.1f s. El perfil validado admite 2–12 s. Hasta 20 s puedes probar el audio completo de forma experimental. El original no se modifica.".format(seconds), 14f, false))
        fun number(label: String, initial: String): EditText {
            fields.addView(text(label, 13f, true))
            return EditText(this).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(initial)
                fields.addView(this)
            }
        }
        val from = number("Inicio (segundos)", "0")
        val length = number("Duración (2–12 segundos)", "12")
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Seleccionar referencia")
            .setView(fields)
            .setNegativeButton("Cancelar") { _, _ -> importingReference = false; updateAsrStatus("Importación cancelada.") }
            .setPositiveButton("Usar fragmento", null)
            .apply {
                if (seconds <= 20.0) setNeutralButton("Usar completo") { _, _ -> saveImportedReference(audio, 0, audio.samples.size) }
            }
            .create()
        dialog.setOnCancelListener { importingReference = false; updateAsrStatus("Importación cancelada.") }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val start = from.text.toString().replace(',', '.').toDoubleOrNull()
                val len = length.text.toString().replace(',', '.').toDoubleOrNull()
                if (start == null || len == null || !start.isFinite() || !len.isFinite() || start < 0 || len !in 2.0..12.0 || start + len > seconds + 0.00001) {
                    toast("Elige un fragmento válido de 2–12 s dentro del audio.")
                } else {
                    val a = (start * audio.sampleRate).toInt()
                    val b = (a + (len * audio.sampleRate).toInt()).coerceAtMost(audio.samples.size)
                    dialog.dismiss()
                    saveImportedReference(audio, a, b)
                }
            }
        }
        dialog.show()
    }

    private fun saveImportedReference(audio: WavData, start: Int, end: Int) {
        work.execute {
            val f = File(filesDir, "references/imported_reference_${System.currentTimeMillis()}.wav")
            try {
                val samples = audio.samples.copyOfRange(start, end)
                WavIO.writePcm16(f, samples, audio.sampleRate)
                ui {
                    asrController?.cancel()
                    refText.setText("")
                    consent.isChecked = false
                    setReference(f, "Audio importado")
                    prefs.edit().putString(KEY_REFERENCE, f.absolutePath).putString(KEY_REF_TEXT, "").apply()
                    importingReference = false
                    updateAsrStatus("ASR: transcribiendo audio importado…")
                    asrController?.transcribeFile(f)
                }
            } catch (t: Throwable) {
                f.delete()
                ui { importingReference = false; updateAsrStatus("Error al guardar: ${t.message}"); toast("No se pudo guardar el audio.") }
            }
        }
    }

    private fun runRoundTrip() {
        val ref = referenceFile ?: run {
            toast("Primero graba o carga una referencia WAV.")
            return
        }
        if (!ModelCatalog.isComplete(filesDir)) {
            toast("Primero descarga el Model Pack.")
            return
        }

        val selectedBackend = Backend.valueOf(backend.selectedItem.toString())
        val out = File(filesDir, "outputs/higgs_roundtrip_${System.currentTimeMillis()}.wav")
        roundTrip.isEnabled = false
        playRoundTrip.isEnabled = false
        appendStatus("ROUND-TRIP START · $selectedBackend")

        work.execute {
            val local = HiggsRoundTrip(filesDir, selectedBackend) { s -> ui { appendStatus(s) } }
            try {
                val stats = local.run(ref, out)
                roundTripFile = stats.outputFile
                ui {
                    roundTrip.isEnabled = true
                    playRoundTrip.isEnabled = true
                    appendStatus(
                        "ROUND-TRIP READY\nframes=${stats.frames}\nencode=${stats.encodeMs} ms\n" +
                            "decode=${stats.decodeMs} ms\ntotal=${stats.totalMs} ms\n" +
                            "input=%.2f s · output=%.2f s".format(stats.inputSeconds, stats.outputSeconds)
                    )
                }
            } catch (t: Throwable) {
                ui {
                    roundTrip.isEnabled = true
                    appendStatus("ROUND-TRIP ERROR: ${t.javaClass.simpleName}: ${t.message}")
                }
            } finally {
                try { local.close() } catch (_: Throwable) {}
                System.gc()
            }
        }
    }

    private fun selectedManualSeconds(): Float? {
        val value = duration.selectedItem.toString()
        return if (value == "AUTO") null else value.toFloat()
    }

    private fun selectedSpeed(): Float = speed.selectedItem.toString().toFloat()

    private fun estimateAuto(target: String): RuleDurationEstimator.Estimate =
        RuleDurationEstimator.estimate(
            targetText = target,
            speed = selectedSpeed(),
            manualSeconds = selectedManualSeconds()
        )

    private fun estimateClone(target: String, refTextValue: String, ref: File): RuleDurationEstimator.Estimate {
        val w = WavIO.readPcm16(ref)
        val seconds = w.samples.size.toFloat() / w.sampleRate
        val approximateRefFrames = (seconds * RuleDurationEstimator.FRAME_RATE).toInt().coerceAtLeast(1)
        return RuleDurationEstimator.estimate(
            targetText = target,
            referenceText = refTextValue,
            referenceFrames = approximateRefFrames,
            speed = selectedSpeed(),
            manualSeconds = selectedManualSeconds()
        )
    }

    private fun generationModeLabel(estimate: RuleDurationEstimator.Estimate): String {
        val speedLabel = if (estimate.source == "MANUAL") "speed=IGNORED" else "speed=${selectedSpeed()}x"
        val clamp = if (estimate.frames != estimate.unclampedFrames) " · clamp ${estimate.unclampedFrames}→${estimate.frames}" else ""
        return "${estimate.source} · ${estimate.frames} frames · %.2fs · $speedLabel$clamp".format(estimate.seconds)
    }

    private fun generateAutoVoice() {
        if (importingReference || isRecording) { toast("Termina de preparar la referencia."); return }
        if (!ModelCatalog.isComplete(filesDir)) {
            toast("Primero descarga el Model Pack.")
            return
        }
        if (InferenceJobStore.read(this)?.state == InferenceJobStore.STATE_RUNNING) {
            toast("Ya hay una generación activa en segundo plano.")
            return
        }
        val target = targetText.text.toString().trim()
        if (target.isBlank()) {
            toast("Escribe el texto a sintetizar.")
            return
        }

        persistUiState()
        val selectedBackend = Backend.valueOf(backend.selectedItem.toString())
        val nSteps = steps.selectedItem.toString().toInt()
        val estimate = estimateAuto(target)
        autoVoiceFile = null
        playAuto.isEnabled = false
        setInferenceButtons(false)
        InferenceJobStore.clear(this)
        lastInferenceMessage = null
        appendStatus("TTS START · servicio dedicado · $selectedBackend · $nSteps steps\n${generationModeLabel(estimate)}")

        try {
            val jobId = VoiceInferenceService.startTts(
                context = this,
                target = target,
                backend = selectedBackend,
                steps = nSteps,
                seconds = estimate.seconds
            )
            prefs.edit().putString(KEY_PENDING_JOB, jobId).apply()
            inferencePollHandler.removeCallbacks(inferencePoll)
            inferencePollHandler.postDelayed(inferencePoll, 250L)
        } catch (t: Throwable) {
            prefs.edit().remove(KEY_PENDING_JOB).apply()
            setInferenceButtons(true)
            appendStatus("TTS START ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun generateClone() {
        if (importingReference || isRecording) { toast("Termina de preparar la referencia."); return }
        if (!consent.isChecked) {
            toast("Debes confirmar consentimiento y uso I+D.")
            return
        }
        if (!ModelCatalog.isComplete(filesDir)) {
            toast("Primero descarga el Model Pack.")
            return
        }
        if (InferenceJobStore.read(this)?.state == InferenceJobStore.STATE_RUNNING) {
            toast("Ya hay una generación activa en segundo plano.")
            return
        }
        val ref = referenceFile ?: run {
            toast("Graba o carga una referencia WAV.")
            return
        }
        val refTx = refText.text.toString().trim()
        val target = targetText.text.toString().trim()
        if (refTx.isBlank()) {
            toast("Espera la transcripción automática o escribe/corrige la referencia.")
            return
        }
        if (target.isBlank()) {
            toast("Escribe el texto a sintetizar.")
            return
        }

        persistUiState()
        val selectedBackend = Backend.valueOf(backend.selectedItem.toString())
        val nSteps = steps.selectedItem.toString().toInt()
        val estimate = estimateClone(target, refTx, ref)
        outputFile = null
        play.isEnabled = false
        setInferenceButtons(false)
        InferenceJobStore.clear(this)
        lastInferenceMessage = null
        appendStatus("CLONE START · servicio dedicado · $selectedBackend · $nSteps steps\n${generationModeLabel(estimate)}")

        try {
            val jobId = VoiceInferenceService.startClone(
                context = this,
                refPath = ref.absolutePath,
                refText = refTx,
                target = target,
                backend = selectedBackend,
                steps = nSteps,
                seconds = estimate.seconds
            )
            prefs.edit().putString(KEY_PENDING_JOB, jobId).apply()
            inferencePollHandler.removeCallbacks(inferencePoll)
            inferencePollHandler.postDelayed(inferencePoll, 250L)
        } catch (t: Throwable) {
            prefs.edit().remove(KEY_PENDING_JOB).apply()
            setInferenceButtons(true)
            appendStatus("CLONE START ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun syncInferenceState() {
        if (!::status.isInitialized) return
        val pendingJob = prefs.getString(KEY_PENDING_JOB, null) ?: return
        val snapshot = InferenceJobStore.read(this) ?: return
        if (snapshot.jobId != pendingJob) return

        when (snapshot.state) {
            InferenceJobStore.STATE_RUNNING -> {
                setInferenceButtons(false)
                if (snapshot.message.isNotBlank() && snapshot.message != lastInferenceMessage) {
                    appendStatus("BG · ${snapshot.message}")
                    lastInferenceMessage = snapshot.message
                }
            }

            InferenceJobStore.STATE_COMPLETED -> {
                val result = snapshot.outputPath?.let(::File)?.takeIf { it.isFile }
                if (snapshot.kind == InferenceJobStore.KIND_CLONE) {
                    outputFile = result
                    play.isEnabled = result != null
                } else if (snapshot.kind == InferenceJobStore.KIND_TTS) {
                    autoVoiceFile = result
                    playAuto.isEnabled = result != null
                }
                setInferenceButtons(true)
                if (snapshot.message != lastInferenceMessage) {
                    appendStatus("BG · ${snapshot.message}")
                }
                lastInferenceMessage = null
                prefs.edit().remove(KEY_PENDING_JOB).apply()
                InferenceJobStore.clear(this)
            }

            InferenceJobStore.STATE_ERROR -> {
                setInferenceButtons(true)
                appendStatus("BG · ${snapshot.message}")
                lastInferenceMessage = null
                prefs.edit().remove(KEY_PENDING_JOB).apply()
                InferenceJobStore.clear(this)
            }
        }
    }

    private fun openAudioStudio(file: File?) {
        startActivity(Intent(this, AudioStudioActivity::class.java).apply {
            file?.let { putExtra("output_path", it.absolutePath) }
        })
    }

    private fun playFile(file: File, label: String) {
        try {
            require(file.isFile) { "Archivo no encontrado" }
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    try { it.release() } catch (_: Throwable) {}
                    player = null
                }
                prepare()
                start()
            }
            appendStatus("PLAY · $label")
        } catch (t: Throwable) {
            appendStatus("PLAY ERROR ($label): ${t.message}")
        }
    }

    private fun persistUiState() {
        val editor = prefs.edit()
            .putString(KEY_REF_TEXT, if (::refText.isInitialized) refText.text.toString() else "")
            .putString(KEY_TARGET, if (::targetText.isInitialized) targetText.text.toString() else "")
        referenceFile?.let { editor.putString(KEY_REFERENCE, it.absolutePath) }
        if (::backend.isInitialized) editor.putString(KEY_BACKEND, backend.selectedItem.toString())
        if (::steps.isInitialized) editor.putString(KEY_STEPS, steps.selectedItem.toString())
        if (::duration.isInitialized) editor.putString(KEY_DURATION, duration.selectedItem.toString())
        if (::speed.isInitialized) editor.putString(KEY_SPEED, speed.selectedItem.toString())
        editor.apply()
    }

    private fun restoreSession() {
        prefs.getString(KEY_REF_TEXT, null)?.let { refText.setText(it) }
        prefs.getString(KEY_TARGET, null)?.let { targetText.setText(it) }
        selectSpinner(backend, prefs.getString(KEY_BACKEND, "CPU"))
        selectSpinner(steps, prefs.getString(KEY_STEPS, "32"))
        selectSpinner(duration, prefs.getString(KEY_DURATION, "AUTO"))
        selectSpinner(speed, prefs.getString(KEY_SPEED, "1.00"))

        prefs.getString(KEY_REFERENCE, null)?.let { path ->
            val f = File(path)
            if (f.isFile) setReference(f, "Referencia restaurada")
        }
        val savedOutputs = File(filesDir, "outputs").listFiles().orEmpty().filter { it.isFile && it.length() > 44 }
        outputFile = savedOutputs.filter { it.name.startsWith("orbi_omnivoice_") && it.extension == "wav" }.maxByOrNull { it.lastModified() }
        autoVoiceFile = savedOutputs.filter { it.name.startsWith("auto_voice_") && it.extension == "wav" }.maxByOrNull { it.lastModified() }
        play.isEnabled = outputFile != null
        playAuto.isEnabled = autoVoiceFile != null
        val savedStatus = prefs.getString(KEY_STATUS, null)
        if (!savedStatus.isNullOrBlank()) status.text = savedStatus
    }

    private fun selectSpinner(spinner: Spinner, value: String?) {
        if (value == null) return
        for (i in 0 until spinner.adapter.count) {
            if (spinner.adapter.getItem(i).toString() == value) {
                spinner.setSelection(i)
                return
            }
        }
    }

    private fun appendStatus(s: String) {
        val lines = (status.text.toString() + "\n" + s).lines()
        val tail = lines.takeLast(110).joinToString("\n")
        status.text = tail
        if (::activityText.isInitialized) activityText.text = s.take(240)
        prefs.edit().putString(KEY_STATUS, tail).apply()
    }

    private fun ui(block: () -> Unit) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun text(s: String, size: Float, bold: Boolean): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(if (bold) INK else MUTED)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun section(s: String): TextView =
        text(s, 18f, true).apply { setPadding(0, dp(5), 0, dp(7)) }

    private fun edit(hintText: String, lines: Int): EditText =
        EditText(this).apply {
            hint = hintText
            minLines = lines
            gravity = Gravity.TOP
            setTextColor(INK)
            setHintTextColor(MUTED)
            textSize = 15f
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = rounded(BG, 12, BORDER)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

    private fun spinner(items: List<String>): Spinner =
        Spinner(this).apply {
            minimumHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                items
            )
        }

    private fun labelled(label: String, child: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(label, 12f, true))
            addView(child)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun space(h: Int) = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(h))
    }

    private fun dp(x: Int): Int = (x * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        inferencePollHandler.removeCallbacks(inferencePoll)
        persistUiState()
        asrController?.cancel()
        downloader?.cancel()
        recorder.cancel()
        player?.release()
        super.onDestroy()
    }

    companion object {
        private val BG = 0xFF10151E.toInt()
        private val PANEL = 0xFF192330.toInt()
        private val BORDER = 0xFF334354.toInt()
        private val SELECTED = 0xFF253746.toInt()
        private val ACCENT = 0xFF65D5D1.toInt()
        private val INK = 0xFFE9EFF8.toInt()
        private val MUTED = 0xFFA5B3C5.toInt()
        private const val KEY_REFERENCE = "reference_path"
        private const val KEY_REF_TEXT = "reference_text"
        private const val KEY_TARGET = "target_text"
        private const val KEY_BACKEND = "backend"
        private const val KEY_STEPS = "steps"
        private const val KEY_DURATION = "duration"
        private const val KEY_SPEED = "speed"
        private const val KEY_STATUS = "status"
        private const val KEY_PENDING_JOB = "pending_inference_job"
        private const val INFERENCE_POLL_MS = 750L
    }
}

package com.orbiecosystem.omnivoice

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.nio.ByteOrder
import java.util.UUID

/** Local, bounded audio import. Never uploads or modifies the source. */
object ReferenceAudioImport {
    private const val MAX_BYTES = 32L * 1024 * 1024
    const val MAX_SECONDS = 60
    const val ENGINE_SECONDS = 12

    fun read(context: Context, uri: Uri): WavData {
        val source = File(context.cacheDir, "import_${UUID.randomUUID()}.audio")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                source.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= MAX_BYTES) { "El archivo supera 32 MB." }
                        out.write(buffer, 0, n)
                    }
                }
            } ?: error("No se pudo abrir el archivo.")
            val wav = try { if (safePcmWav(source)) WavIO.readPcm16(source) else null } catch (_: Exception) { null }
            val data = wav ?: decode(source)
            require(data.sampleRate in 8000..192000) { "Frecuencia de audio no compatible." }
            val seconds = data.samples.size.toDouble() / data.sampleRate
            require(seconds in 2.0..MAX_SECONDS.toDouble()) { "Selecciona un audio de 2 a 60 segundos." }
            return data
        } finally { source.delete() }
    }

    // Validate RIFF chunk boundaries before the legacy PCM reader handles an external file.
    private fun safePcmWav(source: File): Boolean {
        java.io.RandomAccessFile(source, "r").use { f ->
            if (f.length() < 44) return false
            fun tag(): String = String(ByteArray(4).also { f.readFully(it) }, Charsets.US_ASCII)
            fun size(): Long = java.lang.Integer.reverseBytes(f.readInt()).toLong() and 0xffffffffL
            if (tag() != "RIFF") return false
            if (size() + 8 > f.length() || tag() != "WAVE") return false
            var fmt = false
            while (f.filePointer + 8 <= f.length()) {
                val id = tag()
                val n = size()
                val next = f.filePointer + n + (n and 1L)
                if (next > f.length() || n > Int.MAX_VALUE) return false
                if (id == "fmt ") {
                    if (n < 16) return false
                    fmt = true
                }
                if (id == "data") return fmt && n > 0
                f.seek(next)
            }
            return false
        }
    }

    private fun decode(source: File): WavData {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("El archivo no contiene audio compatible.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("Formato desconocido.")
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                require(format.getLong(MediaFormat.KEY_DURATION) <= (MAX_SECONDS + 1L) * 1_000_000L) {
                    "El audio supera 60 segundos."
                }
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            fun validate() {
                require(rate in 8000..192000 && channels in 1..8) { "Formato PCM no compatible." }
                require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    "Codificación PCM no compatible."
                }
            }
            validate()
            var samples = FloatArray(rate * MAX_SECONDS)
            var count = 0
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 90_000
            while (!outputDone) {
                check(SystemClock.elapsedRealtime() < deadline) { "Tiempo de importación agotado." }
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: error("Buffer de entrada no disponible.")
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val output = decoder.outputFormat
                    val newRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val newChannels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (count > 0) require(newRate == rate && newChannels == channels) { "Formato variable no compatible." }
                    rate = newRate
                    channels = newChannels
                    encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        output.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    validate()
                    if (count == 0) samples = FloatArray(rate * MAX_SECONDS)
                } else if (index >= 0) {
                    try {
                        if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val buffer = decoder.getOutputBuffer(index) ?: error("Buffer de audio no disponible.")
                            buffer.order(ByteOrder.LITTLE_ENDIAN)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val frameBytes = channels * if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            require(info.size % frameBytes == 0) { "PCM incompleto." }
                            while (buffer.remaining() >= frameBytes) {
                                require(count < samples.size) { "El audio supera 60 segundos." }
                                var sum = 0f
                                repeat(channels) {
                                    sum += if (encoding == AudioFormat.ENCODING_PCM_FLOAT) buffer.float else buffer.short / 32768f
                                }
                                samples[count++] = (sum / channels).coerceIn(-1f, 1f)
                            }
                        }
                        outputDone = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    } finally { decoder.releaseOutputBuffer(index, false) }
                }
            }
            return WavData(samples.copyOf(count), rate)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }
}

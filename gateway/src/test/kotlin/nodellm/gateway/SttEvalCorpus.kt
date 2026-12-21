package nodellm.gateway

import java.io.File
import java.util.Locale
import java.util.Random

/**
 * Host tool, not a check: builds the Italian short-utterance set for tools/eval/stt-short-eval.py (docs/speech.md, "Short
 * utterances"). Each sentence is synthesized by the app's Supertonic engine with one of three voice/speed pairs, resampled to
 * 16 kHz, padded with a short room-noise lead and tail (the phone's segmenter keeps a similar pad) and mixed with mild white
 * noise. The reference text is the synthesized sentence. SKIPS when the speech library or voice package is missing.
 * Usage: SttEvalCorpusKt [outputDirectory [variant]], default build/stt-eval-20261221/corpus and variant 0. A variant rotates which
 * voice reads which sentence and changes the noise seed, giving an independent set of the same sentences for confirmation.
 */
private val SENTENCES = listOf(
    "Buongiorno.", "Grazie mille.", "Va bene, procediamo.", "Che ore sono?", "Accendi la luce della cucina.",
    "Ricordami di chiamare mia madre.", "Quanto costa il biglietto per Milano?", "Domani piove in tutta la regione.",
    "Apri il calendario e mostra gli impegni di oggi.", "Ho bisogno di un consiglio per scegliere un nuovo telefono.",
    "Metti un timer di dieci minuti per la pasta.", "Il treno per Roma parte dal binario quattro alle nove e quaranta.",
    "Scrivi un messaggio a Marco dicendo che arrivo con mezz'ora di ritardo.",
    "Puoi spiegarmi in modo semplice come funziona la fotosintesi clorofilliana?",
    "Oggi ho dimenticato le chiavi in ufficio e ho dovuto aspettare mia moglie davanti al portone.",
    "Cerca una ricetta con pomodori, basilico e mozzarella che si prepari in meno di venti minuti.",
    "La riunione di domani mattina è stata spostata alle undici perché il direttore è fuori città.",
    "Vorrei prenotare un tavolo per quattro persone sabato sera in un ristorante vicino al centro storico.",
    "Riassumi in poche righe le notizie più importanti della giornata, partendo da quelle di economia.",
    "Dopo la lezione di storia siamo andati in biblioteca a studiare e poi abbiamo preso un caffè insieme.",
    "Sì.", "No, grazie.", "Più forte, per favore.", "Torna indietro di una pagina.",
    "Spegni tutto e vai in modalità silenziosa.", "Dimmi che tempo farà questo fine settimana a Napoli.",
    "Il mio indirizzo è via Garibaldi numero dodici, interno tre.", "Mi serve una traduzione di questa frase in inglese.",
    "Prima di partire controlla che il gas sia chiuso e che le finestre siano ben serrate.",
    "Ho letto che la nuova biblioteca comunale aprirà i battenti all'inizio della prossima primavera.",
    "Domani alle sette devo essere in stazione, quindi imposta la sveglia alle sei meno un quarto.",
    "Quali sono le differenze principali tra un motore elettrico e uno a combustione interna?",
    "Basta così, ho capito.", "Leggimi l'ultimo messaggio ricevuto.", "Aggiungi latte, uova e pane alla lista della spesa.",
    "La signora ha detto che il pacco sarebbe arrivato entro giovedì, ma non si è visto nessuno.",
)
private data class Voice(val id: Int, val speed: Float, val noiseDb: Double)
private val VOICES = listOf(Voice(0, 1.0f, 28.0), Voice(3, 0.9f, 24.0), Voice(6, 1.1f, 30.0))
private const val PAD_SECONDS = 0.3

fun main(args: Array<String>) {
    val library = File(System.getenv("NODELLM_TTS_LIBRARY") ?: "build/speech-onnx/host/libnodellm-speech.so")
    val folder = File(System.getenv("NODELLM_TTS_MODEL_DIR") ?: "build/speech-models/supertonic3")
    val manifest = nodellm.core.TtsCatalog.SUPERTONIC_3_INT8
    if (!library.isFile || !manifest.files.all { File(folder, it.name).let { f -> f.isFile && f.length() == it.bytes } }) {
        println("SttEvalCorpus SKIPPED: library ${library.path} or voice package ${folder.path} is missing"); return
    }
    val out = File(args.firstOrNull() ?: "build/stt-eval-20261221/corpus").apply { mkdirs() }
    SherpaRuntime.install { System.load(library.absolutePath) }
    val engine = sherpaSpeechFactory { 4 }(ActiveTtsModelRef("host-voice", manifest, folder.absolutePath, 0, 1.0f))
    val variant = args.getOrNull(1)?.toInt() ?: 0
    val random = Random(20261221L + variant)
    val rows = StringBuilder("id\tfile\tvoice\tspeed\tseconds\treference\n")
    try {
        SENTENCES.forEachIndexed { index, text ->
            val voice = VOICES[(index + variant) % VOICES.size]
            val chunks = ArrayList<FloatArray>()
            var rate = 44_100
            engine.synthesize(text, voice.id, voice.speed, "it") { samples, sampleRate -> rate = sampleRate; chunks += samples.copyOf(); true }
            val speech = Pcm.resample(chunks.fold(FloatArray(0)) { acc, c -> acc + c }, rate, 16_000)
            val pad = (PAD_SECONDS * 16_000).toInt()
            val clip = FloatArray(pad + speech.size + pad)
            speech.copyInto(clip, pad)
            val rms = Math.sqrt(speech.fold(0.0) { a, s -> a + s * s } / speech.size)
            val sigma = rms / Math.pow(10.0, voice.noiseDb / 20.0)
            for (i in clip.indices) clip[i] = (clip[i] + (random.nextGaussian() * sigma).toFloat()).coerceIn(-1f, 1f)
            val id = "it%02d".format(index + 1)
            val bytes = java.io.ByteArrayOutputStream().also { WavEncoder.pcm16(clip, it) }.toByteArray()
            File(out, "$id.wav").writeBytes(WavEncoder.wav(16_000, bytes))
            val seconds = clip.size / 16_000.0
            rows.append("$id\t$id.wav\t${voice.id}\t${voice.speed}\t${"%.2f".format(Locale.ROOT, seconds)}\t$text\n")
        }
    } finally { engine.close() }
    File(out, "manifest.tsv").writeText(rows.toString())
    println("SttEvalCorpus wrote ${SENTENCES.size} clips to ${out.path}")
}

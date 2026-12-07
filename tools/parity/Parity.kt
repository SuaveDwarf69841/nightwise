// Runs the real SoundAnalyzer.kt on audio dumped by tools/sound-sim.js and prints its events (for the JS/Kotlin parity check).
import com.nightwise.app.SoundAnalyzer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun main(args: Array<String>) {
    val bytes = File(args[0]).readBytes()
    val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val all = ShortArray(sb.remaining()); sb.get(all)
    val out = ArrayList<String>()
    val a = SoundAnalyzer(object : SoundAnalyzer.Listener {
        override fun onEvent(type: String, startMs: Long, durMs: Long, loudDb: Double, clip: ShortArray?) {
            out.add("[\"" + type + "\"," + String.format(java.util.Locale.US, "%.1f", startMs / 1000.0) + "]")
        }
    })
    var i = 0
    while (i + SoundAnalyzer.FRAME <= all.size) {
        a.frame(all.copyOfRange(i, i + SoundAnalyzer.FRAME), Math.round(i / 16000.0 * 1000))
        i += SoundAnalyzer.FRAME
    }
    // "move" events are counted, not reported, in Kotlin; JS reports them for its own test.
    println("[" + out.joinToString(",") + "]")
}

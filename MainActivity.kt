package com.example.btkaraoke

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.WindowManager
import android.widget.*
import java.io.Closeable
import java.util.UUID
import kotlin.concurrent.thread

@SuppressLint("MissingPermission")
class MainActivity : Activity() {
    private val id = UUID.fromString("7a1c2f4e-9b3d-4c8a-a1f5-2d6e8b0c4a91")
    private val rate = 16000
    @Volatile private var session = 0
    private val open = mutableListOf<Closeable>()
    private lateinit var status: TextView
    // Add your own songs here
    private val songs = listOf("My Way", "Bohemian Rhapsody", "Anak", "Dancing Queen",
        "Perfect", "Hallelujah", "Narda", "Ang Huling El Bimbo", "I Will Survive", "Yesterday")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) need.add(Manifest.permission.BLUETOOTH_CONNECT)
        requestPermissions(need.toTypedArray(), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }
        fun button(label: String, action: () -> Unit) =
            Button(this).apply { text = label; setOnClickListener { action() } }.also { root.addView(it) }
        status = TextView(this).apply { textSize = 18f; text = "Choose what this phone will be" }
        root.addView(status)
        button("Use as SPEAKER") { if (ready(false)) speaker() }
        button("Use as MICROPHONE") { if (ready(true)) pickSpeaker() }
        button("Stop") { stop(); status.text = "Stopped" }

        val search = EditText(this).apply { hint = "Search song title"; setSingleLine() }
        root.addView(search)
        val grid = GridLayout(this).apply { columnCount = 2 }
        root.addView(ScrollView(this).apply { addView(grid) })
        fun show(query: String) {
            grid.removeAllViews()
            val found = songs.filter { it.contains(query, true) }.toMutableList()
            if (query.isNotBlank() && found.isEmpty()) found.add(query)
            val width = (resources.displayMetrics.widthPixels - 64) / 2
            found.forEach { title ->
                grid.addView(Button(this).apply {
                    text = title
                    setOnClickListener { play(title) }
                }, GridLayout.LayoutParams().apply { this.width = width; height = width / 2 })
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = show(s.toString())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        show("")
        setContentView(root)
    }

    private fun play(title: String) {
        val url = "https://www.youtube.com/results?search_query=" + Uri.encode("$title karaoke")
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun adapter() = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private fun ready(mic: Boolean): Boolean {
        val missing = (mic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) ||
            (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
        if (missing) status.text = "Allow the permissions in phone Settings first"
        else if (adapter()?.isEnabled != true) status.text = "Turn on Bluetooth first"
        else return true
        return false
    }

    private fun say(mine: Int, message: String) = runOnUiThread { if (mine == session) status.text = message }

    private fun track(c: Closeable) = synchronized(open) { open.add(c) }

    private fun stop() {
        session++
        synchronized(open) { open.forEach { runCatching { it.close() } }; open.clear() }
    }

    private fun speaker() {
        stop()
        val mine = session
        say(mine, "Waiting for the microphone phone...")
        thread {
            var out: AudioTrack? = null
            try {
                val server = adapter().listenUsingRfcommWithServiceRecord("BTKaraoke", id)
                track(server)
                val socket = server.accept()
                track(socket)
                server.close()
                say(mine, "Connected. This phone is the speaker.")
                val size = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                out = AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, size, AudioTrack.MODE_STREAM)
                out.play()
                val data = ByteArray(1024)
                while (mine == session) {
                    val n = socket.inputStream.read(data)
                    if (n < 0) break
                    out.write(data, 0, n)
                }
            } catch (e: Exception) {
                say(mine, "Disconnected. Tap SPEAKER to try again.")
            } finally { out?.release() }
        }
    }

    private fun pickSpeaker() {
        val devices = adapter().bondedDevices.toList()
        if (devices.isEmpty()) { status.text = "Pair the two phones in Bluetooth settings first"; return }
        AlertDialog.Builder(this).setTitle("Which is the speaker phone?")
            .setItems(devices.map { it.name ?: it.address }.toTypedArray()) { _, i -> microphone(devices[i]) }
            .show()
    }

    private fun microphone(device: BluetoothDevice) {
        stop()
        val mine = session
        say(mine, "Connecting...")
        thread {
            var rec: AudioRecord? = null
            try {
                val socket = device.createRfcommSocketToServiceRecord(id)
                track(socket)
                socket.connect()
                val size = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
                rec.startRecording()
                say(mine, "Connected. Sing into this phone!")
                val data = ByteArray(1024)
                while (mine == session) {
                    val n = rec.read(data, 0, data.size)
                    if (n < 0) break
                    socket.outputStream.write(data, 0, n)
                }
            } catch (e: Exception) {
                say(mine, "Connection failed. Start SPEAKER on the other phone first.")
            } finally { rec?.release() }
        }
    }

    override fun onDestroy() { stop(); super.onDestroy() }
}

package com.doroda.app

import android.app.Activity
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var link: EditText
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var results: LinearLayout
    private lateinit var clips: LinearLayout
    private lateinit var from: EditText
    private lateinit var to: EditText
    private lateinit var length: Spinner
    private lateinit var vertical: CheckBox
    private var url: String? = null          // analysed link
    private var local: Uri? = null           // uploaded file
    private var info: JSONObject? = null
    @Volatile private var busy = false
    @Volatile private var engineReady = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        buildUi()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        work("Preparing download engine…") {
            YoutubeDL.getInstance().init(applicationContext)
            FFmpeg.getInstance().init(applicationContext)
            engineReady = true
            // Sites change often, so keep yt-dlp current. Offline is fine.
            runCatching { YoutubeDL.getInstance().updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE) }
            say("Ready")
        }
        takeShare(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); takeShare(i) }

    private fun takeShare(i: Intent?) {
        val text = i?.getStringExtra(Intent.EXTRA_TEXT) ?: return
        Regex("https?://\\S+").find(text)?.let { link.setText(it.value) }
    }

    // ---------- UI ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(color: String) = GradientDrawable().apply { setColor(Color.parseColor(color)); cornerRadius = dp(14).toFloat() }

    private fun LinearLayout.label(t: String, size: Float = 14f) = TextView(context).also {
        it.text = t; it.textSize = size; it.setTextColor(Color.WHITE); it.setPadding(0, dp(8), 0, dp(4)); addView(it)
    }

    private fun LinearLayout.button(t: String, color: String = "#7C3AED", tap: () -> Unit) = Button(context).also {
        it.text = t; it.isAllCaps = false; it.setTextColor(Color.WHITE); it.background = box(color)
        it.setOnClickListener { tap() }
        addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun LinearLayout.field(h: String) = EditText(context).also {
        it.hint = h; it.setSingleLine(); it.setTextColor(Color.WHITE); it.setHintTextColor(Color.GRAY)
        it.background = box("#1E1533"); it.setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun buildUi() {
        val root = column().apply { setPadding(dp(18), dp(40), dp(18), dp(40)) }
        root.label("▶ DORODA", 28f).gravity = Gravity.CENTER
        root.label("Download · Clip · Create").gravity = Gravity.CENTER
        link = root.field("Paste video link here…")
        root.button("Paste from clipboard", "#3B2A63") {
            val c = getSystemService(ClipboardManager::class.java).primaryClip
            c?.getItemAt(0)?.coerceToText(this)?.let { link.setText(it) }
        }
        root.button("Analyze Link ⚡") { analyze() }
        root.button("📁 Upload video from phone", "#3B2A63") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), 1)
        }
        status = root.label("")
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).also { it.max = 100; root.addView(it) }
        root.button("Stop", "#7F1D1D") { YoutubeDL.getInstance().destroyProcessById("job") }
        results = column().also { root.addView(it) }

        root.label("✂ Clip finder", 20f)
        length = Spinner(this).also {
            it.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("15 seconds", "30 seconds", "45 seconds", "60 seconds"))
            it.setSelection(1); root.addView(it)
        }
        vertical = CheckBox(this).also { it.text = "Crop to 9:16 for Shorts"; it.setTextColor(Color.WHITE); it.isChecked = true; root.addView(it) }
        root.button("✨ Find best clips") { findClips() }
        clips = column().also { root.addView(it) }
        root.label("Manual trim (mm:ss or seconds)")
        from = root.field("Start, e.g. 1:20")
        to = root.field("End, e.g. 1:50")
        root.button("Export this part") {
            val a = seconds(from.text.toString()); val z = seconds(to.text.toString())
            if (a == null || z == null || z <= a) say("Enter a valid start and end time") else export(a, z)
        }
        root.label("Only download or re-upload videos you own or have permission to use.", 12f)
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F0A1E")); addView(root) })
    }

    // ---------- helpers ----------
    private fun say(t: String) = runOnUiThread { status.text = t }
    private fun time(s: Int) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    private fun seconds(t: String): Int? {
        var total = 0
        for (p in t.trim().split(":")) total = total * 60 + (p.toIntOrNull() ?: return null)
        return total
    }

    private fun work(msg: String, block: () -> Unit) {
        if (busy) { say("Please wait for the current task to finish"); return }
        busy = true
        say(msg); bar.progress = 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching { startForegroundService(Intent(this, WorkService::class.java)) }
        io.execute {
            try { block() } catch (e: Throwable) { say("Failed: ${e.message?.takeLast(300)}") }
            busy = false
            runOnUiThread {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                window.decorView.postDelayed({ if (!busy) stopService(Intent(this, WorkService::class.java)) }, 1500)
            }
        }
    }

    private fun run(r: YoutubeDLRequest) = YoutubeDL.getInstance().execute(r, "job") { p, eta, _ ->
        runOnUiThread { if (p >= 0) { bar.progress = p.toInt(); status.text = "Downloading ${p.toInt()}% · ${time(eta.toInt().coerceAtLeast(0))} left" } }
    }

    private fun tempDir() = File(getExternalFilesDir(null), "tmp").apply { deleteRecursively(); mkdirs() }

    /** Copies a finished file into Download/Doroda. */
    private fun save(f: File) {
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, f.name)
            put(MediaStore.Downloads.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension) ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Doroda")
        }
        val dest = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Cannot create the file")
        contentResolver.openOutputStream(dest)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
        f.delete()
    }

    // ---------- analyze and download ----------
    private fun analyze() {
        val u = link.text.toString().trim()
        if (!u.startsWith("http")) { say("Paste a full link first"); return }
        if (!engineReady) { say("Engine is not ready. Restart the app."); return }
        work("Finding video…") {
            val r = YoutubeDLRequest(u).addOption("-J").addOption("--no-playlist")
            val j = JSONObject(YoutubeDL.getInstance().execute(r).out)
            url = u; local = null; info = j
            runOnUiThread { showOptions(j) }
            say("Choose a quality")
        }
    }

    private fun showOptions(j: JSONObject) {
        results.removeAllViews(); clips.removeAllViews()
        val live = j.optBoolean("is_live")
        results.label(j.optString("title"), 18f)
        results.label(if (live) "🔴 Live: records from now. Press Stop to finish." else "Length ${time(j.optInt("duration"))}")
        val formats = j.optJSONArray("formats")
        var top = 0
        var wide = 0
        if (formats != null) for (i in 0 until formats.length()) {
            val f = formats.getJSONObject(i)
            val h = f.optInt("height"); val w = f.optInt("width")
            if (h > 0) { val short = if (w > 0) minOf(w, h) else h; top = maxOf(top, short); wide = maxOf(wide, w) }
        }
        // "res" means the shorter side, so vertical videos work too.
        for ((name, res) in listOf("4K" to 2160, "2K" to 1440, "1080p" to 1080, "720p" to 720, "480p" to 480, "360p" to 360))
            if (top == 0 || top >= res * 9 / 10 || wide >= res * 16 / 9 * 9 / 10) results.button("⬇ $name") { download(res, live) }
        results.button("🎵 Audio only (MP3)", "#3B2A63") { download(0, live, "mp3") }
        results.button("🎵 Audio only (M4A)", "#3B2A63") { download(0, live, "m4a") }
    }

    private fun download(res: Int, live: Boolean, audio: String? = null) {
        val u = url ?: return
        work("Starting…") {
            val dir = tempDir()
            val r = YoutubeDLRequest(u).addOption("--no-playlist")
                .addOption("-o", "${dir.path}/%(title).80B [%(id)s] ${audio ?: "${res}p"}.%(ext)s")
                .addOption("--concurrent-fragments", "8")
            if (audio != null) r.addOption("-x").addOption("--audio-format", audio).addOption("--audio-quality", "0")
            else r.addOption("-S", "res:$res,vcodec:h264,acodec:aac").addOption("--merge-output-format", "mp4")
            if (live) r.addOption("--hls-use-mpegts").addOption("--no-part")
            val failure = runCatching { run(r) }.exceptionOrNull()
            // A stopped live recording is still worth keeping.
            if (failure != null && !live) throw failure
            val files = dir.listFiles()?.filter { it.length() > 0 && it.extension != "ytdl" } ?: emptyList()
            if (files.isEmpty()) throw failure ?: IllegalStateException("Nothing was downloaded")
            files.forEach { save(it) }
            say("Saved to Download/Doroda ✅")
        }
    }

    // ---------- clips ----------
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req != 1 || res != RESULT_OK) return
        local = data?.data; url = null; info = null
        results.removeAllViews(); clips.removeAllViews()
        say("Video loaded. Find best clips or trim it below.")
    }

    private fun findClips() {
        val u = url; val f = local; val j = info
        if (u == null && f == null) { say("Analyze a link or upload a video first"); return }
        if (j?.optBoolean("is_live") == true) { say("Download the live stream first, then upload it here"); return }
        val len = (length.selectedItemPosition + 1) * 15
        work("Looking for the best moments…") {
            val heat = j?.optJSONArray("heatmap")
            val found = if (heat != null && heat.length() > 0) {
                Highlights.pick(Highlights.fromHeatmap(heat, j!!.getInt("duration")), len, "Most replayed by viewers")
            } else {
                var source = f
                if (source == null) {
                    val dir = tempDir()
                    run(YoutubeDLRequest(u!!).addOption("--no-playlist").addOption("-f", "ba[ext=m4a]/ba/b").addOption("-o", "${dir.path}/audio.%(ext)s"))
                    source = Uri.fromFile(dir.listFiles()!!.first())
                }
                say("Listening for loud, lively moments…")
                Highlights.pick(Highlights.loudness(this, source), len, "Loud / high-energy")
            }
            runOnUiThread {
                clips.removeAllViews()
                found.forEachIndexed { i, c ->
                    clips.label("${i + 1}. ${time(c.start)} – ${time(c.end)} · ${c.why} · ${c.score.toInt()}/100")
                    clips.button("Preview", "#3B2A63") { preview(c.start) }
                    clips.button("Export clip ${i + 1}") { export(c.start, c.end) }
                }
            }
            say("Found ${found.size} clips")
        }
    }

    private fun preview(start: Int) {
        val u = url
        val i = if (u != null) {
            val parsed = Uri.parse(u)
            val t = if (u.contains("youtu")) parsed.buildUpon().appendQueryParameter("t", "${start}s").build() else parsed
            Intent(Intent.ACTION_VIEW, t)
        } else {
            say("Seek to ${time(start)} in the player")
            Intent(Intent.ACTION_VIEW).setDataAndType(local, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(i) }
    }

    private fun export(a: Int, z: Int) {
        val u = url; val f = local
        if (u == null && f == null) { say("Analyze a link or upload a video first"); return }
        val crop = vertical.isChecked
        work("Exporting ${time(a)} – ${time(z)}…") {
            val dir = tempDir()
            val out = File(dir, "Doroda clip ${a}-${z} ${System.currentTimeMillis()}.mp4")
            var source = f
            var start = a
            var end = z
            if (u != null) {
                run(YoutubeDLRequest(u).addOption("--no-playlist")
                    .addOption("-S", "res:1080,vcodec:h264,acodec:aac").addOption("--merge-output-format", "mp4")
                    .addOption("--download-sections", "*$a-$z").addOption("--force-keyframes-at-cuts")
                    .addOption("-o", "${dir.path}/part.%(ext)s"))
                val part = dir.listFiles()!!.first { it.name.startsWith("part.") }
                if (!crop) { part.renameTo(out); save(out); say("Clip saved to Download/Doroda ✅"); return@work }
                source = Uri.fromFile(part); start = 0; end = z - a
            }
            transform(source!!, start, end, crop, out)
            save(out)
            say("Clip saved to Download/Doroda ✅")
        }
    }

    /** Trims, and optionally centre-crops to 1080x1920. Blocks the worker thread. */
    private fun transform(source: Uri, a: Int, z: Int, crop: Boolean, out: File) {
        val done = java.util.concurrent.CountDownLatch(1)
        var error: Exception? = null
        runOnUiThread {
            try {
                val item = MediaItem.Builder().setUri(source).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(a * 1000L).setEndPositionMs(z * 1000L).build()
                ).build()
                val edited = EditedMediaItem.Builder(item)
                if (crop) edited.setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(1080, 1920, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))))
                Transformer.Builder(this).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(c: Composition, r: ExportResult) { done.countDown() }
                        override fun onError(c: Composition, r: ExportResult, e: ExportException) { error = e; done.countDown() }
                    }).build().start(edited.build(), out.path)
            } catch (e: Exception) { error = e; done.countDown() }
        }
        done.await()
        error?.let { throw it }
    }
}

package com.gazeline.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.GridLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.ContentInfoCompat
import androidx.core.view.OnReceiveContentListener
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import com.gazeline.app.R
import com.gazeline.app.data.GazeData
import com.gazeline.app.export.VideoExporter
import com.gazeline.app.pipeline.PersonColors
import com.gazeline.app.pipeline.ProcessingJob
import com.gazeline.app.pipeline.RecentStore
import com.gazeline.app.render.GazeOverlayView
import com.gazeline.app.render.GazeRenderer
import com.gazeline.app.render.PersonStyle
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** State that survives configuration changes (the activity handles them itself). */
class MainVm : androidx.lifecycle.ViewModel() {
    var job: ProcessingJob? = null
    var exporter: VideoExporter? = null
    var data: GazeData? = null
    var videoFile: File? = null
    var jsonFile: File? = null
    var displayName: String = ""
    var cachedResult = false
    var importing = false
    val styles = HashMap<Int, PersonStyle>()
    var toggles = GazeRenderer.Toggles()
    var exporting = false
    var exportProgress = 0f

    override fun onCleared() {
        job?.cancelJoin()
        exporter?.cancel()
        super.onCleared()
    }
}

class MainActivity : AppCompatActivity() {
    private val vm: MainVm by viewModels()
    private val main = Handler(Looper.getMainLooper())

    // views
    private lateinit var screenHome: View
    private lateinit var screenProcessing: View
    private lateinit var screenPlayer: View
    private lateinit var recentList: android.widget.LinearLayout
    private lateinit var recentHeader: View
    private lateinit var processingTitle: android.widget.TextView
    private lateinit var processingName: android.widget.TextView
    private lateinit var processingProgress: com.google.android.material.progressindicator.LinearProgressIndicator
    private lateinit var processingDetail: android.widget.TextView
    private lateinit var processingEta: android.widget.TextView
    private lateinit var videoContainer: android.widget.FrameLayout
    private lateinit var videoView: TextureView
    private lateinit var overlay: GazeOverlayView
    private lateinit var chipEyes: Chip
    private lateinit var chipLines: Chip
    private lateinit var chipBoxes: Chip
    private lateinit var peopleScroll: View
    private lateinit var peopleGroup: com.google.android.material.chip.ChipGroup
    private lateinit var btnPlay: android.widget.ImageButton
    private lateinit var timeText: android.widget.TextView
    private lateinit var seekBar: SeekBar
    private lateinit var labelEstimated: android.widget.TextView

    private var player: MediaPlayer? = null
    private var playerReady = false
    private var videoW = 0
    private var videoH = 0
    private var seekDragging = false
    private var exportDialog: AlertDialog? = null
    private var exportProgressView: com.google.android.material.progressindicator.LinearProgressIndicator? = null
    private var exportPercentView: android.widget.TextView? = null

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importUri(uri) }
    private val requestStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) startExport() else toast(R.string.storage_permission) }

    private val ticker = object : Runnable {
        override fun run() {
            updateTransport()
            if (isPlaying()) main.postDelayed(this, 33L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        renderRecents()
        setupToggles()
        setupPlayerControls()
        setupDropTarget()

        chipEyes.isChecked = vm.toggles.eyes
        chipLines.isChecked = vm.toggles.lines
        chipBoxes.isChecked = vm.toggles.boxes

        when {
            vm.data != null -> showPlayer(vm.data!!, vm.videoFile!!)
            vm.importing || vm.job != null -> showProcessing(if (vm.importing) getString(R.string.importing) else getString(R.string.processing), vm.displayName)
            else -> showHome()
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun bindViews() {
        screenHome = findViewById(R.id.screen_home)
        screenProcessing = findViewById(R.id.screen_processing)
        screenPlayer = findViewById(R.id.screen_player)
        recentList = findViewById(R.id.recent_list)
        recentHeader = findViewById(R.id.recent_header)
        processingTitle = findViewById(R.id.processing_title)
        processingName = findViewById(R.id.processing_name)
        processingProgress = findViewById(R.id.processing_progress)
        processingDetail = findViewById(R.id.processing_detail)
        processingEta = findViewById(R.id.processing_eta)
        videoContainer = findViewById(R.id.video_container)
        videoView = findViewById(R.id.video_view)
        overlay = findViewById(R.id.overlay_view)
        chipEyes = findViewById(R.id.chip_eyes)
        chipLines = findViewById(R.id.chip_lines)
        chipBoxes = findViewById(R.id.chip_boxes)
        peopleScroll = findViewById(R.id.people_scroll)
        peopleGroup = findViewById(R.id.people_group)
        btnPlay = findViewById(R.id.btn_play)
        timeText = findViewById(R.id.time_text)
        seekBar = findViewById(R.id.seek_bar)
        labelEstimated = findViewById(R.id.label_estimated)

        findViewById<View>(R.id.btn_add).setOnClickListener { pickVideo.launch(arrayOf("video/*")) }
        findViewById<View>(R.id.btn_cancel_process).setOnClickListener { cancelProcessing() }
        findViewById<View>(R.id.btn_export).setOnClickListener { onExportClicked() }
        findViewById<View>(R.id.btn_new_video).setOnClickListener { goHome() }
        findViewById<View>(R.id.btn_more).setOnClickListener { showMoreMenu(it) }
        videoContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutVideo() }
    }

    // ---------------------------------------------------------------- screens

    private fun showHome() {
        stopPlayback()
        screenHome.visibility = View.VISIBLE
        screenProcessing.visibility = View.GONE
        screenPlayer.visibility = View.GONE
        renderRecents()
    }

    private fun showProcessing(title: String, name: String) {
        stopPlayback()
        screenHome.visibility = View.GONE
        screenProcessing.visibility = View.VISIBLE
        screenPlayer.visibility = View.GONE
        processingTitle.text = title
        processingName.text = name
        if (vm.importing) {
            processingProgress.isIndeterminate = true
            processingDetail.text = ""
            processingEta.text = ""
        }
    }

    private fun showPlayer(data: GazeData, file: File) {
        screenHome.visibility = View.GONE
        screenProcessing.visibility = View.GONE
        screenPlayer.visibility = View.VISIBLE
        vm.data = data
        vm.videoFile = file
        overlay.data = data
        overlay.toggles = vm.toggles
        overlay.styles = vm.styles
        overlay.timeProvider = { player?.takeIf { playerReady }?.currentPosition?.div(1000.0) ?: 0.0 }
        videoW = data.video.width
        videoH = data.video.height
        buildPeopleChips(data)
        layoutVideo()
        openPlayer()
        if (vm.cachedResult) { toast(R.string.cached_notice); vm.cachedResult = false }
    }

    private fun goHome() {
        vm.job?.cancelJoin(); vm.job = null
        vm.exporter?.cancel(); vm.exporter = null
        vm.data = null; vm.videoFile = null; vm.jsonFile = null; vm.displayName = ""; vm.styles.clear()
        dismissExportDialog()
        showHome()
    }

    // ---------------------------------------------------------------- import + processing

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { importUri(it); return }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.firstOrNull()?.let { importUri(it); return }
            }
            Intent.ACTION_VIEW -> intent.data?.let { if (it.scheme == "content" || it.scheme == "file") { importUri(it); return } }
        }
    }

    private fun setupDropTarget() {
        ViewCompat.setOnReceiveContentListener(screenHome, arrayOf("video/*"), object : OnReceiveContentListener {
            override fun onReceiveContent(view: View, payload: ContentInfoCompat): ContentInfoCompat? {
                val clip = payload.clip ?: return null
                val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it)?.uri }
                uris.firstOrNull()?.let { importUri(it) }
                return null
            }
        })
    }

    private fun importUri(uri: Uri) {
        if (vm.job != null || vm.importing) { toast("Already busy — cancel first"); return }
        vm.importing = true
        val name = displayNameOf(uri)
        vm.displayName = name
        showProcessing(getString(R.string.importing), name)
        Thread {
            try {
                val videosDir = File(filesDir, "videos").apply { mkdirs() }
                val tmp = File(videosDir, "import_${System.nanoTime()}.tmp")
                val md = MessageDigest.getInstance("SHA-256")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(1 shl 20)
                        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n) }
                    }
                } ?: throw java.io.IOException("Cannot open the selected video.")
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                val dest = File(videosDir, "$sha${name.substringAfterLast('.', ".mp4")}")
                if (!dest.exists()) tmp.renameTo(dest) else tmp.delete()
                val finalName = if (RecentStore.list(this).any { it.sha == sha }) RecentStore.list(this).first { it.sha == sha }.name else name
                main.post { vm.importing = false; startProcessing(dest, finalName) }
            } catch (t: Throwable) {
                main.post { vm.importing = false; showError(t) }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun startProcessing(file: File, name: String) {
        vm.videoFile = File(file.path)
        vm.displayName = name
        vm.jsonFile = null
        showProcessing(getString(R.string.processing), name)
        processingProgress.isIndeterminate = false
        processingProgress.progress = 0
        processingDetail.text = ""
        processingEta.text = ""
        val job = ProcessingJob(applicationContext, file, name)
        vm.job = job
        job.start(object : ProcessingJob.Listener {
            override fun onProgress(done: Int, total: Int, etaMs: Long) {
                if (vm.job !== job) return
                val pct = if (total > 0) (done * 100.0 / total).toInt().coerceIn(0, 99) else 0
                processingProgress.progress = pct
                processingDetail.text = getString(R.string.frames_progress, pct, done.toLong(), total.toLong())
                processingEta.text = getString(R.string.time_left, formatTime(etaMs / 1000.0))
            }

            override fun onDone(data: GazeData, jsonFile: File, cached: Boolean) {
                if (vm.job !== job) return
                vm.job = null
                vm.jsonFile = jsonFile
                vm.cachedResult = cached
                loadUiState(data.video.sha256)
                showPlayer(data, file)
            }

            override fun onError(t: Throwable) {
                if (vm.job !== job) return
                vm.job = null
                showError(t)
            }

            override fun onCancelled() {
                if (vm.job !== job) return
                vm.job = null
                showHome()
            }
        })
    }

    private fun cancelProcessing() {
        vm.job?.cancel()
        vm.job = null
        vm.importing = false
        showHome()
    }

    // ---------------------------------------------------------------- recents

    private fun renderRecents() {
        val entries = RecentStore.list(this).filter { it.video.exists() }
        recentHeader.visibility = if (entries.isEmpty()) View.INVISIBLE else View.VISIBLE
        recentList.removeAllViews()
        if (entries.isEmpty()) {
            val tv = android.widget.TextView(this).apply { text = getString(R.string.recent_empty); setTextColor(0xFF64748B.toInt()) }
            recentList.addView(tv)
            return
        }
        val inflater = LayoutInflater.from(this)
        for (e in entries.take(8)) {
            val row = inflater.inflate(R.layout.item_recent, recentList, false)
            row.findViewById<android.widget.TextView>(R.id.recent_name).text = e.name
            row.findViewById<android.widget.TextView>(R.id.recent_meta).text = formatTime(e.duration) + (if (e.gazeJson.exists()) " · processed" else "")
            row.setOnClickListener {
                val json = e.gazeJson
                if (json.exists()) {
                    runCatching { GazeData.fromJson(json.readText()) }
                        .onSuccess { d -> vm.displayName = e.name; loadUiState(e.sha); showPlayer(d, e.video) }
                        .onFailure { t -> showError(t) }
                } else startProcessing(e.video, e.name)
            }
            row.setOnLongClickListener { confirmDelete(e); true }
            recentList.addView(row)
        }
    }

    private fun confirmDelete(e: RecentStore.Entry) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.delete_recent) + ": ${e.name}?")
            .setPositiveButton(R.string.delete_recent) { _, _ ->
                e.video.delete(); e.gazeJson.delete(); RecentStore.remove(this, e.sha)
                if (vm.videoFile?.absolutePath == e.video.absolutePath) goHome() else renderRecents()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    // ---------------------------------------------------------------- toggles + people

    private fun setupToggles() {
        chipEyes.setOnCheckedChangeListener { _, v -> vm.toggles = vm.toggles.copy(eyes = v); applyToggles() }
        chipLines.setOnCheckedChangeListener { _, v -> vm.toggles = vm.toggles.copy(lines = v); applyToggles() }
        chipBoxes.setOnCheckedChangeListener { _, v -> vm.toggles = vm.toggles.copy(boxes = v); applyToggles() }
    }

    private fun applyToggles() {
        overlay.toggles = vm.toggles
        overlay.refresh()
        saveUiState()
    }

    private val inflater by lazy { LayoutInflater.from(this) }

    private fun buildPeopleChips(data: GazeData) {
        peopleGroup.removeAllViews()
        peopleScroll.visibility = if (data.people.isEmpty()) View.GONE else View.VISIBLE
        for (p in data.people) {
            val chip = inflater.inflate(R.layout.item_person_chip, peopleGroup, false) as Chip
            chip.apply {
                text = getString(R.string.person, p.id)
                isCheckable = true
                isChecked = vm.styles[p.id]?.visible ?: true
                val color = vm.styles[p.id]?.colorOr(p.id) ?: PersonColors.colorFor(p.id)
                chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setSize(16, 16) }
                isChipIconVisible = true
            }
            chip.setOnCheckedChangeListener { _, v -> vm.styles[p.id] = (vm.styles[p.id] ?: PersonStyle()).copy(visible = v); applyToggles() }
            chip.setOnLongClickListener { showColorPicker(p.id); true }
            peopleGroup.addView(chip)
        }
    }

    private fun showColorPicker(id: Int) {
        val grid = GridLayout(this).apply { columnCount = 5; useDefaultMargins = true }
        val dialog = arrayOfNulls<AlertDialog>(1)
        for (c in PersonColors.PALETTE.map { it.toInt() } + listOf(0xFFF8FAFC.toInt(), 0xFFFDE047.toInt())) {
            val b = android.widget.Button(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
                val dp = (resources.displayMetrics.density).toInt()
                layoutParams = GridLayout.LayoutParams().apply { width = 40 * dp; height = 40 * dp; setMargins(6 * dp, 6 * dp, 6 * dp, 6 * dp) }
                contentDescription = String.format("#%06X", c and 0xFFFFFF)
                setOnClickListener { vm.styles[id] = (vm.styles[id] ?: PersonStyle()).copy(color = c); applyToggles(); buildPeopleChips(vm.data!!); dialog[0]?.dismiss() }
            }
            grid.addView(b)
        }
        dialog[0] = MaterialAlertDialogBuilder(this).setTitle(R.string.choose_color).setView(grid).setNegativeButton(R.string.close, null).show()
    }

    private fun uiPrefs() = getSharedPreferences("gaze_ui", MODE_PRIVATE)

    private fun saveUiState() {
        val sha = vm.data?.video?.sha256 ?: return
        val o = org.json.JSONObject()
        o.put("eyes", vm.toggles.eyes); o.put("lines", vm.toggles.lines); o.put("boxes", vm.toggles.boxes)
        val people = org.json.JSONArray()
        for ((id, s) in vm.styles) people.put(org.json.JSONObject().put("id", id).put("visible", s.visible).put("color", s.color))
        o.put("people", people)
        uiPrefs().edit().putString(sha, o.toString()).apply()
    }

    private fun loadUiState(sha: String) {
        vm.styles.clear()
        val o = uiPrefs().getString(sha, null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return
        vm.toggles = GazeRenderer.Toggles(o.optBoolean("eyes", true), o.optBoolean("lines", true), o.optBoolean("boxes", false))
        chipEyes.isChecked = vm.toggles.eyes; chipLines.isChecked = vm.toggles.lines; chipBoxes.isChecked = vm.toggles.boxes
        val arr = o.optJSONArray("people") ?: return
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            vm.styles[p.optInt("id")] = PersonStyle(p.optBoolean("visible", true), p.optInt("color", 0))
        }
    }

    // ---------------------------------------------------------------- player

    private fun setupPlayerControls() {
        videoView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) { openPlayer() }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) { layoutVideo() }
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean { stopPlayback(); return true }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
        btnPlay.setOnClickListener { if (isPlaying()) pause() else play() }
        findViewById<View>(R.id.btn_prev_frame).setOnClickListener { stepFrame(-1) }
        findViewById<View>(R.id.btn_next_frame).setOnClickListener { stepFrame(1) }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) timeText.text = "${formatTime(progress / 1000.0 * duration())} / ${formatTime(duration())}"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { seekDragging = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                seekDragging = false
                val p = player ?: return
                if (playerReady) p.seekTo((sb!!.progress / 1000.0 * duration() * 1000).toInt())
                overlay.refresh()
            }
        })
    }

    private fun openPlayer() {
        val file = vm.videoFile ?: return
        if (player != null || videoView.surfaceTexture == null || vm.data == null) { layoutVideo(); return }
        val st = videoView.surfaceTexture ?: return
        playerReady = false
        player = MediaPlayer().apply {
            setSurface(Surface(st))
            setDataSource(file.absolutePath)
            setOnPreparedListener { mp ->
                playerReady = true
                videoW = mp.videoWidth; videoH = mp.videoHeight
                layoutVideo()
                updateTransport()
            }
            setOnCompletionListener { pause(); updateTransport() }
            setOnErrorListener { _, _, _ -> toast("Could not play this video"); true }
            prepareAsync()
        }
    }

    private fun stopPlayback() {
        main.removeCallbacks(ticker)
        player?.let { runCatching { it.stop() } }
        player?.release()
        player = null
        playerReady = false
        overlay.setAnimating(false)
    }

    private fun isPlaying() = player?.isPlaying == true

    private fun play() {
        val p = player ?: return
        if (!playerReady) return
        if (p.currentPosition >= duration() - 30) p.seekTo(0)
        p.start()
        overlay.setAnimating(true)
        main.post(ticker)
        updatePlayIcon()
    }

    private fun pause() {
        main.removeCallbacks(ticker)
        if (isPlaying()) player?.pause()
        overlay.setAnimating(false)
        overlay.refresh()
        updatePlayIcon()
    }

    private fun stepFrame(dir: Int) {
        val p = player ?: return
        if (!playerReady) return
        pause()
        val fps = (vm.data?.video?.fps ?: 30f).coerceAtLeast(1f)
        val frameMs = 1000.0 / fps
        val target = (p.currentPosition + dir * frameMs).coerceIn(0.0, duration().toDouble()).roundToInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) p.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) else p.seekTo(target)
        main.postDelayed({ overlay.refresh(); updateTransport() }, 60L)
    }

    private fun duration(): Int = player?.takeIf { playerReady }?.duration?.coerceAtLeast(0) ?: ((vm.data?.video?.duration ?: 0.0) * 1000).toInt()

    private fun updateTransport() {
        val p = player ?: return
        if (!playerReady) return
        val pos = p.currentPosition.coerceIn(0, duration())
        timeText.text = "${formatTime(pos / 1000.0)} / ${formatTime(duration() / 1000.0)}"
        if (!seekDragging) seekBar.progress = if (duration() == 0) 0 else (pos * 1000.0 / duration()).toInt()
        overlay.refresh()
    }

    private fun updatePlayIcon() {
        btnPlay.setImageResource(if (isPlaying()) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun layoutVideo() {
        if (!::videoContainer.isInitialized) return
        val cw = videoContainer.width
        val ch = videoContainer.height
        if (cw == 0 || ch == 0 || videoW == 0 || videoH == 0) return
        val scale = min(cw.toFloat() / videoW, ch.toFloat() / videoH)
        val vw = max(1, (videoW * scale).toInt())
        val vh = max(1, (videoH * scale).toInt())
        videoView.layoutParams = android.widget.FrameLayout.LayoutParams(vw, vh, Gravity.CENTER)
        overlay.layoutParams = android.widget.FrameLayout.LayoutParams(vw, vh, Gravity.CENTER)
        overlay.refresh()
    }

    // ---------------------------------------------------------------- export

    private fun onExportClicked() {
        val data = vm.data ?: return
        if (vm.exporting) return
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE); return
        }
        startExport()
    }

    private fun startExport() {
        val data = vm.data ?: return
        val file = vm.videoFile ?: return
        pause()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_export, null)
        exportProgressView = view.findViewById(R.id.export_progress)
        exportPercentView = view.findViewById(R.id.export_percent)
        vm.exporting = true
        vm.exportProgress = 0f
        exportDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.export)
            .setView(view)
            .setNegativeButton(R.string.cancel) { _, _ -> vm.exporter?.cancel(); vm.exporting = false }
            .setCancelable(false)
            .show()
        val exporter = VideoExporter(applicationContext, file, data, vm.toggles, vm.styles)
        vm.exporter = exporter
        exporter.start(object : VideoExporter.Listener {
            override fun onProgress(fraction: Float) {
                if (vm.exporter !== exporter) return
                vm.exportProgress = fraction
                val pct = (fraction * 100).toInt()
                exportProgressView?.progress = pct
                exportPercentView?.text = "$pct%"
            }

            override fun onDone(uri: Uri) {
                if (vm.exporter !== exporter) return
                vm.exporter = null; vm.exporting = false
                dismissExportDialog()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.export_done)
                    .setMessage(R.string.export_hint)
                    .setPositiveButton(R.string.open) { _, _ -> openExport(uri) }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }

            override fun onError(t: Throwable) {
                if (vm.exporter !== exporter) return
                vm.exporter = null; vm.exporting = false
                dismissExportDialog()
                showError(t)
            }

            override fun onCancelled() {
                if (vm.exporter !== exporter) return
                vm.exporter = null; vm.exporting = false
                dismissExportDialog()
            }
        })
    }

    private fun openExport(uri: Uri) {
        val openable = if (uri.scheme == "file") FileProvider.getUriForFile(this, "$packageName.files", File(uri.path!!)) else uri
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(openable, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        } catch (e: ActivityNotFoundException) { toast("No video player found") }
    }

    private fun dismissExportDialog() {
        exportDialog?.dismiss(); exportDialog = null
        exportProgressView = null; exportPercentView = null
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.reprocess)
        popup.menu.add(0, 2, 1, R.string.delete_recent)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { vm.jsonFile?.delete(); val f = vm.videoFile; val n = vm.displayName; if (f != null) startProcessing(f, n) }
                2 -> {
                    val sha = vm.data?.video?.sha256
                    vm.videoFile?.delete(); vm.jsonFile?.delete()
                    if (sha != null) RecentStore.remove(this, sha)
                    goHome()
                }
            }
            true
        }
        popup.show()
    }

    // ---------------------------------------------------------------- helpers

    private fun displayNameOf(uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: "video.mp4"
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        }
        return "video.mp4"
    }

    private fun formatTime(sec: Number): String {
        val s = sec.toDouble().toInt().coerceAtLeast(0)
        return getString(R.string.duration_short, s / 60, s % 60)
    }

    private fun showError(t: Throwable) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.error_title)
            .setMessage(t.message ?: t.javaClass.simpleName)
            .setPositiveButton(R.string.close) { _, _ -> if (vm.data == null) showHome() }
            .setCancelable(false)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    private fun toast(res: Int) = toast(getString(res))

    override fun onPause() {
        if (isPlaying()) pause()
        super.onPause()
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}

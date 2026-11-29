package com.example.smoothzoom

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Chronometer
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

data class LensInfo(
    val cameraId: String,
    val minFocal: Float,
    val maxDigitalZoom: Float,
    val nativeZoom: Float
)

class MainActivity : Activity() {

    private lateinit var previewView: TextureView
    private lateinit var zoomSlider: ZoomSliderView
    private lateinit var zoomLabel: TextView
    private lateinit var qualityLabel: TextView
    private lateinit var lensBar: LinearLayout
    private lateinit var recordButton: ImageButton
    private lateinit var switchButton: ImageButton
    private lateinit var timerView: Chronometer

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var recorderSurface: Surface? = null

    private var backgroundThread: HandlerThread? = null
    private lateinit var backgroundHandler: Handler

    private var lensFacing: Int = CameraCharacteristics.LENS_FACING_BACK
    private var activeLensList: List<LensInfo> = emptyList()
    private var activeLens: LensInfo? = null
    private var switching = false
    private var eqMin = 1f
    private var eqMax = 1f
    private var eqTarget = 1f
    private var previewSize: Size = Size(1920, 1080)
    private var videoSize: Size = Size(VIDEO_WIDTH, VIDEO_HEIGHT)
    private var videoFps: Int = 30
    private var sensorOrientation: Int = 90
    private var activeArray: Rect = Rect()
    private var afModes: IntArray = IntArray(0)
    private var stabModes: IntArray = IntArray(0)
    private var lastEncoderHevc: Boolean = false
    private lateinit var zoomRamp: ZoomRamp

    private var mediaRecorder: MediaRecorder? = null
    private var isRecording = false
    private var videoUri: Uri? = null

    private lateinit var scaleDetector: ScaleGestureDetector
    private var dragStartY = 0f
    private var dragStartP = 0f

    companion object {
        private const val REQUEST_PERMISSIONS = 100
        private const val VIDEO_WIDTH = 1920
        private const val VIDEO_HEIGHT = 1080
        private val REQUIRED_PERMISSIONS = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.preview)
        zoomSlider = findViewById(R.id.zoomSlider)
        zoomLabel = findViewById(R.id.zoomLabel)
        qualityLabel = findViewById(R.id.qualityLabel)
        lensBar = findViewById(R.id.lensBar)
        recordButton = findViewById(R.id.recordButton)
        switchButton = findViewById(R.id.switchButton)
        timerView = findViewById(R.id.timer)

        zoomRamp = ZoomRamp(1f, 1f)
        updateZoomLabel()

        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setEqTarget(eqTarget * detector.scaleFactor)
                return true
            }
        })

        previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = event.y
                    dragStartP = progressOfEq(eqTarget)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress && previewView.height > 0 && eqMax > eqMin) {
                        val p = (dragStartP + (dragStartY - event.y) / (previewView.height * 0.5f))
                            .coerceIn(0f, 1f)
                        setEqFromProgress(p)
                    }
                }
            }
            true
        }

        zoomSlider.onProgressChange = { p -> setEqFromProgress(p) }

        recordButton.setOnClickListener {
            if (isRecording) stopRecording() else startRecording()
        }
        switchButton.setOnClickListener { switchFacing() }

        previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(width, height)
                if (hasPermissions()) openCamera(null)
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(width, height)
            }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                closeCamera()
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        ensurePermissions()
    }

    override fun onResume() {
        super.onResume()
        startBackgroundThread()
        if (previewView.isAvailable) {
            configureTransform(previewView.width, previewView.height)
            if (hasPermissions()) openCamera(null)
        }
    }

    override fun onPause() {
        if (isRecording) stopRecording()
        closeCamera()
        stopBackgroundThread()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) {
            if (hasPermissions()) {
                if (previewView.isAvailable) openCamera(null)
            } else {
                Toast.makeText(this, R.string.permissions_denied, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun hasPermissions(): Boolean =
        REQUIRED_PERMISSIONS.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun ensurePermissions() {
        val missing = REQUIRED_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
    }

    private fun startBackgroundThread() {
        val thread = HandlerThread("CameraBackground").also { it.start() }
        backgroundThread = thread
        backgroundHandler = Handler(thread.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        backgroundThread = null
    }

    private fun buildLenses(manager: CameraManager, facing: Int): List<LensInfo> {
        val raw = manager.cameraIdList.mapNotNull { id ->
            val c = manager.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) != facing) return@mapNotNull null
            val focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?: return@mapNotNull null
            val minF = focals.minOrNull() ?: return@mapNotNull null
            val maxZ = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            LensInfo(id, minF, maxZ, 1f)
        }.sortedBy { it.minFocal }
        val base = raw.firstOrNull()?.minFocal ?: 0f
        return raw.map { it.copy(nativeZoom = if (base > 0f) it.minFocal / base else 1f) }
    }

    private fun lensForEq(eq: Float): LensInfo {
        var chosen = activeLensList.first()
        for (l in activeLensList) {
            if (eq >= l.nativeZoom - 0.001f) chosen = l else break
        }
        return chosen
    }

    private fun digitalFor(lens: LensInfo, eq: Float): Float =
        (eq / lens.nativeZoom).coerceIn(1f, lens.maxDigitalZoom)

    private fun formatLensLabel(nativeZoom: Float): String =
        if (nativeZoom >= 1f && nativeZoom == floor(nativeZoom)) "${nativeZoom.toInt()}×"
        else String.format(Locale.US, "%.1f×", nativeZoom)

    @SuppressLint("MissingPermission")
    private fun openCamera(preferredId: String?) {
        if (cameraDevice != null) return
        if (!hasPermissions()) {
            ensurePermissions()
            return
        }
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        activeLensList = buildLenses(manager, lensFacing)
        if (activeLensList.isEmpty()) return
        val lens = preferredId?.let { id -> activeLensList.find { it.cameraId == id } }
            ?: activeLensList.maxByOrNull { l ->
                val pixels = manager.getCameraCharacteristics(l.cameraId)
                    .get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                pixels?.let { it.width.toLong() * it.height } ?: 0L
            } ?: activeLensList.first()
        activeLens = lens
        eqMin = activeLensList.first().nativeZoom
        eqMax = activeLensList.maxOf { it.nativeZoom * it.maxDigitalZoom }
            .coerceAtLeast(eqMin * 2f)
        eqTarget = if (preferredId == null) lens.nativeZoom else eqTarget.coerceIn(eqMin, eqMax)

        val chars = manager.getCameraCharacteristics(lens.cameraId)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect()
        afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)

        zoomRamp = ZoomRamp(1f, lens.maxDigitalZoom)
        zoomRamp.jumpTo(digitalFor(lens, eqTarget))
        updateZoomLabel()
        updateLensBar()

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        videoSize = chooseVideoSize(map)
        videoFps = chooseVideoFps(map, videoSize)
        val textureSizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        previewSize = choosePreviewSize(textureSizes, videoSize.width.toFloat() / videoSize.height)
        updateQualityLabel(supportsHevc())
        manager.openCamera(lens.cameraId, cameraCallback, backgroundHandler)
    }

    private fun chooseVideoSize(map: StreamConfigurationMap): Size {
        val sizes = map.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(VIDEO_WIDTH, VIDEO_HEIGHT)
        return sizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: Size(VIDEO_WIDTH, VIDEO_HEIGHT)
    }

    private fun chooseVideoFps(map: StreamConfigurationMap, size: Size): Int {
        return try {
            val minFrameNs = map.getOutputMinFrameDuration(MediaRecorder::class.java, size)
            if (minFrameNs <= 0) return 30
            when (val fps = (1_000_000_000L / minFrameNs).toInt()) {
                in 60..Int.MAX_VALUE -> 60
                in 30..59 -> 30
                else -> fps.coerceAtLeast(24)
            }
        } catch (e: Exception) {
            30
        }
    }

    private fun choosePreviewSize(sizes: List<Size>, videoAspect: Float): Size {
        if (sizes.isEmpty()) return Size(VIDEO_WIDTH, VIDEO_HEIGHT)
        val aspect = videoAspect.coerceAtLeast(0.01f)
        val matching = sizes.filter { abs(it.width.toFloat() / it.height - aspect) < 0.02f }
        val candidates = matching.ifEmpty { sizes }
        return candidates.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: sizes.first()
    }

    private fun supportsHevc(): Boolean {
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun videoBitrate(hevc: Boolean): Int {
        val bpp = if (hevc) 0.12 else 0.25
        val raw = videoSize.width.toLong() * videoSize.height * videoFps * bpp
        return raw.toInt().coerceIn(5_000_000, 200_000_000)
    }

    private fun updateQualityLabel(hevc: Boolean) {
        val codec = if (hevc) "HEVC" else "H.264"
        runOnUiThread {
            qualityLabel.text = "${videoSize.width}×${videoSize.height} @ ${videoFps}fps · $codec"
        }
    }

    private val cameraCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            cameraDevice = camera
            switching = false
            startPreview()
            onZoomTargetChanged()
        }
        override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            cameraDevice = null
        }
        override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            cameraDevice = null
            switching = false
            Toast.makeText(this@MainActivity, "Errore fotocamera ($error)", Toast.LENGTH_LONG).show()
        }
    }

    private fun startPreview() {
        val texture = previewView.surfaceTexture ?: return
        if (previewSize.width <= 0 || previewSize.height <= 0) return
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        previewSurface = Surface(texture)
        val camera = cameraDevice ?: return
        val targets = mutableListOf<Surface>(previewSurface!!)
        if (isRecording) recorderSurface?.let { targets.add(it) }
        camera.createCaptureSession(targets, sessionCallback, backgroundHandler)
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(session: CameraCaptureSession) {
            if (cameraDevice == null) {
                session.close()
                return
            }
            captureSession = session
            updateRepeating()
        }
        override fun onConfigureFailed(session: CameraCaptureSession) {
            Toast.makeText(this@MainActivity, R.string.session_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun updateRepeating() {
        val session = captureSession ?: return
        val camera = cameraDevice ?: return
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            previewSurface?.let { builder.addTarget(it) }
            if (isRecording) recorderSurface?.let { builder.addTarget(it) }
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabModes) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
            }
            zoomRamp.applyTo(builder, activeArray)
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (e: Exception) {
            // la sessione puo' chiudersi mentre aggiorniamo lo zoom
        }
    }

    private fun progressOfEq(eq: Float): Float =
        if (eqMax <= eqMin) 0f else ln(eq.coerceAtLeast(eqMin) / eqMin) / ln(eqMax / eqMin)

    private fun setEqFromProgress(p: Float) {
        val eq = eqMin * pow(eqMax / eqMin, p.coerceIn(0f, 1f))
        setEqTarget(eq)
    }

    private fun setEqTarget(z: Float) {
        eqTarget = z.coerceIn(eqMin, eqMax)
        onZoomTargetChanged()
    }

    private fun onZoomTargetChanged() {
        updateZoomLabel()
        if (!::backgroundHandler.isInitialized) return
        backgroundHandler.removeCallbacks(zoomRunnable)
        backgroundHandler.post(zoomRunnable)
    }

    private val zoomRunnable = object : Runnable {
        override fun run() {
            val lens = lensForEq(eqTarget)
            if (lens.cameraId != activeLens?.cameraId) {
                if (!switching) switchLens(lens)
                return
            }
            zoomRamp.setTarget(digitalFor(lens, eqTarget))
            if (zoomRamp.advance()) {
                updateRepeating()
                backgroundHandler.post(this)
            } else {
                updateRepeating()
            }
        }
    }

    private fun updateZoomLabel() {
        runOnUiThread {
            zoomLabel.text = String.format(Locale.US, "%.1f×", eqTarget)
            zoomSlider.setProgress(progressOfEq(eqTarget))
            highlightLensBar()
        }
    }

    private fun updateLensBar() {
        runOnUiThread {
            lensBar.removeAllViews()
            if (lensFacing != CameraCharacteristics.LENS_FACING_BACK || activeLensList.size < 2) {
                lensBar.visibility = View.GONE
                return@runOnUiThread
            }
            lensBar.visibility = View.VISIBLE
            for (lens in activeLensList) {
                val chip = TextView(this).apply {
                    text = formatLensLabel(lens.nativeZoom)
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setPadding(30, 16, 30, 16)
                    setBackgroundResource(R.drawable.lens_chip)
                    tag = lens.cameraId
                    setOnClickListener { setEqTarget(lens.nativeZoom) }
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(12, 0, 12, 0) }
                lensBar.addView(chip, params)
            }
            highlightLensBar()
        }
    }

    private fun highlightLensBar() {
        val activeId = activeLens?.cameraId
        for (i in 0 until lensBar.childCount) {
            val chip = lensBar.getChildAt(i) as? TextView ?: continue
            chip.alpha = if (chip.tag == activeId) 1f else 0.45f
        }
    }

    private fun switchLens(target: LensInfo) {
        if (switching || target.cameraId == activeLens?.cameraId) return
        switching = true
        closeCamera()
        openCamera(target.cameraId)
    }

    private fun switchFacing() {
        if (isRecording) stopRecording()
        lensFacing =
            if (lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
        closeCamera()
        openCamera(null)
    }

    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0) return
        val matrix = Matrix()
        val scale = max(
            viewWidth.toFloat() / previewSize.width,
            viewHeight.toFloat() / previewSize.height
        )
        matrix.postScale(scale, scale)
        matrix.postTranslate(
            (viewWidth - previewSize.width * scale) / 2f,
            (viewHeight - previewSize.height * scale) / 2f
        )
        previewView.setTransform(matrix)
    }

    private fun startRecording() {
        if (isRecording) return
        val camera = cameraDevice ?: return
        try {
            val name = "SmoothZoom_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothZoom")
                }
            }
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            videoUri = contentResolver.insert(collection, values) ?: run {
                Toast.makeText(this, R.string.recording_failed, Toast.LENGTH_LONG).show()
                return
            }
            val pfd = contentResolver.openFileDescriptor(videoUri!!, "w")!!
            val preferHevc = supportsHevc()
            mediaRecorder = try {
                buildRecorder(pfd, preferHevc)
            } catch (e: Exception) {
                if (preferHevc) buildRecorder(pfd, false) else throw e
            }
            pfd.close()
            recorderSurface = mediaRecorder!!.surface
            updateQualityLabel(lastEncoderHevc)
            isRecording = true
            captureSession?.close()
            camera.createCaptureSession(
                listOf(previewSurface!!, recorderSurface!!),
                sessionCallback,
                backgroundHandler
            )
            mediaRecorder!!.start()
            timerView.base = SystemClock.elapsedRealtime()
            timerView.visibility = View.VISIBLE
            timerView.start()
            recordButton.setBackgroundResource(R.drawable.record_stop)
            recordButton.contentDescription = getString(R.string.stop)
            Toast.makeText(this, R.string.recording_started, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            isRecording = false
            mediaRecorder?.release()
            mediaRecorder = null
            recorderSurface = null
            Toast.makeText(this, R.string.recording_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun buildRecorder(pfd: ParcelFileDescriptor, hevc: Boolean): MediaRecorder {
        lastEncoderHevc = hevc
        return MediaRecorder().apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(pfd.fileDescriptor)
            setVideoSize(videoSize.width, videoSize.height)
            setVideoFrameRate(videoFps)
            setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            setVideoEncodingBitRate(videoBitrate(hevc))
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(192_000)
            setAudioSamplingRate(48_000)
            setOrientationHint(
                if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                    (360 - sensorOrientation) % 360
                } else {
                    sensorOrientation
                }
            )
            prepare()
        }
    }

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        timerView.stop()
        timerView.visibility = View.GONE
        recordButton.setBackgroundResource(R.drawable.record_start)
        recordButton.contentDescription = getString(R.string.record)
        try {
            mediaRecorder?.stop()
        } catch (e: Exception) {
            // il file puo' risultare non valido se la registrazione e' troppo breve
        }
        mediaRecorder?.release()
        mediaRecorder = null
        recorderSurface?.release()
        recorderSurface = null
        if (videoUri != null) {
            Toast.makeText(this, R.string.recording_saved, Toast.LENGTH_LONG).show()
        }
        val camera = cameraDevice
        val preview = previewSurface
        if (camera != null && preview != null) {
            captureSession?.close()
            captureSession = null
            camera.createCaptureSession(listOf(preview), sessionCallback, backgroundHandler)
        }
    }

    private fun closeCamera() {
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        previewSurface?.release()
        previewSurface = null
    }
}

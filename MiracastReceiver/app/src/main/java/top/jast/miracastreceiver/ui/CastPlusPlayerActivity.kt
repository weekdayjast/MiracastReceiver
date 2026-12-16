package top.jast.miracastreceiver.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.jast.miracastreceiver.R
import top.jast.miracastreceiver.castplus.CastPlusBackPolicy
import top.jast.miracastreceiver.castplus.CastPlusReceiver
import top.jast.miracastreceiver.util.AppSettings
import top.jast.miracastreceiver.util.videoContentScale

/**
 * Cast+ playback owns a TextureView (normal View) so manual rotation can use the
 * same local, sink-side geometry as the Miracast player: the negotiated source
 * video size is unchanged; only the displayed/input view is rotated and scaled.
 *
 * The Cast+ SDK still receives the Surface plus touch/key events. Touch events
 * are forwarded in the TextureView's own local coordinate space, so Android's
 * input transform keeps them aligned with the rotated picture.
 */
class CastPlusPlayerActivity : AppCompatActivity() {
    companion object {
        private const val ROTATE_BUTTON_HIDE_DELAY_MS = 4_000L
        private val ROTATE_REVEAL_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN
        )
    }

    private var token: String? = null
    private var receiver: CastPlusReceiver? = null
    private lateinit var textureView: TextureView
    private lateinit var root: FrameLayout
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var rotationDegrees = 0
    private var bufferWidth = 0
    private var bufferHeight = 0
    private lateinit var rotateButton: ImageButton
    private var rotateButtonHideJob: Job? = null
    private val backPolicy = CastPlusBackPolicy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rotationDegrees = savedInstanceState?.getInt("castplus_rotation")
            ?: AppSettings.getCastPlusRotation(this)
        token = intent.getStringExtra(CastPlusReceiver.TOKEN)
        receiver = CastPlusReceiver.current
        if (token == null || receiver?.state?.value?.session != token) { finish(); return }
        val owner = intent.getLongExtra(top.jast.miracastreceiver.service.PlaybackSessions.EXTRA_SESSION, -1L)
        if (!top.jast.miracastreceiver.service.PlaybackSessions.bind(owner) { finish() }) { finish(); return }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        textureView = TextureView(this).apply {
            isClickable = true
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    fitSurface()
                    updateSinkSurfaceSize()
                    attachSurface(st)
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    fitSurface()
                    updateSinkSurfaceSize()
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    detachSurface()
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
            setOnTouchListener { _, event ->
                val copy = MotionEvent.obtainNoHistory(event)
                receiver?.sendMotionEvent(copy)
                copy.recycle()
                true
            }
        }
        root.addView(textureView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x88000000.toInt())
            setPadding(24, 12, 24, 12)
            text = getString(R.string.castplus_connecting)
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        layoutInflater.inflate(R.layout.rotate_overlay_button, root, true)
        rotateButton = root.findViewById(R.id.btn_rotate_overlay)
        rotateButton.setOnClickListener {
            // Local-only rotation, matching Miracast: do not change the source
            // capability/video dimensions; only transform the sink view.
            rotationDegrees = (rotationDegrees + 90) % 360
            AppSettings.setCastPlusRotation(this@CastPlusPlayerActivity, rotationDegrees)
            fitSurface()
            showRotateButton(focus = false)
        }
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitSurface()
            updateSinkSurfaceSize()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val shouldExit = backPolicy.onBack(SystemClock.elapsedRealtime()) {
                    receiver?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)) == true &&
                        receiver?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)) == true
                }
                if (shouldExit) exit()
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                receiver!!.state.collect { state ->
                    if (state.session != token) { finish(); return@collect }
                    width = state.width
                    height = state.height
                    fitSurface()
                    status.visibility =
                        if (state.status == CastPlusReceiver.Status.PLAYING) View.GONE
                        else View.VISIBLE
                }
            }
        }
    }

    private fun attachSurface(st: SurfaceTexture) {
        detachSurface()
        val s = Surface(st)
        surface = s
        token?.let { receiver?.setSurface(it, s) }
    }

    private fun detachSurface() {
        token?.let { receiver?.setSurface(it, null) }
        surface?.release()
        surface = null
    }

    private fun updateSinkSurfaceSize() {
        if (!::textureView.isInitialized) return
        val w = textureView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = textureView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        receiver?.setSurfaceSize(w, h)
    }

    /**
     * Match the Miracast player's local-only rotation, without touching the
     * source's declared video size: lay the TextureView out at the video's
     * aspect ratio, rotate/place the view to fit the screen, and report the
     * resulting view size to the SDK for touch mapping.
     */
    private fun fitSurface() {
        if (!::textureView.isInitialized) return
        val vw = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val vh = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (vw <= 0 || vh <= 0) return
        val st = textureView.surfaceTexture
        if (st != null && width > 0 && height > 0) {
            if (bufferWidth != width || bufferHeight != height) {
                bufferWidth = width
                bufferHeight = height
                st.setDefaultBufferSize(width, height)
            }
        }
        val videoW = if (width > 0) width.toFloat() else vw.toFloat()
        val videoH = if (height > 0) height.toFloat() else vh.toFloat()
        val fit = videoContentScale(videoW, videoH, vw.toFloat(), vh.toFloat(), rotationDegrees)
        val w = (videoW * fit).toInt().coerceAtLeast(1)
        val h = (videoH * fit).toInt().coerceAtLeast(1)
        val params = textureView.layoutParams
        if (params != null) {
            if (params.width != w || params.height != h) {
                params.width = w
                params.height = h
                textureView.layoutParams = params
            }
        } else {
            textureView.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
        textureView.pivotX = w / 2f
        textureView.pivotY = h / 2f
        textureView.rotation = rotationDegrees.toFloat()
        textureView.scaleX = 1f
        textureView.scaleY = 1f
    }

    private fun showRotateButton(focus: Boolean) {
        if (!::rotateButton.isInitialized) return
        rotateButton.visibility = View.VISIBLE
        if (focus) rotateButton.requestFocus()
        rotateButtonHideJob?.cancel()
        rotateButtonHideJob = lifecycleScope.launch {
            delay(ROTATE_BUTTON_HIDE_DELAY_MS)
            rotateButton.visibility = View.GONE
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) showRotateButton(focus = false)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::rotateButton.isInitialized) {
            if (rotateButton.visibility == View.VISIBLE && rotateButton.isFocused) {
                return super.dispatchKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in ROTATE_REVEAL_KEYS) {
                showRotateButton(focus = true)
                return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (receiver?.sendKeyEvent(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("castplus_rotation", rotationDegrees)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (receiver?.state?.value?.session == token && token != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            receiver?.setVisible(token!!, true)
            showRotateButton(focus = false)
        }
    }

    override fun onStop() {
        rotateButtonHideJob?.cancel()
        if (::rotateButton.isInitialized) rotateButton.visibility = View.GONE
        token?.let { receiver?.setVisible(it, false) }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onDestroy() {
        rotateButtonHideJob?.cancel()
        token?.let { id ->
            receiver?.setSurface(id, null)
            if (isFinishing && receiver?.state?.value?.session == id) receiver?.end(id)
        }
        surface?.release()
        surface = null
        super.onDestroy()
    }

    private fun exit() {
        token?.let { receiver?.end(it) }
        if (AppSettings.isReturnToAppAfterCast(this)) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        } else finishAffinity()
    }
}

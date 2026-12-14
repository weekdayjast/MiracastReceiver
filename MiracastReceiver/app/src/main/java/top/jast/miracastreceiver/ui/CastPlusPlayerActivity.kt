package top.jast.miracastreceiver.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.huawei.castpluskit.HiSightSurfaceView
import kotlinx.coroutines.launch
import top.jast.miracastreceiver.R
import top.jast.miracastreceiver.castplus.CastPlusBackPolicy
import top.jast.miracastreceiver.castplus.CastPlusReceiver
import top.jast.miracastreceiver.util.AppSettings

/**
 * Cast+ playback uses the SDK's own HiSightSurfaceView: it owns the Surface and
 * implements reverse-control touch/key forwarding internally, so the app must not
 * replace it with a TextureView or re-map touch coordinates.
 */
class CastPlusPlayerActivity : AppCompatActivity() {
    private var token: String? = null
    private var receiver: CastPlusReceiver? = null
    private lateinit var hiSightView: HiSightSurfaceView
    private lateinit var root: FrameLayout
    private val backPolicy = CastPlusBackPolicy()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        token = intent.getStringExtra(CastPlusReceiver.TOKEN)
        receiver = CastPlusReceiver.current
        if (token == null || receiver?.state?.value?.session != token) { finish(); return }
        val owner = intent.getLongExtra(top.jast.miracastreceiver.service.PlaybackSessions.EXTRA_SESSION, -1L)
        if (!top.jast.miracastreceiver.service.PlaybackSessions.bind(owner) { finish() }) { finish(); return }
        root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        hiSightView = HiSightSurfaceView(this).apply {
            setSecure(true)
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    token?.let { receiver?.setSurface(it, holder.surface) }
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    token?.let { receiver?.setSurface(it, null) }
                }
            })
        }
        root.addView(hiSightView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val status = TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(0x88000000.toInt())
            setPadding(24, 12, 24, 12)
            text = getString(R.string.castplus_connecting)
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        setContentView(root)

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
                    status.visibility =
                        if (state.status == CastPlusReceiver.Status.PLAYING) android.view.View.GONE
                        else android.view.View.VISIBLE
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (receiver?.state?.value?.session == token && token != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            receiver?.setVisible(token!!, true)
        }
    }

    override fun onStop() {
        token?.let { receiver?.setVisible(it, false) }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onDestroy() {
        token?.let { id ->
            receiver?.setSurface(id, null)
            if (isFinishing && receiver?.state?.value?.session == id) receiver?.end(id)
        }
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

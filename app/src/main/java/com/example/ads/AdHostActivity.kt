package com.example.ads

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import com.example.ClipApplication

/**
 * Lightweight transparent trampoline Activity used strictly when a user actively interacts
 * with the floating Edge Panel and a preloaded Start.io Interstitial Ad is ready to show.
 */
class AdHostActivity : ComponentActivity() {

    private var didFinish = false
    private var isShowingAd = false
    private val timeoutHandler = Handler(Looper.getMainLooper())
    private val fallbackFinishRunnable = Runnable { finishCleanly() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransition()
        handleInterstitialLaunch()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!isShowingAd) {
            handleInterstitialLaunch()
        }
    }

    private fun handleInterstitialLaunch() {
        val app = application as? ClipApplication
        if (app == null) {
            finishCleanly()
            return
        }

        timeoutHandler.removeCallbacks(fallbackFinishRunnable)
        // Safety guard: if Start.io SDK never invokes a callback within 4 seconds of launch, close cleanly
        timeoutHandler.postDelayed(fallbackFinishRunnable, 4_000L)

        val shown = app.adManager.showLoadedInterstitialForHost(
            activity = this,
            onAdShown = {
                isShowingAd = true
                runOnUiThread {
                    timeoutHandler.removeCallbacks(fallbackFinishRunnable)
                }
            },
            onFinished = {
                runOnUiThread {
                    finishCleanly()
                }
            }
        )
        if (!shown) {
            finishCleanly()
        }
    }

    override fun onDestroy() {
        timeoutHandler.removeCallbacks(fallbackFinishRunnable)
        if (!isShowingAd) {
            (application as? ClipApplication)?.adManager?.clearUnusedHostInterstitial()
        }
        super.onDestroy()
    }

    private fun finishCleanly() {
        if (didFinish || isFinishing || isDestroyed) return
        didFinish = true
        isShowingAd = false
        timeoutHandler.removeCallbacks(fallbackFinishRunnable)
        finish()
        disableTransition()
    }

    @Suppress("DEPRECATION")
    private fun disableTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }
}

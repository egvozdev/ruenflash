package com.egvozdev.flashcards.ui

import android.content.res.Configuration
import android.os.Bundle
import android.os.Debug
import android.util.Log
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.egvozdev.flashcards.R

// Debug logging switch: set to true only while developing.
// In release builds keep it false so debug logs are effectively commented out.
private const val DEBUG_LOGS = false

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Diagnostic log to help identify "Waiting for debugger" situations seen in Logcat
        val dbgConnected = Debug.isDebuggerConnected()
        val dbgWaiting = Debug.waitingForDebugger()
        // Only print debug info when DEBUG_LOGS is enabled. In release it's disabled.
        if (DEBUG_LOGS) {
            Log.d(
                "MainActivity",
                "onCreate: isDebuggerConnected=$dbgConnected waitingForDebugger=$dbgWaiting thread=${Thread.currentThread().name}"
            )
        }
        setContentView(R.layout.activity_main)

        // With edge-to-edge the status/navigation bars are transparent, so pick
        // icon colours that stay visible against the app background.
        val isLightTheme =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
                Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLightTheme
            isAppearanceLightNavigationBars = isLightTheme
        }

        // Edge-to-edge is enforced on Android 15+ when targeting API 35+.
        // Keep the content clear of system bars and display cutouts.
        val root = findViewById<View>(R.id.container)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        supportFragmentManager.beginTransaction()
            .replace(R.id.container, FlashcardFragment())
            .commit()
    }
}

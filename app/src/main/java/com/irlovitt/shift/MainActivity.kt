package com.irlovitt.shift

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {

    /** Bumped on every resume so the app list refreshes after installs and uninstalls. */
    private var resumeCount by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ShiftApp(refreshKey = resumeCount)
        }
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
    }
}

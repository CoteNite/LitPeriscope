package com.luolit.app.shared

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

fun sampleTimetableViewController(): UIViewController = ComposeUIViewController {
    SampleTimetable()
}

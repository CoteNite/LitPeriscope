package com.luolit.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.luolit.app.shared.SampleTimetable

/** 仅 debug 可用的共享课表样例入口，与 iOS 宿主消费同一个 KMP 模型和界面。 */
class SharedTimetableActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SampleTimetable()
        }
    }
}

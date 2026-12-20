package com.luolit.app.shared.edu

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

@Serializable
@JvmInline
internal value class EduSessionId(val value: String)

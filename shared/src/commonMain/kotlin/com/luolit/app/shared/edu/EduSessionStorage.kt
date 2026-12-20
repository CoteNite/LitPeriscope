package com.luolit.app.shared.edu

internal interface EduSessionStorage {
    fun restore(): EduSession?
    fun write(session: EduSession?)
}

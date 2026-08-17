package com.codexremote.app

/** 进程内共享的 CodexClient（单一连接，多界面监听） */
object AppSession {
    var client: CodexClient? = null
}

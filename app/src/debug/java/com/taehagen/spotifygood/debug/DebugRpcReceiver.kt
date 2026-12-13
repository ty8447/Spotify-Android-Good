package com.taehagen.spotifygood.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.taehagen.spotifygood.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Debug builds only: calls a core RPC from adb and logs the result (tag `DebugRpc`). Only the
 * shell can send it (the DUMP permission):
 * `adb shell am broadcast -a com.taehagen.spotifygood.DEBUG_RPC -n <pkg>/com.taehagen.spotifygood.debug.DebugRpcReceiver --es method playlist.mixInfo --es args '{"uri":"…"}'`
 */
class DebugRpcReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val method = intent.getStringExtra("method") ?: return
        val args = intent.getStringExtra("args")?.let { runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
        val graph = (context.applicationContext as App).graph
        val pending = goAsync()
        scope.launch {
            val result = runCatching { graph.rpc.callRaw(method, args) }
            result.onSuccess { out -> out.toString().chunked(3_000).forEach { Log.i(TAG, "$method → $it") } }
                .onFailure { Log.w(TAG, "$method failed", it) }
            pending.finish()
        }
    }

    private companion object {
        const val TAG = "DebugRpc"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

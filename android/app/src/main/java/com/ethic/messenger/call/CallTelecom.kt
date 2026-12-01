package com.ethic.messenger.call

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile

/**
 * Self-managed telecom connection. Android only keeps treating microphone capture as a call
 * (and therefore allows it in the background) when a [Connection] with [Connection.setAudioModeIsVoip]
 * is active. [android.Manifest.permission.MANAGE_OWN_CALLS] is a normal permission, so no prompt.
 */
object CallTelecom {
    private const val ID = "ethic"
    var connection: Connection? = null
        private set
    private var handle: PhoneAccountHandle? = null

    @Suppress("DEPRECATION") // CAPABILITY_SELF_MANAGED is still the self-managed account flag.
    fun ensureAccount(ctx: Context) {
        val tm = ctx.getSystemService(TelecomManager::class.java) ?: return
        val h = PhoneAccountHandle(ComponentName(ctx, CallConnectionService::class.java), ID)
        handle = h
        val account = PhoneAccount.builder(h, "Ethic Messenger")
            .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
            .build()
        runCatching { tm.registerPhoneAccount(account) }
    }

    fun place(ctx: Context, video: Boolean) {
        ensureAccount(ctx)
        val h = handle ?: return
        val extras = Bundle().apply {
            putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, h)
            if (video) putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
        }
        runCatching { ctx.getSystemService(TelecomManager::class.java)?.placeCall(Uri.fromParts("sip", "ethic", null), extras) }
    }

    fun onConnected(c: Connection) { connection = c }

    fun end() {
        val c = connection ?: return
        connection = null
        runCatching {
            c.setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
            c.destroy()
        }
    }
}

class CallConnectionService : ConnectionService() {
    override fun onCreateOutgoingConnection(account: PhoneAccountHandle, request: ConnectionRequest): Connection {
        val c = EthicConnection()
        c.setAddress(request.address, TelecomManager.PRESENTATION_ALLOWED)
        c.setCallerDisplayName("Ethic Messenger", TelecomManager.PRESENTATION_ALLOWED)
        if (VideoProfile.isVideo(request.videoState)) c.videoState = VideoProfile.STATE_BIDIRECTIONAL
        c.setActive()
        CallTelecom.onConnected(c)
        return c
    }
}

private class EthicConnection : Connection() {
    init {
        connectionProperties = PROPERTY_SELF_MANAGED
        audioModeIsVoip = true
        connectionCapabilities = CAPABILITY_MUTE or CAPABILITY_SUPPORT_HOLD
    }

    override fun onDisconnect() { CallManager.leave() }

    override fun onAbort() { CallManager.leave() }
}

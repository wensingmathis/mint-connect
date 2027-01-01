package com.mintconnect.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.widget.Toast

/** Common service binding and pairing dialogs for the native activities. */
abstract class ServiceActivity : Activity() {
    protected var connectService: ConnectService? = null
    protected var manager: ConnectManager? = null

    private var bound = false
    private val activeDialogs = mutableSetOf<AlertDialog>()
    private val incomingDialogs = mutableSetOf<String>()
    private val outgoingDialogs = mutableSetOf<String>()

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as? ConnectService.LocalBinder)?.getService() ?: return
            connectService = service
            val current = service.manager ?: return
            manager = current
            current.addListener(eventListener)
            onManagerReady(current)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            manager?.removeListener(eventListener)
            manager = null
            connectService = null
        }
    }

    private val eventListener: (ConnectEvent) -> Unit = { event ->
        if (!isDestroyed) {
            runOnUiThread {
                when (event.name) {
                    "pair_request" -> showIncomingPair(event)
                    "pair_request_sent" -> showOutgoingPair(event)
                }
                onConnectEvent(event)
            }
        }
    }

    protected open fun onManagerReady(manager: ConnectManager) {}

    protected open fun onConnectEvent(event: ConnectEvent) {}

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, ConnectService::class.java)
        runCatching { startForegroundService(intent) }
        bound = bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        manager?.removeListener(eventListener)
        if (bound) {
            runCatching { unbindService(serviceConnection) }
            bound = false
        }
        manager = null
        connectService = null
        for (dialog in activeDialogs.toList()) runCatching { dialog.dismiss() }
        activeDialogs.clear()
        super.onStop()
    }

    protected fun showToast(message: CharSequence) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun showIncomingPair(event: ConnectEvent) {
        val id = event.data["deviceId"] as? String ?: return
        if (!incomingDialogs.add(id)) return
        val name = event.data["name"] as? String ?: "Appareil"
        val code = event.data["verificationCode"] as? String ?: "--------"
        val fingerprint = (event.data["fingerprint"] as? String).orEmpty()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Association — $name")
            .setMessage(
                "Code de vérification : $code\n\n" +
                    "Comparez ce code sur les deux appareils, puis validez.\n" +
                    "Empreinte SHA-256 : $fingerprint",
            )
            .setPositiveButton("Valider") { _, _ ->
                if (incomingDialogs.remove(id)) manager?.acceptPair(id)
            }
            .setNegativeButton("Refuser") { _, _ ->
                if (incomingDialogs.remove(id)) manager?.rejectPair(id)
            }
            .create()
        dialog.setOnCancelListener {
            if (incomingDialogs.remove(id)) manager?.rejectPair(id)
        }
        dialog.setOnDismissListener {
            activeDialogs.remove(dialog)
            incomingDialogs.remove(id)
        }
        activeDialogs.add(dialog)
        dialog.show()
    }

    private fun showOutgoingPair(event: ConnectEvent) {
        val id = event.data["deviceId"] as? String ?: return
        if (!outgoingDialogs.add(id)) return
        val code = event.data["verificationCode"] as? String ?: "--------"
        val fingerprint = (event.data["fingerprint"] as? String).orEmpty()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Demande d’association envoyée")
            .setMessage(
                "Code de vérification : $code\nEmpreinte SHA-256 : $fingerprint\n\n" +
                    "Validez ce code sur l’autre appareil. L’association sera confirmée " +
                    "lorsque la réponse response=true arrivera.",
            )
            .setPositiveButton("J’ai vérifié le code") { _, _ ->
                manager?.confirmPair(id)
            }
            .setNegativeButton("Annuler") { _, _ ->
                if (outgoingDialogs.remove(id)) manager?.cancelPairRequest(id)
            }
            .create()
        dialog.setOnCancelListener {
            if (outgoingDialogs.remove(id)) manager?.cancelPairRequest(id)
        }
        dialog.setOnDismissListener {
            activeDialogs.remove(dialog)
            outgoingDialogs.remove(id)
        }
        activeDialogs.add(dialog)
        dialog.show()
    }
}

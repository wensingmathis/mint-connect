package com.mintconnect.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.mintconnect.app.protocol.JsonObject

class DeviceActivity : ServiceActivity() {
    private lateinit var deviceId: String
    private lateinit var titleText: TextView
    private lateinit var statusText: TextView
    private lateinit var batteryText: TextView
    private lateinit var pairButton: Button
    private lateinit var clipboardInput: EditText
    private lateinit var notificationTitle: EditText
    private lateinit var notificationText: EditText
    private lateinit var mediaText: TextView
    private lateinit var commandInput: EditText
    private lateinit var volumeSeek: SeekBar
    private lateinit var volumeLabel: TextView
    private lateinit var muteCheck: CheckBox
    private lateinit var remoteHint: TextView
    private lateinit var touchpad: TouchpadView
    private lateinit var keyInput: EditText
    private lateinit var specialSpinner: Spinner
    private val remoteControls = mutableListOf<View>()
    private val modifierBoxes = mutableMapOf<String, CheckBox>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: run {
            finish()
            return
        }
        val root = Ui.column(this, 16)
        titleText = Ui.text(this, "Appareil", 24f, Ui.primary, true)
        statusText = Ui.text(this, "Connexion…", 14f, Ui.secondary)
        batteryText = Ui.text(this, "Batterie : —", 14f, Ui.secondary)
        root.addView(titleText)
        root.addView(statusText)
        root.addView(batteryText)

        val connectionRow = Ui.row(this)
        pairButton = Ui.button(this, "Associer") { togglePair() }
        connectionRow.addView(
            Ui.button(this, "Connecter") { connect() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        connectionRow.addView(
            pairButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        connectionRow.addView(
            Ui.button(this, "Autorisations") { showPermissions() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(connectionRow)

        root.addView(
            buttonRow(
                "Ping" to { manager?.ping(deviceId) },
                "Trouver le téléphone" to { manager?.findPhone(deviceId) },
                "Fichiers…" to { chooseFiles() },
            ),
        )

        root.addView(sectionTitle("Presse-papiers"))
        clipboardInput = EditText(this).apply {
            hint = "Texte à partager avec Linux"
            minLines = 2
            setSingleLine(false)
        }
        root.addView(clipboardInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(Ui.button(this, "Envoyer le presse-papiers") {
            manager?.clipboardChanged(clipboardInput.text.toString(), deviceId)
        })

        root.addView(sectionTitle("Notification Android → Linux"))
        notificationTitle = EditText(this).apply { hint = "Titre"; setSingleLine(true) }
        notificationText = EditText(this).apply { hint = "Contenu"; minLines = 2; setSingleLine(false) }
        root.addView(notificationTitle)
        root.addView(notificationText)
        root.addView(Ui.button(this, "Envoyer la notification") {
            manager?.notification(notificationTitle.text.toString(), notificationText.text.toString(), deviceId)
        })

        root.addView(sectionTitle("Contrôle média → Linux"))
        root.addView(buttonRow("Play" to { sendMedia("Play") }, "Pause" to { sendMedia("Pause") }, "Play/Pause" to { sendMedia("PlayPause") }))
        root.addView(buttonRow("Précédent" to { sendMedia("Previous") }, "Suivant" to { sendMedia("Next") }, "Stop" to { sendMedia("Stop") }))
        mediaText = Ui.text(this, "État média : —", 14f, Ui.secondary)
        root.addView(mediaText)

        root.addView(sectionTitle("Commandes configurées → Linux"))
        commandInput = EditText(this).apply {
            hint = "Identifiant défini dans commands.json"
            setSingleLine(true)
        }
        root.addView(commandInput)
        root.addView(Ui.button(this, "Envoyer la commande") {
            val id = commandInput.text.toString().trim()
            if (id.isEmpty()) showToast("Identifiant de commande requis") else manager?.command(id, deviceId)
        })

        root.addView(sectionTitle("Volume → Linux"))
        volumeLabel = Ui.text(this, "Volume : 50 %", 14f, Ui.secondary)
        root.addView(volumeLabel)
        volumeSeek = SeekBar(this).apply {
            max = 100
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    volumeLabel.text = "Volume : $progress %"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(volumeSeek)
        muteCheck = CheckBox(this).apply { text = "Muet" }
        root.addView(muteCheck)
        root.addView(Ui.button(this, "Envoyer le volume") {
            manager?.volumeChanged(volumeSeek.progress, muteCheck.isChecked, deviceId)
        })

        root.addView(sectionTitle("Pavé tactile et clavier → Linux"))
        remoteHint = Ui.text(this, "", 13f, Ui.secondary)
        root.addView(remoteHint)
        touchpad = TouchpadView(this).apply {
            onMovement = { dx, dy -> sendRemote(mapOf("dx" to dx, "dy" to dy)) }
            onTap = { sendRemote(mapOf("singleclick" to true)) }
            onRightClick = { sendRemote(mapOf("rightclick" to true)) }
        }
        remoteControls.add(touchpad)
        root.addView(touchpad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 190)))
        val clicks = Ui.row(this)
        val rightClick = Ui.button(this, "Clic droit") { sendRemote(mapOf("rightclick" to true)) }
        val doubleClick = Ui.button(this, "Double clic") { sendRemote(mapOf("doubleclick" to true)) }
        remoteControls.add(rightClick)
        remoteControls.add(doubleClick)
        clicks.addView(rightClick, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        clicks.addView(doubleClick, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(clicks)

        keyInput = EditText(this).apply { hint = "Touche libre (ex. a, Return)"; setSingleLine(true) }
        remoteControls.add(keyInput)
        root.addView(keyInput)
        val specialKeys = listOf(
            "Touche spéciale…", "Retour arrière", "Tabulation", "Entrée", "Gauche", "Haut",
            "Droite", "Bas", "Page préc.", "Page suiv.", "Début", "Fin", "Insertion", "Suppr.",
            "Échap", "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
        )
        specialSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@DeviceActivity, android.R.layout.simple_spinner_item, specialKeys).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        remoteControls.add(specialSpinner)
        root.addView(specialSpinner)
        val modifiers = Ui.row(this)
        for ((key, label) in listOf("ctrl" to "Ctrl", "alt" to "Alt", "shift" to "Shift", "super" to "Super")) {
            val box = CheckBox(this).apply { text = label }
            modifierBoxes[key] = box
            remoteControls.add(box)
            modifiers.addView(box)
        }
        root.addView(modifiers)
        val sendKeyboard = Ui.button(this, "Envoyer la touche") { sendKeyboard() }
        remoteControls.add(sendKeyboard)
        root.addView(sendKeyboard)

        setContentView(Ui.scroll(this, root))
        updateRemoteAvailability()
    }

    override fun onResume() {
        super.onResume()
        updateRemoteAvailability()
    }

    override fun onManagerReady(manager: ConnectManager) {
        refreshStatus()
        updateRemoteAvailability()
    }

    override fun onConnectEvent(event: ConnectEvent) {
        refreshStatus()
        if (event.data["deviceId"] != deviceId) return
        when (event.name) {
            "battery" -> {
                val body = event.data["body"] as? Map<*, *>
                val charge = (body?.get("currentCharge") as? Number)?.toInt() ?: -1
                val charging = body?.get("isCharging") as? Boolean == true
                batteryText.text = if (charge >= 0) "Batterie Linux : $charge %${if (charging) " • charge" else ""}" else "Batterie Linux : inconnue"
            }
            "media" -> {
                val body = event.data["body"] as? Map<*, *>
                val players = body?.get("players") as? List<*>
                val current = players?.firstOrNull() as? Map<*, *> ?: body
                val title = current?.get("title")?.toString().orEmpty().ifEmpty {
                    current?.get("player")?.toString().orEmpty()
                }
                val artist = current?.get("artist")?.toString().orEmpty()
                mediaText.text = if (title.isEmpty()) "État média : aucun lecteur" else {
                    title + if (artist.isEmpty()) "" else " — $artist"
                }
            }
            "command_result" -> {
                val body = event.data["body"] as? Map<*, *>
                val success = body?.get("success") as? Boolean == true
                showToast(if (success) "Commande terminée" else "Commande refusée : ${body?.get("error") ?: "erreur"}")
            }
            "clipboard_received" -> clipboardInput.setText(event.data["content"]?.toString().orEmpty())
            "notification_received" -> showToast("Notification reçue de Linux")
            "find_phone" -> showToast("Linux demande de trouver ce téléphone")
            "file_sending", "file_progress" -> {
                val sent = (event.data["sent"] as? Number)?.toLong()
                val total = (event.data["total"] as? Number)?.toLong()
                if (sent != null && total != null) statusText.text = "Transfert : $sent / $total octets"
            }
            "file_sent", "file_received" -> showToast("Transfert : ${event.data["filename"]}")
            "file_error" -> showToast(event.data["error"]?.toString() ?: "Erreur de fichier")
            "error", "connection_error" -> showToast(event.data["error"]?.toString() ?: "Erreur réseau")
        }
    }

    private fun sectionTitle(value: String): TextView = Ui.text(this, value, 19f, Ui.primary, true)

    private fun buttonRow(vararg actions: Pair<String, () -> Unit>): LinearLayout {
        val row = Ui.row(this)
        for ((label, action) in actions) {
            row.addView(
                Ui.button(this, label, action),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        return row
    }

    private fun refreshStatus() {
        if (!::statusText.isInitialized) return
        val current = manager
        val record = current?.device(deviceId)
        titleText.text = record?.name ?: "Appareil"
        val connected = current?.isConnected(deviceId) == true
        statusText.text = when {
            connected && record?.paired == true -> "Associé et connecté"
            connected -> "Connecté — association requise"
            record?.paired == true -> "Associé — hors ligne"
            else -> "Non associé"
        }
        pairButton.text = if (record?.paired == true) "Dissocier" else "Associer"
    }

    private fun updateRemoteAvailability() {
        if (!::remoteHint.isInitialized) return
        val enabled = manager?.settings?.remoteInputEnabled == true
        remoteHint.text = if (enabled) {
            "Glissez sur le pavé ; appuyez longuement pour le clic droit."
        } else {
            "Désactivé : activez « Entrée distante (opt-in) » dans les paramètres."
        }
        for (control in remoteControls) control.isEnabled = enabled
        touchpad.alpha = if (enabled) 1f else 0.45f
    }

    private fun showPermissions() {
        val current = manager ?: return
        val record = current.device(deviceId) ?: return
        val panel = Ui.column(this, 8)
        val plugins = listOf(
            "clipboard" to "Presse-papiers",
            "notification" to "Notifications",
            "file" to "Fichiers",
            "media" to "Multimédia",
            "remote" to "Souris et clavier",
            "volume" to "Volume",
            "command" to "Commandes configurées",
        )
        val checks = linkedMapOf<String, CheckBox>()
        for ((plugin, label) in plugins) {
            val check = CheckBox(this).apply {
                text = label
                isChecked = plugin !in record.disabledPlugins
            }
            checks[plugin] = check
            panel.addView(check)
        }
        AlertDialog.Builder(this)
            .setTitle("Autorisations — ${record.name}")
            .setView(panel)
            .setPositiveButton("Enregistrer") { _, _ ->
                val disabled = checks.filterValues { !it.isChecked }.keys.toList()
                runCatching { current.setDevicePermissions(deviceId, disabled) }
                    .onFailure { showToast(it.message ?: "Autorisations invalides") }
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun togglePair() {
        val current = manager ?: return
        try {
            val record = current.device(deviceId)
            when {
                record?.paired == true -> current.unpair(deviceId)
                current.isConnected(deviceId) -> current.requestPair(deviceId)
                else -> current.connect(deviceId)
            }
        } catch (error: Exception) {
            showToast(error.message ?: "Action impossible")
        }
    }

    private fun connect() {
        val current = manager ?: return
        val record = current.device(deviceId)
        if (record?.address.isNullOrEmpty()) {
            showToast("Adresse découverte indisponible")
        } else {
            current.connect(deviceId)
        }
    }

    private fun chooseFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQUEST_FILES)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FILES || resultCode != Activity.RESULT_OK || data == null) return
        val uris = mutableListOf<android.net.Uri>()
        data.clipData?.let { clip: ClipData ->
            repeat(clip.itemCount) { uris.add(clip.getItemAt(it).uri) }
        }
        data.data?.let(uris::add)
        if (uris.isEmpty()) {
            showToast("Aucun fichier sélectionné")
        } else {
            manager?.sendFiles(deviceId, uris.take(100))
            showToast("Envoi de ${uris.size} fichier(s)…")
        }
    }

    private fun sendMedia(action: String) = manager?.mediaAction(action, deviceId) ?: Unit

    private fun sendRemote(body: JsonObject) {
        val current = manager ?: return
        if (!current.settings.remoteInputEnabled) {
            showToast("Entrée distante désactivée")
            return
        }
        current.remoteAction(body, deviceId)
    }

    private fun sendKeyboard() {
        val body = linkedMapOf<String, Any?>()
        val special = specialSpinner.selectedItemPosition
        val key = keyInput.text.toString().trim()
        if (special > 0) body["specialKey"] = special else if (key.isNotEmpty()) body["key"] = key
        for ((name, box) in modifierBoxes) if (box.isChecked) body[name] = true
        if (body.isEmpty()) {
            showToast("Choisissez une touche")
        } else {
            sendRemote(body)
        }
    }

    companion object {
        const val EXTRA_DEVICE_ID = "com.mintconnect.app.extra.DEVICE_ID"
        private const val REQUEST_FILES = 42
    }
}

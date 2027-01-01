package com.mintconnect.app

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

class MainActivity : ServiceActivity() {
    private lateinit var statusText: TextView
    private lateinit var deviceAdapter: DeviceAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermission()

        val root = Ui.column(this, 16)
        val titleRow = Ui.row(this)
        titleRow.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_launcher)
                contentDescription = "Logo Mint Connect"
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)),
        )
        titleRow.addView(Ui.text(this, "Mint Connect", 26f, Ui.primary, true))
        root.addView(titleRow)
        root.addView(
            Ui.text(
                this,
                "Connexions locales chiffrées — aucun cloud, aucun compte",
                14f,
                Ui.secondary,
            ),
        )
        root.addView(
            Ui.text(this, "Projet open source — licence GNU GPLv3", 13f, Ui.secondary),
        )
        statusText = Ui.text(this, "Démarrage du service local…", 14f, Ui.secondary)
        root.addView(statusText)

        val actions = Ui.row(this)
        actions.addView(
            Ui.button(this, "Paramètres") { showSettings() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        actions.addView(
            Ui.button(this, "Notifications") { openNotificationListenerSettings() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(actions)

        deviceAdapter = DeviceAdapter()
        val list = ListView(this).apply {
            adapter = deviceAdapter
            setOnItemClickListener { _, _, position, _ ->
                val record = deviceAdapter.getItem(position) ?: return@setOnItemClickListener
                startActivity(Intent(this@MainActivity, DeviceActivity::class.java).putExtra(DeviceActivity.EXTRA_DEVICE_ID, record.deviceId))
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = Ui.row(this)
        bottom.addView(
            Ui.button(this, "Actualiser") { refresh() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        bottom.addView(
            Ui.button(this, "Autoriser les notifications") { requestNotificationPermission() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(bottom)
        setContentView(root)
    }

    override fun onManagerReady(manager: ConnectManager) {
        refresh()
    }

    override fun onConnectEvent(event: ConnectEvent) {
        when (event.name) {
            "error", "connection_error" -> showToast(event.data["error"]?.toString() ?: "Erreur réseau")
            "file_received" -> showToast("Fichier reçu : ${event.data["filename"]}")
            "file_sent" -> showToast("Fichier envoyé : ${event.data["filename"]}")
            "file_error" -> showToast(event.data["error"]?.toString() ?: "Erreur de transfert")
        }
        refresh()
    }

    private fun refresh() {
        if (!::deviceAdapter.isInitialized) return
        deviceAdapter.notifyDataSetChanged()
        val current = manager
        statusText.text = if (current == null) {
            "Service en cours de connexion…"
        } else {
            "TCP ${current.tcpPort} • UDP ${current.udpPort} • ${current.devices().size} appareil(s)"
        }
    }

    private fun showSettings() {
        val current = manager ?: run {
            showToast("Le service n’est pas encore prêt")
            return
        }
        val panel = Ui.column(this, 8)
        panel.addView(Ui.text(this, "Fonctions et permissions", 20f, Ui.primary, true))
        fun option(label: String, checked: Boolean, change: (Boolean) -> Unit) {
            panel.addView(
                CheckBox(this).apply {
                    text = label
                    isChecked = checked
                    setOnCheckedChangeListener { _, value -> change(value) }
                },
            )
        }
        option("Presse-papiers bidirectionnel", current.settings.clipboardEnabled) {
            current.settings.clipboardEnabled = it
        }
        option("Notifications Android ↔ Linux", current.settings.notificationsEnabled) {
            current.settings.notificationsEnabled = it
        }
        option("Entrée distante (opt-in)", current.settings.remoteInputEnabled) {
            current.settings.remoteInputEnabled = it
        }
        option("Commandes configurées (opt-in)", current.settings.commandsEnabled) {
            current.settings.commandsEnabled = it
        }
        option("Recevoir des fichiers", current.settings.receiveFiles) {
            current.settings.receiveFiles = it
        }
        option("Découverte UDP", current.settings.discoveryEnabled) {
            current.settings.discoveryEnabled = it
        }
        option("Reconnexion automatique", current.settings.autoReconnect) {
            current.settings.autoReconnect = it
        }
        panel.addView(
            Ui.text(
                this,
                "La découverte est relue au prochain démarrage du service. " +
                    "Les notifications nécessitent aussi l’accès Notification Listener ci-contre.",
                13f,
                Ui.secondary,
            ),
        )
        AlertDialog.Builder(this)
            .setTitle("Paramètres Mint Connect")
            .setView(panel)
            .setPositiveButton("Fermer", null)
            .setNeutralButton("Notification Listener") { _, _ -> openNotificationListenerSettings() }
            .show()
    }

    private fun openNotificationListenerSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            .onFailure { showToast("Impossible d’ouvrir les notifications système") }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
        }
    }

    private inner class DeviceAdapter : BaseAdapter() {
        private val items: List<DeviceRecord> get() = manager?.devices().orEmpty()

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): DeviceRecord? = items.getOrNull(position)

        override fun getItemId(position: Int): Long = getItem(position)?.deviceId?.hashCode()?.toLong() ?: position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val record = getItem(position) ?: return Ui.text(this@MainActivity, "Appareil indisponible")
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 18), Ui.dp(this@MainActivity, 12))
            }
            row.removeAllViews()
            row.addView(Ui.text(this@MainActivity, record.name, 18f, Ui.text, true))
            val connected = manager?.isConnected(record.deviceId) == true
            val status = when {
                connected && record.paired -> "Associé • connecté"
                connected -> "Connecté • association requise"
                record.paired -> "Associé • hors ligne"
                else -> "Découvert • non associé"
            }
            row.addView(Ui.text(this@MainActivity, status, 14f, if (record.paired) Ui.primary else Ui.secondary))
            row.addView(
                Ui.text(
                    this@MainActivity,
                    "${record.deviceType} • ${record.address}:${record.port}" +
                        (record.fingerprint.takeIf { it.isNotEmpty() }?.let { " • ${it.take(12)}…" } ?: ""),
                    12f,
                    Ui.secondary,
                ),
            )
            return row
        }
    }
}

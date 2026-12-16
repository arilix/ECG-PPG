package com.example.myapplication.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.button.MaterialButtonToggleGroup
import androidx.fragment.app.Fragment
import com.example.myapplication.App
import com.example.myapplication.MonitorEngine
import com.example.myapplication.R
import com.example.myapplication.data.GoogleAuth
import com.example.myapplication.data.StorageExporter
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

/** Pengaturan (tampil di drawer samping): akun Google, lokasi penyimpanan, data dummy, tampilan. */
class SettingsFragment : Fragment() {
    private lateinit var engine: MonitorEngine
    private lateinit var tvAvatar: TextView
    private lateinit var tvAccName: TextView
    private lateinit var tvAccSub: TextView
    private lateinit var btnAccount: MaterialButton
    private lateinit var tvStoreTitle: TextView
    private lateinit var tvStorePath: TextView
    private lateinit var btnReset: MaterialButton

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            requireContext().contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        engine.prefs.exportTreeUri = uri.toString()
        renderAccountAndStorage()
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View =
        i.inflate(R.layout.fragment_settings, c, false)

    override fun onViewCreated(v: View, s: Bundle?) {
        engine = (requireActivity().application as App).engine
        val prefs = engine.prefs
        val ctx = requireContext()

        // ---- akun & penyimpanan ----
        tvAvatar = v.findViewById(R.id.tvAvatar); tvAccName = v.findViewById(R.id.tvAccName)
        tvAccSub = v.findViewById(R.id.tvAccSub); btnAccount = v.findViewById(R.id.btnAccount)
        tvStoreTitle = v.findViewById(R.id.tvStoreTitle); tvStorePath = v.findViewById(R.id.tvStorePath)
        btnReset = v.findViewById(R.id.btnResetFolder)
        btnAccount.setOnClickListener { if (prefs.googleEmail == null) signIn() else signOut() }
        v.findViewById<View>(R.id.btnPickFolder).setOnClickListener { pickFolder.launch(null) }
        btnReset.setOnClickListener { prefs.exportTreeUri = null; renderAccountAndStorage() }
        renderAccountAndStorage()

        // ---- tampilan ----
        fun bindSpinner(sp: Spinner, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
            sp.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, labels)
            sp.setSelection(selected.coerceAtLeast(0))
            // Hanya terima pilihan dari sentuhan pengguna: Spinner mengirim callback awal
            // (kadang berulang) saat layout, yang tidak boleh menimpa preferensi.
            var touched = false
            sp.setOnTouchListener { _, _ -> touched = true; false }
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    if (!touched) return
                    onPick(pos)
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        val windows = listOf(5, 10, 20)
        bindSpinner(v.findViewById(R.id.spWindow), windows.map { "$it detik" }, windows.indexOf(prefs.windowSec)) { prefs.windowSec = windows[it] }

        // ---- tema (Sistem / Terang / Gelap) ----
        val toggle = v.findViewById<MaterialButtonToggleGroup>(R.id.toggleTheme)
        toggle.check(when (prefs.themeMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> R.id.btnThemeLight
            AppCompatDelegate.MODE_NIGHT_YES -> R.id.btnThemeDark
            else -> R.id.btnThemeSystem
        })
        toggle.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val mode = when (id) {
                R.id.btnThemeLight -> AppCompatDelegate.MODE_NIGHT_NO
                R.id.btnThemeDark -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (mode != prefs.themeMode) { prefs.themeMode = mode; AppCompatDelegate.setDefaultNightMode(mode) }   // Activity dibuat ulang otomatis
        }

    }

    private fun signIn() {
        val activity = requireActivity()
        if (!GoogleAuth.isConfigured) {
            AlertDialog.Builder(activity)
                .setTitle("Login Google belum disiapkan")
                .setMessage("Isi GOOGLE_WEB_CLIENT_ID di local.properties lalu build ulang. Langkahnya ada di doc/LOGIN_GOOGLE.md.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        btnAccount.isEnabled = false
        GoogleAuth.signIn(activity) { name, email, error ->
            if (email != null) { engine.prefs.googleName = name; engine.prefs.googleEmail = email }
            if (view == null) return@signIn
            btnAccount.isEnabled = true
            if (error != null) Toast.makeText(activity, error, Toast.LENGTH_LONG).show()
            renderAccountAndStorage()
        }
    }

    private fun signOut() {
        GoogleAuth.signOut(requireActivity())
        engine.prefs.googleName = null; engine.prefs.googleEmail = null; renderAccountAndStorage()
    }

    private fun renderAccountAndStorage() {
        val prefs = engine.prefs
        val email = prefs.googleEmail; val name = prefs.googleName
        if (email == null) {
            tvAvatar.text = "?"; tvAccName.text = "Belum masuk"; tvAccSub.text = "Masuk dengan akun Google mana pun"
            btnAccount.text = "Masuk"
        } else {
            tvAvatar.text = (name ?: email).first().uppercase(); tvAccName.text = name ?: email
            tvAccSub.text = email; btnAccount.text = "Keluar"
        }
        val tree = prefs.exportTreeUri?.let { Uri.parse(it) }
        if (tree == null) {
            tvStoreTitle.text = "Penyimpanan internal aplikasi"
            tvStorePath.text = "Privat; tidak butuh izin storage"
            btnReset.visibility = View.GONE
        } else {
            tvStoreTitle.text = "Internal + salinan ke folder"
            tvStorePath.text = StorageExporter.folderLabel(tree)
            btnReset.visibility = View.VISIBLE
        }
    }
}

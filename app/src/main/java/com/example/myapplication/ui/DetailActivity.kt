package com.example.myapplication.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.myapplication.App
import com.example.myapplication.R
import com.example.myapplication.data.CsvLoader
import com.example.myapplication.data.LoadedSession
import com.example.myapplication.data.SessionInfo
import com.example.myapplication.ml.Analyzers
import com.example.myapplication.ml.MiniJson
import com.example.myapplication.ml.ModelStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlin.math.abs
import kotlin.math.max

/** Detail rekaman: baca CSV, susun ulang grafik ECG/PPG dengan zoom/pan (sinkron antar-grafik). */
class DetailActivity : AppCompatActivity() {
    private lateinit var info: SessionInfo
    private lateinit var tvInfo: TextView
    private lateinit var charts: List<WaveformView>
    private var loaded: LoadedSession? = null
    private var dMin = 0.0
    private var dMax = 10.0
    private val spanIds = mapOf(R.id.btnSpan5 to 5.0, R.id.btnSpan10 to 10.0, R.id.btnSpan15 to 15.0, R.id.btnSpan30 to 30.0, R.id.btnSpanAll to 0.0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_detail)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.detailRoot)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val id = intent.getStringExtra(EXTRA_ID)
        val found = id?.let { (application as App).engine.repo.find(it) }
        if (found == null) { finish(); return }
        info = found
        title = "Sesi ${info.id}"

        tvInfo = findViewById(R.id.tvDetailInfo)
        val ecg = findViewById<WaveformView>(R.id.dEcg)
        val ir = findViewById<WaveformView>(R.id.dIr)
        val red = findViewById<WaveformView>(R.id.dRed)
        charts = listOf(ecg, ir, red)
        ecg.title = "ECG"; ecg.subtitle = "ADC 0–4095"; ecg.lineColor = Color.parseColor("#3DDC84")
        ir.title = "PPG IR"; ir.subtitle = "MAX30102"; ir.lineColor = Color.parseColor("#4FC3F7")
        red.title = "PPG Red"; red.subtitle = "MAX30102"; red.lineColor = Color.parseColor("#FF6E6E")
        charts.forEach { c ->
            c.live = false
            c.onWindowChanged = { a, b -> charts.filter { it !== c }.forEach { it.setWindow(a, b) }; updateControls(a, b) }
        }
        tvInfo.text = "Memuat CSV…"

        Thread {
            val result = runCatching { CsvLoader.load(info.csvFile) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { s ->
                    loaded = s
                    findViewById<MaterialButton>(R.id.btnAnalyze).apply { isEnabled = true; setOnClickListener { runAnalysis() } }
                    ecg.series = s.ecg; ir.series = s.ir; red.series = s.red
                    dMin = minOf(if (s.ecg.size > 0) s.ecg.firstX() else Double.MAX_VALUE, if (s.ir.size > 0) s.ir.firstX() else Double.MAX_VALUE)
                    dMax = max(max(s.ecg.lastX(), s.ir.lastX()), dMin + 1.0)
                    setupControls()
                    ecg.setWindowNotify(dMin, dMin + INITIAL_SPAN)
                    findViewById<TextView>(R.id.tvStatDur).text = formatDuration(info.durationS)
                    findViewById<TextView>(R.id.tvStatBpm).text = s.avgEcgBpm?.toString() ?: "--"
                    findViewById<TextView>(R.id.tvStatGap).text = (s.ecgGaps + s.ppgGaps).toString()
                    tvInfo.text = buildString {
                        append(formatDate(info.startedAtMs))
                        append(" · ECG ${s.ecg.size} · PPG ${s.ir.size} baris")
                        if (s.ecgGaps + s.ppgGaps > 0) append("\nGap — ECG ${s.ecgGaps}, PPG ${s.ppgGaps}: garis sengaja diputus")
                        if (s.badRows > 0) append("\n${s.badRows} baris rusak dilewati")
                        if (info.partial) append("\nSesi parsial")
                    }
                }.onFailure { e ->
                    tvInfo.text = "Gagal membuka CSV: ${e.message}"
                }
            }
        }.start()
    }

    // ---- analisis bentuk sinyal (ML) ---------------------------------------------------------

    private fun fmt(v: Double?, d: Int = 0) = if (v == null || v.isNaN()) "--" else String.format(java.util.Locale.US, "%.${d}f", v)

    private fun runAnalysis() {
        val s = loaded ?: return
        val btn = findViewById<MaterialButton>(R.id.btnAnalyze); val prog = findViewById<View>(R.id.progAnalysis)
        btn.isEnabled = false; prog.visibility = View.VISIBLE
        listOf(R.id.tvAnalysisEcg, R.id.tplEcg, R.id.tvAnalysisPpg, R.id.tplPpg, R.id.tvAnalysisFusi, R.id.tvAnalysisBench).forEach { findViewById<View>(it).visibility = View.GONE }
        Thread {
            val out = runCatching {
                val m = ModelStore.get(applicationContext)
                val e = if (s.ecg.size > 0) Analyzers.analyzeEcg(s.ecg.ys, s.ecg.size, m.ecg, m.ecgTemplat, xs = s.ecg.xs) else null
                val p = if (s.ir.size > 0) Analyzers.analyzePpg(s.ir.ys, s.ir.size, m.ppg, m.ppgTemplat, xs = s.ir.xs) else null
                Triple(m, e, p)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                prog.visibility = View.GONE; btn.isEnabled = true; btn.text = "Ulangi analisis"
                out.onSuccess { (m, e, p) -> showAnalysis(m, e, p) }
                    .onFailure { findViewById<TextView>(R.id.tvAnalysisEcg).apply { visibility = View.VISIBLE; text = "Analisis gagal: ${it.message}" } }
            }
        }.start()
    }

    private fun showAnalysis(m: ModelStore, e: com.example.myapplication.ml.EcgResult?, p: com.example.myapplication.ml.PpgResult?) {
        val tvE = findViewById<TextView>(R.id.tvAnalysisEcg); val tplE = findViewById<TemplateView>(R.id.tplEcg)
        val tvP = findViewById<TextView>(R.id.tvAnalysisPpg); val tplP = findViewById<TemplateView>(R.id.tplPpg)
        tvE.visibility = View.VISIBLE
        if (e == null) tvE.text = "ECG: tidak ada data ECG pada sesi ini."
        else if (e.jendela == 0) tvE.text = "ECG: ${fmt(e.menit, 1)} menit berisi data, tetapi tidak ada potongan bersambung ≥10 detik (sampel lead-off/tidak valid memutus sinyal), sehingga bentuk detak tidak dapat dibaca."
        else if (e.valid == 0) tvE.text = "ECG: ${fmt(e.menit, 1)} menit dibaca, 0 dari ${e.jendela} jendela 10 detik memenuhi kualitas. Bentuk detak tidak konsisten, selang R-R tidak teratur, atau banyak sampel nol, sehingga model bentuk detak TIDAK dijalankan pada sinyal ini."
        else {
            val k = e.kelas
            tvE.text = "ECG: ${fmt(e.menit, 1)} menit, jendela valid ${e.valid}/${e.jendela} (${fmt(100.0 * e.valid / e.jendela)}%)\nBPM ${fmt(e.bpm)} · SDNN ${fmt(e.sdnn)} ms · RMSSD ${fmt(e.rmssd)} ms\nBentuk detak: N ${k[0]} · S ${k[1]} · V ${k[2]} · F ${k[3]}\nKemiripan detak normal dengan MIT-BIH: r = ${fmt(e.korelasiTemplat, 2)}"
            val cs = ArrayList<TemplateView.Curve>(); cs.add(TemplateView.Curve("MIT-BIH (N)", m.ecgTemplat, Color.parseColor("#3DDC84")))
            e.templat?.let { cs.add(TemplateView.Curve("sesi ini", it, Color.parseColor("#FF6E6E"))) }
            tplE.curves = cs; tplE.visibility = View.VISIBLE
        }
        tvP.visibility = View.VISIBLE
        if (p == null) tvP.text = "PPG: tidak ada data PPG pada sesi ini (jari tidak menempel atau sensor mati)."
        else if (p.valid == 0) tvP.text = "PPG: 0 dari ${p.jendela} jendela 10 detik memenuhi kualitas (denyut baik ${p.denyutBaik} dari ${p.denyut})."
        else {
            tvP.text = "PPG: jendela valid ${p.valid}/${p.jendela} (${fmt(100.0 * p.valid / p.jendela)}%) · denyut baik ${p.denyutBaik} dari ${p.denyut}\nBPM ${fmt(p.bpm)} · SDNN ${fmt(p.sdnn)} ms · RMSSD ${fmt(p.rmssd)} ms\nKemiripan bentuk denyut dengan BIDMC: r = ${fmt(p.korelasiTemplat, 2)}"
            val cs = ArrayList<TemplateView.Curve>(); cs.add(TemplateView.Curve("BIDMC", m.ppgTemplat, Color.parseColor("#3DDC84")))
            m.ppgTemplatAlat?.let { cs.add(TemplateView.Curve("MAX30102 (acuan)", it, Color.parseColor("#F2A541"))) }
            p.templat?.let { cs.add(TemplateView.Curve("sesi ini", it, Color.parseColor("#4FC3F7"))) }
            tplP.curves = cs; tplP.visibility = View.VISIBLE
        }
        val tvF = findViewById<TextView>(R.id.tvAnalysisFusi); tvF.visibility = View.VISIBLE
        tvF.text = if (e != null && p != null && e.valid > 0 && p.valid > 0) {
            val f = Analyzers.fuse(e, p)
            if (f.jendelaCocok == 0) "Fusi ECG+PPG: tidak ada jendela ECG dan PPG yang valid pada waktu yang sama."
            else "Fusi ECG+PPG: ${f.jendelaCocok} jendela bersamaan, selisih BPM rata-rata ${fmt(f.maeBpm, 1)} (dalam 5 bpm: ${fmt(100 * (f.dalam5Bpm ?: 0.0))}%)"
        } else "Fusi ECG+PPG: belum bisa, butuh jendela valid dari ECG dan PPG sekaligus."
        val tvB = findViewById<TextView>(R.id.tvAnalysisBench); tvB.visibility = View.VISIBLE; tvB.text = benchText(m.infoJson)
    }

    @Suppress("UNCHECKED_CAST")
    private fun benchText(json: String): String = runCatching {
        val r = MiniJson.parse(json) as Map<String, Any?>; val e = r["ecg"] as Map<String, Any?>; val p = r["ppg"] as Map<String, Any?>
        val pk = e["per_kelas"] as Map<String, Map<String, Any?>>; val f = p["fusi_bpm_ppg_vs_ecg"] as Map<String, Any?>
        fun rc(c: String) = fmt((pk[c]?.get("recall") as Double?), 2)
        "Acuan model: MIT-BIH (uji antar-pasien) akurasi ${fmt(100 * (e["akurasi"] as Double), 1)}%; recall N ${rc("N")}, V ${rc("V")}, S ${rc("S")}, F ${rc("F")} (S dan F lemah). " +
            "BIDMC: akurasi denyut ${fmt(100 * (p["akurasi"] as Double), 1)}%, selisih BPM PPG vs ECG ${fmt(f["MAE_bpm"] as Double, 1)} bpm. Sinyal satu sadapan dibandingkan sebagai mirip, bukan setara."
    }.getOrDefault("")

    private fun setupControls() {
        val total = dMax - dMin
        findViewById<View>(R.id.cardWindow).visibility = View.VISIBLE
        // sembunyikan pilihan lebar yang tidak lebih kecil dari total durasi
        spanIds.forEach { (id, s) -> if (s > 0 && s >= total) findViewById<View>(id).visibility = View.GONE }
        spanIds.forEach { (id, sp) ->
            findViewById<MaterialButton>(id).setOnClickListener {
                setSpan(if (sp > 0) sp else total)
                updateControls(charts[0].windowMin, charts[0].windowMax)   // paksa tepat satu tombol terpilih
            }
        }
        findViewById<SeekBar>(R.id.seekPos).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val span = charts[0].windowMax - charts[0].windowMin
                val maxStart = dMax - span
                val lo = dMin + (maxStart - dMin) * p / sb.max
                charts[0].setWindowNotify(lo, lo + span)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    private fun setSpan(w: Double) {
        val lo = charts[0].windowMin
        charts[0].setWindowNotify(lo, lo + w)
    }

    /** Selaraskan tombol lebar, slider, dan label rentang dengan jendela grafik. */
    private fun updateControls(a: Double, b: Double) {
        val total = dMax - dMin
        val span = b - a
        val sel = when {
            abs(span - total) < 0.01 -> R.id.btnSpanAll
            else -> spanIds.entries.firstOrNull { it.value > 0 && abs(it.value - span) < 0.01 }?.key
        }
        spanIds.keys.forEach { findViewById<MaterialButton>(it).isChecked = (it == sel) }
        val seek = findViewById<SeekBar>(R.id.seekPos)
        val maxStart = dMax - span
        seek.isEnabled = maxStart > dMin + 0.01
        seek.progress = if (seek.isEnabled) ((a - dMin) / (maxStart - dMin) * seek.max).toInt().coerceIn(0, seek.max) else 0
        findViewById<TextView>(R.id.tvRange).text =
            "${formatDuration(a - dMin)} – ${formatDuration(b - dMin)} dari ${formatDuration(total)}"
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.detail, menu); return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> { finish(); true }
        R.id.action_share -> { share(); true }
        R.id.action_delete -> { confirmDelete(); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun share() {
        val auth = "$packageName.fileprovider"
        val uris = ArrayList(listOfNotNull(info.csvFile, info.metaFile.takeIf { it.exists() })
            .map { FileProvider.getUriForFile(this, auth, it) })
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Bagikan rekaman"))
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle("Hapus rekaman?")
            .setMessage("File CSV dan metadata sesi ${info.id} akan dihapus dari penyimpanan lokal.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ ->
                (application as App).engine.repo.delete(info); finish()
            }.show()
    }

    companion object {
        const val EXTRA_ID = "session_id"
        /** Lebar jendela awal (detik) agar gelombang tidak berdempetan. */
        const val INITIAL_SPAN = 10.0
    }
}

package com.am2cc.dic

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.am2cc.dic.core.CapCutConverter
import com.am2cc.dic.core.Preset
import com.am2cc.dic.core.PresetException
import com.am2cc.dic.core.PresetParser
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val kerja = Executors.newSingleThreadExecutor()
    private var presets: List<Preset> = emptyList()
    private val centang = ArrayList<CheckBox>()
    private var hasil: Uri? = null
    private var sibuk = false

    private lateinit var daftar: LinearLayout
    private lateinit var status: TextView
    private lateinit var progres: ProgressBar
    private lateinit var btnPilih: View
    private lateinit var btnLink: View
    private lateinit var btnConvert: View
    private lateinit var btnSimpan: View
    private lateinit var btnBagi: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (layar, k) = Ui.halaman(this)
        k.addView(Ui.teks(this, "AM2CC DIC", 30f, Ui.NEON))
        k.addView(Ui.teks(this, "Preset Alight Motion → Draft CapCut (offline)", 14f, Ui.ABU))
        btnPilih = Ui.tombol(this, "Pilih File Preset AM", true) { pilihFile() }.also { k.addView(it) }
        btnConvert = Ui.tombol(this, "Convert", true) { konversi() }.also { k.addView(it) }
        k.addView(Ui.teks(this, "Mendukung: .xml, .ampreset, .preset, .json, .zip, Link Preset AM - Max 50MB", 12f, Ui.ABU))
        btnLink = Ui.tombol(this, "Tempel Link Preset", false) { mintaLink() }.also { k.addView(it) }
        progres = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE; progressTintList = ColorStateList.valueOf(Ui.NEON)
            indeterminateTintList = ColorStateList.valueOf(Ui.NEON)
        }
        k.addView(progres)
        status = Ui.teks(this, "").also { k.addView(it) }
        daftar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        k.addView(daftar)
        btnSimpan = Ui.tombol(this, "Simpan ke CapCut", true) { caraPasang() }.also { k.addView(it) }
        btnBagi = Ui.tombol(this, "Bagikan", false) { bagikan() }.also { k.addView(it) }
        k.addView(Ui.tombol(this, "Bantuan", false) { startActivity(Intent(this, HelpActivity::class.java)) })
        setContentView(layar)
        btnSimpan.visibility = View.GONE
        btnBagi.visibility = View.GONE
        Ui.aktif(btnConvert, false)
        if (savedInstanceState == null) terima(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        terima(intent)
    }

    override fun onDestroy() {
        kerja.shutdown()
        super.onDestroy()
    }

    /** File/link yang datang dari "Bagikan" atau "Buka dengan". */
    private fun terima(i: Intent?) {
        if (i == null) return
        when (i.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) muatUri(uri)
                else i.getStringExtra(Intent.EXTRA_TEXT)?.let { muatLink(it) }
            }
            Intent.ACTION_VIEW -> i.data?.let { muatUri(it) }
        }
    }

    private fun pilihFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        @Suppress("DEPRECATION")
        startActivityForResult(i, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { muatUri(it) }
    }

    private fun mintaLink() {
        val input = android.widget.EditText(this).apply { hint = "https://..." }
        AlertDialog.Builder(this).setTitle("Link Preset").setView(input)
            .setPositiveButton("Ambil") { _, _ -> muatLink(input.text.toString()) }
            .setNegativeButton("Batal", null).show()
    }

    private fun muatUri(uri: Uri) {
        // hanya content:// supaya intent luar tidak bisa menunjuk file privat aplikasi
        if (uri.scheme != "content") { pesan("Buka file lewat tombol Pilih File Preset AM"); return }
        jalankan("Membaca file...") {
            var nama = "preset"
            var ukuran = -1L
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0) nama = c.getString(n) ?: nama
                    if (s >= 0 && !c.isNull(s)) ukuran = c.getLong(s)
                }
            }
            val input = contentResolver.openInputStream(uri) ?: throw PresetException("File tidak bisa dibuka")
            val data = input.use { PresetParser.bacaTerbatas(it) { n -> laporkan(n, ukuran) } }
            tampilkan(PresetParser.parse(data, nama))
        }
    }

    private fun muatLink(teks: String) {
        val link = PresetParser.cariLink(teks)
        if (link == null) { pesan("Link tidak ditemukan"); return }
        val host = Uri.parse(link).host.orEmpty().lowercase()
        if (host == "alight.link" || host.endsWith("alightcreative.com") || host.endsWith("alightmotion.com")) {
            pesan(
                "Link Alight Motion hanya bisa dibuka oleh aplikasi Alight Motion.\n\n" +
                    "Buka link di Alight Motion, impor, lalu ekspor sebagai XML dan pilih file XML itu di sini."
            )
            return
        }
        if (!link.startsWith("https://")) { pesan("Hanya link https yang didukung"); return }
        jalankan("Mengunduh preset...") {
            val c = URL(link).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            try {
                if (c.responseCode != 200) throw PresetException("Gagal mengunduh (kode ${c.responseCode})")
                val total = c.contentLength.toLong()
                val data = c.inputStream.use { PresetParser.bacaTerbatas(it) { n -> laporkan(n, total) } }
                tampilkan(PresetParser.parse(data, Uri.parse(link).lastPathSegment ?: "preset"))
            } finally {
                c.disconnect()
            }
        }
    }

    private fun laporkan(n: Long, total: Long) {
        if (total > 5L * 1024 * 1024) runOnUiThread {
            progres.isIndeterminate = false
            progres.progress = (n * 100 / total).toInt()
        }
    }

    private fun jalankan(info: String, tugas: () -> Unit) {
        if (sibuk) return
        sibuk = true
        status.text = info
        progres.isIndeterminate = true
        progres.visibility = View.VISIBLE
        listOf(btnPilih, btnLink, btnConvert).forEach { Ui.aktif(it, false) }
        kerja.execute {
            val galat: String? = try {
                tugas(); null
            } catch (e: PresetException) {
                e.message
            } catch (e: java.io.IOException) {
                "Gagal membaca/menyimpan: periksa file, koneksi, atau ruang penyimpanan"
            } catch (e: OutOfMemoryError) {
                "Memori HP tidak cukup untuk file ini"
            } catch (e: Exception) {
                "Terjadi kesalahan: ${e.message}"
            }
            runOnUiThread {
                sibuk = false
                progres.visibility = View.GONE
                Ui.aktif(btnPilih, true)
                Ui.aktif(btnLink, true)
                Ui.aktif(btnConvert, presets.isNotEmpty())
                if (galat != null) { status.text = ""; pesan(galat) }
            }
        }
    }

    /** Preview sebelum convert, dengan centang per preset. */
    private fun tampilkan(baru: List<Preset>) = runOnUiThread {
        presets = baru
        hasil = null
        centang.clear()
        daftar.removeAllViews()
        btnSimpan.visibility = View.GONE
        btnBagi.visibility = View.GONE
        status.text = "${baru.size} preset ditemukan. Centang yang mau dikonversi:"
        baru.forEach { p ->
            val kartu = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.latar(context, Ui.KARTU)
                val d = Ui.dp(context, 14)
                setPadding(d, d, d, d)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 10) }
            }
            val cb = CheckBox(this).apply {
                text = p.nama; isChecked = true; textSize = 16f; setTextColor(Ui.PUTIH)
                buttonTintList = ColorStateList.valueOf(Ui.NEON)
            }
            centang.add(cb)
            kartu.addView(cb)
            kartu.addView(Ui.teks(this, p.ringkasan(), 13f, Ui.ABU))
            daftar.addView(kartu)
        }
    }

    private fun konversi() {
        val pilihan = presets.filterIndexed { i, _ -> centang[i].isChecked }
        if (pilihan.isEmpty()) { pesan("Centang minimal satu preset"); return }
        jalankan("Mengonversi...") {
            val nama = "AM2CC_${CapCutConverter.namaAman(pilihan[0].nama)}_${System.currentTimeMillis()}.zip"
            val nilai = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nama)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AM2CC")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, nilai)
                ?: throw PresetException("Tidak bisa membuat file di folder Download")
            val peringatan = try {
                contentResolver.openOutputStream(uri)!!.use { out ->
                    CapCutConverter.tulisZip(pilihan, out) { persen ->
                        runOnUiThread { progres.isIndeterminate = false; progres.progress = persen }
                    }
                }
            } catch (e: Throwable) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            runOnUiThread {
                hasil = uri
                status.text = "Selesai! Tersimpan di Download/AM2CC/$nama"
                btnSimpan.visibility = View.VISIBLE
                btnBagi.visibility = View.VISIBLE
                if (peringatan.isNotEmpty()) pesan("Peringatan:\n\n• " + peringatan.joinToString("\n• "))
            }
        }
    }

    private fun caraPasang() {
        AlertDialog.Builder(this).setTitle("Simpan ke CapCut")
            .setMessage(
                "Android melarang aplikasi lain menulis langsung ke folder CapCut, jadi pindahkan manual:\n\n" +
                    "1. Buat satu proyek kosong di CapCut, lalu tutup CapCut.\n" +
                    "2. Ekstrak zip di Download/AM2CC.\n" +
                    "3. Dengan file manager yang bisa mengakses Android/data (atau lewat PC), cari folder draft CapCut " +
                    "di dalam Android/data/com.lemon.lvoverseas/files.\n" +
                    "4. Cadangkan folder proyek kosong tadi, lalu ganti file JSON di dalamnya dengan hasil ekstrak " +
                    "dan salin juga file gambarnya.\n\n" +
                    "Catatan: tidak semua HP dan versi CapCut mengizinkan atau mau membuka draft dari luar."
            )
            .setPositiveButton("Buka CapCut") { _, _ ->
                val i = packageManager.getLaunchIntentForPackage("com.lemon.lvoverseas")
                if (i != null) startActivity(i) else pesan("CapCut belum terpasang")
            }
            .setNegativeButton("Tutup", null).show()
    }

    private fun bagikan() {
        val u = hasil ?: return
        val i = Intent(Intent.ACTION_SEND).setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Bagikan draft"))
    }

    private fun pesan(isi: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(isi).setPositiveButton("OK", null).show()
    }
}

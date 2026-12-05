package com.am2cc.dic

import android.app.Activity
import android.os.Bundle

class HelpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (layar, k) = Ui.halaman(this)
        k.addView(Ui.teks(this, "Bantuan", 26f, Ui.NEON))
        listOf(
            "Langkah 1: Pilih File Preset AM" to "Dari file manager, tombol Bagikan di Alight Motion, atau link unduhan langsung (https).",
            "Langkah 2: Cek preview lalu Convert" to "Lihat durasi, jumlah layer, dan nama preset. Centang yang mau dikonversi.",
            "Langkah 3: Pindahkan ke CapCut" to "Tekan Simpan ke CapCut dan ikuti petunjuknya, atau Bagikan file zip-nya.",
            "Yang perlu diketahui" to "• Foto/video diganti gambar abu-abu, ganti di CapCut.\n• Audio tidak ikut.\n• Efek shake hanya ditiru dengan keyframe.\n" +
                "• Link alight.link harus dibuka di Alight Motion dulu, lalu ekspor XML.\n• Format draft CapCut tidak resmi, update CapCut bisa membuatnya tidak terbaca.\n" +
                "• Hanya konversi preset buatanmu sendiri atau yang pembuatnya mengizinkan."
        ).forEach { (judul, isi) ->
            k.addView(Ui.teks(this, judul, 17f))
            k.addView(Ui.teks(this, isi, 14f, Ui.ABU))
        }
        k.addView(Ui.tombol(this, "Kembali", false) { finish() })
        setContentView(layar)
    }
}

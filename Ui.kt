package com.am2cc.dic

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object Ui {
    val HITAM = Color.parseColor("#0B0B0D")
    val KARTU = Color.parseColor("#17171B")
    val PUTIH = Color.WHITE
    val ABU = Color.parseColor("#9A9AA2")
    val NEON = Color.parseColor("#39FF14")

    fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()

    fun latar(c: Context, warna: Int) = GradientDrawable().apply { setColor(warna); cornerRadius = dp(c, 14).toFloat() }

    fun teks(c: Context, isi: String, ukuran: Float = 14f, warna: Int = PUTIH) = TextView(c).apply {
        text = isi; textSize = ukuran; setTextColor(warna); setPadding(0, dp(c, 6), 0, dp(c, 6))
    }

    fun tombol(c: Context, isi: String, utama: Boolean, aksi: () -> Unit) = Button(c).apply {
        text = isi; textSize = 16f; isAllCaps = false
        setTextColor(if (utama) HITAM else PUTIH)
        background = latar(c, if (utama) NEON else KARTU)
        minHeight = dp(c, 58)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 12) }
        setOnClickListener { aksi() }
    }

    fun aktif(v: View, ya: Boolean) { v.isEnabled = ya; v.alpha = if (ya) 1f else 0.4f }

    /** Kolom yang bisa digulir; fitsSystemWindows agar tidak tertutup status bar. */
    fun halaman(c: Context): Pair<ScrollView, LinearLayout> {
        val kolom = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 20), dp(c, 24), dp(c, 20), dp(c, 24))
        }
        val gulir = ScrollView(c).apply { setBackgroundColor(HITAM); fitsSystemWindows = true; addView(kolom) }
        return gulir to kolom
    }
}

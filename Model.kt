package com.am2cc.dic.core

const val PESAN_BUKAN_PRESET = "File bukan preset AM, coba pilih file lain"
const val MAKS_BYTE = 50L * 1024 * 1024

class PresetException(message: String) : Exception(message)

enum class JenisLayer(val label: String) { FOTO("foto"), VIDEO("video"), TEKS("teks"), SHAPE("shape") }

/** t = posisi relatif terhadap durasi layer (0..1). */
data class Keyframe(val t: Double, val v: List<Double>, val easing: String?)

data class Properti(val tetap: List<Double>, val kf: List<Keyframe> = emptyList())

data class Efek(val id: String, val angka: Map<String, Double>)

data class Layer(
    val nama: String,
    val jenis: JenisLayer,
    val mulaiMs: Long,
    val selesaiMs: Long,
    val posisi: Properti,
    val skala: Properti,
    val rotasi: Properti,
    val opacity: Properti,
    val teks: String = "",
    val warna: String = "#FFFFFF",
    val efek: List<Efek> = emptyList()
)

data class Preset(
    val nama: String,
    val lebar: Int,
    val tinggi: Int,
    val fps: Int,
    val durasiMs: Long,
    val layers: List<Layer>,
    val peringatan: List<String>
) {
    val jumlahKeyframe: Int
        get() = layers.sumOf { it.posisi.kf.size + it.skala.kf.size + it.rotasi.kf.size + it.opacity.kf.size }

    fun ringkasan(): String {
        val per = JenisLayer.values().joinToString(", ") { j -> "${layers.count { it.jenis == j }} ${j.label}" }
        return "Durasi: ${"%.1f".format(durasiMs / 1000.0)} detik\nLayer: ${layers.size} ($per)\n" +
            "Keyframe: $jumlahKeyframe | Efek: ${layers.sumOf { it.efek.size }}\nUkuran: ${lebar}x$tinggi @ $fps fps"
    }
}

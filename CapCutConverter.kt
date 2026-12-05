package com.am2cc.dic.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Preset -> draft CapCut (format tidak resmi, disusun dari proyek komunitas).
 * Kurva easing "dipanggang" menjadi keyframe linear rapat agar tidak bergantung
 * pada format kurva internal CapCut.
 */
object CapCutConverter {
    /** Asumsi: atribut e pada keyframe mengatur gerakan MENUJU keyframe itu. Ubah bila kurva terasa tergeser. */
    private const val EASING_DI_KEYFRAME_TUJUAN = true
    private const val PH = "##_draftpath_placeholder_0E685133-18CE-45ED-8CB8-2904A212EC80_##"

    data class Hasil(val draft: Map<String, Any?>, val gambar: Map<String, ByteArray>, val peringatan: List<String>)

    private fun id() = UUID.randomUUID().toString().uppercase()

    fun bezier(x1: Double, y1: Double, x2: Double, y2: Double, x: Double): Double {
        fun b(a: Double, c: Double, s: Double) = 3 * a * s * (1 - s) * (1 - s) + 3 * c * s * s * (1 - s) + s * s * s
        var lo = 0.0
        var hi = 1.0
        repeat(30) { val m = (lo + hi) / 2; if (b(x1, x2, m) < x) lo = m else hi = m }
        return b(y1, y2, (lo + hi) / 2)
    }

    private fun ease(e: String?, x: Double, catatan: MutableSet<String>): Double {
        if (e == null || e == "linear") return x
        val p = e.trim().split(Regex("[\\s,()]+")).filter { it.isNotEmpty() }
        val n = p.drop(1).mapNotNull { it.toDoubleOrNull() }
        if (p.firstOrNull()?.lowercase() == "cubicbezier" && n.size == 4) return bezier(n[0], n[1], n[2], n[3], x)
        if (p.firstOrNull()?.lowercase() in listOf("step", "hold")) return if (x >= 1.0) 1.0 else 0.0
        catatan.add("Kurva '${p.firstOrNull()}' tidak dikenal, diganti ease in-out")
        return x * x * (3 - 2 * x)
    }

    private fun nilaiPada(p: Properti, t: Double, i: Int, catatan: MutableSet<String>): Double {
        fun ambil(l: List<Double>) = l.getOrElse(i) { l.first() }
        val kf = p.kf
        if (kf.isEmpty()) return ambil(p.tetap)
        if (t <= kf.first().t) return ambil(kf.first().v)
        if (t >= kf.last().t) return ambil(kf.last().v)
        val k = kf.indexOfFirst { it.t > t }
        val a = kf[k - 1]
        val b = kf[k]
        val x = (t - a.t) / (b.t - a.t)
        val y = ease(if (EASING_DI_KEYFRAME_TUJUAN) b.easing else a.easing, x, catatan)
        return ambil(a.v) + (ambil(b.v) - ambil(a.v)) * y
    }

    /** Waktu sampel (0..1): keyframe asli + titik tambahan pada segmen berkurva atau saat ada getaran. */
    private fun waktuSampel(p: Properti, durasiDetik: Double, fps: Int, getar: Boolean): List<Double> {
        val langkah = maxOf(1.0 / (fps * durasiDetik), 1.0 / 600)
        val set = sortedSetOf<Double>()
        p.kf.forEach { set.add(it.t.coerceIn(0.0, 1.0)) }
        for (k in 1 until p.kf.size) {
            val e = if (EASING_DI_KEYFRAME_TUJUAN) p.kf[k].easing else p.kf[k - 1].easing
            if (e != null && e != "linear") {
                var t = p.kf[k - 1].t + langkah
                while (t < p.kf[k].t) { if (t in 0.0..1.0) set.add(t); t += langkah }
            }
        }
        if (getar) {
            var t = 0.0
            while (t <= 1.0) { set.add(t); t += langkah }
        }
        return set.toList()
    }

    private class Getar(val jenis: String, val kuat: Double, val frek: Double)

    private fun efekGerak(l: Layer, catatan: MutableSet<String>): List<Getar> = l.efek.mapNotNull { ef ->
        val n = ef.id.substringAfterLast('.').lowercase()
        val jenis = when {
            "shake" in n || "wiggle" in n || "jitter" in n -> "posisi"
            "swing" in n || "oscillat" in n -> "rotasi"
            "pulse" in n || "zoom" in n || "bounce" in n -> "skala"
            else -> null
        }
        if (jenis == null) {
            catatan.add("Efek '$n' tidak ada padanannya, tidak diterapkan")
            return@mapNotNull null
        }
        fun cari(vararg kunci: String) = ef.angka.entries.firstOrNull { e -> kunci.any { it in e.key } }?.value
        val dasar = when (jenis) { "posisi" -> 30.0; "rotasi" -> 8.0; else -> 0.08 }
        val batas = when (jenis) { "posisi" -> 500.0; "rotasi" -> 90.0; else -> 1.0 }
        val kuat = cari("magnitude", "amplitude", "strength", "mag")?.takeIf { abs(it) <= batas } ?: dasar
        val frek = cari("freq", "speed")?.takeIf { it > 0 && it <= 30 } ?: 6.0
        catatan.add("Efek '$n' ditiru dengan keyframe $jenis (perkiraan, tidak sama persis)")
        Getar(jenis, kuat, frek)
    }

    fun konversi(preset: Preset): Hasil {
        val catatan = LinkedHashSet(preset.peringatan)
        val video = ArrayList<Any?>()
        val teks = ArrayList<Any?>()
        val speeds = ArrayList<Any?>()
        val gambar = LinkedHashMap<String, ByteArray>()
        // tiap track berisi segmen yang tidak saling tumpang tindih
        class Track(val tipe: String) { var akhir = 0L; val segmen = ArrayList<Any?>() }
        val tracks = ArrayList<Track>()
        var lantai = 0

        preset.layers.forEachIndexed { urutan, l ->
            val mulai = l.mulaiMs.coerceAtLeast(0) * 1000
            val durasi = (l.selesaiMs - l.mulaiMs) * 1000
            val detik = durasi / 1_000_000.0
            val matId = id()
            val tipeTrack: String
            if (l.jenis == JenisLayer.TEKS) {
                tipeTrack = "text"
                val isi = l.teks.ifBlank { l.nama }
                val gaya = mapOf(
                    "range" to listOf(0, isi.length), "size" to 12.0,
                    "fill" to mapOf("content" to mapOf("solid" to mapOf("color" to listOf(1.0, 1.0, 1.0))))
                )
                teks.add(mapOf("id" to matId, "type" to "text", "content" to Json.tulis(mapOf("text" to isi, "styles" to listOf(gaya)))))
            } else {
                tipeTrack = "video"
                val warna = if (l.jenis == JenisLayer.SHAPE) l.warna else "#303030"
                val file = "placeholder_${warna.filter { it.isLetterOrDigit() }}.png"
                gambar.getOrPut(file) { pngPolos(preset.lebar.coerceAtMost(2160), preset.tinggi.coerceAtMost(3840), warna) }
                video.add(
                    mapOf(
                        "id" to matId, "type" to "photo", "path" to "$PH/$file", "material_name" to l.nama,
                        "width" to preset.lebar, "height" to preset.tinggi, "duration" to 10_800_000_000L
                    )
                )
                if (l.jenis != JenisLayer.SHAPE) catatan.add("Foto/video diganti gambar abu-abu: pakai 'Ganti' di CapCut")
            }

            val getar = efekGerak(l, catatan)
            val setengahW = preset.lebar / 2.0
            val setengahH = preset.tinggi / 2.0
            val daftarKf = ArrayList<Any?>()

            fun kanal(tipe: String, p: Properti, indeks: Int, jenisGetar: String, fase: Double, ubah: (Double) -> Double): Double {
                val g = getar.filter { it.jenis == jenisGetar }
                fun hitung(t: Double): Double {
                    var v = nilaiPada(p, t, indeks, catatan)
                    g.forEach { v += it.kuat * sin(2 * PI * it.frek * t * detik + fase) }
                    return ubah(v)
                }
                if (p.kf.isNotEmpty() || g.isNotEmpty()) {
                    val titik = waktuSampel(p, detik, preset.fps, g.isNotEmpty()).map { t ->
                        mapOf(
                            "id" to id(), "curveType" to "Line", "graphID" to "", "string_value" to "",
                            "left_control" to mapOf("x" to 0.0, "y" to 0.0), "right_control" to mapOf("x" to 0.0, "y" to 0.0),
                            "time_offset" to (t * durasi).toLong(), "values" to listOf(hitung(t))
                        )
                    }
                    daftarKf.add(mapOf("id" to id(), "material_id" to "", "property_type" to tipe, "keyframe_list" to titik))
                }
                return hitung(0.0)
            }

            val x = kanal("KFTypePositionX", l.posisi, 0, "posisi", 0.0) { (it - setengahW) / setengahW }
            val y = kanal("KFTypePositionY", l.posisi, 1, "posisi", PI / 2) { -(it - setengahH) / setengahH }
            val sx = kanal("KFTypeScaleX", l.skala, 0, "skala", 0.0) { it }
            val sy = kanal("KFTypeScaleY", l.skala, 1, "skala", 0.0) { it }
            val rot = kanal("KFTypeRotation", l.rotasi, 0, "rotasi", 0.0) { it }
            val alpha = kanal("KFTypeAlpha", l.opacity, 0, "opacity", 0.0) { it.coerceIn(0.0, 1.0) }

            val speedId = id()
            speeds.add(mapOf("id" to speedId, "type" to "speed", "mode" to 0, "speed" to 1.0))
            // urutan layer dipertahankan: hanya boleh memakai track di atas layer yang masih tumpang tindih
            var k = (lantai until tracks.size).firstOrNull { tracks[it].tipe == tipeTrack && tracks[it].akhir <= mulai }
            if (k == null) { tracks.add(Track(tipeTrack)); k = tracks.size - 1 }
            val adaBentrok = preset.layers.drop(urutan + 1).any { it.mulaiMs < l.selesaiMs && it.selesaiMs > l.mulaiMs }
            if (adaBentrok) lantai = maxOf(lantai, k + 1)
            tracks[k].akhir = mulai + durasi
            tracks[k].segmen.add(
                mapOf(
                    "id" to id(), "material_id" to matId,
                    "target_timerange" to mapOf("start" to mulai, "duration" to durasi),
                    "source_timerange" to mapOf("start" to 0L, "duration" to durasi),
                    "speed" to 1.0, "volume" to 1.0, "visible" to true, "render_index" to urutan,
                    "extra_material_refs" to listOf(speedId),
                    "clip" to mapOf(
                        "alpha" to alpha, "rotation" to rot, "scale" to mapOf("x" to sx, "y" to sy),
                        "transform" to mapOf("x" to x, "y" to y), "flip" to mapOf("horizontal" to false, "vertical" to false)
                    ),
                    "common_keyframes" to daftarKf
                )
            )
        }

        val draft = mapOf(
            "id" to id(), "name" to preset.nama, "fps" to preset.fps.toDouble(),
            "duration" to preset.durasiMs * 1000, "version" to 360000, "new_version" to "110.0.0",
            "canvas_config" to mapOf("width" to preset.lebar, "height" to preset.tinggi, "ratio" to "original"),
            "platform" to mapOf("app_source" to "cc", "os" to "android"),
            "materials" to mapOf("videos" to video, "texts" to teks, "speeds" to speeds, "audios" to emptyList<Any>()),
            "tracks" to tracks.map { mapOf("id" to id(), "type" to it.tipe, "attribute" to 0, "segments" to it.segmen) }
        )
        return Hasil(draft, gambar, catatan.toList())
    }

    fun namaAman(s: String) = s.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "Preset" }

    /** Tulis satu zip berisi satu folder draft per preset. Mengembalikan daftar peringatan. */
    fun tulisZip(presets: List<Preset>, keluar: OutputStream, progres: (Int) -> Unit = {}): List<String> {
        val semua = ArrayList<String>()
        ZipOutputStream(keluar).use { zip ->
            fun tambah(nama: String, isi: ByteArray) { zip.putNextEntry(ZipEntry(nama)); zip.write(isi); zip.closeEntry() }
            presets.forEachIndexed { i, p ->
                val h = konversi(p)
                val folder = "AM2CC_${i + 1}_${namaAman(p.nama)}"
                val isi = Json.tulis(h.draft).toByteArray()
                tambah("$folder/draft_content.json", isi)
                tambah("$folder/draft_info.json", isi)
                val meta = mapOf(
                    "draft_id" to h.draft["id"], "draft_name" to p.nama, "tm_duration" to p.durasiMs * 1000,
                    "draft_materials" to emptyList<Any>()
                )
                tambah("$folder/draft_meta_info.json", Json.tulis(meta).toByteArray())
                h.gambar.forEach { (n, b) -> tambah("$folder/$n", b) }
                h.peringatan.forEach { semua.add("${p.nama}: $it") }
                progres((i + 1) * 100 / presets.size)
            }
        }
        return semua
    }

    private fun pngPolos(w: Int, h: Int, hex: String): ByteArray {
        // #RRGGBB atau #AARRGGBB
        val rgb = hex.removePrefix("#").takeLast(6).toIntOrNull(16) ?: 0x303030
        val baris = ByteArray(1 + w * 3)
        for (x in 0 until w) {
            baris[1 + x * 3] = (rgb shr 16).toByte()
            baris[2 + x * 3] = (rgb shr 8).toByte()
            baris[3 + x * 3] = rgb.toByte()
        }
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat).use { z -> repeat(h) { z.write(baris) } }
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(tipe: String, data: ByteArray) {
            val t = tipe.toByteArray()
            d.writeInt(data.size); d.write(t); d.write(data)
            d.writeInt(CRC32().apply { update(t); update(data) }.value.toInt())
        }
        val ihdr = ByteArrayOutputStream()
        DataOutputStream(ihdr).apply { writeInt(w); writeInt(h); write(byteArrayOf(8, 2, 0, 0, 0)) }
        chunk("IHDR", ihdr.toByteArray())
        chunk("IDAT", idat.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}

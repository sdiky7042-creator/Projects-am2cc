package com.am2cc.dic.core

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Deteksi jenis file dari ISINYA (bukan ekstensi), lalu baca preset.
 * Struktur XML AM tidak punya dokumentasi resmi; sesuaikan di sini bila preset asli berbeda.
 */
object PresetParser {
    private val RE_LINK = Regex("""https?://[^\s"'<>]+""")

    fun cariLink(teks: String): String? = RE_LINK.find(teks)?.value

    fun bacaTerbatas(masuk: InputStream, batas: Long = MAKS_BYTE, progres: (Long) -> Unit = {}): ByteArray {
        val keluar = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = masuk.read(buf)
            if (n < 0) break
            total += n
            if (total > batas) throw PresetException("File terlalu besar (maksimal 50MB)")
            keluar.write(buf, 0, n)
            progres(total)
        }
        return keluar.toByteArray()
    }

    fun parse(data: ByteArray, namaFile: String): List<Preset> {
        val hasil = try {
            deteksi(data, namaFile, 0)
        } catch (e: PresetException) {
            throw e
        } catch (e: Exception) {
            throw PresetException(PESAN_BUKAN_PRESET)
        } catch (e: StackOverflowError) {
            throw PresetException(PESAN_BUKAN_PRESET)
        }
        if (hasil.isEmpty()) throw PresetException(PESAN_BUKAN_PRESET)
        return hasil
    }

    private fun deteksi(data: ByteArray, nama: String, dalam: Int): List<Preset> {
        if (dalam > 2 || data.size < 4) return emptyList()
        if (data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()) return dariZip(data, dalam)
        if (data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte())
            return deteksi(bacaTerbatas(GZIPInputStream(ByteArrayInputStream(data))), nama, dalam + 1)
        val teks = String(data, Charsets.UTF_8).removePrefix("﻿").trim()
        return when {
            teks.startsWith("<") -> dariXml(teks, nama)
            teks.startsWith("{") || teks.startsWith("[") -> dariJson(Json.baca(teks), nama, 0)
            else -> emptyList()
        }
    }

    /** Isi zip hanya dibaca ke memori, tidak pernah ditulis memakai nama entrinya. */
    private fun dariZip(data: ByteArray, dalam: Int): List<Preset> {
        val hasil = ArrayList<Preset>()
        var sisa = MAKS_BYTE
        var jumlah = 0
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (++jumlah > 2000) break
                val n = e.name.lowercase()
                val cocok = listOf(".xml", ".ampreset", ".preset", ".json", ".zip", ".alight", ".amproj").any { n.endsWith(it) }
                if (e.isDirectory || !cocok) continue
                val isi = bacaTerbatas(zip, sisa)
                sisa -= isi.size
                // satu entri rusak tidak boleh menggagalkan preset lain
                runCatching { deteksi(isi, e.name.substringAfterLast('/'), dalam + 1) }
                    .onSuccess { hasil.addAll(it) }
            }
        }
        return hasil
    }

    // ---------- XML ----------

    private fun Element.anak(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.anak(tag: String): Element? = anak().firstOrNull { it.tagName == tag }

    private fun dariXml(teks: String, nama: String): List<Preset> {
        // tolak DTD (mencegah serangan entity expansion)
        if (teks.contains("<!DOCTYPE", true) || teks.contains("<!ENTITY", true)) return emptyList()
        val f = DocumentBuilderFactory.newInstance()
        val doc = f.newDocumentBuilder().parse(ByteArrayInputStream(teks.toByteArray(Charsets.UTF_8)))
        val akar = doc.documentElement
        val scenes = if (akar.tagName == "scene") listOf(akar) else akar.anak().filter { it.tagName == "scene" }
        return scenes.mapIndexedNotNull { i, s -> bacaScene(s, nama, i) }
    }

    private fun bacaScene(s: Element, namaFile: String, urutan: Int): Preset? {
        val lebar = s.getAttribute("width").toIntOrNull()?.takeIf { it > 0 } ?: 1080
        val tinggi = s.getAttribute("height").toIntOrNull()?.takeIf { it > 0 } ?: 1920
        val fps = s.getAttribute("fps").toDoubleOrNull()?.toInt()?.takeIf { it in 1..120 } ?: 30
        val catatan = LinkedHashSet<String>()
        val layers = ArrayList<Layer>()
        bacaLayers(s, 0L, lebar, tinggi, layers, catatan, 0)
        if (layers.isEmpty()) return null
        val total = s.getAttribute("totalTime").toLongOrNull()?.takeIf { it > 0 } ?: layers.maxOf { it.selesaiMs }
        val nama = s.getAttribute("title").ifBlank { namaFile.substringBeforeLast('.') + " #${urutan + 1}" }
        return Preset(nama, lebar, tinggi, fps, total, layers, catatan.toList())
    }

    private fun bacaLayers(
        induk: Element, geser: Long, w: Int, h: Int,
        keluar: MutableList<Layer>, catatan: MutableSet<String>, dalam: Int
    ) {
        if (dalam > 8) return
        for (e in induk.anak()) {
            if (keluar.size >= 500) { catatan.add("Layer lebih dari 500, sisanya dilewati"); return }
            val tag = e.tagName
            val mulai = geser + (e.getAttribute("startTime").toDoubleOrNull()?.toLong() ?: 0L)
            val selesai = geser + (e.getAttribute("endTime").toDoubleOrNull()?.toLong() ?: 0L)
            val jenis = when (tag) {
                "text" -> JenisLayer.TEKS
                "video" -> JenisLayer.VIDEO
                "image" -> JenisLayer.FOTO
                "shape", "drawing" -> if (e.getAttribute("fillType") == "media") JenisLayer.FOTO else JenisLayer.SHAPE
                "audio" -> { catatan.add("Audio tidak ikut dikonversi, tambahkan lagu di CapCut"); null }
                "nullObj", "camera" -> { catatan.add("Null object/kamera tidak didukung, gerakan parent bisa hilang"); null }
                "embedScene", "group" -> {
                    catatan.add("Grup dibongkar: gerakan/efek milik grup tidak ikut")
                    bacaLayers(e.anak("scene") ?: e, mulai, w, h, keluar, catatan, dalam + 1)
                    null
                }
                "scene" -> { bacaLayers(e, geser, w, h, keluar, catatan, dalam + 1); null }
                else -> null
            } ?: continue
            if (selesai <= mulai) continue
            if (e.getAttribute("parent").isNotEmpty()) catatan.add("Hubungan parent antar layer diabaikan")
            if (jenis == JenisLayer.SHAPE) catatan.add("Shape diganti kotak warna polos")

            val t = e.anak("transform")
            fun prop(namaTag: String, default: List<Double>): Properti {
                val p = t?.anak(namaTag) ?: return Properti(default)
                val kf = p.anak().filter { it.tagName == "kf" }.mapNotNull { k ->
                    val waktu = k.getAttribute("t").toDoubleOrNull() ?: return@mapNotNull null
                    val v = angka(k.getAttribute("v")) ?: return@mapNotNull null
                    Keyframe(waktu, v, k.getAttribute("e").ifBlank { null })
                }.sortedBy { it.t }
                return Properti(angka(p.getAttribute("value")) ?: kf.firstOrNull()?.v ?: default, kf)
            }

            val efek = e.anak().filter { it.tagName == "effect" }.map { ef ->
                val nilai = HashMap<String, Double>()
                for (p in ef.anak().filter { it.tagName == "property" }) {
                    val x = p.getAttribute("value").toDoubleOrNull()
                        ?: p.anak("kf")?.getAttribute("v")?.toDoubleOrNull()
                    if (x != null) nilai[p.getAttribute("name").lowercase()] = x
                }
                Efek(ef.getAttribute("id"), nilai)
            }
            val warna = e.anak("fillColor")?.getAttribute("value").orEmpty()
            keluar.add(
                Layer(
                    nama = e.getAttribute("label").ifBlank { "${jenis.label} ${keluar.size + 1}" },
                    jenis = jenis, mulaiMs = mulai, selesaiMs = selesai,
                    posisi = prop("location", listOf(w / 2.0, h / 2.0)),
                    skala = prop("scale", listOf(1.0, 1.0)),
                    rotasi = prop("rotation", listOf(0.0)),
                    opacity = prop("opacity", listOf(1.0)),
                    teks = e.anak("content")?.textContent?.trim() ?: e.getAttribute("text"),
                    warna = if (warna.startsWith("#")) warna else "#FFFFFF",
                    efek = efek
                )
            )
        }
    }

    private fun angka(s: String): List<Double>? {
        if (s.isBlank()) return null
        val l = s.split(",").map { it.trim().toDoubleOrNull() ?: return null }
        return l.takeIf { x -> x.all { !it.isNaN() && !it.isInfinite() } }
    }

    // ---------- JSON ----------

    /**
     * Menerima: pembungkus yang berisi string XML scene, atau skema sederhana
     * {"name","width","height","duration","layers":[{type,start,end,position|scale|rotation|opacity:[{t,v,e}]}]}
     */
    private fun dariJson(j: Any?, nama: String, dalam: Int): List<Preset> {
        if (dalam > 6) return emptyList()
        return when (j) {
            is String -> if (j.trimStart().startsWith("<") && j.contains("<scene")) dariXml(j.trim(), nama) else emptyList()
            is List<*> -> j.flatMap { dariJson(it, nama, dalam + 1) }
            is Map<*, *> -> {
                val layers = j["layers"] as? List<*>
                if (layers != null) listOfNotNull(skemaSederhana(j, layers, nama))
                else j.values.flatMap { dariJson(it, nama, dalam + 1) }
            }
            else -> emptyList()
        }
    }

    private fun skemaSederhana(m: Map<*, *>, daftar: List<*>, nama: String): Preset? {
        val w = (m["width"] as? Double)?.toInt()?.takeIf { it > 0 } ?: 1080
        val h = (m["height"] as? Double)?.toInt()?.takeIf { it > 0 } ?: 1920
        val layers = daftar.take(500).mapNotNull { x ->
            val l = x as? Map<*, *> ?: return@mapNotNull null
            val jenis = when (l["type"]) {
                "text" -> JenisLayer.TEKS
                "video" -> JenisLayer.VIDEO
                "image", "photo" -> JenisLayer.FOTO
                "shape" -> JenisLayer.SHAPE
                else -> return@mapNotNull null
            }
            val a = (l["start"] as? Double)?.toLong() ?: 0L
            val b = (l["end"] as? Double)?.toLong() ?: return@mapNotNull null
            if (b <= a) return@mapNotNull null
            fun list(v: Any?): List<Double>? = when (v) {
                is Double -> listOf(v)
                is List<*> -> v.map { it as? Double ?: return null }.takeIf { it.isNotEmpty() }
                else -> null
            }
            fun prop(k: String, def: List<Double>): Properti {
                val v = l[k]
                if (v is List<*> && v.firstOrNull() is Map<*, *>) {
                    val kf = v.mapNotNull { q ->
                        val o = q as? Map<*, *> ?: return@mapNotNull null
                        Keyframe(o["t"] as? Double ?: return@mapNotNull null, list(o["v"]) ?: return@mapNotNull null, o["e"] as? String)
                    }.sortedBy { it.t }
                    return Properti(kf.firstOrNull()?.v ?: def, kf)
                }
                return Properti(list(v) ?: def)
            }
            Layer(
                l["name"] as? String ?: jenis.label, jenis, a, b,
                prop("position", listOf(w / 2.0, h / 2.0)), prop("scale", listOf(1.0, 1.0)),
                prop("rotation", listOf(0.0)), prop("opacity", listOf(1.0)),
                teks = l["text"] as? String ?: ""
            )
        }
        if (layers.isEmpty()) return null
        return Preset(
            m["name"] as? String ?: nama.substringBeforeLast('.'), w, h,
            (m["fps"] as? Double)?.toInt()?.takeIf { it in 1..120 } ?: 30,
            (m["duration"] as? Double)?.toLong()?.takeIf { it > 0 } ?: layers.maxOf { it.selesaiMs },
            layers, emptyList()
        )
    }
}

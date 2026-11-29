package com.listingprep.ml

import android.graphics.Bitmap
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.listingprep.data.Item
import kotlinx.coroutines.tasks.await

/** Reads text (brands, model numbers, labels) from photos. On-device. */
object Ocr {
    fun client() = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun linesIn(client: com.google.mlkit.vision.text.TextRecognizer, bmp: Bitmap): List<String> =
        runCatching { client.process(InputImage.fromBitmap(bmp, 0)).await() }
            .getOrNull()?.textBlocks?.flatMap { b -> b.lines.map { it.text.trim() } }.orEmpty()

    fun clean(lines: List<String>): String = lines
        .filter { line ->
            val letters = line.count { it.isLetter() }
            line.length >= 3 && letters >= 2 && line.count { it.isLetterOrDigit() || it == ' ' } >= line.length * 0.8
        }
        .distinctBy { it.lowercase() }
        .take(20)
        .joinToString("\n")
        .take(500)

    suspend fun read(images: List<Bitmap>): String {
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val lines = images.flatMap { bmp ->
                runCatching { client.process(InputImage.fromBitmap(bmp, 0)).await() }
                    .getOrNull()?.textBlocks?.flatMap { b -> b.lines.map { it.text.trim() } }.orEmpty()
            }
            return lines
                .filter { line ->
                    val letters = line.count { it.isLetter() }
                    line.length >= 3 && letters >= 2 && line.count { it.isLetterOrDigit() || it == ' ' } >= line.length * 0.8
                }
                .distinctBy { it.lowercase() }
                .take(20)
                .joinToString("\n")
                .take(500)
        } finally {
            client.close()
        }
    }
}

/** Finds barcodes (EAN/UPC/ISBN, Code 128, …) and QR codes in photos. On-device; no lookup. */
object Codes {
    fun scanner() = BarcodeScanning.getClient()

    suspend fun foundIn(scanner: com.google.mlkit.vision.barcode.BarcodeScanner, bmp: Bitmap): List<String> =
        runCatching { scanner.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrNull().orEmpty().mapNotNull { b ->
            val value = (b.rawValue ?: b.displayValue)?.trim()?.take(300) ?: return@mapNotNull null
            if (value.isEmpty()) null else "${formatName(b.format)}: $value"
        }

    suspend fun read(images: List<Bitmap>): List<String> {
        val scanner = BarcodeScanning.getClient()
        try {
            return images.flatMap { bmp ->
                runCatching { scanner.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrNull().orEmpty()
            }.mapNotNull { b ->
                val value = (b.rawValue ?: b.displayValue)?.trim()?.take(300) ?: return@mapNotNull null
                if (value.isEmpty()) null else "${formatName(b.format)}: $value"
            }.distinct().take(8)
        } finally {
            scanner.close()
        }
    }

    private fun formatName(f: Int) = when (f) {
        Barcode.FORMAT_QR_CODE -> "QR"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_AZTEC -> "Aztec"
        else -> "Barcode"
    }
}

/** The listing prompt and the checks on the AI's answer (Claude and Gemini Nano use the same format). */
object Describer {
    fun prompt(item: Item, ocrText: String, style: String, place: String = "", currency: String = ""): String = buildString {
        appendLine("You write product descriptions for second-hand items on Facebook Marketplace. Look carefully at the photo(s) first, work out what the product is, then write the kind of description a good shop would write for it: what it is, what it's for, its key features and specs, then its condition.")
        appendLine("Don't narrate the photo: never write things like \"This is a black leather wallet\" or \"The image shows\". Write about the product itself.")
        if (style.isNotBlank()) {
            appendLine("WRITING STYLE (the seller's own instructions; follow them for tone, length and wording): ${style.trim().take(800)}")
        }
        appendLine("Only state facts you can see, read below, or reliably know about this exact product. If you can't tell the exact product, describe it by type (for example \"genuine leather bifold wallet\") without inventing a brand or model.")
        appendLine()
        appendLine("FACTS")
        if (item.identity.isNotBlank()) appendLine(
            "WHAT THE ITEM IS (typed by the seller; it is the right product but may be abbreviated or misspelled, " +
                "e.g. \"bose qc45\" = Bose QuietComfort 45; use the correct full product name): ${item.identity.trim().take(200)}"
        )
        appendLine("Condition (from the seller): ${item.condition}")
        if (item.notes.isNotBlank()) appendLine("Seller's notes (true): ${item.notes.trim().take(600)}")
        val qr = item.codes.filter { it.startsWith("QR:") }
        if (qr.isNotEmpty()) appendLine("QR code text: ${qr.joinToString(" | ").take(300)}")
        if (ocrText.isNotBlank()) {
            appendLine("Words printed on the item or its labels (machine-read, may contain mistakes; ignore anything that isn't a real word, brand or model number):")
            appendLine(ocrText)
        }
        if (place.isNotBlank()) appendLine("Seller location: $place (use the spelling and units normal there)")
        appendLine()
        appendLine(if (style.isNotBlank()) "EXAMPLE of the format only (a different item; use the seller's WRITING STYLE, not this tone):" else "EXAMPLE of the format and tone (a different item):")
        appendLine("TITLE: Bose QuietComfort 45 noise cancelling headphones, black")
        appendLine("DESCRIPTION:")
        appendLine("Wireless over-ear headphones with Bose's excellent active noise cancelling and up to 24 hours of battery life. Light and comfortable for long flights, commutes or working from home, with Aware mode when you need to hear what's around you.")
        appendLine("- Bluetooth 5.1, USB-C charging (15 min charge = 3 hours)")
        appendLine("- Includes carry case, USB-C cable and audio cable")
        appendLine("- Fully working, light wear on the headband")
        appendLine("IDENTIFIED: yes")
        appendLine("MSRP: 329")
        appendLine()
        appendLine("Now write the listing for the item in the photo(s), in exactly that format:")
        appendLine("TITLE: under 70 characters; brand and model first if known, then what it is and one key detail")
        appendLine("DESCRIPTION: two or three sentences selling the product (what it is, what it's good for, standout features), then 2 to 5 lines starting with \"- \" (key specs, what's included, condition and any visible wear)")
        appendLine("IDENTIFIED: yes if you know the exact brand and model or title, otherwise no")
        appendLine("MSRP: the product's original retail price when new as a plain number" + (if (currency.isNotBlank()) " in $currency" else "") + ", only if you know this exact product; otherwise unknown")
        appendLine()
        appendLine("Rules: English only. No emojis or hashtags. No prices, pickup or payment details in the title or description. Never invent a brand, model, size or spec.")
        if (style.isNotBlank()) {
            appendLine("Remember the seller's WRITING STYLE: ${style.trim().take(800)}")
        }
    }

    data class Listing(val title: String, val description: String, val identified: Boolean, val msrp: Double? = null)

    /** Splits the model's answer into title, description and whether it knew the product. */
    fun parse(raw: String): Listing {
        val idLine = Regex("""(?im)^\s*IDENTIFIED:\s*(\w+).*$""")
        val msrpLine = Regex("""(?im)^\s*MSRP:\s*(.*)$""")
        val identified = idLine.find(raw)?.groupValues?.get(1)?.lowercase()?.startsWith("y") ?: true
        val msrp = msrpLine.find(raw)?.groupValues?.get(1)
            ?.let { Regex("""[0-9][0-9,]*(\.[0-9]+)?""").find(it)?.value }
            ?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > 0 && it < 1_000_000 }
        // The model always ends with IDENTIFIED/MSRP; if they're missing, the answer was cut off.
        val complete = idLine.containsMatchIn(raw) || msrpLine.containsMatchIn(raw)
        val text = raw.replace("**", "").replace(idLine, "").replace(msrpLine, "").trim()
        val title = Regex("""TITLE:\s*(.+)""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val dIdx = text.indexOf("DESCRIPTION:", ignoreCase = true)
        val description = if (dIdx >= 0) {
            text.substring(dIdx + "DESCRIPTION:".length).trim()
        } else {
            text.lines().filterNot { it.trim().startsWith("TITLE:", ignoreCase = true) }.joinToString("\n").trim()
        }
        return Listing(title.take(100), if (complete) description else trimToLastComplete(description), identified, msrp)
    }

    /** Drops a half-written last sentence or line, so a cut-off answer never ends mid-word. */
    fun trimToLastComplete(text: String): String {
        val t = text.trimEnd()
        if (t.isEmpty() || t.last() in ".!?)\"'") return t
        val lines = t.lines()
        val last = lines.last()
        // "- " detail lines often have no full stop, so they're left alone; a sentence is cut back to its last full stop.
        if (last.trimStart().startsWith("-")) return t
        val stop = t.lastIndexOfAny(charArrayOf('.', '!', '?'))
        return if (stop > t.length / 3) t.substring(0, stop + 1) else t
    }

    /**
     * Catches garbage output: missing parts, repetition loops, made-up "words" and stray
     * symbols. A broken answer is never saved.
     */
    fun looksBroken(l: Listing): Boolean {
        val text = l.title + "\n" + l.description
        if (l.title.length < 4 || l.description.length < 30) return true
        val words = Regex("[A-Za-z]{2,}").findAll(text).map { it.value.lowercase() }.toList()
        if (words.size < 8) return true
        if (words.toSet().size < words.size * 0.35) return true // stuck repeating itself
        val noVowel = words.count { w -> w.length >= 5 && w.none { it in "aeiouy" } }
        if (noVowel > words.size * 0.12) return true
        val odd = text.count { !(it.isLetterOrDigit() || it.isWhitespace() || it in ".,;:!?'\"()-–—/&%+°×#*\u2019") }
        if (odd > text.length * 0.06) return true
        val lines = l.description.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 4 && lines.toSet().size <= lines.size / 2) return true
        return false
    }
}

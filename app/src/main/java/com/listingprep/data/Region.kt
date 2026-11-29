package com.listingprep.data

import java.util.Currency
import java.util.Locale

/** A country or territory, including special administrative regions (Hong Kong SAR, Macao SAR). */
data class Region(val code: String, val name: String, val currency: String, val symbol: String)

object Regions {
    fun of(code: String): Region {
        val locale = Locale("", code)
        val currency = runCatching { Currency.getInstance(locale) }.getOrNull()
        return Region(
            code = code,
            name = locale.getDisplayCountry(Locale.ENGLISH).ifBlank { code },
            currency = currency?.currencyCode.orEmpty(),
            symbol = currency?.getSymbol(Locale.getDefault()).orEmpty(),
        )
    }

    /** "Glasgow, United Kingdom": your area, then the country. */
    fun describe(settings: Settings): String =
        listOf(settings.area.trim(), current(settings).name).filter { it.isNotBlank() }.joinToString(", ")

    /** The region picked in older builds, or the phone's own region. */
    fun current(settings: Settings): Region =
        of(settings.region.ifBlank { Locale.getDefault().country.takeIf { it.length == 2 } ?: "US" })
}

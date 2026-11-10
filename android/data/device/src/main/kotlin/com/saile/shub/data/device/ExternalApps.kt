package com.saile.shub.data.device

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Integrações com apps do aparelho usadas por mais de uma ferramenta. */
object ExternalApps {
    /** Rota de carro até o ponto no Google Maps; sem ele, abre o app de mapas que o aparelho tiver. */
    fun openRoute(context: Context, lat: Double, lon: Double, label: String? = null) {
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=driving"))
            .setPackage("com.google.android.apps.maps")
        val query = if (label.isNullOrBlank()) "$lat,$lon" else "$lat,$lon(${Uri.encode(label)})"
        val any = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$query"))
        runCatching { context.startActivity(maps) }.recoverCatching { context.startActivity(any) }
    }
}

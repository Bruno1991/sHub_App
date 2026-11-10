package com.saile.shub.feature.camera

import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Regras puras dos índices do sFoto (testadas sem Android). */
internal object MediaIndex {
    /** null = conteúdo corrompido (nunca tratar como índice vazio, senão a próxima gravação apaga tudo). */
    fun parse(text: String): JSONObject? = runCatching { JSONObject(text) }.getOrNull()

    /**
     * Remove os dados de captura de mídias que não existem mais (apagadas pelo sistema ao vencer a lixeira ou
     * após a confirmação do usuário). Entradas gravadas a partir de [listedAt] ficam: a mídia pode ter sido salva
     * depois da consulta. Devolve quantas saíram.
     */
    fun prune(all: JSONObject, keep: Set<String>, listedAt: Long): Int {
        val gone = all.keys().asSequence().toList().filter { name ->
            name !in keep && (all.optJSONObject(name)?.optLong(SAVED_AT, 0L) ?: 0L) < listedAt
        }
        gone.forEach { all.remove(it) }
        return gone.size
    }

    /** Data da captura: DATE_TAKEN (ms) gravado pelo app; sem ele, a data de modificação (s). */
    fun captureTime(dateTakenMs: Long, dateModifiedSec: Long): Long = if (dateTakenMs > 0) dateTakenMs else dateModifiedSec * 1000

    const val SAVED_AT = "saved"
}

/**
 * Leitura e gravação atômicas dos índices JSON: se o processo morrer ou o disco encher no meio, o arquivo
 * anterior continua inteiro ([AtomicFile]). Um arquivo ilegível é guardado como "*.corrompido", não sobrescrito.
 */
internal object JsonFiles {
    /** Conteúdo atual, ou null se o arquivo ainda não existe. */
    fun read(file: File): String? = try {
        AtomicFile(file).readFully().decodeToString()
    } catch (e: FileNotFoundException) {
        null
    }

    fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val af = AtomicFile(file)
        val out = af.startWrite()
        try {
            out.write(text.toByteArray())
            af.finishWrite(out)
        } catch (t: Throwable) {
            af.failWrite(out)
            throw t
        }
    }

    /** Tira do caminho um arquivo ilegível, guardando-o para análise. */
    fun quarantine(file: File) {
        val bad = File(file.parentFile, file.name + ".corrompido")
        bad.delete()
        file.renameTo(bad)
    }
}

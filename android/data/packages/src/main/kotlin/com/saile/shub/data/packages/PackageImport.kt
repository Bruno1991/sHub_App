package com.saile.shub.data.packages

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Uma pasta com o pacote de uma região: exatamente o conteúdo de `.data/packages/<uf>/` gerado pelo pipeline. */
interface ImportSource {
    /** Nome → tamanho (bytes) dos arquivos da pasta. */
    fun list(): Map<String, Long>
    fun open(name: String): InputStream
}

/** Pasta comum (testes e, se um dia for preciso, armazenamento local). */
class DirectoryImportSource(private val dir: File) : ImportSource {
    override fun list() = dir.listFiles()?.filter { it.isFile }?.associate { it.name to it.length() } ?: emptyMap()
    override fun open(name: String): InputStream = File(dir, name).inputStream()
}

/** Pasta escolhida no seletor do sistema (SAF, ACTION_OPEN_DOCUMENT_TREE). Só os arquivos do primeiro nível. */
class TreeImportSource(private val context: Context, private val tree: Uri) : ImportSource {
    private val docs: Map<String, Pair<String, Long>> by lazy {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = HashMap<String, Pair<String, Long>>()
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                out[c.getString(1)] = c.getString(0) to (if (c.isNull(2)) -1L else c.getLong(2))
            }
        } ?: throw ImportException("Não foi possível ler a pasta escolhida.")
        out
    }

    override fun list() = docs.mapValues { it.value.second }
    override fun open(name: String): InputStream {
        val id = docs[name]?.first ?: throw ImportException("Arquivo não encontrado na pasta: $name")
        return context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
            ?: throw ImportException("Não foi possível abrir $name")
    }
}

class ImportException(message: String) : IOException(message)

/** O que a pasta traz, já conferido (assinatura, região, arquivos presentes e tamanhos). */
data class ImportPlan(val manifest: RegionManifest, val signature: String, val pending: List<PackageFile>) {
    val pendingBytes: Long get() = pending.sumOf { it.size }
}

/**
 * Importação de dados de uma pasta, sem servidor e sem ativação. Mesma confiança e mesma troca atômica do
 * download: manifesto com a assinatura conferida pela chave embutida; cada arquivo copiado para `.partial`
 * com SHA-256 calculado durante a cópia; só com tudo conferido os arquivos vão para o lugar e o manifesto
 * é gravado por último ([RegionStore.install]).
 */
class PackageImport(private val store: RegionStore, private val verifier: ManifestVerifier) {

    /** Valida a pasta sem copiar nada. Lança [ImportException] ou [ManifestRejectedException] com mensagem clara. */
    fun plan(source: ImportSource): ImportPlan {
        val files = source.list()
        val manifests = files.keys.mapNotNull { MANIFEST.matchEntire(it)?.groupValues?.get(1) }.sorted()
        when {
            manifests.isEmpty() -> throw ImportException(
                "A pasta não tem o arquivo manifest_<uf>.json. Escolha a pasta do pacote da região (a mesma gerada pelo pipeline).",
            )
            manifests.size > 1 -> throw ImportException(
                "A pasta tem mais de uma região (${manifests.joinToString { it.uppercase() }}). Deixe só uma por pasta.",
            )
        }
        val uf = manifests.single()
        val manifestName = "manifest_$uf.json"
        if ("$manifestName.sig" !in files) throw ImportException("Falta o arquivo $manifestName.sig (assinatura) na pasta.")
        val raw = source.open(manifestName).use { it.readBytes() }
        val signature = source.open("$manifestName.sig").use { String(it.readBytes(), Charsets.UTF_8) }.trim()
        if (!verifier.verify(raw, signature)) throw ManifestRejectedException()
        val manifest = runCatching { RegionManifest.parse(raw) }.getOrElse { throw ImportException("Manifesto ilegível: ${it.message}") }
        if (!manifest.region.equals(uf, ignoreCase = true)) {
            throw ImportException("O manifesto é da região ${manifest.region}, mas o arquivo se chama $manifestName.")
        }
        val pending = store.pending(manifest)
        val missing = pending.filter { it.name !in files }
        if (missing.isNotEmpty()) throw ImportException("Faltam arquivos na pasta: ${missing.joinToString { it.name }}.")
        val wrongSize = pending.filter { files[it.name].let { s -> s != null && s >= 0 && s != it.size } }
        if (wrongSize.isNotEmpty()) {
            throw ImportException(
                "Tamanho diferente do manifesto: " +
                    wrongSize.joinToString { "${it.name} (${files[it.name]} bytes; esperado ${it.size})" } +
                    ". Copie a pasta de novo.",
            )
        }
        return ImportPlan(manifest, signature, pending)
    }

    /**
     * Copia, confere e instala. [planned] = resultado de [plan] já feito (para saber o total antes); devolve o plano
     * executado (arquivos copiados em [ImportPlan.pending]).
     */
    suspend fun import(
        source: ImportSource,
        planned: ImportPlan? = null,
        onProgress: (SyncProgress) -> Unit = {},
    ): ImportPlan = withContext(Dispatchers.IO) {
        val plan = planned ?: plan(source)
        val uf = plan.manifest.region
        val partial = store.partialDir(uf)
        // aviso antecipado e aproximado (sem Context para o StorageManager); a cópia falha de qualquer jeito se faltar espaço
        @SuppressLint("UsableSpace") val free = partial.usableSpace
        if (free in 1 until plan.pendingBytes + SPACE_MARGIN) {
            throw ImportException("Espaço insuficiente no celular: precisa de ${plan.pendingBytes / MB + SPACE_MARGIN / MB} MB livres.")
        }
        val total = plan.pending.size
        val parts = plan.pending.map { File(partial, it.name + "." + it.sha256.take(12)) }
        // falha ou cancelamento: apaga as cópias desta importação (a versão instalada continua intacta)
        val staged = try {
            plan.pending.mapIndexed { i, f -> f to copyChecked(source, f, parts[i], i + 1, total, onProgress) }
        } catch (e: Throwable) {
            parts.forEach { it.delete() }
            throw e
        }
        store.install(plan.manifest, plan.signature, staged)
        plan
    }

    /** Copia um arquivo calculando o SHA-256 no caminho; confere tamanho e hash com o manifesto. */
    private suspend fun copyChecked(
        source: ImportSource, f: PackageFile, part: File, index: Int, total: Int, onProgress: (SyncProgress) -> Unit,
    ): File {
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var lastReport = 0L
        onProgress(SyncProgress.Downloading(f, index, total, 0, f.size))
        source.open(f.name).use { input ->
            part.outputStream().buffered(BUFFER).use { out ->
                val buf = ByteArray(BUFFER)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                    done += n
                    if (done - lastReport >= REPORT_EVERY) { lastReport = done; onProgress(SyncProgress.Downloading(f, index, total, done, f.size)) }
                }
            }
        }
        onProgress(SyncProgress.Downloading(f, index, total, done, f.size))
        onProgress(SyncProgress.Verifying(f, index, total))
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (done != f.size || sha != f.sha256) {
            part.delete()
            throw ImportException(
                if (done != f.size) "Arquivo ${f.name} incompleto ($done de ${f.size} bytes). Copie a pasta de novo."
                else "Arquivo ${f.name} não confere com o manifesto (SHA-256 diferente). Copie a pasta de novo.",
            )
        }
        return part
    }

    companion object {
        private val MANIFEST = Regex("^manifest_([a-z]{2})\\.json$")
        private const val BUFFER = 1 shl 20
        private const val REPORT_EVERY = 4L shl 20
        private const val MB = 1024L * 1024L
        private const val SPACE_MARGIN = 50L * MB
    }
}

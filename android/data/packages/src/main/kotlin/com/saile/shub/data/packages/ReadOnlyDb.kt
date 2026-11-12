package com.saile.shub.data.packages

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.Closeable
import java.io.File

/**
 * Banco de pacote (somente leitura) aberto com o SQLite EMBUTIDO no app, e não o do sistema:
 * o SQLite de fábrica varia por fabricante/versão do Android e em vários aparelhos (ex.: Galaxy A23)
 * vem sem o módulo R*Tree usado nos índices espaciais. Com o embutido (3.46, R*Tree + FTS4/5),
 * o comportamento é o mesmo em todos os aparelhos.
 *
 * Uma conexão por banco, protegida por trava (consultas curtas; leitura concorrente não é necessária).
 * Depois de [close] (troca de região ou atualização) as consultas devolvem vazio em vez de falhar: quem ainda tem o
 * estado anterior (sGis, carimbo) só deixa de achar dados, e nada derruba o app. Como o fechamento também pega a
 * trava, uma consulta em andamento nunca é cortada no meio.
 */
internal class ReadOnlyDb(file: File) : Closeable {
    private val conn: SQLiteConnection = BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY)
    private var closed = false

    init {
        // tabelas temporárias e ordenações em memória; o arquivo nunca é escrito
        exec("PRAGMA temp_store = MEMORY")
        exec("PRAGMA cache_size = -16000")   // ~16 MB por banco
    }

    private fun exec(sql: String) = synchronized(this) { conn.prepare(sql).use { it.step() } }

    fun <T> query(sql: String, vararg args: Any?, row: (Row) -> T): List<T> = synchronized(this) {
        if (closed) return emptyList()
        conn.prepare(sql).use { st ->
            bind(st, args)
            val r = Row(st)
            buildList { while (st.step()) add(row(r)) }
        }
    }

    /** Percorre linhas até [row] devolver não-nulo (parada antecipada). */
    fun <T : Any> firstOf(sql: String, vararg args: Any?, row: (Row) -> T?): T? = synchronized(this) {
        if (closed) return null
        conn.prepare(sql).use { st ->
            bind(st, args)
            val r = Row(st)
            while (st.step()) row(r)?.let { return it }
            null
        }
    }

    private fun bind(st: SQLiteStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            val idx = i + 1
            when (a) {
                null -> st.bindNull(idx)
                is String -> st.bindText(idx, a)
                is Int -> st.bindLong(idx, a.toLong())
                is Long -> st.bindLong(idx, a)
                is Double -> st.bindDouble(idx, a)
                is Float -> st.bindDouble(idx, a.toDouble())
                else -> st.bindText(idx, a.toString())
            }
        }
    }

    override fun close() = synchronized(this) {
        if (!closed) {
            closed = true
            conn.close()
        }
    }

    /** Acesso às colunas da linha atual (índice a partir de 0). */
    class Row(private val st: SQLiteStatement) {
        fun long(i: Int) = st.getLong(i)
        fun int(i: Int) = st.getInt(i)
        fun double(i: Int) = st.getDouble(i)
        fun doubleOrNull(i: Int) = if (st.isNull(i)) null else st.getDouble(i)
        fun text(i: Int) = if (st.isNull(i)) "" else st.getText(i)
        fun textOrNull(i: Int) = if (st.isNull(i)) null else st.getText(i)
        fun blobOrNull(i: Int) = if (st.isNull(i)) null else st.getBlob(i)
    }
}

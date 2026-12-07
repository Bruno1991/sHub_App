package com.saile.shub.data.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager

/**
 * Busca de logradouros da camada de endereços (2.9.0, como o localizador do QField): contrato da tabela `logradouro`
 * + `logradouro_fts` com o pipeline, conferido num SQLite real (FTS4), e a ordem/limite dos resultados.
 */
class StreetSearchTest {

    private data class Row(val id: Int, val nome: String, val bairro: String?, val municipio: String?, val lon: Double, val lat: Double)

    private val rows = listOf(
        Row(1, "Avenida Sete de Setembro", "Centro", "Cacoal", -61.447, -11.438),
        Row(2, "Rua Sete", "Jardim Clodoaldo", "Cacoal", -61.450, -11.420),
        Row(3, "Avenida Sete de Setembro", "Centro", "Porto Velho", -63.901, -8.761),
        Row(4, "Rua João Pessoa", "Princesa Isabel", "Cacoal", -61.440, -11.430),
        Row(5, "Rua Joaquim Nabuco", "Centro", "Ji-Paraná", -61.951, -10.877),
        Row(6, "Linha 184", null, "Cacoal", -61.300, -11.500),
        Row(7, "Rua das Flores", "Setor Sete", "Vilhena", -60.130, -12.740),
    )

    /** Banco no formato que o pipeline grava (termos = normalize(nome + bairro + município), FTS4 sem conteúdo). */
    private fun database(withStreets: Boolean = true): Pair<Connection, File> {
        val f = Files.createTempFile("enderecos", ".sqlite").toFile().apply { deleteOnExit() }
        val c = DriverManager.getConnection("jdbc:sqlite:" + f.absolutePath)
        c.createStatement().use { st ->
            st.execute("CREATE TABLE ponto(id INTEGER PRIMARY KEY, nome TEXT, lon REAL, lat REAL)")
            if (withStreets) {
                st.execute("CREATE TABLE logradouro(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, bairro TEXT, municipio TEXT, lon REAL NOT NULL, lat REAL NOT NULL)")
                st.execute("CREATE VIRTUAL TABLE logradouro_fts USING fts4(content=\"\", termos)")
            }
        }
        if (withStreets) {
            val ins = c.prepareStatement("INSERT INTO logradouro VALUES (?, ?, ?, ?, ?, ?)")
            val fts = c.prepareStatement("INSERT INTO logradouro_fts(docid, termos) VALUES (?, ?)")
            for (r in rows) {
                ins.setInt(1, r.id); ins.setString(2, r.nome); ins.setString(3, r.bairro); ins.setString(4, r.municipio)
                ins.setDouble(5, r.lon); ins.setDouble(6, r.lat); ins.executeUpdate()
                fts.setInt(1, r.id); fts.setString(2, Codec.normalize(listOfNotNull(r.nome, r.bairro, r.municipio).joinToString(" "))); fts.executeUpdate()
            }
        }
        return c to f
    }

    /** O que o [AddressDb.searchStreets] faz, com o mesmo SQL, num SQLite da JVM. */
    private fun search(c: Connection, text: String, limit: Int = 25): List<Street> {
        val hasTable = c.createStatement().use { it.executeQuery(AddressDb.HAS_STREETS_SQL).next() }
        if (!hasTable) return emptyList()
        val q = Codec.ftsQuery(text) ?: return emptyList()
        val found = c.prepareStatement(AddressDb.STREETS_SQL).use { st ->
            st.setString(1, q)
            st.setInt(2, limit * StreetSearch.FETCH_FACTOR)
            st.executeQuery().use { rs ->
                buildList { while (rs.next()) add(Street(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4), rs.getDouble(5))) }
            }
        }
        return StreetSearch.rank(found, text, limit)
    }

    @Test
    fun `finds streets by name prefix without accents and returns point, district and municipality`() {
        val (c, _) = database()
        c.use {
            val hits = search(it, "rua joao")
            assertEquals(listOf("Rua João Pessoa"), hits.map { h -> h.name })
            val h = hits.single()
            assertEquals("Princesa Isabel · Cacoal", h.place)
            assertEquals(-11.430, h.lat, 1e-9)
            assertEquals(-61.440, h.lon, 1e-9)
            // prefixo de cada termo, sem acento e sem maiúsculas: "JOÃ" acha João e Joaquim
            assertEquals(setOf("Rua João Pessoa", "Rua Joaquim Nabuco"), search(it, "JOÃ").map { h -> h.name }.toSet())
        }
    }

    @Test
    fun `district and municipality also match, like the qfield locator`() {
        val (c, _) = database()
        c.use {
            val inCacoalCentro = search(it, "centro cacoal")
            assertEquals(listOf("Avenida Sete de Setembro"), inCacoalCentro.map { h -> h.name })
            assertEquals("Cacoal", inCacoalCentro.single().municipality)
            assertEquals(listOf("Linha 184"), search(it, "linha 184").map { h -> h.name })
            assertEquals("Cacoal", search(it, "linha 184").single().place)
        }
    }

    @Test
    fun `order puts the name match first and the limit is respected`() {
        val (c, _) = database()
        c.use {
            val hits = search(it, "sete")
            // nome que começa por "sete"? nenhum; nome com o termo vem antes do que bateu só pelo bairro ("Setor Sete")
            assertEquals(listOf("Rua Sete", "Avenida Sete de Setembro", "Avenida Sete de Setembro", "Rua das Flores"), hits.map { h -> h.name })
            assertEquals("mesmo nome em municípios diferentes: os dois, em ordem", listOf("Cacoal", "Porto Velho"), hits.drop(1).take(2).map { h -> h.municipality })
            assertEquals(2, search(it, "sete", limit = 2).size)
            assertTrue(search(it, "  !!  ").isEmpty())
        }
    }

    @Test
    fun `old database without the street table gives an empty search`() {
        val (c, _) = database(withStreets = false)
        c.use { assertTrue(search(it, "rua joao").isEmpty()) }
    }

    @Test
    fun `rank is pure - exact, prefix, all terms, then other fields, without repeats`() {
        fun s(name: String, district: String? = null, city: String? = "Cacoal") = Street(name, district, city, 0.0, 0.0)
        val rows = listOf(
            s("Rua Dom Pedro II", "Centro"),
            s("Rua Pedro Álvares Cabral"),
            s("Pedro"),
            s("Rua Pedro Álvares Cabral"),          // repetido
            s("Rua das Palmeiras", "Vila Pedro"),  // só pelo bairro
            s("Pedro Teixeira"),
        )
        assertEquals(
            listOf("Pedro", "Pedro Teixeira", "Rua Dom Pedro II", "Rua Pedro Álvares Cabral", "Rua das Palmeiras"),
            StreetSearch.rank(rows, "pedro", 10).map { it.name },
        )
        assertEquals(listOf("Pedro"), StreetSearch.rank(rows, "PEDRO", 1).map { it.name })
        assertEquals("", s("Linha 1", null, null).place)
        assertEquals("Centro", s("Rua A", "Centro", " ").place)
    }
}

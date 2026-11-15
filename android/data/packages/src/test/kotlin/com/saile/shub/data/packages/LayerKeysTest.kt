package com.saile.shub.data.packages

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mesmo contrato do pipeline (tests/test_pipeline.py::test_chave_da_camada_estavel_e_repetidas_numeradas). */
class LayerKeysTest {
    @Test fun `key is the kind and repeated kinds are numbered in id order`() {
        val keys = LayerKeys.fallback(listOf(5 to "switch", 1 to "switch", 2 to "pole", 9 to "switch"))
        assertEquals(mapOf(1 to "switch", 2 to "pole", 5 to "switch-2", 9 to "switch-3"), keys)
    }

    @Test fun `real RO package keeps one key per kind`() {
        val ro = listOf(1 to "capacitor", 2 to "switch", 4 to "pole", 5 to "tx_pole", 6 to "regulator", 7 to "substation",
            8 to "tower", 9 to "transformer", 10 to "span_at", 11 to "span_bt", 12 to "span_mt")
        assertEquals(ro.associate { it }, LayerKeys.fallback(ro))
    }
}

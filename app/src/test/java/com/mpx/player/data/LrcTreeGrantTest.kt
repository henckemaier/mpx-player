package com.mpx.player.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTreeGrantTest {
    private val t = "content://com.android.externalstorage.documents/tree/primary%3ALetras"

    @Test fun comPermissao() = assertTrue(LrcTreeGrant.isGranted(t, listOf("content://x", t)))
    @Test fun semPermissao() = assertFalse(LrcTreeGrant.isGranted(t, listOf("content://x")))
    @Test fun listaVazia() = assertFalse(LrcTreeGrant.isGranted(t, emptyList()))
}

package com.mpx.player.data

/** Lógica PURA: a pasta .lrc (URI de árvore SAF) ainda tem permissão persistida neste aparelho? */
object LrcTreeGrant {
    fun isGranted(tree: String, granted: Collection<String>): Boolean = tree in granted
}

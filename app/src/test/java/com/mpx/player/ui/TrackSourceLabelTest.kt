package com.mpx.player.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackSourceLabelTest {
    @Test fun semBuscaMantemAllTracks() = assertEquals("/all_tracks", trackSourceLabel(""))

    @Test fun apenasEspacosContamComoSemBusca() = assertEquals("/all_tracks", trackSourceLabel("   "))

    @Test fun comBuscaUsaMinusculas() = assertEquals("/busca:null sector", trackSourceLabel("  Null SECTOR "))
}

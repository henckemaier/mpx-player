package com.mpx.player.ui.screens

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.model.EqSettings
import com.mpx.player.ui.theme.LocalLandscape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * 1.8 (Lupa, 360x640 dp): no EQ em retrato o RESET/SAVE ficava com 1 px (espremido pelo
 * Spacer(weight) quando os alvos de 48 dp passaram da altura). Agora o meio rola e o cabeçalho e
 * RESET/SAVE ficam fixos. Sem compose-ui-test no projeto: lê a árvore de semântica pela
 * ViewRootForTest e injeta MotionEvents no ComposeView.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w800dp-h1000dp-mdpi")
class EqScreenShortScreenTest {

    private class Host(val activity: ComponentActivity, val bands: MutableList<Pair<Int, Int>>) {
        val view: ComposeView get() =
            (activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as ComposeView
        val density: Float get() = activity.resources.displayMetrics.density
        val root: SemanticsNode get() = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode
    }

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun host(widthDp: Int, heightDp: Int, landscape: Boolean = false): Host {
        val bands = mutableListOf<Pair<Int, Int>>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            var eq by androidx.compose.runtime.remember { mutableStateOf(EqSettings()) }
            val actions = EqActions(
                toggleOn = {}, preset = {},
                setBand = { b, l -> bands += b to l; eq = eq.copy(levels = eq.levels.toMutableList().also { it[b] = l }) },
                preamp = {}, bass = {}, surround = {}, loudness = {}, reset = {}, save = {},
            )
            CompositionLocalProvider(LocalLandscape provides landscape) {
                Box(Modifier.size(widthDp.dp, heightDp.dp)) { EqScreen(eq, 0, actions) }
            }
        }
        repeat(5) { idle() }
        return Host(activity, bands)
    }

    private fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { all(it) }

    private fun Host.byText(t: String): SemanticsNode = all(root).firstOrNull { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == t } == true
    } ?: error("no '$t' na tela: ${all(root).mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { a -> a.text } }}")

    private fun Host.byDesc(d: String): SemanticsNode = all(root).first { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(d) } == true
    }

    private fun Host.scrollNode(): SemanticsNode? = all(root).firstOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }

    private fun Host.scrollValue(): Float = scrollNode()!!.config[SemanticsProperties.VerticalScrollAxisRange].value()
    private fun Host.scrollMax(): Float = scrollNode()!!.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

    private fun Host.assertButtonsVisible(heightDp: Int, ctx: String) {
        val minPx = 48 * density - 0.5f
        val bottomPx = heightDp * density + 0.5f
        for (label in listOf("RESET", "SAVE PRESET.EQ")) {
            val b: Rect = byText(label).boundsInRoot
            assertTrue("$ctx: $label com altura ${b.height} px < 48 dp ($minPx px)", b.height >= minPx)
            assertTrue("$ctx: $label fora da janela (bottom=${b.bottom}, limite=$bottomPx)", b.bottom <= bottomPx && b.top >= 0f)
        }
    }

    private val trace = mutableListOf<String>()

    private fun Host.drag(x: Float, fromY: Float, toY: Float, steps: Int = 12) {
        val down = SystemClock.uptimeMillis()
        // Dedo de verdade (toolType FINGER, pressão 1): o obtain simples cria toolType UNKNOWN.
        // Como um toque real: raw = coordenada de TELA, x/y = locais da view (o Compose converte o raw).
        val loc = IntArray(2).also { view.getLocationOnScreen(it) }
        trace += "viewOnScreen=${loc.toList()}"
        fun ev(action: Int, y: Float, t: Long): MotionEvent {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { this.x = x + loc[0]; this.y = y + loc[1]; pressure = 1f; size = 1f }
            return MotionEvent.obtain(down, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                .also { it.offsetLocation(-loc[0].toFloat(), -loc[1].toFloat()) }
        }
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, fromY, down)); idle(16)
        for (i in 1..steps) {
            val y = fromY + (toY - fromY) * i / steps
            val handled = view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, y, down + i * 16L)); idle(16)
            trace += "move$i y=$y handled=$handled scroll=${scrollNode()?.let { scrollValue() }}"
        }
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, toY, down + (steps + 1) * 16L)); idle(16)
        repeat(20) { idle() } // termina fling/recomposição
    }

    // ------------------------------------------------------------------ retrato

    @Test fun `tela baixa 360x560 - RESET e SAVE inteiros com 48 dp e dentro da janela, meio rolavel`() {
        val h = host(360, 560)
        h.assertButtonsVisible(560, "360x560")
        assertTrue("o meio precisa rolar em tela baixa (max=${h.scrollMax()})", h.scrollMax() > 0f)
        // Cabeçalho fixo (fora da área rolável): o [ON ] ocupa a altura da barra, no topo.
        assertEquals(0f, h.byText("[ON ]").boundsInRoot.top, 0.5f)
    }

    @Test fun `tela baixa - rolar ate o fim mostra LOUDNESS acima dos botoes e os botoes nao se movem`() {
        val h = host(360, 560)
        val resetBefore = h.byText("RESET").boundsInRoot
        h.scrollNode()!!.config[SemanticsActions.ScrollBy].action!!(0f, 10_000f)
        repeat(5) { idle() }
        assertEquals("rolou ate o fim", h.scrollMax(), h.scrollValue(), 0.5f)
        val loud = h.byText("[ ] LOUDNESS").boundsInRoot
        val reset = h.byText("RESET").boundsInRoot
        assertTrue("LOUDNESS (bottom=${loud.bottom}) acima do RESET (top=${reset.top})", loud.bottom <= reset.top + 0.5f)
        assertEquals("RESET fixo", resetBefore, reset)
        h.assertButtonsVisible(560, "apos rolar")
    }

    @Test fun `tela normal 362x760 - nada rola e o layout e o de antes (conteudo no topo, botoes no rodape)`() {
        val h = host(362, 760)
        h.assertButtonsVisible(760, "362x760")
        assertEquals("nada a rolar em tela normal", 0f, h.scrollMax(), 0.5f)
        val d = h.density
        assertEquals("botoes no rodape", 760 * d, h.byText("RESET").boundsInRoot.bottom, 0.5f)
        assertEquals("cabecalho no topo", 0f, h.byText("[ON ]").boundsInRoot.top, 0.5f)
        // Mesma posição de antes: cabeçalho 48 dp + espaço 10 dp -> fileira de presets em 58 dp.
        assertEquals("presets logo abaixo do cabecalho", 58 * d, h.byText("FLAT").boundsInRoot.top, 0.5f)
    }

    // ------------------------------------------------------------------ gestos

    /**
     * Prova que a banda RECEBE o gesto (nível vai a 12). O "não rola" aqui é fraco: sob o Robolectric
     * nenhum arrasto injetado rola o verticalScroll (ver o teste ignorado abaixo); a prova de que
     * arrastar numa banda NÃO rola é da Lupa no APK.
     */
    @Test fun `arrastar uma banda muda a banda e NAO rola a tela`() {
        val h = host(360, 560)
        val band = h.byDesc("Banda ").boundsInRoot
        h.drag(band.center.x, band.bottom - 4f, band.top + 4f)
        assertTrue("a banda recebeu o gesto (${h.bands})", h.bands.isNotEmpty())
        assertEquals("o nivel subiu ao topo", 12, h.bands.last().second)
        assertEquals("a tela NAO rolou ao arrastar a banda", 0f, h.scrollValue(), 0.5f)
    }

    /**
     * IGNORADO com justificativa (regra do Claude Code: não afrouxar; limite do ambiente -> prova da
     * Lupa no APK). Sob o Robolectric 4.14.1 + Compose BOM 2024.12.01, o arrasto injetado no
     * ComposeView NÃO move o verticalScroll: os MotionEvents chegam (dispatchTouchEvent=true em todos
     * os MOVE), o arrasto passa do touch slop (16 px) e a view está em (0,0) na tela; o scroll fica
     * em 0 mesmo sem overscroll. A banda recebe o mesmo tipo de evento normalmente, e a rolagem pela
     * semântica (ScrollBy) funciona. Causa exata não identificada, sem compose-ui-test no projeto.
     * Prova OBRIGATÓRIA: Lupa, APK final, EQ 360x640 retrato: arrastar com o dedo FORA das bandas
     * rola até o LOUDNESS; arrastar NUMA banda muda a banda e NÃO rola.
     */
    @org.junit.Ignore("Robolectric: arrasto injetado nao move o verticalScroll (ver KDoc); prova da Lupa no APK final")
    @Test fun `arrastar FORA das bandas rola o meio`() {
        val h = host(360, 560)
        val pre = h.byText(":: PREAMP").boundsInRoot
        h.drag(pre.center.x, pre.center.y, pre.center.y - 200 * h.density)
        assertTrue("rolou (valor=${h.scrollValue()}, max=${h.scrollMax()}, inicio=$pre, slop=${android.view.ViewConfiguration.get(h.activity).scaledTouchSlop}, trace=$trace)", h.scrollValue() > 0f)
        assertTrue("nenhuma banda mexeu: ${h.bands}", h.bands.isEmpty())
    }

    @Test fun `semantica das bandas inalterada (descricao, estado, faixa e setProgress)`() {
        val h = host(360, 560)
        val n = h.byDesc("Banda ")
        assertNotNull(n.config.getOrNull(SemanticsProperties.StateDescription))
        val range = n.config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..12f, range.range)
        assertEquals(11, range.steps)
        n.config[SemanticsActions.SetProgress].action!!(9f)
        assertEquals(0 to 9, h.bands.last())
    }

    // ------------------------------------------------------------------ paisagem

    @Test fun `paisagem baixa 640x300 - RESET e SAVE inteiros com 48 dp na coluna direita`() {
        val h = host(640, 300, landscape = true)
        h.assertButtonsVisible(300, "paisagem 640x300")
    }

    /**
     * Paisagem na altura de projeto (360 dp): a coluna ESQUERDA (cabeçalho 48 + presets 48 + info +
     * bandas) passa da altura e rola; os rótulos de frequência ficam alcançáveis rolando. A coluna
     * direita não precisa rolar e os botões ficam no rodapé.
     */
    @Test fun `paisagem 760x360 - botoes no rodape e rotulos das bandas alcancaveis rolando a coluna esquerda`() {
        val h = host(760, 360, landscape = true)
        h.assertButtonsVisible(360, "paisagem 760x360")
        assertEquals(360 * h.density, h.byText("RESET").boundsInRoot.bottom, 0.5f)
        h.assertBandLabelsReachable(360, "paisagem 760x360")
    }

    @Test fun `paisagem baixa 640x300 - rotulos das bandas alcancaveis rolando`() {
        val h = host(640, 300, landscape = true)
        h.assertBandLabelsReachable(300, "paisagem 640x300")
    }

    /** Rola TODAS as áreas roláveis até o fim e confere que o último rótulo de banda cabe na janela. */
    private fun Host.assertBandLabelsReachable(heightDp: Int, ctx: String) {
        all(root).filter { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            .forEach { it.config[SemanticsActions.ScrollBy].action!!(0f, 100_000f) }
        repeat(5) { idle() }
        val last = com.mpx.player.model.EqPresets.freqLabels.last()
        val b = byText(last).boundsInRoot
        assertTrue("$ctx: rotulo '$last' fora da janela apos rolar (bottom=${b.bottom}, limite=${heightDp * density})", b.bottom <= heightDp * density + 0.5f && b.top >= 0f)
    }
}

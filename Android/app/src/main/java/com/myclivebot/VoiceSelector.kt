package com.myclivebot

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch

data class Voz(
    val id: String,
    val nombre: String,
    val idioma: String,
    val sexo: String = "",
    val instalada: Boolean = true
)

private enum class SexoVoz(val etiqueta: String) { F("Femenina"), M("Masculina"), N("Neutra") }

private fun sexoDeVoz(v: Voz): SexoVoz {
    val s = "${v.sexo} ${v.id} ${v.nombre}".lowercase()
    return when {
        Regex("female|femenin|mujer").containsMatchIn(s) -> SexoVoz.F
        Regex("male|masculin|hombre").containsMatchIn(s) -> SexoVoz.M
        else -> SexoVoz.N
    }
}

private class AzarVoz(texto: String) {
    private var h = 2166136261L.toInt()
    init { texto.forEach { h = (h xor it.code) * 16777619 } }
    fun <T> de(lista: List<T>): T {
        h = (h xor (h ushr 13)) * 1274126177
        return lista[((h.toLong() and 0xFFFFFFFFL) % lista.size).toInt()]
    }
}

private val acentosVoz = listOf(
    Color(0xFF8B6CFF), Color(0xFFFF5C8A), Color(0xFF00D1B2),
    Color(0xFFFFB020), Color(0xFF3EA6FF), Color(0xFFFF6B4A), Color(0xFF9BE15D)
)
private fun acentoDeVoz(v: Voz) = AzarVoz(v.id + "color").de(acentosVoz)

/** Compact region mark matching the HTML reference (never render a full language name). */
private fun marcaIdioma(idioma: String, idVoz: String): String {
    val raw = idioma.trim().replace('_', '-')
    val tag = when {
        Regex("(?i)^es[- ]?mx$|méxico|mexico").containsMatchIn(raw) -> "es-MX"
        Regex("(?i)^es[- ]?es$|españa|espana").containsMatchIn(raw) -> "es-ES"
        Regex("(?i)^es[- ]?ar$|argentina").containsMatchIn(raw) -> "es-AR"
        Regex("(?i)^es[- ]?co$|colombia").containsMatchIn(raw) -> "es-CO"
        Regex("(?i)^pt[- ]?br$|portugu[eê]s|br_").containsMatchIn(raw + " " + idVoz) -> "pt-BR"
        Regex("(?i)^en[- ]?us$|ingl[eé]s").containsMatchIn(raw) -> "en-US"
        Regex("(?i)^ko[- ]?kr$|coreano").containsMatchIn(raw) -> "ko-KR"
        Regex("(?i)^ja[- ]?jp$|japon[eé]s").containsMatchIn(raw) -> "ja-JP"
        Regex("(?i)^fr[- ]?fr$|franc[eé]s").containsMatchIn(raw) -> "fr-FR"
        Regex("(?i)^de[- ]?de$|alem[aá]n").containsMatchIn(raw) -> "de-DE"
        Regex("(?i)^it[- ]?it$|italiano").containsMatchIn(raw) -> "it-IT"
        else -> raw
    }
    val region = tag.substringAfter('-', "").uppercase()
    if (region.isNotBlank() && region.length <= 3) return region
    val language = tag.substringBefore('-').lowercase()
    return when (language) {
        "es" -> "ES"; "pt" -> "PT"; "en" -> "EN"; "ko" -> "KR"
        "ja" -> "JP"; "fr" -> "FR"; "de" -> "DE"; "it" -> "IT"
        else -> language.take(2).uppercase().ifBlank { "??" }
    }
}

private data class RasgosVoz(
    val piel: Color, val pelo: Color, val ropa: Color, val estilo: String,
    val audifonos: Boolean, val lentes: Boolean, val barba: Boolean, val sexo: SexoVoz
)

private fun rasgosDeVoz(v: Voz): RasgosVoz {
    val r = AzarVoz(v.id)
    val sexo = sexoDeVoz(v)
    val piel = r.de(listOf(0xFFFFD9B8, 0xFFF1C27D, 0xFFE0AC69, 0xFFC68642, 0xFF8D5524)).let { Color(it) }
    val pelo = r.de(listOf(0xFF1F1A17, 0xFF4A2C1D, 0xFF8C5A2B, 0xFFD9A441, 0xFFB23A48, 0xFF5B4B8A)).let { Color(it) }
    val estilo = r.de(when (sexo) {
        SexoVoz.F -> listOf("largo", "melena", "chongo")
        SexoVoz.M -> listOf("corto", "lado", "picos", "rizos")
        SexoVoz.N -> listOf("melena", "lado", "rizos", "corto")
    })
    val unoDeTres = listOf(true, false, false)
    return RasgosVoz(piel, pelo, acentoDeVoz(v), estilo, r.de(unoDeTres), r.de(unoDeTres), sexo == SexoVoz.M && r.de(unoDeTres), sexo)
}

private fun DrawScope.personajeVoz(r: RasgosVoz, apagar: Float, brazo: Float?, ojos: Float, boca: Float?, cabeceo: Float, respiro: Float) {
    fun tono(color: Color): Color {
        val gris = color.red * .299f + color.green * .587f + color.blue * .114f
        val f = apagar.coerceIn(0f, 1f)
        val k = 1f - f * .4f
        return Color(
            (color.red + (gris - color.red) * f) * k,
            (color.green + (gris - color.green) * f) * k,
            (color.blue + (gris - color.blue) * f) * k,
            color.alpha
        )
    }
    fun oval(x: Float, y: Float, rx: Float, ry: Float, color: Color) =
        drawOval(tono(color), androidx.compose.ui.geometry.Offset(x - rx, y - ry), androidx.compose.ui.geometry.Size(rx * 2, ry * 2))
    fun circle(x: Float, y: Float, radius: Float, color: Color) =
        drawCircle(tono(color), radius, androidx.compose.ui.geometry.Offset(x, y))
    fun path(points: List<Pair<Float, Float>>, color: Color, width: Float) {
        val p = Path().apply {
            moveTo(points.first().first, points.first().second)
            points.drop(1).forEach { lineTo(it.first, it.second) }
        }
        drawPath(p, tono(color), style = Stroke(width, cap = StrokeCap.Round))
    }
    val dark = Color(0xFF222222)
    val sx = size.width / 200f
    val sy = size.height / 240f
    scale(sx, sy, androidx.compose.ui.geometry.Offset.Zero) {
        translate(0f, respiro) {
            if (r.estilo == "largo") {
                drawOval(tono(r.pelo), androidx.compose.ui.geometry.Offset(40f, 22f), androidx.compose.ui.geometry.Size(120f, 165f))
            } else if (r.estilo == "melena") {
                drawOval(tono(r.pelo), androidx.compose.ui.geometry.Offset(45f, 25f), androidx.compose.ui.geometry.Size(110f, 120f))
            } else if (r.estilo == "chongo") circle(100f, 34f, 23f, r.pelo)
            val torso = Path().apply {
                moveTo(28f, 240f)
                cubicTo(30f, 178f, 60f, 156f, 100f, 156f)
                cubicTo(140f, 156f, 170f, 178f, 172f, 240f)
                close()
            }
            drawPath(torso, tono(r.ropa))
            drawRoundRect(tono(r.piel), androidx.compose.ui.geometry.Offset(86f, 132f), androidx.compose.ui.geometry.Size(28f, 36f), androidx.compose.ui.geometry.CornerRadius(12f))
            path(listOf(80f to 160f, 90f to 172f, 110f to 172f, 120f to 160f), Color.White.copy(alpha = .7f), 6f)
            if (brazo != null) {
                path(listOf(156f to 206f, 176f to 188f, 184f to 146f), r.ropa, 24f)
                circle(184f, 136f, 14f, r.piel)
            }
            rotate(cabeceo, androidx.compose.ui.geometry.Offset(100f, 150f)) {
                circle(55f, 102f, 10f, r.piel); circle(145f, 102f, 10f, r.piel)
                oval(100f, 98f, 46f, 50f, r.piel)
                scale(1f, ojos, androidx.compose.ui.geometry.Offset(100f, 99f)) {
                    oval(81f, 99f, 6f, 8f, dark); oval(119f, 99f, 6f, 8f, dark)
                    circle(83f, 96f, 2.5f, Color.White); circle(121f, 96f, 2.5f, Color.White)
                }
                if (r.sexo == SexoVoz.F) {
                    path(listOf(73f to 93f, 67f to 88f), dark, 3f); path(listOf(127f to 93f, 133f to 88f), dark, 3f)
                }
                path(listOf(72f to 83f, 82f to 80f, 90f to 82f), r.pelo, 4f)
                path(listOf(110f to 82f, 120f to 79f, 128f to 83f), r.pelo, 4f)
                circle(68f, 116f, 8f, Color(0x4DFF5C7A)); circle(132f, 116f, 8f, Color(0x4DFF5C7A))
                if (r.barba) {
                    drawOval(tono(r.pelo), androidx.compose.ui.geometry.Offset(61f, 108f), androidx.compose.ui.geometry.Size(78f, 44f))
                }
                if (boca == null) {
                    val smile = Path().apply { moveTo(86f, 122f); quadraticTo(100f, 136f, 114f, 122f) }
                    drawPath(smile, Color(0xFF3A1414), style = Stroke(4f, cap = StrokeCap.Round))
                }
                else scale(1f, boca, androidx.compose.ui.geometry.Offset(100f, 126f)) {
                    oval(100f, 126f, 12f, 11f, Color(0xFF3A1414))
                    oval(100f, 132f, 7f, 3.5f, Color(0xFFFF6B81))
                }
                if (r.lentes) {
                    drawCircle(tono(dark), 14f, androidx.compose.ui.geometry.Offset(81f, 99f), style = Stroke(3f))
                    drawCircle(tono(dark), 14f, androidx.compose.ui.geometry.Offset(119f, 99f), style = Stroke(3f))
                    path(listOf(95f to 99f, 105f to 99f), dark, 3f)
                }
                when (r.estilo) {
                    "corto" -> drawOval(tono(r.pelo), androidx.compose.ui.geometry.Offset(54f, 42f), androidx.compose.ui.geometry.Size(92f, 48f))
                    "picos" -> {
                        val p = Path().apply { moveTo(54f, 88f); lineTo(56f,48f); lineTo(72f,60f); lineTo(82f,28f); lineTo(97f,50f); lineTo(114f,26f); lineTo(122f,52f); lineTo(146f,38f); lineTo(140f,66f); lineTo(148f,90f); close() }
                        drawPath(p, tono(r.pelo))
                    }
                    "rizos" -> listOf(58f to 66f,74f to 52f,92f to 45f,110f to 46f,128f to 53f,142f to 68f).forEach { circle(it.first,it.second,17f,r.pelo) }
                    else -> drawOval(tono(r.pelo), androidx.compose.ui.geometry.Offset(54f, 30f), androidx.compose.ui.geometry.Size(92f, 64f))
                }
                if (r.audifonos) {
                    drawArc(Color.White, 180f, 180f, false, androidx.compose.ui.geometry.Offset(44f, 18f), androidx.compose.ui.geometry.Size(112f, 112f), style = Stroke(8f))
                    drawRoundRect(Color.White, androidx.compose.ui.geometry.Offset(42f,84f), androidx.compose.ui.geometry.Size(17f,32f), androidx.compose.ui.geometry.CornerRadius(8f))
                    drawRoundRect(Color.White, androidx.compose.ui.geometry.Offset(141f,84f), androidx.compose.ui.geometry.Size(17f,32f), androidx.compose.ui.geometry.CornerRadius(8f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectorVoces(
    voces: List<Voz>,
    vozEnUso: String?,
    hablando: Boolean,
    progresoDescarga: (Voz) -> Float?,
    onEscuchar: (Voz) -> Unit,
    onUsar: (Voz) -> Unit,
    onDescargar: (Voz) -> Unit,
    modifier: Modifier = Modifier
) {
    if (voces.isEmpty()) return
    val pager = rememberPagerState(initialPage = voces.indexOfFirst { it.id == vozEnUso }.coerceAtLeast(0)) { voces.size }
    val voz = voces[pager.currentPage.coerceIn(voces.indices)]
    val acento by animateColorAsState(acentoDeVoz(voz), label = "acentoVoz")
    val scope = rememberCoroutineScope()
    val haptica = LocalHapticFeedback.current
    val festejo = remember { Animatable(1f) }
    val t = rememberInfiniteTransition(label = "personajesVoz")
    val giro = t.animateFloat(0f, 360f, infiniteRepeatable(tween(5000, easing = LinearEasing)), label = "giroVoz")
    val ojos = t.animateFloat(1f, 1f, infiniteRepeatable(keyframes { durationMillis = 3500; 1f at 3220; .1f at 3325; 1f at 3500 }), label = "ojosVoz")
    val respiro = t.animateFloat(0f, -3f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "respiroVoz")
    val boca = t.animateFloat(.25f, 1f, infiniteRepeatable(tween(160), RepeatMode.Reverse), label = "bocaVoz")
    val cabeza = t.animateFloat(-4f, 4f, infiniteRepeatable(tween(450), RepeatMode.Reverse), label = "cabezaVoz")
    val onda = t.animateFloat(0f, 6.283f, infiniteRepeatable(tween(700, easing = LinearEasing)), label = "ondaVoz")
    LaunchedEffect(pager.currentPage) { haptica.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(300.dp).drawBehind {
                drawRect(Brush.radialGradient(listOf(acento.copy(alpha = .45f), Color.Transparent), center = androidx.compose.ui.geometry.Offset(size.width / 2, size.height * .52f), radius = size.width * .55f))
                val center = androidx.compose.ui.geometry.Offset(size.width / 2, 152.dp.toPx())
                rotate(giro.value, center) {
                    drawCircle(Brush.sweepGradient(listOf(Color.Transparent, acento, Color.White, Color.Transparent, Color.Transparent, acento, Color.Transparent), center), 110.dp.toPx(), center, style = Stroke(4.dp.toPx()))
                }
                val base = androidx.compose.ui.geometry.Offset(size.width / 2, size.height - 22.dp.toPx())
                scale(1f, .2f, base) {
                    drawCircle(Color(0xAA000000), 100.dp.toPx(), base)
                    drawCircle(acento, 100.dp.toPx(), base, style = Stroke(5.dp.toPx()))
                    drawCircle(Color(0x88FFFFFF), 82.dp.toPx(), base, style = Stroke(6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(30f,30f), giro.value * 2)))
                }
            }
        ) {
            Text(marcaIdioma(voz.idioma, voz.id), modifier = Modifier.align(Alignment.TopCenter), style = TextStyle(color = Color(0x22FFFFFF), fontSize = 130.sp, fontWeight = FontWeight.ExtraBold, drawStyle = Stroke(3f)))
            HorizontalPager(
                state = pager,
                pageSize = PageSize.Fixed(180.dp),
                contentPadding = PaddingValues(horizontal = (maxWidth - 180.dp) / 2),
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = voces[page]
                val rasgos = remember(item) { rasgosDeVoz(item) }
                val selected = page == pager.currentPage
                val saludo = remember { Animatable(0f) }
                LaunchedEffect(selected) {
                    if (selected) repeat(3) { saludo.animateTo(18f, tween(350)); saludo.animateTo(0f, tween(350)) }
                    else saludo.snapTo(0f)
                }
                Box(
                    Modifier.width(180.dp).fillMaxHeight().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        scope.launch { pager.animateScrollToPage(page) }
                    },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Canvas(Modifier.padding(bottom = 20.dp).size(180.dp, 216.dp).graphicsLayer {
                        val x = pager.currentPage - page + pager.currentPageOffsetFraction
                        val d = abs(x).coerceAtMost(1.3f)
                        rotationY = x.coerceIn(-1f,1f) * 35f
                        scaleX = 1f - d * .3f
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(.5f,.9f)
                        cameraDistance = 12f * density
                        if (selected) translationY = -30.dp.toPx() * sin(festejo.value * Math.PI.toFloat())
                    }) {
                        val x = pager.currentPage - page + pager.currentPageOffsetFraction
                        val activeTalking = selected && hablando
                        personajeVoz(rasgos, abs(x).coerceAtMost(1f), if (selected) saludo.value else null, if (selected) ojos.value else 1f, if (activeTalking) boca.value else null, if (activeTalking) cabeza.value else 0f, if (selected) respiro.value else 0f)
                    }
                }
            }
            if (hablando) Text("¡Hola! Soy ${voz.nombre}, yo leeré tu chat.", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.TopCenter).background(Color.White, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 9.dp))
        }
        AnimatedContent(targetState = voz, transitionSpec = { (slideInVertically { it / 3 } + fadeIn()) togetherWith fadeOut(tween(90)) }, label = "fichaVoz") { v ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(v.nombre, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val lang = java.util.Locale.forLanguageTag(v.idioma).getDisplayName(java.util.Locale("es")).replaceFirstChar { it.uppercase() }
                    EtiquetaVoz(lang, acentoDeVoz(v), Color.Black)
                    EtiquetaVoz(sexoDeVoz(v).etiqueta, Color.Black, Color.White)
                }
            }
        }
        Text("${pager.currentPage + 1} de ${voces.size}, desliza para ver más", color = Color(0xFF8E8E93), fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
            val step = 8.dp.toPx()
            val x0 = (size.width - 18 * step) / 2
            repeat(19) { i ->
                val height = if (hablando) 4.dp.toPx() + 20.dp.toPx() * abs(sin(onda.value + i * .9f)) else 4.dp.toPx()
                drawRoundRect(if (hablando) acento else Color(0xFF333333), androidx.compose.ui.geometry.Offset(x0 + i * step - 2.dp.toPx(), (size.height - height) / 2), androidx.compose.ui.geometry.Size(4.dp.toPx(), height), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).drawWithContent {
                drawContent()
                val p = festejo.value
                if (p < 1f) repeat(26) { i ->
                    val a = i / 26f * 6.283f
                    val d = (60 + (i * 37) % 70).dp.toPx() * p
                    drawRect((if (i % 3 == 0) Color.White else acentosVoz[i % 7]).copy(alpha = 1f - p), androidx.compose.ui.geometry.Offset(size.width * .75f + cos(a) * d, size.height / 2 + sin(a) * d), androidx.compose.ui.geometry.Size(8.dp.toPx(), 8.dp.toPx()))
                }
            },
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BotonVoz("▶ Escuchar", Modifier.weight(1f)) { if (voz.instalada) onEscuchar(voz) }
            val progress = progresoDescarga(voz)
            val inUse = voz.instalada && voz.id == vozEnUso
            BotonVoz(
                texto = when { progress != null -> "${(progress * 100).toInt()}%"; !voz.instalada -> "⬇ Descargar"; inUse -> "✓ En uso"; else -> "Usar esta voz" },
                modifier = Modifier.weight(1f),
                fondo = if (progress != null) Color(0xFF555555) else if (inUse) Color.Black else Color.White,
                color = if (inUse) Color.White else Color.Black,
                borde = if (inUse) acento else Color.Transparent,
                progreso = progress
            ) {
                if (progress != null) return@BotonVoz
                if (!voz.instalada) onDescargar(voz)
                else {
                    onUsar(voz)
                    scope.launch { festejo.snapTo(0f); festejo.animateTo(1f, tween(750, easing = LinearOutSlowInEasing)) }
                }
            }
        }
    }
}

@Composable
private fun EtiquetaVoz(texto: String, fondo: Color, color: Color) {
    Text(texto, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.background(fondo, CircleShape).border(1.dp, if (fondo == Color.Black) Color(0xFF333333) else fondo, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp))
}

@Composable
private fun BotonVoz(texto: String, modifier: Modifier = Modifier, fondo: Color = Color.Black, color: Color = Color.White, borde: Color = Color(0xFF333333), progreso: Float? = null, onClick: () -> Unit) {
    Box(modifier.height(52.dp).clip(CircleShape).background(fondo).drawBehind { if (progreso != null) drawRect(Color.White, size = androidx.compose.ui.geometry.Size(size.width * progreso.coerceIn(0f,1f), size.height)) }.border(1.dp, borde, CircleShape).clickable(enabled = progreso == null, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(texto, color = color, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
    }
}

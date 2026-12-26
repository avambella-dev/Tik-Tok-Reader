package com.myclivebot

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

private val RubikBlack = FontFamily(Font(R.font.rubik_black, FontWeight.Black))

private data class IntroPath(val path: Path, val bounds: Rect)

private val EaseOutCss = CubicBezierEasing(0f, 0f, .58f, 1f)
private val EaseInOutCss = CubicBezierEasing(.42f, 0f, .58f, 1f)
private val EaseInCss = CubicBezierEasing(.42f, 0f, 1f, 1f)
private val Caer = CubicBezierEasing(.2f, .9f, .3f, 1.2f)
private val Pop = CubicBezierEasing(.3f, 1.6f, .5f, 1f)
private val Subir = CubicBezierEasing(.2f, .8f, .2f, 1.2f)

@Composable
internal fun IntroAnimation(appLista: Boolean, onTerminado: () -> Unit) {
    var ms by remember { mutableLongStateOf(0L) }
    var salida by remember { mutableFloatStateOf(0f) }
    var quieto by remember { mutableStateOf(false) }
    var audioFinalizado by remember { mutableStateOf(false) }
    var audioIniciado by remember { mutableStateOf(false) }
    val contexto = LocalContext.current

    val partes by produceState<List<IntroPath>>(initialValue = emptyList()) {
        try {
            // Parse all seven original SVG paths off the main thread and publish
            // them together, so the animation never starts with missing pieces.
            value = withContext(Dispatchers.Default) {
                listOf(DIADEMA, VASO_IZQ, VASO_DER, ALMOHADA_IZQ, ALMOHADA_DER, ONDA, LIVE)
                    .map(::trazo)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            // The startup timeout below remains the final safety fallback.
        }
    }

    DisposableEffect(contexto, partes.size >= 7) {
        var disposed = false
        var released = false
        val player = if (partes.size >= 5) MediaPlayer() else null

        fun releasePlayer() {
            if (!released) {
                released = true
                player?.let { runCatching { it.release() } }
            }
        }

        if (player != null) {
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                val descriptor = contexto.resources.openRawResourceFd(R.raw.intro_sonido)
                try {
                    player.setDataSource(
                        descriptor.fileDescriptor,
                        descriptor.startOffset,
                        descriptor.length
                    )
                } finally {
                    descriptor.close()
                }
                player.setVolume(.7f, .7f)
                player.setOnPreparedListener { prepared ->
                    if (!disposed && !released) {
                        runCatching {
                            prepared.start()
                            audioIniciado = true
                        }.onFailure {
                            audioFinalizado = true
                            releasePlayer()
                        }
                    }
                }
                player.setOnCompletionListener {
                    audioFinalizado = true
                    releasePlayer()
                }
                player.setOnErrorListener { _, _, _ ->
                    audioFinalizado = true
                    releasePlayer()
                    true
                }
                player.prepareAsync()
            } catch (_: Exception) {
                audioFinalizado = true
                releasePlayer()
            }
        }

        onDispose {
            disposed = true
            player?.let { runCatching { if (it.isPlaying) it.stop() } }
            releasePlayer()
        }
    }
    val lista by rememberUpdatedState(appLista)
    val terminar by rememberUpdatedState(onTerminado)

    LaunchedEffect(Unit) {
        // Start as soon as the five headset paths are ready; the waveform
        // continues parsing off the main thread and is drawn when available.
        val rutasIniciales = withTimeoutOrNull(8000L) {
            snapshotFlow { partes.size }.first { it >= 7 }
            true
        } ?: false
        if (!rutasIniciales) {
            // A parsing fallback may skip the vector animation, but it must
            // never uncover an uncomposed Home screen.
            snapshotFlow { lista }.first { it }
            salida = 1f
            terminar()
            return@LaunchedEffect
        }
        if (coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor == 0f) {
            quieto = true
            ms = 2000L
            snapshotFlow { lista }.first { it }
            salida = 1f
            terminar()
            return@LaunchedEffect
        }

        // The animation clock starts immediately. The waveform keeps pulsing
        // while Home composes; the exit only begins after Home, audio and SVG
        // assets are all ready, preserving the original visual timings.
        // Start the visual clock with the audio when preparation succeeds.
        // A bounded fallback prevents a broken media decoder from blocking the intro.
        withTimeoutOrNull(3000L) {
            snapshotFlow { audioIniciado || audioFinalizado }.first { it }
        }
        val cero = withFrameMillis { it }
        var inicioSalida = -1L
        while (salida < 1f) {
            ms = withFrameMillis { it } - cero
            val puedeSalir = lista && ms >= 1700L && partes.size >= 7 && audioFinalizado
            if (inicioSalida < 0L && puedeSalir) inicioSalida = ms
            if (inicioSalida >= 0L) {
                salida = ((ms - inicioSalida) / 300f).coerceIn(0f, 1f)
            }
        }
        terminar()
    }

    val anchoPantalla = LocalConfiguration.current.screenWidthDp
    val tamano = (anchoPantalla * .095f).coerceIn(30f, 40f).sp
    val estilo = remember(tamano) {
        TextStyle(
            color = Color.White,
            fontFamily = RubikBlack,
            fontWeight = FontWeight.Black,
            fontSize = tamano,
            letterSpacing = (-0.5).sp
        )
    }
    val caracteresTitulo = remember {
        "Tik Tok Reader".mapIndexed { index, character ->
            index to if (character == ' ') "\u00A0" else character.toString()
        }
    }

    val rutasDibujo = partes.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val e = EaseInCss.transform(salida)
                alpha = 1f - e
                scaleX = 1f + .06f * e
                scaleY = scaleX
            }
            .background(Color.Black),
        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(
            Modifier
                .width((anchoPantalla * .58f).coerceAtMost(240f).dp)
                .aspectRatio(3612f / 2950f)
        ) {
            if (rutasDibujo.size >= 5) {
                val k = size.width / 3612f
                withTransform({
                    scale(k, k, Offset.Zero)
                    translate(-240f, -560f)
                }) {
                    val (diadema, vasoIzq, vasoDer, padIzq, padDer) = rutasDibujo
                    val d = fase(ms, 0, 500, Caer)
                    pieza(diadema, alfa = d, dy = -.35f * (1 - d), escala = .9f + .1f * d)

                    val v = fase(ms, 200, 450, EaseOutCss)
                    pieza(vasoIzq, alfa = v, dx = -1.8f * (1 - v))
                    pieza(vasoDer, alfa = v, dx = 1.8f * (1 - v))

                    val a = fase(ms, 320, 450, EaseOutCss)
                    pieza(padIzq, alfa = a, dx = -1.8f * (1 - a))
                    pieza(padDer, alfa = a, dx = 1.8f * (1 - a))

                    if (rutasDibujo.size >= 6) {
                        val onda = rutasDibujo[5]
                        val caja = onda.bounds
                        val dibujo = fase(ms, 550, 550, EaseOutCss)
                        var latido = 0f
                        if (!quieto && ms > 1150) {
                            val n = (ms - 1150) / 450f
                            val vuelta = n.toInt()
                            val x = if (vuelta % 2 == 0) n - vuelta else 1f - (n - vuelta)
                            latido = EaseInOutCss.transform(x)
                        }
                        withTransform({ scale(1f, 1f - .4f * latido, caja.center) }) {
                            clipRect(caja.left, caja.top, caja.left + caja.width * dibujo, caja.bottom) {
                                drawPath(onda.path, Color.White)
                            }
                        }
                    }

                    if (rutasDibujo.size >= 7) {
                        val l = fase(ms, 1000, 400, Pop)
                        pieza(rutasDibujo[6], alfa = l, escala = l)
                    }
                }
            }
        }

        Row {
            caracteresTitulo.forEach { (i, caracter) ->
                BasicText(
                    text = caracter,
                    style = estilo,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer {
                        val p = fase(ms, 900L + i * 30L, 400, Subir)
                        alpha = p.coerceIn(0f, 1f)
                        translationY = 28.dp.toPx() * (1 - p)
                        scaleX = .8f + .2f * p
                        scaleY = scaleX
                    }
                )
            }
        }
    }
}

private fun fase(ms: Long, inicio: Long, duracion: Int, curva: Easing): Float =
    curva.transform(((ms - inicio) / duracion.toFloat()).coerceIn(0f, 1f))

private fun trazo(datos: String): IntroPath {
    val path = PathParser().parsePathString(datos).toPath().apply {
        fillType = PathFillType.EvenOdd
    }
    return IntroPath(path, path.getBounds())
}

private fun DrawScope.pieza(path: IntroPath, alfa: Float, dx: Float = 0f, dy: Float = 0f, escala: Float = 1f) {
    val caja = path.bounds
    withTransform({
        translate(dx * caja.width, dy * caja.height)
        scale(escala, escala, caja.center)
    }) {
        drawPath(path.path, Color.White, alpha = alfa.coerceIn(0f, 1f))
    }
}
private const val DIADEMA = "M2925.5 3403.6C2947.9 3349.1 2962.6 3291.8 2976.8 3234.8C3028.9 3025.3 3051.1 2808.7 3040.3 2592.4C3038 2545.4 3036.4 2497 3027.7 2450.6L3048.3 2453.9C3043.6 2274.3 2983.2 2101.6 2889 1950C2779.6 1774.2 2611.6 1637.7 2421.2 1559.1C1946.2 1363.2 1406.9 1569.4 1165 2019C1090.7 2157.1 1056.2 2302.2 1042.4 2457.4L1065.6 2450.6C1031.9 2716.7 1055.1 2992.8 1120.8 3251.7C1133.9 3303.1 1150.4 3353.2 1166.4 3403.7C1095.1 3407.2 1035.7 3404.5 981.3 3351.4C930.8 3302 915 3228.8 899.5 3162.5C893.3 3136.3 886.2 3110.5 880.8 3084.1C859.2 2979 850.5 2870.8 850.4 2763.4C850.4 2720.1 850.1 2675.7 856.6 2632.7C860.4 2607.7 868.3 2582.6 881.6 2560.9C887.1 2551.8 914.4 2522.7 915.4 2516.9C917.8 2502.3 915.8 2485.8 916.1 2471C916.6 2447.5 918.5 2423.5 920.8 2400.2C929.8 2310 948.8 2220.6 976.7 2134.5C1097 1762.6 1419.4 1473.2 1798.2 1384.9C1915.9 1357.4 2037.4 1353.1 2157.6 1363.4C2476.4 1391 2773.4 1568.6 2960.9 1826.6C3067.7 1973.4 3145.2 2162.4 3167.6 2342.5C3172.5 2382.1 3176.5 2422 3178.5 2461.9C3179.4 2480.1 3176.1 2501 3179.7 2518.8C3181.1 2525.8 3205.4 2551.4 3211.1 2560.8C3226.8 2586.9 3234.2 2615.4 3239 2645.3C3244.9 2682.1 3243.9 2722.8 3243.9 2760.1C3243.9 2895.2 3226 3024.3 3196.4 3155.6C3186 3201.8 3175.3 3249.4 3155.2 3292.6C3145.1 3314.2 3131.2 3334.4 3114.1 3351.1C3086.9 3377.6 3045.9 3399.1 3007.8 3403.6C2980.5 3406.8 2952.9 3404.4 2925.5 3403.6Z"
private const val VASO_IZQ = "M1328.5 3442.5C1297.7 3446.4 1259.8 3430 1241.1 3405.4C1218.6 3375.8 1209.9 3330.6 1199.4 3295.4C1144.8 3111.4 1117 2912.3 1115.7 2719.8C1115.3 2662.3 1116.5 2605.3 1119.6 2547.9C1121.6 2509.7 1120.1 2464.3 1137.2 2429.1C1148.9 2405 1174.2 2387.2 1199.1 2379.3C1223.8 2371.4 1251.3 2374 1274.7 2385C1306.9 2400 1329.6 2427.5 1338.9 2461.6C1347.1 2491.4 1338.5 2560.6 1336.8 2594.2C1335 2631.8 1335.8 2669.6 1335.9 2707.2C1336.3 2830.6 1350.2 2954.4 1372.7 3075.4C1380.5 3117.8 1390.1 3160 1400.7 3201.7C1411.8 3245.9 1439.2 3304.9 1431.5 3349.5C1422.9 3399.4 1376.9 3436.5 1328.5 3442.5Z"
private const val VASO_DER = "M2776.5 3442.5C2717.6 3447.4 2668.1 3395.1 2661.1 3340.3C2656.5 3304 2681.1 3243.8 2691.2 3207.1C2702.4 3166.9 2710.9 3125.6 2719.3 3084.8C2743.9 2965.3 2756.1 2842.1 2759.6 2719.9C2761.3 2663.2 2757.9 2606.7 2756 2550.1C2755 2520.1 2748.8 2490.2 2756.7 2460.6C2765.2 2428.3 2788.2 2398.4 2819.2 2384.7C2871.5 2361.7 2935.9 2382.2 2959.1 2436.6C2970.8 2464.3 2970.2 2497.4 2972.5 2527C2977.2 2587.2 2980.1 2647.3 2979.9 2707.7C2979.1 2903 2947.3 3098.3 2896.7 3286C2886.4 3324.5 2878.1 3369.3 2854.3 3402.2C2836.2 3427.2 2806.7 3440 2776.5 3442.5Z"
private const val ALMOHADA_IZQ = "M790.3 2678.6C785.3 2722.1 786.2 2767.2 787.6 2810.9C791.2 2925.2 805 3037.9 831.4 3148.9C838.9 3180.6 845.8 3213.9 858.6 3243.9C823.4 3230.8 795 3210.1 773.4 3179C707.2 3083.7 686.3 2856.8 732.9 2750.6C745.9 2721.1 765.9 2699.2 790.3 2678.6Z"
private const val ALMOHADA_DER = "M3235.7 3243.8C3245.9 3214.9 3253.3 3185.1 3260.7 3155.3C3299.2 2999.9 3312.5 2838.9 3303.4 2678.7C3332.3 2702.7 3354.6 2731.3 3367.4 2766.9C3407.9 2880.7 3384.1 3106.8 3302.9 3199.5C3284.3 3220.7 3261.8 3234.2 3235.7 3243.8Z"
private const val ONDA = "M1997.4 2412C1996.3 2413.8 1994.6 2414.8 1993.6 2416.8C1990.9 2422.6 1992.1 2431.4 1991.2 2437.7C1986.8 2470.7 1983.4 2503.8 1979 2536.8C1961.2 2669.4 1947.3 2802.5 1929.1 2935.1C1922.1 2985.6 1916.2 3036.1 1908.4 3086.4C1902.6 3123.9 1896.9 3163.5 1879 3197.5C1863.2 3227.5 1825.8 3232.7 1803.3 3206.8C1766.8 3164.8 1752.5 3012.9 1743.3 2953.8C1734.8 2899.3 1726.6 2844.6 1716.9 2790.3C1712.6 2766.3 1707.1 2715.5 1696.1 2696.3C1684.4 2714.3 1674.1 2763.8 1667.3 2787C1659.7 2812.5 1652.5 2839.1 1638.8 2862.2C1607.1 2915.3 1555.8 2915 1500.9 2915C1472.4 2915 1443.8 2914.6 1415.3 2914.7L1406.5 2844.2C1427.6 2844.7 1551.7 2847.4 1562.5 2842.9C1618.1 2819.5 1613.4 2603.7 1685.7 2592.1C1707.3 2588.7 1725.8 2595.2 1738.8 2613.2C1768.4 2654.3 1776.3 2746.8 1784.8 2797.7C1796.4 2866.5 1807 2935.6 1819.2 3004.3C1823.3 3027.5 1826.9 3072.2 1837.3 3091.3C1841.8 3080.3 1842.7 3068.2 1844.7 3056.4C1849.2 3029.1 1852.9 3001.8 1856.6 2974.4C1876.9 2826.4 1892.3 2677.7 1911.4 2529.5C1916.5 2489.5 1921.8 2449.7 1927.3 2409.8C1933 2368.5 1938.9 2326.5 1952.9 2287.1C1959.3 2269 1968.8 2253.2 1987.1 2246C2027.5 2230 2047.9 2289.1 2052 2317.8C2053.7 2329.9 2057.2 2341.9 2059.3 2354C2063.9 2381.5 2067.6 2409.3 2071.2 2437C2080.5 2508.6 2085.8 2580.9 2092.2 2652.8C2102.3 2766.9 2113.8 2880.9 2123.5 2995.1C2129.6 3066.7 2135.2 3138.5 2143 3210C2146 3237.4 2145.2 3267.4 2153.2 3293.7C2165.4 3273.2 2169.2 3209.6 2172.8 3183.2C2191.5 3044.1 2206.8 2904.5 2227.2 2765.5C2235.8 2706.7 2240.4 2619.2 2265.2 2566.3C2273.7 2548.2 2289.6 2531.6 2310.7 2531.1C2346.6 2530.4 2356.2 2567.9 2366.1 2594.8C2379.9 2632.3 2386.1 2691.1 2392.7 2731.7C2403.3 2797.3 2415.5 2862.8 2427.2 2928.2C2431.5 2952 2435.4 2996.1 2446 3016C2460.2 2998.4 2465 2967.2 2473.3 2945.7C2482.2 2922.7 2490.6 2899.8 2506 2880.1C2535.5 2842.6 2580.9 2844.1 2624 2844.3C2645.4 2844.4 2666.8 2844.4 2688.2 2844.2L2679.1 2913.5C2652.4 2915 2577.3 2908.5 2559 2922.6C2547.3 2931.6 2543.5 2950.8 2539.2 2964.2C2526.4 3004.3 2500.3 3111.2 2448.1 3111.9C2435 3112.1 2422.3 3108 2412.4 3099.3C2381.4 3072.5 2372.1 3004.5 2364.7 2965.4C2350.6 2889.9 2339.1 2813.9 2324.8 2738.4C2320.8 2717.3 2320.8 2691.2 2309.9 2672.5C2303.4 2692.9 2302.2 2715.5 2299.1 2736.8C2293.4 2776.6 2288.6 2816.6 2283.1 2856.5C2264.5 2993.7 2249.5 3131.4 2228.6 3268.3C2221.6 3314.3 2216 3381.8 2194.5 3422.6C2181.9 3446.5 2155.6 3462.7 2130 3445.8C2116.6 3437 2108.1 3420.9 2104.2 3405.7C2088.2 3343.1 2081.7 3278.7 2075.2 3214.5C2069.6 3158.8 2064 3103.2 2059.5 3047.4C2049 2919.3 2034.5 2791.5 2024.4 2663.3C2020 2607.2 2014.1 2551.2 2008.5 2495.2C2005.8 2468.4 2006.4 2437.4 1997.4 2412Z"
private const val LIVE = "M3594.5 1026.5C3553.3 1030.8 3502.7 1027.2 3460.5 1027.2C3369.2 1027.2 3277.8 1027.1 3186.5 1027.3C3117.1 1027.4 3047.8 1027.3 2978.4 1027.3C2939.1 1027.3 2897.3 1031.3 2858.7 1023.3C2811.8 1013.6 2769.8 987.8 2739.7 950.5C2700.4 902 2685.2 833.2 2703.2 773.1C2722.5 709.1 2765.5 657.3 2829.1 632.8C2866.3 618.5 2905.1 620.1 2944.4 620.1C2974.7 620.1 3005 620.1 3035.4 620.1C3130.7 620.1 3226.1 620.3 3321.4 620.1C3374.1 620.1 3426.8 620.1 3479.5 620.1C3538.4 620.1 3601.6 612.7 3656.9 636.9C3852 722.5 3804.8 1004.3 3594.5 1026.5Z M3191.7 921.4L3196.2 887.8L3102.5 887.7L3102.7 727.4L3060.2 727.7L3059.9 921.4L3191.7 921.4Z M3625.5 921.9L3629.6 887.6L3529.5 887.8L3529.5 837.2L3619.9 837.4L3619.7 803.9L3529.8 803.9L3530 761.7L3624.1 761.2L3624.2 727.5L3488.9 727.6L3488.6 921.6L3625.5 921.9Z M3260.8 921.5L3260.4 727.7L3219.7 727.8L3219.1 921.5L3260.8 921.5Z M3398 921.8L3467.4 727.8L3426.2 727.7L3376 878.8L3327.1 727.8L3283 727.8L3350.3 922L3398 921.8Z M2909.8 893.5C2961.2 887 2991.6 827.7 2959.7 784.2C2928.5 741.6 2862.2 745.3 2840.5 795.4C2820 842.4 2856.2 900.2 2909.8 893.5Z"

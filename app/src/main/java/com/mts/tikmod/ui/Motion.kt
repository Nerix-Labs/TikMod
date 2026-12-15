package com.mts.tikmod.ui

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.PausableMonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.mts.tikmod.R
import com.mts.tikmod.ui.theme.Neon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * TikMod's own motion speed. Many people speed up Android's animations (Developer options, 0.5x) and then every
 * animation in here is over before it's seen. Inside TikMod they run at least at normal speed; a slower setting is
 * kept, and "animations off" (0, also the accessibility "remove animations") is respected: then nothing moves.
 */
object Motion {
    @Volatile var factor: Float = 1f
        private set

    fun read(activity: ComponentActivity) {
        val s = runCatching { Settings.Global.getFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
        factor = if (s <= 0f) 0f else maxOf(s, 1f)
    }

    private object Scale : MotionDurationScale {
        override val scaleFactor: Float get() = factor
    }

    /**
     * The recomposer the activity's content runs on: the window's own one, except that its animations use [factor]
     * instead of the system speed. Its clock stops while the activity isn't visible (no animation frames in the
     * background), like the default one.
     */
    fun recomposer(activity: ComponentActivity): Recomposer {
        read(activity)
        val ui = AndroidUiDispatcher.CurrentThread
        val clock = PausableMonotonicFrameClock(ui[MonotonicFrameClock]!!)
        val context = ui + clock + Scale
        val recomposer = Recomposer(context)
        val scope = CoroutineScope(context)
        activity.lifecycle.addObserver(LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> { read(activity); clock.resume() }
                Lifecycle.Event.ON_STOP -> clock.pause()
                Lifecycle.Event.ON_DESTROY -> { recomposer.cancel(); scope.cancel() }
                else -> {}
            }
        })
        scope.launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        return recomposer
    }
}

/** Shown once per launch: the mark springs in, a ring of light opens around it, the name types in, then it all lifts away. */
object BootIntro {
    @Volatile var played = false
}

@Composable
fun BootIntroOverlay(onDone: () -> Unit = {}) {
    if (BootIntro.played || Motion.factor == 0f) { LaunchedEffect(Unit) { BootIntro.played = true; onDone() }; return }
    var visible by remember { mutableStateOf(true) }
    if (!visible) return
    val logo = remember { Animatable(0f) }
    val ring = remember { Animatable(0f) }
    val text = remember { Animatable(0f) }
    val out = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { logo.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) }
        launch { delay(120); ring.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
        launch { delay(260); text.animateTo(1f, tween(520, easing = FastOutSlowInEasing)) }
        delay(1050)
        out.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
        BootIntro.played = true
        visible = false
        onDone()
    }
    val bg = MaterialTheme.colorScheme.background
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - out.value }.background(bg),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer { translationY = -60f * out.value; scaleX = 1f + 0.08f * out.value; scaleY = scaleX }) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(190.dp)) {
                    val r = size.minDimension / 2f * (0.45f + 0.55f * ring.value)
                    drawCircle(
                        Brush.sweepGradient(listOf(Neon.Cyan, Neon.Violet, Neon.Pink, Neon.Cyan), center),
                        radius = r, alpha = (1f - ring.value).coerceIn(0f, 1f) * 0.9f, style = Stroke(width = 6.dp.toPx() * (1f - ring.value * 0.7f))
                    )
                    drawCircle(Brush.radialGradient(listOf(Neon.Cyan.copy(alpha = 0.35f * logo.value), Color.Transparent), center, size.minDimension / 2f),
                        radius = size.minDimension / 2f)
                }
                Image(
                    painterResource(R.drawable.ic_launcher_foreground), null,
                    modifier = Modifier.size(150.dp).graphicsLayer {
                        scaleX = 0.4f + 0.6f * logo.value; scaleY = scaleX
                        rotationZ = (1f - logo.value) * -25f
                        alpha = logo.value.coerceIn(0f, 1f)
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            val name = "TikMod"
            Row {
                name.forEachIndexed { i, ch ->
                    val p = ((text.value * (name.length + 2)) - i).coerceIn(0f, 1f)
                    Text(ch.toString(), fontSize = 34.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.graphicsLayer { alpha = p; translationY = (1f - p) * 26f })
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.width(140.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f))) {
                Box(Modifier.width(140.dp * text.value).height(3.dp).background(Brush.horizontalGradient(Neon.brand)))
            }
        }
    }
}

/** Three bars that bounce while something is being recorded. */
@Composable
fun RecBars(color: Color, active: Boolean = true, height: Dp = 14.dp) {
    val t = rememberInfiniteTransition(label = "bars")
    val a by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(520, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    val b by t.animateFloat(1f, 0.3f, infiniteRepeatable(tween(410, easing = LinearEasing), RepeatMode.Reverse), label = "b")
    val c by t.animateFloat(0.45f, 0.95f, infiniteRepeatable(tween(610, easing = LinearEasing), RepeatMode.Reverse), label = "c")
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom, modifier = Modifier.height(height)) {
        listOf(a, b, c).forEach { v ->
            Box(Modifier.width(3.dp).height(height * (if (active) v else 0.3f)).clip(RoundedCornerShape(2.dp)).background(color))
        }
    }
}

/** A ring of light that opens once from the middle each time [trigger] turns true (a mode switched on). */
@Composable
fun BurstRing(trigger: Boolean, color: Color, size: Dp) {
    val p = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(trigger) {
        if (first) { first = false; return@LaunchedEffect }
        if (trigger) { p.snapTo(0f); p.animateTo(1f, tween(700, easing = FastOutSlowInEasing)) }
    }
    if (p.value >= 1f) return
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f * (0.35f + 0.65f * p.value)
        drawCircle(color, radius = r, alpha = (1f - p.value) * 0.8f, style = Stroke(width = 4.dp.toPx() * (1f - p.value) + 1f))
        drawCircle(color, radius = r * 0.6f, alpha = (1f - p.value) * 0.25f, center = Offset(this.size.width / 2f, this.size.height / 2f))
    }
}

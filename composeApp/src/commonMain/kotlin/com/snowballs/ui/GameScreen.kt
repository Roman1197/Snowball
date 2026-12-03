package com.snowballs.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.snowballs.game.*
import com.snowballs.net.GameSession
import com.snowballs.net.Remote
import com.snowballs.net.SessionStatus
import com.snowballs.net.randomId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Пересчёт координат поля в экранные и обратно. Гостю поле переворачивается. */
private class Viewport(w: Float, h: Float, val flip: Boolean) {
    val s = min(w / Field.W.toFloat(), h / Field.H.toFloat())
    private val ox = (w - Field.W.toFloat() * s) / 2f
    private val oy = (h - Field.H.toFloat() * s) / 2f

    fun toScreen(x: Double, y: Double): Offset {
        val wx = if (flip) Field.W - x else x
        val wy = if (flip) Field.H - y else y
        return Offset(ox + wx.toFloat() * s, oy + wy.toFloat() * s)
    }

    fun toScreen(p: Pt) = toScreen(p.x, p.y)

    fun toWorld(o: Offset): Pt {
        val wx = ((o.x - ox) / s).toDouble()
        val wy = ((o.y - oy) / s).toDouble()
        return if (flip) Pt(Field.W - wx, Field.H - wy) else Pt(wx, wy)
    }

    fun len(v: Double) = (v * s).toFloat()
}

/** Состояние пальца. Обычный класс, а не State: экран и так перерисовывается каждый кадр. */
private class Touch {
    var id: Int? = null
    var target: Pt? = null   // куда тянем человечка
    var grabDx = 0.0         // смещение пальца от центра человечка
    var grabDy = 0.0
    var charge = 0.0         // 0..1
}

private fun teamColor(t: Team) = if (t == Team.HOST) TeamRed else TeamBlue
private fun teamName(t: Team) = if (t == Team.HOST) "красные" else "синие"

@Composable
fun GameScreen(session: GameSession, onExit: () -> Unit) {
    val engine = remember(session) { GameEngine(session.myTeam, session.judgeAll) }
    val touch = remember { Touch() }
    val textMeasurer = rememberTextMeasurer()
    val sparkles = remember { makeSparkles() }

    val status by produceState<SessionStatus>(
        if (session.judgeAll) SessionStatus.Playing else SessionStatus.Waiting("…"), session,
    ) {
        try {
            session.status.collect { value = it }
        } catch (e: Throwable) {
            value = SessionStatus.Gone(e.message ?: "Ошибка соединения")
        }
    }
    val playing = status is SessionStatus.Playing

    var frame by remember { mutableStateOf(0L) }
    var winner by remember { mutableStateOf<Team?>(null) }
    var showHint by remember { mutableStateOf(true) }

    // События от соперника
    LaunchedEffect(session) {
        runCatching {
            session.remote.collect { r ->
                when (r) {
                    is Remote.Pos -> engine.setRemotePos(r.id, r.x, r.y)
                    is Remote.BallThrown -> engine.addRemoteBall(r.id, r.owner, r.x, r.y, r.dirX, r.dirY, r.power)
                    is Remote.HitMsg -> engine.applyHit(r.hit)
                }
            }
        }
    }

    // Игровой цикл: каждый кадр
    LaunchedEffect(session, playing) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1e9).coerceIn(0.0, 0.05)
            last = now

            touch.id?.let { id ->
                if (!engine.alive(id) || engine.winner != null) {
                    touch.id = null
                } else {
                    if (engine.canThrow(id)) touch.charge = min(touch.charge + dt / CHARGE_TIME, 1.0)
                    touch.target?.let { t ->
                        if (engine.moveToward(id, t.x, t.y, dt)) session.sendPos(id, engine.pos[id])
                    }
                }
            }
            session.tick(engine, dt)
            engine.update(dt).forEach { session.sendHit(it) }
            winner = engine.winner
            frame = now
        }
    }

    val flip = session.myTeam == Team.GUEST
    val playingRef = rememberUpdatedState(playing)

    Box(Modifier.fillMaxSize().background(Color(0xFFCFE5FA))) {
        Canvas(
            Modifier.fillMaxSize().safeDrawingPadding().padding(top = 56.dp)
                .pointerInput(flip) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!playingRef.value || engine.winner != null) return@awaitEachGesture
                        val vp = Viewport(size.width.toFloat(), size.height.toFloat(), flip)
                        val w = vp.toWorld(down.position)
                        val f = FIGHTERS
                            .filter { it.team == session.myTeam && engine.alive(it.id) }
                            .minByOrNull { hypot(engine.pos[it.id].x - w.x, engine.pos[it.id].y - w.y) }
                            ?: return@awaitEachGesture
                        val p = engine.pos[f.id]
                        if (hypot(p.x - w.x, p.y - w.y) > BODY_R * 2) return@awaitEachGesture

                        down.consume()
                        showHint = false
                        touch.id = f.id
                        touch.charge = 0.0
                        touch.grabDx = p.x - w.x
                        touch.grabDy = p.y - w.y
                        touch.target = null

                        // Тянем, пока палец на экране
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            c.consume()
                            val fw = vp.toWorld(c.position)
                            touch.target = Pt(fw.x + touch.grabDx, fw.y + touch.grabDy)
                        }

                        // Отпустили — бросок
                        val id = touch.id
                        val power = touch.charge
                        touch.id = null
                        touch.target = null
                        if (id != null) {
                            engine.throwBall(id, power, randomId(10))?.let { session.sendBall(it) }
                        }
                    }
                },
        ) {
            frame // подписка на перерисовку каждый кадр
            val vp = Viewport(size.width, size.height, flip)
            // тряска экрана при попадании
            val sh = engine.shake.toFloat() * 40f
            val t = engine.time
            translate(sin(t * 91).toFloat() * sh, cos(t * 77).toFloat() * sh) {
                drawField(vp, sparkles)
                touch.id?.let { drawThrowArrow(vp, engine, it, touch.charge) }
                drawScene(vp, engine, session.myTeam, touch.id, touch.charge)
                engine.particles.forEach { drawParticle(vp, it) }
                engine.popups.forEach { drawPopup(vp, textMeasurer, it) }
            }
            drawFallingSnow(t)
        }

        // Верхняя панель
        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onExit) { Text("← Меню") }
            Spacer(Modifier.weight(1f))
            Text(
                "Вы: ${teamName(session.myTeam)} · против: ${session.opponentLabel}",
                color = teamColor(session.myTeam), fontWeight = FontWeight.SemiBold,
            )
        }

        if (showHint && playing) {
            Text(
                "Зажми своего человечка.\nТащи — он бегает, держи — копится сила.\nОтпусти — бросок!",
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 24.dp)
                    .background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                fontWeight = FontWeight.Bold,
            )
        }

        when (val st = status) {
            is SessionStatus.Gone -> InfoCard("Игра окончена", st.reason, "В меню", onExit)
            is SessionStatus.Waiting -> InfoCard(
                "Код комнаты: ${st.code}",
                "Скажите этот код другу — пусть нажмёт «Войти» и введёт его.",
                "Отмена", onExit,
            )
            SessionStatus.Playing -> winner?.let { w ->
                InfoCard(
                    if (w == session.myTeam) "Победа! 🏆" else "Поражение ☃",
                    if (w == session.myTeam) "Все соперники засыпаны снегом" else "Попробуй ещё раз",
                    "В меню", onExit,
                )
            }
        }
    }
}

@Composable
private fun BoxScope.InfoCard(title: String, text: String, button: String, onClick: () -> Unit) {
    Card(
        Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 380.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = 28.sp, fontWeight = FontWeight.Black, color = Ice)
            Spacer(Modifier.height(8.dp))
            Text(text, color = Color.DarkGray)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClick) { Text(button) }
        }
    }
}

// ---------- Рисование ----------

private val Skin = Color(0xFFF5CBA7)
private val Pants = Color(0xFF34495E)
private val Boots = Color(0xFF2B2B2B)
private val SnowShade = Color(0xFFBFD9F2)

private class Sparkle(val x: Double, val y: Double, val r: Double, val bright: Boolean)

private fun makeSparkles(): List<Sparkle> {
    val rnd = Random(7)
    return List(120) {
        Sparkle(rnd.nextDouble() * Field.W, rnd.nextDouble() * Field.H, 2 + rnd.nextDouble() * 4, rnd.nextBoolean())
    }
}

private fun DrawScope.drawField(vp: Viewport, sparkles: List<Sparkle>) {
    val a = vp.toScreen(0.0, 0.0)
    val b = vp.toScreen(Field.W, Field.H)
    val tl = Offset(min(a.x, b.x), min(a.y, b.y))
    val sz = Size(abs(a.x - b.x), abs(a.y - b.y))
    drawRect(
        Brush.verticalGradient(
            listOf(Color(0xFFEAF4FF), Color.White, Color(0xFFF7FBFF), Color(0xFFEAF4FF)),
            tl.y, tl.y + sz.height,
        ),
        tl, sz,
    )
    // искорки и неровности снега
    for (sp in sparkles) {
        val c = vp.toScreen(sp.x, sp.y)
        if (sp.bright) drawCircle(Color.White, vp.len(sp.r), c)
        else drawOval(Color(0x223C78C8), c - Offset(vp.len(sp.r * 3), vp.len(sp.r)), Size(vp.len(sp.r * 6), vp.len(sp.r * 2)))
    }
    drawRect(Color(0xFF9CC4EA), tl, sz, style = Stroke(6f))
    drawLine(
        Color(0x993C78C8), vp.toScreen(0.0, Field.H / 2), vp.toScreen(Field.W, Field.H / 2),
        strokeWidth = 5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(22f, 16f)),
    )
}

/** Сугроб-укрытие в виде снеговика. Сталкиваемся с нижним шаром. */
private fun DrawScope.drawSnowman(vp: Viewport, p: SnowPile) {
    val c = vp.toScreen(p.x, p.y)
    val u = vp.len(1.0)
    val r = p.r.toFloat() * u
    drawOval(Color(0x33000000), c + Offset(-r, r * 0.55f), Size(r * 2, r * 0.6f))
    fun ball(center: Offset, rad: Float) {
        drawCircle(Color.White, rad, center)
        drawCircle(SnowShade, rad, center, style = Stroke(3f))
        drawCircle(Color(0x22BFD9F2), rad * 0.6f, center + Offset(rad * 0.25f, rad * 0.25f))
    }
    val mid = c - Offset(0f, r * 1.05f)
    val head = c - Offset(0f, r * 1.8f)
    // руки-веточки
    val stick = Color(0xFF7A5230)
    drawLine(stick, mid + Offset(-r * 0.55f, 0f), mid + Offset(-r * 1.25f, -r * 0.45f), 5f, StrokeCap.Round)
    drawLine(stick, mid + Offset(r * 0.55f, 0f), mid + Offset(r * 1.25f, -r * 0.5f), 5f, StrokeCap.Round)
    ball(c, r)
    ball(mid, r * 0.68f)
    ball(head, r * 0.48f)
    // пуговицы, глаза, морковка
    val coal = Color(0xFF222222)
    for (i in 0..2) drawCircle(coal, 3.5f * u, mid + Offset(0f, (i - 1) * r * 0.22f))
    drawCircle(coal, 3.5f * u, head + Offset(-r * 0.16f, -r * 0.08f))
    drawCircle(coal, 3.5f * u, head + Offset(r * 0.16f, -r * 0.08f))
    val nose = Path().apply {
        moveTo(head.x, head.y + r * 0.02f)
        lineTo(head.x + r * 0.42f, head.y + r * 0.1f)
        lineTo(head.x, head.y + r * 0.16f)
        close()
    }
    drawPath(nose, Color(0xFFF08A24))
    // ведро на голове
    drawRect(Color(0xFF5D6D7E), head + Offset(-r * 0.32f, -r * 0.78f), Size(r * 0.64f, r * 0.36f))
}

/** Всё, что стоит на поле, рисуем по порядку сверху вниз, чтобы нижние перекрывали верхних. */
private fun DrawScope.drawScene(vp: Viewport, e: GameEngine, myTeam: Team, selected: Int?, charge: Double) {
    val items = mutableListOf<Pair<Float, () -> Unit>>()
    for (p in PILES) items += vp.toScreen(p.x, p.y).y to { drawSnowman(vp, p) }
    for (f in FIGHTERS) {
        val c = vp.toScreen(e.pos[f.id].x, e.pos[f.id].y + e.knock[f.id])
        items += c.y to { drawFighter(vp, e, f, c, myTeam, selected, charge) }
    }
    for (b in e.balls) {
        items += vp.toScreen(b.x, b.y).y to { drawSnowball(vp, b) }
    }
    items.sortBy { it.first }
    items.forEach { it.second() }
}

private fun DrawScope.drawFighter(
    vp: Viewport, e: GameEngine, f: Fighter, c: Offset, myTeam: Team, selected: Int?, charge: Double,
) {
    val u = vp.len(1.0)
    val id = f.id
    val alive = e.alive(id)
    val color = teamColor(f.team)

    if (!alive) {
        drawBuried(c, u, color)
        return
    }

    // подсветка выбранного и перезарядка — эллипс под ногами
    val feet = c + Offset(0f, 52f * u)
    if (id == selected) drawOval(Color(0x99FFC83D), feet - Offset(46f * u, 16f * u), Size(92f * u, 32f * u))
    if (f.team == myTeam && e.cooldown[id] > 0) {
        val k = (e.cooldown[id] / THROW_COOLDOWN).toFloat()
        drawArc(
            Color(0xAA3C78C8), -90f, 360f * k, useCenter = false,
            topLeft = feet - Offset(42f * u, 14f * u), size = Size(84f * u, 28f * u), style = Stroke(5f),
        )
    }

    drawPerson(
        c = c, u = u, color = color,
        facingCamera = f.team != myTeam,
        walk = e.walkPhase[id], moving = e.speed[id] > 40,
        charging = if (id == selected) charge.toFloat() else -1f,
        throwing = e.throwAnim[id] > 0,
        hurt = (e.hurt[id] / 0.45).toFloat(),
        blink = (e.time + id * 0.7) % 3.2 < 0.12,
    )

    // Полоска жизни над головой
    val hp = e.hp[id]
    val w = 84f * u
    val h = 10f * u
    val top = Offset(c.x - w / 2, c.y - 98f * u)
    drawRoundRect(Color(0x66000000), top - Offset(2f, 2f), Size(w + 4f, h + 4f), CornerRadius(h))
    val frac = hp / MAX_HP.toFloat()
    drawRoundRect(lerp(Color(0xFFE53935), Color(0xFF43A047), frac), top, Size(w * frac, h), CornerRadius(h / 2))
}

/** Маленький человечек: ноги, куртка, руки, шарф, голова, шапка с помпоном. */
private fun DrawScope.drawPerson(
    c: Offset, u: Float, color: Color, facingCamera: Boolean,
    walk: Double, moving: Boolean, charging: Float, throwing: Boolean, hurt: Float, blink: Boolean,
) {
    val dark = lerp(color, Color.Black, 0.3f)
    val swing = if (moving) sin(walk).toFloat() else 0f
    val bob = if (moving) abs(sin(walk)).toFloat() * 3f * u else 0f
    val body = c - Offset(0f, bob)

    // тень
    drawOval(Color(0x33000000), c + Offset(-32f * u, 46f * u), Size(64f * u, 16f * u))

    // ноги и ботинки
    val hipY = body.y + 14f * u
    val footY = body.y + 50f * u
    for (side in listOf(-1f, 1f)) {
        val lx = body.x + side * 11f * u
        val fx = lx + swing * side * 10f * u
        drawLine(Pants, Offset(lx, hipY), Offset(fx, footY), 13f * u, StrokeCap.Round)
        drawOval(Boots, Offset(fx - 10f * u, footY - 4f * u), Size(20f * u, 11f * u))
    }

    // рука без снежка — качается при ходьбе
    val shY = body.y - 14f * u
    val l0 = Offset(body.x - 24f * u, shY)
    val l1 = Offset(body.x - 34f * u - swing * 4f * u, shY + 30f * u)
    drawLine(dark, l0, l1, 11f * u, StrokeCap.Round)
    drawCircle(dark, 7f * u, l1)

    // куртка
    drawRoundRect(color, Offset(body.x - 27f * u, body.y - 24f * u), Size(54f * u, 46f * u), CornerRadius(16f * u))
    drawRoundRect(dark, Offset(body.x - 27f * u, body.y + 12f * u), Size(54f * u, 8f * u), CornerRadius(4f * u))
    if (facingCamera) drawLine(dark, Offset(body.x, body.y - 20f * u), Offset(body.x, body.y + 12f * u), 2f * u)

    // рука со снежком: замах при заряде, вытянута после броска
    val r0 = Offset(body.x + 24f * u, shY)
    val r1 = when {
        charging >= 0f -> Offset(body.x + 34f * u, shY - (14f + 26f * charging) * u)
        throwing -> Offset(body.x + 18f * u, shY - 40f * u)
        else -> Offset(body.x + 34f * u + swing * 4f * u, shY + 30f * u)
    }
    drawLine(dark, r0, r1, 11f * u, StrokeCap.Round)
    drawCircle(dark, 7f * u, r1)
    if (charging >= 0f) {
        // снежок в руке растёт вместе с силой
        val br = (7f + 5f * charging) * u
        drawCircle(Color.White, br, r1 - Offset(0f, 8f * u))
        drawCircle(SnowShade, br, r1 - Offset(0f, 8f * u), style = Stroke(2f))
    }

    // шарф
    drawRoundRect(Color.White, Offset(body.x - 20f * u, body.y - 30f * u), Size(40f * u, 10f * u), CornerRadius(5f * u))
    drawRect(color, Offset(body.x - 8f * u, body.y - 30f * u), Size(5f * u, 10f * u))
    drawRect(color, Offset(body.x + 4f * u, body.y - 30f * u), Size(5f * u, 10f * u))
    drawRoundRect(Color.White, Offset(body.x + 8f * u, body.y - 24f * u), Size(8f * u, 18f * u), CornerRadius(3f * u))

    // голова
    val head = Offset(body.x, body.y - 50f * u)
    drawCircle(Skin, 21f * u, head)
    if (facingCamera) {
        val eyeY = head.y + 2f * u
        val ink = Color(0xFF2B2B2B)
        if (hurt > 0f) {
            // глаза-крестики
            for (ex in listOf(-8f, 8f)) {
                val e0 = Offset(head.x + ex * u, eyeY)
                drawLine(ink, e0 - Offset(4f * u, 4f * u), e0 + Offset(4f * u, 4f * u), 2.5f * u)
                drawLine(ink, e0 + Offset(-4f * u, 4f * u), e0 + Offset(4f * u, -4f * u), 2.5f * u)
            }
            drawCircle(ink, 4f * u, head + Offset(0f, 12f * u)) // «ой!»
        } else {
            if (blink) {
                drawLine(ink, Offset(head.x - 11f * u, eyeY), Offset(head.x - 5f * u, eyeY), 2f * u)
                drawLine(ink, Offset(head.x + 5f * u, eyeY), Offset(head.x + 11f * u, eyeY), 2f * u)
            } else {
                drawCircle(ink, 3.2f * u, Offset(head.x - 8f * u, eyeY))
                drawCircle(ink, 3.2f * u, Offset(head.x + 8f * u, eyeY))
            }
            drawArc(
                ink, 20f, 140f, useCenter = false,
                topLeft = head + Offset(-7f * u, 4f * u), size = Size(14f * u, 9f * u), style = Stroke(2f * u),
            )
        }
        drawCircle(Color(0x66FF7F7F), 4.5f * u, head + Offset(-13f * u, 8f * u))
        drawCircle(Color(0x66FF7F7F), 4.5f * u, head + Offset(13f * u, 8f * u))
    }

    // шапка: купол, отворот, помпон
    drawArc(dark, 180f, 180f, useCenter = true, topLeft = head - Offset(23f * u, 25f * u), size = Size(46f * u, 46f * u))
    val bandY = if (facingCamera) -7f else 2f
    drawRoundRect(Color.White, head + Offset(-23f * u, bandY * u), Size(46f * u, 9f * u), CornerRadius(4.5f * u))
    if (!facingCamera) {
        // со спины шапка закрывает почти всю голову
        drawArc(dark, 0f, 180f, useCenter = true, topLeft = head - Offset(21f * u, 21f * u), size = Size(42f * u, 20f * u))
    }
    drawCircle(Color.White, 8f * u, head - Offset(0f, 26f * u))
    drawCircle(SnowShade, 8f * u, head - Offset(0f, 26f * u), style = Stroke(1.5f * u))

    // снег на лице/куртке после попадания
    if (hurt > 0f) {
        val a = hurt.coerceIn(0f, 1f)
        drawCircle(Color.White.copy(alpha = a), 13f * u, head + Offset(5f * u, 3f * u))
        drawCircle(Color.White.copy(alpha = a * 0.8f), 9f * u, body + Offset(-8f * u, -4f * u))
    }
}

/** Выбывший — засыпан сугробом, торчит только шапка и варежка. */
private fun DrawScope.drawBuried(c: Offset, u: Float, color: Color) {
    val dark = lerp(color, Color.Black, 0.3f)
    drawOval(Color(0x33000000), c + Offset(-46f * u, 30f * u), Size(92f * u, 22f * u))
    drawOval(Color(0xFFF7FBFF), c + Offset(-44f * u, -6f * u), Size(88f * u, 54f * u))
    drawOval(SnowShade, c + Offset(-44f * u, -6f * u), Size(88f * u, 54f * u), style = Stroke(3f))
    drawArc(dark, 180f, 180f, useCenter = true, topLeft = c + Offset(-17f * u, -20f * u), size = Size(34f * u, 34f * u))
    drawCircle(Color.White, 7f * u, c + Offset(0f, -22f * u))
    drawCircle(dark, 7f * u, c + Offset(30f * u, -12f * u))
}

/** Стрелка полёта: от человечка вперёд до точки, куда упадёт снежок при текущей силе. */
private fun DrawScope.drawThrowArrow(vp: Viewport, e: GameEngine, id: Int, charge: Double) {
    val team = FIGHTERS[id].team
    val p = e.pos[id]
    val dir = team.forward
    val startY = p.y + dir * (BODY_R + BALL_R + 2)
    val power = maxOf(charge, 0.0)
    val endY = (startY + dir * rangeFor(power)).coerceIn(0.0, Field.H)
    val maxY = (startY + dir * rangeFor(1.0)).coerceIn(0.0, Field.H)

    val start = vp.toScreen(p.x, startY)
    val end = vp.toScreen(p.x, endY)
    val color = if (power < MIN_POWER) Color(0x88888888)
    else lerp(Color(0xFF43A047), Color(0xFFE53935), power.toFloat())

    // бледная полоса до максимальной дальности
    drawLine(
        Color(0x333C78C8), start, vp.toScreen(p.x, maxY), strokeWidth = vp.len(BALL_R * 2),
        cap = StrokeCap.Round,
    )
    // текущая дальность
    drawLine(
        color, start, end, strokeWidth = 10f, cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(22f, 14f)),
    )
    // наконечник
    drawLine(color, end, vp.toScreen(p.x - 26, endY - dir * 36), strokeWidth = 10f, cap = StrokeCap.Round)
    drawLine(color, end, vp.toScreen(p.x + 26, endY - dir * 36), strokeWidth = 10f, cap = StrokeCap.Round)
    // куда упадёт
    drawCircle(color, vp.len(BALL_R + 8), end, style = Stroke(4f))
    drawCircle(color.copy(alpha = 0.25f), vp.len(BALL_R + 8), end)

    // шкала силы под ногами
    val c = vp.toScreen(p)
    val u = vp.len(1.0)
    val w = 100f * u
    val h = 12f * u
    val top = Offset(c.x - w / 2, c.y + 70f * u)
    drawRoundRect(Color(0x66000000), top - Offset(2f, 2f), Size(w + 4f, h + 4f), CornerRadius(h))
    drawRoundRect(color, top, Size(w * power.toFloat(), h), CornerRadius(h / 2))
}

private fun DrawScope.drawSnowball(vp: Viewport, b: Ball) {
    val ground = vp.toScreen(b.x, b.y)
    val maxH = 40.0 + 90.0 * b.power
    val low = (1 - b.height / maxH).toFloat().coerceIn(0f, 1f)
    // тень: чем ниже снежок, тем она темнее и чётче
    drawOval(
        Color.Black.copy(alpha = 0.12f + 0.25f * low),
        ground - Offset(vp.len(BALL_R), vp.len(BALL_R * 0.45)), Size(vp.len(BALL_R * 2), vp.len(BALL_R * 0.9)),
    )
    // хвост
    for (k in 1..3) {
        val back = b.traveled - k * 30.0
        if (back < 0) break
        val tp = vp.toScreen(b.x0 + b.dirX * back, b.y0 + b.dirY * back)
        val prog = (back / b.range).coerceIn(0.0, 1.0)
        val th = (maxH * 4 * prog * (1 - prog)).toFloat()
        drawCircle(Color.White.copy(alpha = 0.5f / k), vp.len(BALL_R) * (1f - k * 0.18f), tp - Offset(0f, vp.len(1.0) * th))
    }
    val ball = ground - Offset(0f, vp.len(b.height))
    val rad = vp.len(BALL_R) * (1f + 0.35f * (1f - low))
    drawCircle(Color.White, rad, ball)
    drawCircle(Color(0x33BFD9F2), rad * 0.7f, ball + Offset(rad * 0.25f, rad * 0.25f))
    drawCircle(Color(0xFF9CC4EA), rad, ball, style = Stroke(2.5f))
}

private fun DrawScope.drawParticle(vp: Viewport, p: Particle) {
    val a = (p.life / p.maxLife).toFloat().coerceIn(0f, 1f)
    val c = vp.toScreen(p.x, p.y) - Offset(0f, vp.len(p.z))
    drawCircle(Color.White.copy(alpha = a), vp.len(p.size), c)
    drawCircle(SnowShade.copy(alpha = a * 0.7f), vp.len(p.size), c, style = Stroke(1.5f))
}

/** Падающий снег поверх всего (в экранных координатах). */
private fun DrawScope.drawFallingSnow(t: Double) {
    val w = size.width
    val h = size.height
    for (i in 0 until 45) {
        val seed = i * 9301.0 + 49297.0
        val sx = (seed * 0.123) % w
        val speed = 30 + (i * 37) % 60
        val y = ((seed * 0.317) + t * speed) % h
        val x = sx + sin(t * 0.8 + i) * 18
        drawCircle(Color.White.copy(alpha = 0.75f), 1.5f + (i % 3), Offset(x.toFloat(), y.toFloat()))
    }
}

private fun DrawScope.drawPopup(vp: Viewport, tm: TextMeasurer, p: Popup) {
    val alpha = (1.0 - p.age / 1.2).toFloat().coerceIn(0f, 1f)
    // выпрыгивает вверх и чуть увеличивается в начале
    val pop = if (p.age < 0.12) (p.age / 0.12).toFloat() else 1f
    val c = vp.toScreen(p.x, p.y) - Offset(0f, vp.len(110.0 + p.age * 120))
    val style = TextStyle(
        color = (if (p.bad) Color(0xFFE53935) else Color(0xFF1E6FB8)).copy(alpha = alpha),
        fontSize = (if (p.text.startsWith("В ГОЛОВУ")) 22f else 26f).times(0.6f + 0.4f * pop).sp,
        fontWeight = FontWeight.Black,
    )
    val layout = tm.measure(p.text, style)
    drawText(layout, topLeft = c - Offset(layout.size.width / 2f, layout.size.height / 2f))
}

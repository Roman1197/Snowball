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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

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
            drawField(vp)
            touch.id?.let { drawThrowArrow(vp, engine, it, touch.charge) }
            drawFighters(vp, engine, session.myTeam, touch.id)
            engine.balls.forEach { drawSnowball(vp, it) }
            engine.popups.forEach { drawPopup(vp, textMeasurer, it) }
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

private fun DrawScope.drawField(vp: Viewport) {
    val a = vp.toScreen(0.0, 0.0)
    val b = vp.toScreen(Field.W, Field.H)
    val tl = Offset(min(a.x, b.x), min(a.y, b.y))
    val sz = Size(abs(a.x - b.x), abs(a.y - b.y))
    drawRect(
        Brush.verticalGradient(listOf(Color(0xFFF4FAFF), Color.White, Color(0xFFF4FAFF)), tl.y, tl.y + sz.height),
        tl, sz,
    )
    drawRect(Color(0xFF9CC4EA), tl, sz, style = Stroke(4f))
    drawLine(
        Color(0x883C78C8), vp.toScreen(0.0, Field.H / 2), vp.toScreen(Field.W, Field.H / 2),
        strokeWidth = 4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 14f)),
    )
    for (p in PILES) {
        val c = vp.toScreen(p.x, p.y)
        drawCircle(Color(0x22000000), vp.len(p.r), c + Offset(5f, 7f))
        drawCircle(Color.White, vp.len(p.r), c)
        drawCircle(Color(0xFFBFD9F2), vp.len(p.r), c, style = Stroke(4f))
        drawCircle(Color(0xFFE3EFFA), vp.len(p.r * 0.55), c + Offset(-vp.len(12.0), -vp.len(12.0)))
    }
}

private fun DrawScope.drawKid(vp: Viewport, c: Offset, color: Color) {
    drawCircle(Color(0x33000000), vp.len(BODY_R), c + Offset(5f, 8f))   // тень
    drawCircle(color, vp.len(BODY_R), c)                                // тело (плечи)
    drawCircle(Color(0x33000000), vp.len(BODY_R), c, style = Stroke(3f))
    drawCircle(Color(0xFFF2C9A0), vp.len(HEAD_R), c)                    // голова
    drawCircle(lerp(color, Color.Black, 0.25f), vp.len(HEAD_R * 0.78), c) // шапка
    drawCircle(Color.White, vp.len(7.0), c)                             // помпон
}

private fun DrawScope.drawFighters(vp: Viewport, e: GameEngine, myTeam: Team, selected: Int?) {
    for (f in FIGHTERS) {
        val c = vp.toScreen(e.pos[f.id])
        val hp = e.hp[f.id]
        val alive = hp > 0
        val color = if (alive) teamColor(f.team) else Color(0xFFB0B8C0)

        if (f.id == selected) drawCircle(Color(0x88FFC83D), vp.len(BODY_R + 18), c)
        drawKid(vp, c, color)

        if (!alive) {
            // засыпан снегом
            drawCircle(Color.White.copy(alpha = 0.85f), vp.len(BODY_R * 0.75), c + Offset(vp.len(8.0), vp.len(6.0)))
            continue
        }
        // перезарядка своих: дуга, которая заполняется
        if (f.team == myTeam && e.cooldown[f.id] > 0) {
            val k = (e.cooldown[f.id] / THROW_COOLDOWN).toFloat()
            val r = vp.len(BODY_R + 8)
            drawArc(
                Color(0x99FFFFFF), -90f, 360f * k, useCenter = false,
                topLeft = c - Offset(r, r), size = Size(r * 2, r * 2), style = Stroke(6f),
            )
        }

        // Полоска жизни — всегда над человечком на экране
        val w = vp.len(110.0)
        val h = vp.len(14.0)
        val top = Offset(c.x - w / 2, c.y - vp.len(BODY_R + 30))
        drawRect(Color(0x55000000), top, Size(w, h))
        val frac = hp / MAX_HP.toFloat()
        drawRect(lerp(Color(0xFFE53935), Color(0xFF43A047), frac), top, Size(w * frac, h))
    }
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

    // бледная линия до максимальной дальности
    drawLine(
        Color(0x333C78C8), start, vp.toScreen(p.x, maxY), strokeWidth = vp.len(BALL_R * 2),
        cap = StrokeCap.Round,
    )
    // текущая дальность
    drawLine(
        color, start, end, strokeWidth = 10f, cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(22f, 14f)),
    )
    // наконечник стрелки
    val back = vp.toScreen(p.x - 26, endY - dir * 36)
    val back2 = vp.toScreen(p.x + 26, endY - dir * 36)
    drawLine(color, end, back, strokeWidth = 10f, cap = StrokeCap.Round)
    drawLine(color, end, back2, strokeWidth = 10f, cap = StrokeCap.Round)
    // куда упадёт
    drawCircle(color, vp.len(BALL_R + 6), end, style = Stroke(4f))

    // шкала силы под человечком
    val c = vp.toScreen(p)
    val w = vp.len(120.0)
    val h = vp.len(16.0)
    val top = Offset(c.x - w / 2, c.y + vp.len(BODY_R + 14))
    drawRect(Color(0x55000000), top, Size(w, h))
    drawRect(color, top, Size(w * power.toFloat(), h))
}

private fun DrawScope.drawSnowball(vp: Viewport, b: Ball) {
    val p = b.progress.toFloat()
    val ground = vp.toScreen(b.x, b.y)
    val arc = sin(PI * p).toFloat()
    drawCircle(Color(0x33000000), vp.len(BALL_R) * (1f - 0.3f * arc), ground)   // тень на снегу
    val ball = ground - Offset(0f, vp.len(60.0) * arc)                            // снежок в воздухе
    val rad = vp.len(BALL_R) * (1f + 0.5f * arc)
    drawCircle(Color.White, rad, ball)
    drawCircle(Color(0xFF9CC4EA), rad, ball, style = Stroke(3f))
}

private fun DrawScope.drawPopup(vp: Viewport, tm: TextMeasurer, p: Popup) {
    val alpha = (1.0 - p.age / 1.2).toFloat().coerceIn(0f, 1f)
    val c = vp.toScreen(p.x, p.y) - Offset(0f, vp.len(90.0 + p.age * 120))
    val style = TextStyle(
        color = (if (p.bad) Color(0xFFE53935) else Color(0xFF1E6FB8)).copy(alpha = alpha),
        fontSize = if (p.text.startsWith("В ГОЛОВУ")) 22.sp else 26.sp,
        fontWeight = FontWeight.Black,
    )
    val layout = tm.measure(p.text, style)
    drawText(layout, topLeft = c - Offset(layout.size.width / 2f, layout.size.height / 2f))
}

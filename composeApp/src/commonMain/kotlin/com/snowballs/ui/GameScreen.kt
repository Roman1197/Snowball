package com.snowballs.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.snowballs.game.*
import com.snowballs.net.GameSession
import com.snowballs.net.RoomSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private sealed interface RoomUi {
    data object Loading : RoomUi
    data class Ready(val room: RoomSnapshot) : RoomUi
    data class Gone(val reason: String) : RoomUi
}

private enum class Mode { THROW, MOVE }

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

private fun teamColor(t: Team) = if (t == Team.HOST) TeamRed else TeamBlue
private fun teamName(t: Team) = if (t == Team.HOST) "красные" else "синие"

@Composable
fun GameScreen(session: GameSession, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()

    val ui by produceState<RoomUi>(RoomUi.Loading, session) {
        try {
            session.room.collect { value = if (it == null) RoomUi.Gone("Комната закрыта") else RoomUi.Ready(it) }
        } catch (e: Throwable) {
            value = RoomUi.Gone(e.message ?: "Ошибка соединения")
        }
    }
    val room = (ui as? RoomUi.Ready)?.room
    val events = room?.events ?: emptyList()

    // Сколько событий уже показано (анимировано). null — ещё не синхронизировались.
    var shown by remember { mutableStateOf<Int?>(null) }
    var flying by remember { mutableStateOf<ThrowResult?>(null) }
    var moving by remember { mutableStateOf<MoveResult?>(null) }
    val progress = remember { Animatable(0f) }
    var banner by remember { mutableStateOf<String?>(null) }
    var hitId by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf(false) }

    LaunchedEffect(room != null, events.size) {
        pending = false
        if (room == null) return@LaunchedEffect
        if (shown == null) { shown = events.size; return@LaunchedEffect } // зашли в идущую игру — без анимации
        while ((shown ?: 0) < events.size) {
            val idx = shown ?: 0
            val st = step(replay(events.take(idx)), events[idx])
            val mv = st?.move
            val res = st?.throwResult
            when {
                mv != null -> {
                    moving = mv
                    progress.snapTo(0f)
                    progress.animateTo(1f, tween(350, easing = FastOutSlowInEasing))
                    moving = null
                    shown = idx + 1
                }
                res != null -> {
                    flying = res
                    progress.snapTo(0f)
                    progress.animateTo(1f, tween((300 + res.distance * 0.45).toInt(), easing = LinearEasing))
                    flying = null
                    shown = idx + 1
                    hitId = res.targetId
                    banner = when {
                        res.targetId != null && res.headshot -> "В ГОЛОВУ! −${res.damage}"
                        res.targetId != null -> "Попал! −${res.damage}"
                        res.hitPile -> "В сугроб!"
                        else -> "Мимо!"
                    }
                    delay(800)
                    hitId = null
                    banner = null
                }
                else -> shown = idx + 1
            }
        }
    }

    // Пока идёт анимация перемещения, показываем состояние ДО него и двигаем человечка вручную
    val state = remember(events, shown) { replay(events.take(shown ?: events.size)) }
    val online = session.myTeam != null
    val waitingGuest = online && room != null && room.guestId == null
    val controlTeam = session.myTeam ?: state.turn
    val canAct = room != null && !waitingGuest && state.winner == null && flying == null && moving == null &&
        !pending && shown == events.size && controlTeam == state.turn
    val flip = session.myTeam == Team.GUEST

    var mode by remember { mutableStateOf(Mode.THROW) }
    LaunchedEffect(state.turn, state.movedThisTurn) { mode = Mode.THROW }

    // Палец: какой человечек выбран и где палец (в координатах поля)
    var dragId by remember { mutableStateOf<Int?>(null) }
    var dragMode by remember { mutableStateOf(Mode.THROW) }
    var finger by remember { mutableStateOf(Pt(0.0, 0.0)) }

    val canActRef = rememberUpdatedState(canAct)
    val stateRef = rememberUpdatedState(state)
    val controlRef = rememberUpdatedState(controlTeam)
    val modeRef = rememberUpdatedState(mode)

    fun aimPower(): Double {
        val p = state.posOf(dragId ?: return 0.0)
        return min(hypot(p.x - finger.x, p.y - finger.y) / MAX_DRAG, 1.0)
    }

    fun send(e: GameEvent) {
        pending = true
        scope.launch {
            try { session.sendEvent(e) }
            catch (ex: Throwable) { pending = false; banner = "Не отправилось: ${ex.message}" }
        }
    }

    fun release() {
        val id = dragId ?: return
        dragId = null
        if (!canActRef.value) return
        val s = stateRef.value
        when (dragMode) {
            Mode.MOVE -> {
                val to = moveTarget(s, id, finger.x, finger.y) ?: return
                val from = s.posOf(id)
                if (hypot(to.x - from.x, to.y - from.y) < 5) return
                send(GameEvent(type = TYPE_MOVE, fighter = id, x = to.x, y = to.y))
            }
            Mode.THROW -> {
                val p = s.posOf(id)
                val vx = p.x - finger.x
                val vy = p.y - finger.y
                val power = min(hypot(vx, vy) / MAX_DRAG, 1.0)
                if (power < MIN_POWER) return
                send(GameEvent(type = TYPE_THROW, fighter = id, dirX = vx, dirY = vy, power = power))
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFFCFE5FA))) {
        Canvas(
            Modifier.fillMaxSize().safeDrawingPadding().padding(top = 56.dp, bottom = 72.dp)
                .pointerInput(flip) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            if (!canActRef.value) return@detectDragGestures
                            val vp = Viewport(size.width.toFloat(), size.height.toFloat(), flip)
                            val w = vp.toWorld(pos)
                            val s = stateRef.value
                            val f = FIGHTERS
                                .filter { it.team == controlRef.value && s.alive(it.id) }
                                .minByOrNull { hypot(s.posOf(it.id).x - w.x, s.posOf(it.id).y - w.y) }
                            if (f != null && hypot(s.posOf(f.id).x - w.x, s.posOf(f.id).y - w.y) < BODY_R * 2) {
                                dragId = f.id
                                dragMode = modeRef.value
                                finger = w
                            }
                        },
                        onDrag = { change, _ ->
                            if (dragId != null) {
                                change.consume()
                                val vp = Viewport(size.width.toFloat(), size.height.toFloat(), flip)
                                finger = vp.toWorld(change.position)
                            }
                        },
                        onDragEnd = { release() },
                        onDragCancel = { dragId = null },
                    )
                },
        ) {
            val vp = Viewport(size.width, size.height, flip)
            drawField(vp)

            // позиции для рисования (с учётом анимации перемещения)
            val p = progress.value
            val pos: (Int) -> Pt = { id ->
                val m = moving
                if (m != null && m.fighter == id) {
                    Pt(m.from.x + (m.to.x - m.from.x) * p, m.from.y + (m.to.y - m.from.y) * p)
                } else state.posOf(id)
            }

            val highlight = if (canAct) controlTeam else null
            drawFighters(vp, state, pos, highlight, hitId, hideId = if (dragMode == Mode.MOVE) dragId else null)

            dragId?.let { id ->
                when (dragMode) {
                    Mode.THROW -> drawAim(vp, state.posOf(id), finger, aimPower())
                    Mode.MOVE -> drawMoveGhost(vp, state, id, finger)
                }
            }
            flying?.let { drawSnowball(vp, it, p) }
        }

        // Верхняя панель
        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onExit) { Text("← Меню") }
            Spacer(Modifier.weight(1f))
            val status = when {
                ui is RoomUi.Loading -> "Подключение…"
                waitingGuest -> "Ждём соперника"
                state.winner != null -> ""
                !online -> "Ход: ${teamName(state.turn)}"
                state.turn == session.myTeam -> "Ваш ход!"
                else -> "Ход соперника…"
            }
            Text(
                status, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                color = if (!online) teamColor(state.turn)
                else if (state.turn == session.myTeam) Ice else Color.DarkGray,
            )
            Spacer(Modifier.weight(1f))
            session.myTeam?.let {
                Text("Вы: ${teamName(it)}", color = teamColor(it), fontWeight = FontWeight.SemiBold)
            }
        }

        // Нижняя панель: режим хода
        Row(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().fillMaxWidth()
                .height(72.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val moveEnabled = canAct && !state.movedThisTurn
            val moveSelected = mode == Mode.MOVE && moveEnabled
            ModeButton(
                text = if (state.movedThisTurn && canAct) "🏃 Уже двигали" else "🏃 Двигать",
                selected = moveSelected, enabled = moveEnabled,
                modifier = Modifier.weight(1f),
            ) { mode = Mode.MOVE }
            ModeButton("❄ Бросать", selected = !moveSelected, enabled = canAct, modifier = Modifier.weight(1f)) {
                mode = Mode.THROW
            }
        }

        // Подсказка во время жеста
        val hint = when {
            dragId != null && dragMode == Mode.THROW -> aimPower().let {
                if (it < MIN_POWER) "Тяни сильнее" else "Сила ${(it * 100).roundToInt()}%"
            }
            dragId != null && dragMode == Mode.MOVE ->
                if (moveTarget(state, dragId!!, finger.x, finger.y) == null) "Здесь тесно" else "Отпусти, чтобы встать сюда"
            canAct && mode == Mode.MOVE -> "Перетащи человечка (один раз за ход)"
            else -> null
        }
        hint?.let {
            Text(
                it,
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 80.dp)
                    .background(Color.White.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                fontWeight = FontWeight.Bold,
            )
        }

        banner?.let {
            Text(
                it,
                Modifier.align(Alignment.Center)
                    .background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                fontSize = 30.sp, fontWeight = FontWeight.Black,
                color = if (it.startsWith("В ГОЛОВУ")) TeamRed else Ice,
            )
        }

        val gone = ui as? RoomUi.Gone
        val winner = state.winner
        when {
            gone != null -> InfoCard("Игра окончена", gone.reason, "В меню", onExit)
            waitingGuest -> InfoCard(
                "Код комнаты: ${room?.code}",
                "Скажите этот код другу — пусть нажмёт «Войти» и введёт его.",
                "Отмена", onExit,
            )
            winner != null && flying == null && banner == null -> {
                val title = when {
                    !online -> "Победили ${teamName(winner)}!"
                    winner == session.myTeam -> "Победа! 🏆"
                    else -> "Поражение ☃"
                }
                InfoCard(title, "Бросков в игре: ${state.validThrows}", "В меню", onExit)
            }
        }
    }
}

@Composable
private fun ModeButton(
    text: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit,
) {
    if (selected) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxHeight()) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxHeight()) { Text(text) }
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

private fun DrawScope.drawKid(vp: Viewport, c: Offset, color: Color, alpha: Float = 1f) {
    drawCircle(Color(0x33000000), vp.len(BODY_R), c + Offset(5f, 8f), alpha = alpha)  // тень
    drawCircle(color, vp.len(BODY_R), c, alpha = alpha)                                // тело (плечи)
    drawCircle(Color(0x33000000), vp.len(BODY_R), c, style = Stroke(3f), alpha = alpha)
    drawCircle(Color(0xFFF2C9A0), vp.len(HEAD_R), c, alpha = alpha)                    // голова
    drawCircle(lerp(color, Color.Black, 0.25f), vp.len(HEAD_R * 0.78), c, alpha = alpha) // шапка
    drawCircle(Color.White, vp.len(7.0), c, alpha = alpha)                             // помпон
}

private fun DrawScope.drawFighters(
    vp: Viewport, state: GameState, pos: (Int) -> Pt, active: Team?, hitId: Int?, hideId: Int?,
) {
    for (f in FIGHTERS) {
        val c = vp.toScreen(pos(f.id))
        val hp = state.hp[f.id] ?: 0
        val alive = hp > 0
        val color = if (alive) teamColor(f.team) else Color(0xFFB0B8C0)

        if (alive && f.team == active) {
            drawCircle(Color(0x66FFC83D), vp.len(BODY_R + 16), c)
        }
        // во время перетаскивания оригинал полупрозрачный, а "призрак" рисуется отдельно
        drawKid(vp, c, color, alpha = if (f.id == hideId) 0.35f else 1f)

        if (!alive) {
            drawCircle(Color.White.copy(alpha = 0.8f), vp.len(BODY_R * 0.7), c + Offset(vp.len(10.0), vp.len(6.0)))
        }
        if (f.id == hitId) {
            drawCircle(Color(0xCCFF3B30), vp.len(BODY_R + 10), c, style = Stroke(8f))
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

private fun DrawScope.drawMoveGhost(vp: Viewport, state: GameState, id: Int, finger: Pt) {
    val from = state.posOf(id)
    // круг, в пределах которого можно двигаться
    drawCircle(
        Color(0x553C78C8), vp.len(MOVE_LIMIT), vp.toScreen(from),
        style = Stroke(3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))),
    )
    val to = moveTarget(state, id, finger.x, finger.y)
    if (to == null) {
        drawCircle(Color(0x66FF3B30), vp.len(BODY_R), vp.toScreen(finger))
        return
    }
    drawLine(Color(0x663C78C8), vp.toScreen(from), vp.toScreen(to), strokeWidth = 5f)
    drawKid(vp, vp.toScreen(to), teamColor(FIGHTERS[id].team), alpha = 0.85f)
}

private fun DrawScope.drawAim(vp: Viewport, from: Pt, finger: Pt, power: Double) {
    val c = vp.toScreen(from)
    val f = vp.toScreen(finger)
    // "резинка" от человечка к пальцу
    drawLine(Color(0x99555555), c, f, strokeWidth = 6f)
    drawCircle(Color.White, vp.len(BALL_R), f)
    drawCircle(Color.Gray, vp.len(BALL_R), f, style = Stroke(2f))
    if (power < MIN_POWER) return
    // направление броска — в обратную сторону
    val dx = from.x - finger.x
    val dy = from.y - finger.y
    val n = hypot(dx, dy)
    val len = rangeFor(power) * 0.4
    val end = vp.toScreen(from.x + dx / n * len, from.y + dy / n * len)
    drawLine(
        lerp(Color(0xFF43A047), Color(0xFFE53935), power.toFloat()), c, end,
        strokeWidth = 8f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f)),
    )
}

private fun DrawScope.drawSnowball(vp: Viewport, r: ThrowResult, p: Float) {
    val d = r.distance * p
    val ground = vp.toScreen(r.startX + r.dirX * d, r.startY + r.dirY * d)
    val arc = sin(PI * p).toFloat()
    drawCircle(Color(0x33000000), vp.len(BALL_R) * (1f - 0.3f * arc), ground)          // тень на снегу
    val ball = ground - Offset(0f, vp.len(70.0) * arc)                                   // снежок в воздухе
    val rad = vp.len(BALL_R) * (1f + 0.5f * arc)
    drawCircle(Color.White, rad, ball)
    drawCircle(Color(0xFF9CC4EA), rad, ball, style = Stroke(3f))
}

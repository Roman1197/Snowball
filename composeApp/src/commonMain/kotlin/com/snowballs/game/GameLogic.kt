package com.snowballs.game

import kotlinx.serialization.Serializable
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Вся игровая логика — чистые функции без случайности.
 * Оба телефона получают один и тот же список событий из Firebase,
 * проигрывают его через replay() и получают одинаковый результат.
 *
 * Координаты "мира": поле 1000 x 1600. Команда HOST (красные) внизу,
 * GUEST (синие) вверху. Гостю поле рисуется перевёрнутым, так что
 * каждый игрок видит свою команду снизу.
 * Вид сверху: большой круг — тело (плечи), маленький круг в центре — голова.
 *
 * Ход игрока: (необязательно) один раз передвинуть одного человечка
 * по своей половине поля, затем бросить снежок любым живым человечком.
 */

object Field {
    const val W = 1000.0
    const val H = 1600.0
}

const val BODY_R = 58.0
const val HEAD_R = 26.0
const val BALL_R = 14.0
const val MAX_HP = 100
const val MAX_DRAG = 280.0     // насколько далеко можно оттянуть палец (в единицах поля)
const val MIN_POWER = 0.12     // слабее — бросок не засчитывается
const val HEADSHOT_MULT = 2
const val MOVE_LIMIT = 260.0   // на сколько можно передвинуть человечка за ход
const val HALF_MARGIN = 20.0   // отступ от центральной линии

enum class Team { HOST, GUEST;
    fun other() = if (this == HOST) GUEST else HOST
}

data class Pt(val x: Double, val y: Double)

data class Fighter(val id: Int, val team: Team, val startX: Double, val startY: Double)

data class SnowPile(val x: Double, val y: Double, val r: Double)

val FIGHTERS: List<Fighter> = listOf(
    Fighter(0, Team.HOST, 200.0, 1320.0),
    Fighter(1, Team.HOST, 500.0, 1410.0),
    Fighter(2, Team.HOST, 800.0, 1320.0),
    Fighter(3, Team.GUEST, 800.0, 280.0),
    Fighter(4, Team.GUEST, 500.0, 190.0),
    Fighter(5, Team.GUEST, 200.0, 280.0),
)

/** Сугробы-укрытия посередине поля: снежок в них застревает. */
val PILES: List<SnowPile> = listOf(
    SnowPile(310.0, 800.0, 62.0),
    SnowPile(690.0, 800.0, 62.0),
)

const val TYPE_THROW = "throw"
const val TYPE_MOVE = "move"

/** Одно событие игры. Именно это пишется в Firebase. */
@Serializable
data class GameEvent(
    val type: String = TYPE_THROW,
    val fighter: Int = 0,
    // для броска
    val dirX: Double = 0.0,
    val dirY: Double = 0.0,
    val power: Double = 0.0,
    // для перемещения
    val x: Double = 0.0,
    val y: Double = 0.0,
    val by: String = "",
)

data class ThrowResult(
    val startX: Double,
    val startY: Double,
    val dirX: Double,
    val dirY: Double,
    val distance: Double,      // сколько пролетел снежок
    val targetId: Int?,        // в кого попал (null — мимо)
    val headshot: Boolean,
    val damage: Int,
    val hitPile: Boolean,
)

data class MoveResult(val fighter: Int, val from: Pt, val to: Pt)

data class GameState(
    val hp: Map<Int, Int>,
    val pos: Map<Int, Pt>,
    val turn: Team,
    val winner: Team?,
    val validThrows: Int,
    val movedThisTurn: Boolean,
) {
    fun alive(id: Int) = (hp[id] ?: 0) > 0
    fun posOf(id: Int) = pos.getValue(id)
}

/** Результат одного события: новое состояние + что анимировать. */
data class Step(val state: GameState, val throwResult: ThrowResult? = null, val move: MoveResult? = null)

fun initialState() = GameState(
    hp = FIGHTERS.associate { it.id to MAX_HP },
    pos = FIGHTERS.associate { it.id to Pt(it.startX, it.startY) },
    turn = Team.HOST,
    winner = null,
    validThrows = 0,
    movedThisTurn = false,
)

fun rangeFor(power: Double) = 380.0 + 1150.0 * power

fun damageFor(power: Double, headshot: Boolean): Int {
    val base = (12 + 28 * power).roundToInt()          // 12..40
    return if (headshot) base * HEADSHOT_MULT else base // голова: до 80
}

// ---------- Перемещение ----------

/**
 * Куда реально встанет человечек, если игрок тянет его в (x, y):
 * не дальше MOVE_LIMIT и только по своей половине.
 * null — двигать нельзя (не его ход, уже двигали, тесно рядом с другим).
 */
fun moveTarget(state: GameState, id: Int, x: Double, y: Double): Pt? {
    if (state.winner != null || state.movedThisTurn) return null
    val f = FIGHTERS.getOrNull(id) ?: return null
    if (f.team != state.turn || !state.alive(id)) return null
    val from = state.posOf(id)

    var dx = x - from.x
    var dy = y - from.y
    val len = hypot(dx, dy)
    if (len > MOVE_LIMIT) { dx *= MOVE_LIMIT / len; dy *= MOVE_LIMIT / len }

    val half = Field.H / 2
    val nx = (from.x + dx).coerceIn(BODY_R, Field.W - BODY_R)
    val ny = if (f.team == Team.HOST) {
        (from.y + dy).coerceIn(half + BODY_R + HALF_MARGIN, Field.H - BODY_R)
    } else {
        (from.y + dy).coerceIn(BODY_R, half - BODY_R - HALF_MARGIN)
    }

    for (o in FIGHTERS) {
        if (o.id == id || !state.alive(o.id)) continue
        val p = state.posOf(o.id)
        if (hypot(p.x - nx, p.y - ny) < BODY_R * 2) return null
    }
    for (p in PILES) {
        if (hypot(p.x - nx, p.y - ny) < BODY_R + p.r) return null
    }
    return Pt(nx, ny)
}

// ---------- Бросок ----------

/**
 * Расстояние вдоль луча, на котором шар радиуса BALL_R касается круга (cx, cy, r),
 * или null, если не касается на отрезке [0, len].
 */
private fun touchDistance(
    sx: Double, sy: Double, dx: Double, dy: Double, len: Double,
    cx: Double, cy: Double, r: Double,
): Double? {
    val rr = r + BALL_R
    val fx = sx - cx
    val fy = sy - cy
    val b = fx * dx + fy * dy
    val c = fx * fx + fy * fy - rr * rr
    val disc = b * b - c
    if (disc < 0) return null
    val t = -b - sqrt(disc)
    if (t < 0 || t > len) return null
    return t
}

/** Минимальное расстояние от центра цели до траектории. */
private fun closestApproach(
    sx: Double, sy: Double, dx: Double, dy: Double, len: Double, cx: Double, cy: Double,
): Double {
    val t = ((cx - sx) * dx + (cy - sy) * dy).coerceIn(0.0, len)
    return hypot(sx + dx * t - cx, sy + dy * t - cy)
}

/** Считает бросок. null — бросок недопустим. */
fun simulateThrow(e: GameEvent, state: GameState): ThrowResult? {
    if (state.winner != null) return null
    val shooter = FIGHTERS.getOrNull(e.fighter) ?: return null
    if (shooter.team != state.turn || !state.alive(shooter.id)) return null
    val power = e.power.coerceIn(0.0, 1.0)
    if (power < MIN_POWER) return null
    val norm = hypot(e.dirX, e.dirY)
    if (norm < 1e-6) return null
    val dx = e.dirX / norm
    val dy = e.dirY / norm

    val sp = state.posOf(shooter.id)
    // Стартуем с края тела, чтобы не попасть в себя
    val sx = sp.x + dx * (BODY_R + BALL_R + 2)
    val sy = sp.y + dy * (BODY_R + BALL_R + 2)
    val len = min(rangeFor(power), exitDistance(sx, sy, dx, dy))

    var bestT = len
    var target: Int? = null
    var pile = false

    for (p in PILES) {
        val d = touchDistance(sx, sy, dx, dy, len, p.x, p.y, p.r) ?: continue
        if (d < bestT) { bestT = d; pile = true; target = null }
    }
    for (f in FIGHTERS) {
        if (f.team == shooter.team || !state.alive(f.id)) continue // по своим снежок летит поверх голов
        val fp = state.posOf(f.id)
        val d = touchDistance(sx, sy, dx, dy, len, fp.x, fp.y, BODY_R) ?: continue
        if (d < bestT) { bestT = d; target = f.id; pile = false }
    }

    var headshot = false
    var damage = 0
    if (target != null) {
        val tp = state.posOf(target)
        headshot = closestApproach(sx, sy, dx, dy, len, tp.x, tp.y) <= HEAD_R + BALL_R
        damage = damageFor(power, headshot)
    }
    return ThrowResult(sx, sy, dx, dy, bestT, target, headshot, damage, pile)
}

private fun exitDistance(sx: Double, sy: Double, dx: Double, dy: Double): Double {
    var t = Double.MAX_VALUE
    if (dx > 0) t = min(t, (Field.W - sx) / dx)
    if (dx < 0) t = min(t, -sx / dx)
    if (dy > 0) t = min(t, (Field.H - sy) / dy)
    if (dy < 0) t = min(t, -sy / dy)
    return max(0.0, t)
}

// ---------- Применение событий ----------

/** Применяет одно событие. null — событие недопустимо и игнорируется. */
fun step(state: GameState, e: GameEvent): Step? = when (e.type) {
    TYPE_MOVE -> moveTarget(state, e.fighter, e.x, e.y)?.let { to ->
        val from = state.posOf(e.fighter)
        Step(
            state.copy(pos = state.pos + (e.fighter to to), movedThisTurn = true),
            move = MoveResult(e.fighter, from, to),
        )
    }
    TYPE_THROW -> simulateThrow(e, state)?.let { r ->
        val hp = state.hp.toMutableMap()
        r.targetId?.let { hp[it] = max(0, (hp[it] ?: 0) - r.damage) }
        val hostAlive = FIGHTERS.any { it.team == Team.HOST && (hp[it.id] ?: 0) > 0 }
        val guestAlive = FIGHTERS.any { it.team == Team.GUEST && (hp[it.id] ?: 0) > 0 }
        val winner = when {
            !guestAlive -> Team.HOST
            !hostAlive -> Team.GUEST
            else -> null
        }
        Step(
            state.copy(
                hp = hp, turn = state.turn.other(), winner = winner,
                validThrows = state.validThrows + 1, movedThisTurn = false,
            ),
            throwResult = r,
        )
    }
    else -> null
}

/** Проигрывает все события по порядку. Недопустимые игнорируются. */
fun replay(events: List<GameEvent>): GameState =
    events.fold(initialState()) { s, e -> step(s, e)?.state ?: s }

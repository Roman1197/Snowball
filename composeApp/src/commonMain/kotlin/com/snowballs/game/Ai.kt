package com.snowballs.game

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

enum class Difficulty(
    val title: String,
    val angleError: Double,   // разброс прицела, радианы
    val powerError: Double,   // разброс силы
    val aimHeadChance: Double, // как часто целится именно в голову
) {
    EASY("Лёгкий", 0.16, 0.18, 0.2),
    NORMAL("Средний", 0.08, 0.10, 0.5),
    HARD("Сложный", 0.035, 0.05, 0.85),
}

/**
 * Простой компьютерный противник.
 * Перебирает все пары «свой человечек → живой враг», проверяет через simulateThrow,
 * долетит ли снежок без сугробов, и выбирает лучший бросок. Потом добавляет «человеческую»
 * ошибку прицела в зависимости от сложности.
 * Если чистого выстрела нет, сначала двигает человечка туда, откуда он есть.
 */
class SnowballAi(private val difficulty: Difficulty, private val rnd: Random = Random.Default) {

    /** События хода компьютера: [move?] + throw. */
    fun planTurn(state: GameState): List<GameEvent> {
        val team = state.turn
        var s = state
        val out = mutableListOf<GameEvent>()

        val best = bestShot(s, team)
        val wantsToDodge = rnd.nextDouble() < 0.3
        if (best == null || best.score < 1.0 || wantsToDodge) {
            planMove(s, team, needShot = best == null || best.score < 1.0)?.let { mv ->
                step(s, mv)?.let { s = it.state; out += mv }
            }
        }

        val shot = bestShot(s, team) ?: fallbackShot(s, team) ?: return out
        out += addError(shot.event)
        return out
    }

    private data class Shot(val event: GameEvent, val score: Double)

    private fun aimAt(state: GameState, shooterId: Int, tx: Double, ty: Double): GameEvent {
        val p = state.posOf(shooterId)
        val dx = tx - p.x
        val dy = ty - p.y
        val dist = hypot(dx, dy)
        // сила, при которой снежок долетает чуть дальше цели
        val power = ((dist + 40 - 380.0) / 1150.0).coerceIn(MIN_POWER + 0.03, 1.0)
        return GameEvent(type = TYPE_THROW, fighter = shooterId, dirX = dx, dirY = dy, power = power)
    }

    private fun bestShot(state: GameState, team: Team): Shot? {
        var best: Shot? = null
        for (me in FIGHTERS) {
            if (me.team != team || !state.alive(me.id)) continue
            for (enemy in FIGHTERS) {
                if (enemy.team == team || !state.alive(enemy.id)) continue
                val ep = state.posOf(enemy.id)
                val e = aimAt(state, me.id, ep.x, ep.y)
                val r = simulateThrow(e, state) ?: continue
                if (r.targetId == null) continue
                val hp = state.hp[r.targetId] ?: 0
                // Чем больше урон и чем ближе к добиванию — тем лучше
                var score = 1.0 + r.damage / 40.0
                if (r.damage >= hp) score += 3.0
                score += (MAX_HP - hp) / 100.0
                score -= r.distance / 4000.0 // ближние броски точнее
                if (best == null || score > best.score) best = Shot(e, score)
            }
        }
        return best
    }

    /** Если чистых выстрелов нет — бросаем хоть куда-то в ближайшего врага. */
    private fun fallbackShot(state: GameState, team: Team): Shot? {
        val me = FIGHTERS.firstOrNull { it.team == team && state.alive(it.id) } ?: return null
        val enemy = FIGHTERS.firstOrNull { it.team != team && state.alive(it.id) } ?: return null
        val ep = state.posOf(enemy.id)
        return Shot(aimAt(state, me.id, ep.x, ep.y), 0.0)
    }

    private fun planMove(state: GameState, team: Team, needShot: Boolean): GameEvent? {
        var bestMove: GameEvent? = null
        var bestScore = Double.NEGATIVE_INFINITY
        repeat(40) {
            val me = FIGHTERS.filter { it.team == team && state.alive(it.id) }.randomOrNull(rnd) ?: return null
            val p = state.posOf(me.id)
            val a = rnd.nextDouble() * 2 * kotlin.math.PI
            val d = MOVE_LIMIT * (0.3 + 0.7 * rnd.nextDouble())
            val to = moveTarget(state, me.id, p.x + cos(a) * d, p.y + sin(a) * d) ?: return@repeat
            val ev = GameEvent(type = TYPE_MOVE, fighter = me.id, x = to.x, y = to.y)
            val after = step(state, ev)?.state ?: return@repeat
            val shot = bestShot(after, team)
            var score = shot?.score ?: -1.0
            // уклонение: меньше врагов, которые могут в нас попасть
            if (!needShot) score -= threatsOn(after, me.id) * 0.8
            if (score > bestScore) { bestScore = score; bestMove = ev }
        }
        return bestMove
    }

    /** Сколько вражеских человечков могут попасть в этого (грубая оценка: линия не закрыта сугробом). */
    private fun threatsOn(state: GameState, id: Int): Int {
        val target = state.posOf(id)
        val team = FIGHTERS[id].team
        return FIGHTERS.count { e ->
            if (e.team == team || !state.alive(e.id)) return@count false
            val r = simulateThrow(
                aimAt(state, e.id, target.x, target.y),
                state.copy(turn = e.team, movedThisTurn = false),
            )
            r?.targetId == id
        }
    }

    private fun addError(e: GameEvent): GameEvent {
        val d = difficulty
        // целимся в голову или чуть мимо неё (в тело)
        val bodyOffset = if (rnd.nextDouble() < d.aimHeadChance) 0.0 else (rnd.nextDouble() - 0.5) * 0.12
        val angle = atan2(e.dirY, e.dirX) + (rnd.nextDouble() - 0.5) * 2 * d.angleError + bodyOffset
        val power = (e.power + (rnd.nextDouble() - 0.5) * 2 * d.powerError).coerceIn(MIN_POWER + 0.02, 1.0)
        return e.copy(dirX = cos(angle), dirY = sin(angle), power = power)
    }
}

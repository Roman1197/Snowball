package com.snowballs.game

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

enum class Difficulty(
    val title: String,
    val aimError: Double,     // промах по X, единиц поля
    val powerError: Double,   // разброс силы
    val thinkTime: Double,    // как часто выбирает новую цель, секунд
    val speed: Double,        // скорость бега относительно игрока
    val dodgeChance: Double,  // шанс увернуться от летящего снежка
    val fireGap: Double,      // минимальная пауза между бросками всей команды
) {
    EASY("Лёгкий", 90.0, 0.15, 2.6, 0.55, 0.15, 1.6),
    NORMAL("Средний", 45.0, 0.08, 1.9, 0.75, 0.45, 1.0),
    HARD("Сложный", 18.0, 0.04, 1.3, 0.95, 0.8, 0.6),
}

/**
 * Компьютер управляет синими в реальном времени:
 * выбирает цель, выбегает напротив неё, набирает нужную силу и бросает;
 * уворачивается от летящих в него снежков.
 */
class SnowballAi(private val d: Difficulty, private val rnd: Random = Random.Default) {

    private class Brain(var tx: Double, var ty: Double) {
        var target = -1
        var aimOffset = 0.0
        var charge = -1.0      // сколько секунд уже держит; -1 — не заряжает
        var wantPower = 0.0
        var think = 0.0
        var dodgeTime = 0.0
    }

    private val team = Team.GUEST
    private val brains = mutableMapOf<Int, Brain>()
    private val seenBalls = mutableSetOf<String>()
    private var fireWait = 1.5

    private fun noise() = rnd.nextDouble() * 2 - 1

    fun update(e: GameEngine, dt: Double) {
        if (e.winner != null) return
        fireWait -= dt
        val mine = FIGHTERS.filter { it.team == team && e.alive(it.id) }
        val enemies = FIGHTERS.filter { it.team != team && e.alive(it.id) }
        if (enemies.isEmpty()) return

        for (f in mine) {
            val p = e.pos[f.id]
            val b = brains.getOrPut(f.id) { Brain(p.x, p.y) }
            b.think -= dt
            b.dodgeTime -= dt

            // Уклонение: вражеский снежок летит в нашу сторону по нашей линии
            for (ball in e.balls) {
                if (ball.owner == team || ball.id in seenBalls) continue
                val ahead = (p.y - ball.y) * ball.dirY > 0
                if (ahead && abs(ball.x - p.x) < BODY_R + BALL_R + 20 && abs(ball.y - p.y) < 700) {
                    seenBalls += ball.id
                    if (rnd.nextDouble() < d.dodgeChance) {
                        val side = if (ball.x > p.x) -1.0 else 1.0
                        b.tx = p.x + side * (BODY_R * 2.6)
                        if (b.tx < BODY_R || b.tx > Field.W - BODY_R) b.tx = p.x - side * BODY_R * 2.6
                        b.dodgeTime = 0.5
                        b.charge = -1.0
                    }
                }
            }

            // Новая цель
            if (b.think <= 0 && b.dodgeTime <= 0) {
                val t = if (rnd.nextDouble() < 0.6) enemies.minBy { e.hp[it.id] } else enemies.random(rnd)
                b.target = t.id
                b.aimOffset = noise() * d.aimError
                val yr = halfRange(team)
                b.ty = yr.start + rnd.nextDouble() * (yr.endInclusive - yr.start) * 0.7
                b.think = d.thinkTime * (0.7 + 0.6 * rnd.nextDouble())
            }

            // Бежим напротив цели (на сложном — следим за ней постоянно)
            if (b.dodgeTime <= 0 && b.target >= 0 && e.alive(b.target)) {
                b.tx = e.pos[b.target].x + b.aimOffset
            }
            e.moveToward(f.id, b.tx, b.ty, dt, MOVE_SPEED * d.speed)

            // Заряд и бросок
            if (b.charge < 0 && fireWait <= 0 && e.canThrow(f.id) && b.dodgeTime <= 0 &&
                b.target >= 0 && e.alive(b.target) && abs(e.pos[f.id].x - b.tx) < 60
            ) {
                val dist = abs(e.pos[b.target].y - e.pos[f.id].y)
                b.wantPower = (powerForDistance(dist + 40) + noise() * d.powerError).coerceIn(MIN_POWER + 0.02, 1.0)
                b.charge = 0.0
                fireWait = d.fireGap * (0.8 + 0.4 * rnd.nextDouble())
            }
            if (b.charge >= 0) {
                b.charge += dt
                val power = b.charge / CHARGE_TIME
                if (power >= b.wantPower) {
                    e.throwBall(f.id, max(power, MIN_POWER).coerceAtMost(1.0))
                    b.charge = -1.0
                    b.think = 0.0 // после броска — новая цель
                }
            }
        }
    }
}

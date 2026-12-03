package com.snowballs.net

import com.snowballs.game.Ball
import com.snowballs.game.Difficulty
import com.snowballs.game.GameEngine
import com.snowballs.game.Hit
import com.snowballs.game.Pt
import com.snowballs.game.SnowballAi
import com.snowballs.game.Team
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

sealed interface SessionStatus {
    data class Waiting(val code: String) : SessionStatus
    data object Playing : SessionStatus
    data class Gone(val reason: String) : SessionStatus
}

/** Что пришло от соперника по сети. */
sealed interface Remote {
    data class Pos(val id: Int, val x: Double, val y: Double) : Remote
    data class BallThrown(
        val id: String, val owner: Team,
        val x: Double, val y: Double, val dirX: Double, val dirY: Double, val power: Double,
    ) : Remote
    data class HitMsg(val hit: Hit) : Remote
}

interface GameSession {
    /** Кем управляет этот телефон. */
    val myTeam: Team
    /** Как назвать соперника: «соперник» / «компьютер». */
    val opponentLabel: String
    /** true — все попадания считаем сами (игра с компьютером). */
    val judgeAll: Boolean
    val status: Flow<SessionStatus>
    val remote: Flow<Remote>
    fun sendPos(id: Int, p: Pt) {}
    fun sendBall(b: Ball) {}
    fun sendHit(h: Hit) {}
    /** Вызывается каждый кадр — тут думает компьютер. */
    fun tick(engine: GameEngine, dt: Double) {}
    suspend fun leave() {}
}

/** Игра против компьютера: игрок — красные (снизу), компьютер — синие. Без интернета. */
class AiSession(difficulty: Difficulty) : GameSession {
    override val myTeam = Team.HOST
    override val opponentLabel = "компьютер"
    override val judgeAll = true
    override val status: Flow<SessionStatus> = flowOf(SessionStatus.Playing)
    override val remote: Flow<Remote> = emptyFlow()

    private val ai = SnowballAi(difficulty)

    override fun tick(engine: GameEngine, dt: Double) = ai.update(engine, dt)
}

fun randomId(len: Int = 12, alphabet: String = "abcdefghijklmnopqrstuvwxyz0123456789") =
    (1..len).map { alphabet.random() }.joinToString("")

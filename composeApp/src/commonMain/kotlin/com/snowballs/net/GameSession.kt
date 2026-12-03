package com.snowballs.net

import com.snowballs.game.Difficulty
import com.snowballs.game.GameEvent
import com.snowballs.game.SnowballAi
import com.snowballs.game.TYPE_MOVE
import com.snowballs.game.Team
import com.snowballs.game.replay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RoomSnapshot(
    val code: String,
    val hostId: String,
    val guestId: String?,
    val events: List<GameEvent>,
)

interface GameSession {
    /** За кого играет этот телефон. */
    val myTeam: Team
    val myId: String
    /** Как называть соперника в статусе: «Ход соперника…» / «Ход компьютера…» */
    val opponentLabel: String get() = "соперника"
    val room: Flow<RoomSnapshot?>
    suspend fun sendEvent(t: GameEvent)
    suspend fun leave() {}
}

/**
 * Игра против компьютера. Игрок — красные (снизу), компьютер — синие.
 * Работает без интернета и без Firebase.
 */
class AiSession(difficulty: Difficulty) : GameSession {
    override val myTeam = Team.HOST
    override val myId = "player"
    override val opponentLabel = "компьютера"

    private val ai = SnowballAi(difficulty)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val state = MutableStateFlow<RoomSnapshot?>(RoomSnapshot("AI", myId, "computer", emptyList()))
    override val room: Flow<RoomSnapshot?> = state

    private fun append(e: GameEvent) {
        state.update { cur -> cur?.copy(events = cur.events + e) }
    }

    override suspend fun sendEvent(t: GameEvent) {
        append(t.copy(by = myId))
        val s = replay(state.value?.events ?: return)
        if (s.turn == Team.GUEST && s.winner == null) {
            scope.launch {
                delay(2200) // даём доиграть анимацию броска игрока
                val plan = ai.planTurn(replay(state.value?.events ?: return@launch))
                for (e in plan) {
                    append(e.copy(by = "computer"))
                    delay(if (e.type == TYPE_MOVE) 900 else 0)
                }
            }
        }
    }

    override suspend fun leave() {
        scope.cancel()
    }
}

fun randomId(len: Int = 12, alphabet: String = "abcdefghijklmnopqrstuvwxyz0123456789") =
    (1..len).map { alphabet.random() }.joinToString("")

package com.snowballs.net

import com.snowballs.game.Team
import com.snowballs.game.GameEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

data class RoomSnapshot(
    val code: String,
    val hostId: String,
    val guestId: String?,
    val events: List<GameEvent>,
)

interface GameSession {
    /** За кого играет этот телефон. null — игра вдвоём на одном телефоне. */
    val myTeam: Team?
    val myId: String
    val room: Flow<RoomSnapshot?>
    suspend fun sendEvent(t: GameEvent)
    suspend fun leave() {}
}

/** Игра вдвоём на одном устройстве — удобно и для проверки без Firebase. */
class LocalSession : GameSession {
    override val myTeam: Team? = null
    override val myId = "local"
    private val state = MutableStateFlow<RoomSnapshot?>(RoomSnapshot("—", "local", "local", emptyList()))
    override val room: Flow<RoomSnapshot?> = state

    override suspend fun sendEvent(t: GameEvent) {
        val cur = state.value ?: return
        state.value = cur.copy(events = cur.events + t)
    }
}

fun randomId(len: Int = 12, alphabet: String = "abcdefghijklmnopqrstuvwxyz0123456789") =
    (1..len).map { alphabet.random() }.joinToString("")

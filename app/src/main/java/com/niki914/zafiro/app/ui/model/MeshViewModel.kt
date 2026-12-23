package com.niki914.zafiro.app.ui.model

import androidx.lifecycle.viewModelScope
import com.niki914.uikit.base.ComposeMVIViewModel
import com.niki914.zafiro.app.mesh.Mesh
import com.niki914.zafiro.app.mesh.MeshState
import com.niki914.zafiro.app.mesh.MeshInvite
import com.niki914.zafiro.app.mesh.MeshRole
import com.niki914.zafiro.app.mesh.MeshWire
import kotlinx.coroutines.launch
import com.niki914.zafiro.app.mesh.validRelay

internal val meshEfforts = listOf("", "low", "medium", "high")
private val MeshState.canAssign: Boolean
    get() = role == MeshRole.Group && connected && self.isNotBlank() && self == coordinator

internal data class MeshUiState(
    val session: MeshState = Mesh.state.value,
    val url: String = "",
    val local: Boolean = true,
    val bluetooth: Boolean = false,
    val bluetoothDenied: Boolean = false,
    val name: String = "",
    val secret: String = "",
    val reveal: Boolean = false,
    val peer: String = "",
    val kind: String = "message",
    val effort: String = "",
    val draft: String = "",
    val reviewId: String? = null,
    val failed: Boolean = false,
    val invite: MeshInvite? = null,
    val scanned: MeshInvite? = null,
    val invalidQr: Boolean = false,
    val inviteWhenReady: Boolean = false,
) {
    val validUrl: Boolean get() = url.trim().length <= 512 && validRelay(url.trim())
    val room: String get() = Mesh.roomId(secret.trim())
    val canCreate: Boolean
        get() = !session.connected && !session.connecting && (if (url.isBlank()) local || bluetooth else validUrl) &&
            MeshWire.validName(name.trim())
    val canConnect get() = canCreate && room.isNotEmpty()
    val isCoordinator: Boolean get() = session.canAssign
    val kinds: List<String> get() = if (isCoordinator) listOf("message", "context", "task", "status")
        else listOf("message", "context", "status")
    val canSend: Boolean
        get() = session.connected && kind in kinds && draft.trim().length in 1..2000 && when (peer) {
            "*" -> kind == "task" && session.peers.keys.any { it != session.self }
            else -> peer.isNotEmpty() && peer in session.peers && peer != session.self
        }
    val review get() = session.inbox.firstOrNull { it.id == reviewId && it.pending && it.kind in setOf("task", "open_app") }

    override fun toString() = "MeshUiState(connected=${session.connected}, peers=${session.peers.size})"
}

internal sealed interface MeshIntent {
    class Bluetooth(val value: Boolean, val denied: Boolean = false) : MeshIntent
    class Local(val value: Boolean) : MeshIntent
    class Copy(val sensitive: Boolean) : MeshIntent
    class Url(val value: String) : MeshIntent
    class Name(val value: String) : MeshIntent
    class Secret(val value: String) : MeshIntent
    data object CreateHub : MeshIntent
    data object Invite : MeshIntent
    data object CopyInviteRoom : MeshIntent
    data object DismissQr : MeshIntent
    class Scan(val value: String) : MeshIntent
    data object Join : MeshIntent
    class Media(val allow: Boolean) : MeshIntent
    data object Generate : MeshIntent
    data object ShowCode : MeshIntent
    data object Connect : MeshIntent
    data object Disconnect : MeshIntent
    class Select(val peer: String) : MeshIntent
    class Kind(val value: String) : MeshIntent
    class Draft(val value: String) : MeshIntent
    data object Claim : MeshIntent
    class Effort(val value: String) : MeshIntent
    data object Send : MeshIntent
    class Review(val id: String?) : MeshIntent
    class Decide(val id: String, val allow: Boolean) : MeshIntent
}

internal class MeshClipboard(val text: String, val sensitive: Boolean)

internal class MeshViewModel : ComposeMVIViewModel<MeshIntent, MeshUiState, MeshClipboard>() {
    override fun initUiState() = MeshUiState(name = android.os.Build.MODEL.orEmpty().trim().take(32).ifBlank { "Android" })

    init {
        viewModelScope.launch {
            Mesh.state.collect { next ->
                updateState {
                    val lostTaskRole = kind == "task" && !next.canAssign
                    copy(
                        session = next,
                        invite = when {
                            next.self.isBlank() -> null
                            inviteWhenReady && next.role == MeshRole.Hub -> Mesh.invite()
                            else -> invite
                        },
                        inviteWhenReady = inviteWhenReady && next.connecting && next.self.isEmpty(),
                        kind = if (lostTaskRole) "message" else kind,
                        effort = if (next.canAssign) effort else "",
                        secret = if (next.connected) "" else secret,
                        reveal = reveal && !next.connected && !next.connecting,
                        peer = peer.takeIf {
                            next.connected && !lostTaskRole && (it in next.peers || it == "*" && next.peers.isNotEmpty())
                        }.orEmpty(),
                        draft = if (next.connected) draft else "",
                        reviewId = reviewId?.takeIf { id -> next.connected && next.inbox.any { it.id == id && it.pending } },
                        failed = false,
                    )
                }
            }
        }
    }

    override suspend fun handleIntent(intent: MeshIntent) {
        val state = currentState
        when (intent) {
            is MeshIntent.Bluetooth -> updateState { copy(bluetooth = intent.value, bluetoothDenied = intent.denied) }
            is MeshIntent.Local -> updateState { copy(local = intent.value) }
            is MeshIntent.Copy -> if (!state.session.connected && !state.session.connecting && state.room.isNotEmpty()) {
                if (!intent.sensitive || state.reveal) {
                    sendEffect(MeshClipboard(if (intent.sensitive) state.secret.trim() else state.room, intent.sensitive))
                }
            }
            is MeshIntent.Url -> updateState { copy(url = intent.value) }
            is MeshIntent.Name -> updateState { copy(name = intent.value) }
            is MeshIntent.Secret -> updateState { copy(secret = intent.value.trim().lowercase(), reveal = false) }
            MeshIntent.CreateHub -> if (state.canCreate) {
                updateState { copy(inviteWhenReady = true, reveal = false, secret = "", invalidQr = false) }
                val secret = if (state.url.isNotBlank() && state.room.isNotEmpty()) state.secret.trim() else Mesh.newSecret()
                Mesh.connect(state.url.trim(), secret, state.name.trim(), state.local, state.bluetooth, MeshRole.Hub)
            }
            MeshIntent.Invite -> updateState { copy(invite = Mesh.invite()) }
            MeshIntent.CopyInviteRoom -> state.invite?.takeIf { it.relay.isNotEmpty() }?.let {
                sendEffect(MeshClipboard(Mesh.roomId(it.secret), true))
            }
            MeshIntent.DismissQr -> updateState { copy(invite = null, scanned = null, inviteWhenReady = false) }
            is MeshIntent.Scan -> if (!state.session.connected && !state.session.connecting) {
                val parsed = MeshInvite.parse(intent.value, System.currentTimeMillis())
                updateState { copy(scanned = parsed, invalidQr = parsed == null, reveal = false) }
            }
            MeshIntent.Join -> state.scanned?.let { code ->
                if (code.expires <= System.currentTimeMillis()) {
                    updateState { copy(scanned = null, invalidQr = true) }
                } else {
                    updateState { copy(scanned = null, secret = "", reveal = false, invalidQr = false) }
                    Mesh.connect(code.relay, code.secret, state.name.trim(), code.local, code.bluetooth, code.role, code.hub)
                }
            }
            is MeshIntent.Media -> Mesh.allowMedia(intent.allow)
            MeshIntent.Generate -> updateState { copy(secret = Mesh.newSecret(), reveal = true) }
            MeshIntent.ShowCode -> updateState { copy(reveal = !reveal) }
            MeshIntent.Connect -> if (state.canConnect) {
                updateState { copy(reveal = false, failed = false) }
                Mesh.connect(state.url.trim(), state.secret.trim(), state.name.trim(), state.local, state.bluetooth)
            }
            MeshIntent.Disconnect -> {
                updateState { copy(secret = "", reveal = false, draft = "", reviewId = null, invite = null, scanned = null, inviteWhenReady = false) }
                Mesh.disconnect()
            }
            is MeshIntent.Select -> when (intent.peer) {
                "*" -> if (state.isCoordinator) updateState { copy(peer = "*", kind = "task") }
                in state.session.peers -> updateState { copy(peer = intent.peer) }
                else -> Unit
            }
            is MeshIntent.Kind -> if (intent.value in state.kinds) updateState { copy(kind = intent.value) }
            MeshIntent.Claim -> if (state.session.role == MeshRole.Group && state.session.connected && !state.isCoordinator) Mesh.claim()
            is MeshIntent.Effort -> if (state.isCoordinator && intent.value in meshEfforts) {
                updateState { copy(effort = intent.value) }
            }
            is MeshIntent.Draft -> updateState { copy(draft = intent.value) }
            MeshIntent.Send -> if (state.canSend) {
                val effort = if (state.kind == "task") state.effort else ""
                Mesh.send(state.peer, state.kind, state.draft.trim(), effort)
                if (Mesh.state.value.error.isBlank()) updateState { copy(draft = "", failed = false) }
            }
            is MeshIntent.Review -> updateState { copy(reviewId = intent.id) }
            is MeshIntent.Decide -> if (state.session.connected && state.review?.id == intent.id) {
                updateState { copy(reviewId = null) }
                if (intent.allow) Mesh.accept(intent.id) else Mesh.reject(intent.id)
            }
        }
    }

    // The connection code and any server errors stay out of logs and saved state.
    override fun onError(error: Throwable) {
        updateState { copy(failed = true, reveal = false) }
    }
}

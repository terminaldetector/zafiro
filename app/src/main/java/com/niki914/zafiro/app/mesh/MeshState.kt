package com.niki914.zafiro.app.mesh

internal data class MeshState(
    val connected: Boolean = false, val connecting: Boolean = false,
    val self: String = "", val peers: Map<String, String> = emptyMap(),
    val inbox: List<MeshItem> = emptyList(), val error: String = "",
    val coordinator: String = "", val models: Map<String, String> = emptyMap(),
    val wan: Boolean = false, val lan: Boolean = false, val ble: Boolean = false,
)

internal data class MeshItem(
    val id: String, val from: String, val text: String, val kind: String, val pending: Boolean = false,
) {
    override fun toString() = "MeshItem(kind=$kind, pending=$pending)"
}

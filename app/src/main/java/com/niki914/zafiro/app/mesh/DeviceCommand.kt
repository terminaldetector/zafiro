package com.niki914.zafiro.app.mesh

internal enum class DeviceCommand(val wire: String) {
    Status("status"), Message("message"), Pause("pause"), Resume("resume"),
    Next("next"), Previous("previous"), Quieter("quieter"), Louder("louder"), Open("open_app");

    val media get() = this != Status && this != Message && this != Open

    fun valid(value: String) = when (this) {
        Open -> value.length <= 180 && packageName.matches(value)
        Message -> value.isNotBlank() && value.length <= 1000
        else -> value.isEmpty()
    }

    companion object {
        private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        fun parse(op: String) = entries.firstOrNull { it.wire == op }
    }
}

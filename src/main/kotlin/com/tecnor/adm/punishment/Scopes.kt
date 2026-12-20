package com.tecnor.adm.punishment

data class ScopedArguments(val words: List<String>, val scope: String, val silent: Boolean)

fun scopeMatches(scope: String, server: String, world: String? = null) =
    scope == "global" || scope == "server:$server" || world != null && scope == "world:$world"

fun scopedArguments(input: List<String>, worldAllowed: Boolean): ScopedArguments {
    val result = mutableListOf<String>()
    var scope = "global"
    var silent = false
    var index = 0
    while (index < input.size) {
        when (val value = input[index++]) {
            "--silent" -> silent = true
            "-s", "-w" -> {
                require(scope == "global" && index < input.size) { "Supply exactly one scope and its value" }
                require(value != "-w" || worldAllowed) { "World scope is only supported for mutes and warnings" }
                val target = input[index++]
                require(target.matches(Regex("[a-zA-Z0-9_.-]{1,64}"))) { "Invalid scope value" }
                scope = "${if (value == "-s") "server" else "world"}:$target"
            }
            else -> result.add(value)
        }
    }
    return ScopedArguments(result, scope, silent)
}
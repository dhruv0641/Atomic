package com.friday.assistant.tools

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolRegistry @Inject constructor(
    builtInTools: Set<@JvmSuppressWildcards FridayTool>
) {
    private val toolsByName = ConcurrentHashMap<String, FridayTool>()

    init {
        builtInTools.forEach { toolsByName[it.name] = it }
    }

    fun allTools(): List<FridayTool> = toolsByName.values.sortedBy { it.name }

    fun findTool(name: String): FridayTool? = toolsByName[name]

    fun registerDynamicTool(tool: FridayTool) {
        toolsByName[tool.name] = tool
    }

    fun unregisterDynamicTool(name: String) {
        toolsByName.remove(name)
    }
}

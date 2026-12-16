// 保护：拒绝跨会话字段、伪造优先级、空任务及重复提交。
package com.niki914.zafiro.chat.agentic.buildin.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskPoolBuiltinTest {
    @Test fun validatesEntireBatchAndRefusesForgedContext() {
        fun parse(text: String) = parsePoolCommand(requireNotNull(parseScreenObject(text)))
        assertEquals(listOf(TaskPlan("ABC", 8)), parse("""{"operation":"submit","jobs":[{"text":"ABC","priority":8}]}""")?.jobs)
        for (bad in listOf(
            """{"operation":"list","chat":"other"}""",
            """{"operation":"cancel","id":"  "}""",
            """{"operation":"reprioritize","id":"x","priority":"3"}""",
            """{"operation":"submit","jobs":[{"text":"A","priority":1},{"text":"A","priority":2}]}""",
            """{"operation":"submit","jobs":[{"text":"A","priority":10}]}""",
            """{"operation":"submit","jobs":[{"text":"A","priority":5,"screen":"phone"}]}"""
        )) assertNull(parse(bad))
    }
}

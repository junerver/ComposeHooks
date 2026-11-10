package xyz.junerver.compose.ai.usegenerateobject

import kotlin.test.Test
import kotlin.test.assertEquals

class JsonHealingTest {
    @Test
    fun testExtractJsonFromMarkdown() {
        val input =
            """
            ```json
            {"name": "John"}
            ```
            """.trimIndent()
        val result = healJson(input)
        assertEquals("""{"name":"John"}""", result)
    }

    @Test
    fun testExtractJsonFromText() {
        val input = """Here's the result: {"name": "John", "age": 30} and that's it"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testRemoveSingleLineComments() {
        val input = """{"name": "John", // this is a comment
"age": 30}"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testRemoveMultiLineComments() {
        val input = """{"name": "John", /* this is a
multi-line comment */ "age": 30}"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testFixSingleQuotes() {
        val input = """{'name': 'John', 'age': 30}"""
        val result = healJson(input)
        assertEquals("""{"name":'John',"age":30}""", result)
    }

    @Test
    fun testRemoveTrailingCommasInObject() {
        val input = """{"name": "John", "age": 30,}"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testRemoveTrailingCommasInArray() {
        val input = """{"items": [1, 2, 3,]}"""
        val result = healJson(input)
        assertEquals("""{"items":[1,2,3]}""", result)
    }

    @Test
    fun testBalanceMissingClosingBrace() {
        val input = """{"name": "John", "age": 30"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testBalanceMissingClosingBracket() {
        val input = """{"items": [1, 2, 3}"""
        val result = healJson(input)
        assertEquals("""{"items":[1,2,3]}""", result)
    }

    @Test
    fun testBalanceNestedStructures() {
        val input = """{"user": {"name": "John", "items": [1, 2"""
        val result = healJson(input)
        assertEquals("""{"user":{"name":"John","items":[1,2]}}""", result)
    }

    @Test
    fun testComplexScenario() {
        val input =
            """
            ```json
            {
                'name': 'John', // user name
                'age': 30,
                'items': [1, 2, 3,],
                'address': {
                    'city': 'NYC'
            ```
            """.trimIndent()
        val result = healJson(input)
        assertEquals("""{"name":'John',"age":30,"items":[1,2,3],"address":{"city":'NYC'}}""", result)
    }

    @Test
    fun testDisableHealing() {
        val input = """{'name': 'John',}"""
        val result = healJson(input, enableHealing = false)
        assertEquals("""{'name': 'John'}""", result)
    }

    @Test
    fun testEmptyString() {
        val result = healJson("")
        assertEquals("", result)
    }

    @Test
    fun testValidJson() {
        val input = """{"name": "John", "age": 30}"""
        val result = healJson(input)
        assertEquals("""{"name":"John","age":30}""", result)
    }

    @Test
    fun testArrayAtRoot() {
        val input = """[1, 2, 3,]"""
        val result = healJson(input)
        assertEquals("""[1,2,3]""", result)
    }

    @Test
    fun testEscapedQuotesInString() {
        val input = """{"message": "He said \"hello\""}"""
        val result = healJson(input)
        assertEquals("""{"message":"He said \"hello\""}""", result)
    }

    @Test
    fun testUrlInStringValueSurvivesCommentRemoval() {
        // 合法 JSON 里包含 "//"（URL）：注释剥离必须感知字符串字面量，
        // 此前正则会把 "//github.com/foo"} 整段当注释删掉
        val input = """{"repo": "https://github.com/foo"}"""
        val result = healJson(input)
        assertEquals("""{"repo":"https://github.com/foo"}""", result)
    }

    @Test
    fun testPrettyPrintedJsonWithUrlSurvives() {
        val input = "{\n  \"repo\": \"https://github.com/foo\",\n  \"stars\": 42\n}"
        val result = healJson(input)
        assertEquals("""{"repo":"https://github.com/foo","stars":42}""", result)
    }

    @Test
    fun testCommentInsideStringLiteralIsKeptWhileRealCommentRemoved() {
        val input = """{"text": "use // carefully"} // trailing comment"""
        val result = healJson(input)
        assertEquals("""{"text":"use // carefully"}""", result)
    }
}

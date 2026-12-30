package gg.seoai.control

import gg.seoai.control.brain.BrainReply
import gg.seoai.control.brain.DemoBrain
import gg.seoai.control.brain.OpenAiBrain
import gg.seoai.control.brain.ToolSpec
import gg.seoai.control.brain.UserMsg
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainTest {
    private val tools = listOf("open_app", "web_search", "web_scrape", "call", "sms", "set_alarm", "torch", "read_screen", "tap_text", "back", "home", "scroll", "type")
        .map { ToolSpec(it, "", JSONObject()) }

    @Test fun demoParsesCommands() = runTest {
        val b = DemoBrain()
        assertEquals("open_app", b.reply(listOf(UserMsg("open clock")), tools, "").calls.single().name)
        assertEquals("Clock", b.reply(listOf(UserMsg("Open Clock")), tools, "").calls.single().args.getString("name"))
        val search = b.reply(listOf(UserMsg("search weather")), tools, "")
        assertEquals("web_search", search.calls.single().name)
        assertEquals("weather", search.calls.single().args.getString("query"))
        val alarm = b.reply(listOf(UserMsg("alarm 7:30")), tools, "")
        assertEquals("set_alarm", alarm.calls.single().name)
        assertEquals(7, alarm.calls.single().args.getInt("hour"))
        assertEquals(30, alarm.calls.single().args.getInt("minute"))
        assertEquals(false, b.reply(listOf(UserMsg("turn off torch")), tools, "").calls.single().args.getBoolean("on"))
        assertEquals("call", b.reply(listOf(UserMsg("call 1234567890")), tools, "").calls.single().name)
        assertEquals("sms", b.reply(listOf(UserMsg("text 1234567890 running late")), tools, "").calls.single().name)
        assertEquals("read_screen", b.reply(listOf(UserMsg("read screen")), tools, "").calls.single().name)
        assertEquals("tap_text", b.reply(listOf(UserMsg("tap Settings")), tools, "").calls.single().name)
        assertEquals("home", b.reply(listOf(UserMsg("home")), tools, "").calls.single().name)
        val fallback = b.reply(listOf(UserMsg("tell me a joke")), tools, "")
        assertTrue(fallback.calls.isEmpty() && fallback.text.contains("Demo mode"))
    }

    @Test fun openAiToolCallParsed() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().body("""
            {"choices":[{"message":{"content":"","tool_calls":[
              {"id":"c1","type":"function","function":{"name":"open_app","arguments":"{\"name\":\"Clock\"}"}}
            ]}}]}
        """.trimIndent()).build())
        server.start()
        val brain = OpenAiBrain(server.url("/v1").toString(), "sk-test", "gpt-4o-mini")
        val reply = brain.reply(listOf(UserMsg("open clock")), tools, "sys")
        assertEquals("open_app", reply.calls.single().name)
        assertEquals("Clock", reply.calls.single().args.getString("name"))
        val req = server.takeRequest()
        assertEquals("Bearer sk-test", req.headers["Authorization"])
        assertTrue(req.body?.utf8().orEmpty().contains("\"tools\""))
        server.close()
    }

    @Test fun openAiPlainTextParsed() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().body("""{"choices":[{"message":{"content":"Torch is on."}}]}""").build())
        server.start()
        val brain = OpenAiBrain(server.url("/v1").toString(), "", "llama3.2")
        val reply: BrainReply = brain.reply(listOf(UserMsg("turn torch on")), tools, "sys")
        assertEquals("Torch is on.", reply.text)
        assertTrue(reply.calls.isEmpty())
        server.close()
    }
}

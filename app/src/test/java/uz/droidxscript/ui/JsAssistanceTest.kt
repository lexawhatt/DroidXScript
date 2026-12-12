package uz.droidxscript.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.droidxscript.runtime.JsBootstrap

class JsAssistanceTest {
    private fun complete(text: String, name: String, at: Int = text.length) =
        JsAssistance(text).completions(at).single { it.name == name }.apply(text)

    @Test fun matchesPublicBridge() {
        val script = JsBootstrap.buildBootstrapScript("test", true, true)
        val objects = Regex("""(?ms)^( *)const (\w+)Api = Object.freeze\(\{\n(.*?)^\1\}\);""")
            .findAll(script).associate {
                val (indent, name, body) = it.destructured
                val members = Regex("(?m)^$indent    (\\w+):").findAll(body).map { match -> match.groupValues[1] }
                name to members.toSet()
            }
        assertEquals(objects.getValue("droidx"), jsMembers.getValue("droidx").map { it.substringBefore('(') }.toSet())
        for ((path, signatures) in bridgeMembers) {
            val namespace = path.substringAfter('.')
            val members = if (namespace == "device") {
                Regex("""invoke\("device\.(\w+)"""").findAll(script).map { it.groupValues[1] }.toSet()
            } else objects.getValue(namespace)
            assertEquals(path, members, signatures.map { it.substringBefore('(') }.toSet())
        }
    }

    @Test fun chainsAndKeepsExistingCall() {
        assertEquals("droidx." to 7, complete("dr", "droidx"))
        assertEquals("droidx.device." to 14, complete("droidx.de", "device"))
        val result = "droidx.device.getBattery()"
        assertEquals(result to result.length, complete("droidx.device.getB", "getBattery"))
        val line = "droidx.fs.readText('a')"
        assertEquals(line to line.indexOf('\''), complete("droidx.fs.readTxx('a')", "readText", 14))
        assertEquals("console.log()" to 12, complete("console.l", "log"))
    }

    @Test fun understandsContext() {
        val code = "const powerLevel = 10;\npo"
        assertTrue(complete(code, "powerLevel").first.endsWith("powerLevel"))
        for (text in listOf("// droidx.", "/* dr", "'console.", "`droidx.fs.`".dropLast(1), "other.device.", "foo.droidx.")) {
            assertTrue(text, JsAssistance(text).completions(text.length).isEmpty())
        }
        val nested = "droidx.fs.writeText(path, JSON.stringify(')')"
        assertEquals("writeText(path, content)", JsAssistance(nested).callHint(nested.length))
    }

    @Test fun errorsUseUtf16AndIgnoreNonCode() {
        val text = "const x = '🚀'; droidx.device.getBatery();\nconst y = ;\n(]"
        val found = JsAssistance(text).issues
        assertEquals(listOf(text.indexOf("getBatery"), text.lastIndexOf(';'), text.lastIndex), found.map { it.offset })
        val valid = """
            // droidx.missing()
            const a = "";
            const z = /[('"]/g.test(a) && 10 / 2 === 5;
            droidx.device.getInfo(); /* [ */
            droidx.require("./module");
        """.trimIndent()
        assertEquals(emptyList<JsIssue>(), JsAssistance(valid).issues)
    }

    @Test fun boundedAndUnterminated() {
        assertEquals(12, JsAssistance("(".repeat(50000)).issues.size)
        assertEquals(1, JsAssistance("/*/").issues.size)
        assertEquals(1, JsAssistance("'unterminated\nconsole.log()").issues.size)
        assertEquals(1, JsAssistance("droidx.unknown.getInfo()").issues.size)
    }
}

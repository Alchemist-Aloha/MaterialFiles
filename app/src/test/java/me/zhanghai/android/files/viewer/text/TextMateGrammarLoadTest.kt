/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import org.eclipse.tm4e.core.grammar.IStateStack
import org.eclipse.tm4e.core.internal.grammar.tokenattrs.EncodedTokenAttributes
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IRegistryOptions
import org.eclipse.tm4e.core.registry.IThemeSource
import org.eclipse.tm4e.core.registry.Registry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration

class TextMateGrammarLoadTest {
    private val assetDir = File("src/main/assets/textmate")
    private val index = File(assetDir, "index.tsv").bufferedReader()
        .use { SyntaxLanguageIndex(it) }

    private fun loadTheme(name: String, isDark: Boolean): ThemeModel {
        val file = File(assetDir, "themes/$name.json")
        return ThemeModel(IThemeSource.fromFile(file), name).apply {
            setDark(isDark)
            load()
        }
    }

    private fun createRegistry(themeModel: ThemeModel): Registry =
        Registry(object : IRegistryOptions {
            override fun getGrammarSource(scopeName: String): IGrammarSource? {
                val lang = index.findByScopeName(scopeName) ?: return null
                return IGrammarSource.fromFile(File(assetDir, "grammars/${lang.id}.json"))
            }
        }).apply {
            setTheme(themeModel.theme)
        }

    @Test
    fun loadsLightAndDarkThemes() {
        val light = loadTheme("github-light-default", isDark = false)
        val dark = loadTheme("github-dark-default", isDark = true)
        assertTrue(light.theme.colorMap.isNotEmpty())
        assertTrue(dark.theme.colorMap.isNotEmpty())
    }

    @Test
    fun loadsAndTokenizesEveryBundledGrammar() {
        val registry = createRegistry(loadTheme("github-dark-default", isDark = true))
        for (language in index.allLanguages) {
            val grammar = registry.loadGrammar(language.scopeName)
            assertNotNull("Failed to load ${language.id} (${language.scopeName})", grammar)
            val result = grammar!!.tokenizeLine2("val x = 1", null, Duration.ofSeconds(2))
            assertTrue("No tokens for ${language.id}", result.tokens.isNotEmpty())
        }
    }

    @Test
    fun producesDistinctColorsForRepresentativeLanguages() {
        val registry = createRegistry(loadTheme("github-dark-default", isDark = true))
        val samples = mapOf(
            "kotlin" to """
                // comment
                fun greet(name: String): String = "Hello, ${'$'}name"
            """.trimIndent(),
            "python" to """
                # comment
                def greet(name: str) -> str:
                    return f"Hello, {name}"
            """.trimIndent(),
            "json" to """{"key": "value", "count": 42, "enabled": true}""",
            "html" to """
                <!DOCTYPE html>
                <html>
                <head><style>body { color: #fff; }</style></head>
                <body><script>const x = 1;</script></body>
                </html>
            """.trimIndent(),
            "markdown" to """
                # Title

                ```kotlin
                fun main() = println("hi")
                ```
            """.trimIndent(),
            "cpp" to """
                #include <iostream>
                int main() { return 0; }
            """.trimIndent(),
            "rust" to """
                fn main() {
                    let count: i32 = 42;
                    println!("{}", count);
                }
            """.trimIndent(),
            "shellscript" to """
                #!/usr/bin/env bash
                # comment
                echo "hello"
            """.trimIndent(),
            "yaml" to """
                # config
                name: app
                enabled: true
                count: 3
            """.trimIndent(),
            "sql" to """SELECT id, name FROM users WHERE active = 1;""",
            "diff" to """
                diff --git a/a.txt b/a.txt
                -old line
                +new line
            """.trimIndent()
        )
        for ((id, snippet) in samples) {
            val lang = index.findById(id)!!
            val grammar = registry.loadGrammar(lang.scopeName)!!
            val foregrounds = mutableSetOf<Int>()
            var state: IStateStack? = null
            for (line in snippet.lines()) {
                val res = grammar.tokenizeLine2(line + "\n", state, Duration.ofSeconds(2))
                state = res.ruleStack
                val tokens = res.tokens
                for (i in 0 until tokens.size / 2) {
                    val metadata = tokens[2 * i + 1]
                    foregrounds += EncodedTokenAttributes.getForeground(metadata)
                }
            }
            assertTrue(
                "Expected multiple foreground colors for $id, got $foregrounds",
                foregrounds.size >= 2
            )
        }
    }
}

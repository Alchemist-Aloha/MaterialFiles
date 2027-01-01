/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.util.isLightTheme
import org.eclipse.tm4e.core.grammar.IGrammar
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IRegistryOptions
import org.eclipse.tm4e.core.registry.IThemeSource
import org.eclipse.tm4e.core.registry.Registry
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

object TextMateSyntaxManager {
    private const val ASSET_DIR = "textmate"

    val index: SyntaxLanguageIndex by lazy {
        application.assets.open("$ASSET_DIR/index.tsv").bufferedReader()
            .use { SyntaxLanguageIndex(it) }
    }

    private val lightEnvironment by lazy { Environment(isDark = false) }
    private val darkEnvironment by lazy { Environment(isDark = true) }

    fun createColorScheme(context: Context): MaterialTextMateColorScheme {
        val env = environmentFor(isDark = !context.isLightTheme)
        return MaterialTextMateColorScheme(context, env.themeRegistry, env.themeModel)
    }

    suspend fun createLanguage(scopeName: String, isDark: Boolean): Language =
        withContext(Dispatchers.Default) {
            try {
                val env = environmentFor(isDark)
                val grammar = env.loadGrammar(scopeName) ?: return@withContext EmptyLanguage()
                FastTextMateLanguage(grammar, env.themeRegistry)
            } catch (e: Exception) {
                e.printStackTrace()
                EmptyLanguage()
            }
        }

    private fun environmentFor(isDark: Boolean): Environment =
        if (isDark) darkEnvironment else lightEnvironment

    private class Environment(isDark: Boolean) {
        val themeModel: ThemeModel
        val themeRegistry: ThemeRegistry
        private val registry: Registry

        init {
            val themePath = if (isDark) {
                "$ASSET_DIR/themes/github-dark-default.json"
            } else {
                "$ASSET_DIR/themes/github-light-default.json"
            }
            themeModel = ThemeModel(AssetThemeSource(themePath), if (isDark) "dark" else "light")
                .apply {
                    setDark(isDark)
                    load()
                }
            themeRegistry = ThemeRegistry().apply {
                loadTheme(themeModel, true)
            }
            registry = Registry(object : IRegistryOptions {
                override fun getGrammarSource(scopeName: String): IGrammarSource? {
                    val assetPath = index.getGrammarAssetPath(scopeName) ?: return null
                    return AssetGrammarSource(assetPath)
                }
            }).apply {
                // Share the exact Theme and ColorMap instance so token IDs match TextMateColorScheme.
                setTheme(themeModel.theme)
            }
        }

        @Synchronized
        fun loadGrammar(scopeName: String): IGrammar? =
            registry.grammarForScopeName(scopeName) ?: registry.loadGrammar(scopeName)
    }

    private class AssetThemeSource(private val assetPath: String) : IThemeSource {
        override fun getFilePath(): String = assetPath

        override fun getContentType(): IThemeSource.ContentType = IThemeSource.ContentType.JSON

        override fun getReader(): Reader =
            InputStreamReader(application.assets.open(assetPath), StandardCharsets.UTF_8)
    }

    private class AssetGrammarSource(private val assetPath: String) : IGrammarSource {
        override fun getFilePath(): String = assetPath

        override fun getContentType(): IGrammarSource.ContentType = IGrammarSource.ContentType.JSON

        override fun getReader(): Reader =
            InputStreamReader(application.assets.open(assetPath), StandardCharsets.UTF_8)
    }
}

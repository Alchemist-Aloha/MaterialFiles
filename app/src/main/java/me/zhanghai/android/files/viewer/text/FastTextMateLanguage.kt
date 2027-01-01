/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.IncrementalAnalyzeManager
import io.github.rosemoe.sora.lang.styling.Span
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.langs.textmate.MyState
import io.github.rosemoe.sora.langs.textmate.TextMateAnalyzer
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.grammar.IGrammar

class FastTextMateLanguage(
    grammar: IGrammar,
    themeRegistry: ThemeRegistry
) : TextMateLanguage(grammar, null, null, themeRegistry, /* collectIdentifiers = */ false) {
    private val fastAnalyzer: FastTextMateAnalyzer

    init {
        isAutoCompleteEnabled = false
        symbolPairs.setEnabled(false)
        // TextMateLanguage's constructor creates a default analyzer registered on ThemeRegistry.
        super.getAnalyzeManager().destroy()
        fastAnalyzer = FastTextMateAnalyzer(this, grammar, themeRegistry)
    }

    override fun getAnalyzeManager(): AnalyzeManager = fastAnalyzer

    override fun destroy() {
        fastAnalyzer.destroy()
        super.destroy()
    }
}

internal class FastTextMateAnalyzer(
    language: TextMateLanguage,
    grammar: IGrammar,
    themeRegistry: ThemeRegistry
) : TextMateAnalyzer(language, grammar, null, themeRegistry) {
    @Synchronized
    override fun tokenizeLine(
        lineC: CharSequence,
        state: MyState?,
        lineIndex: Int
    ): IncrementalAnalyzeManager.LineTokenizeResult<MyState, Span> {
        if (lineC.length > MAX_TOKENIZE_LINE_LENGTH) {
            return IncrementalAnalyzeManager.LineTokenizeResult(
                MyState(state?.tokenizeState, null, 0, null),
                null,
                listOf(SpanFactory.obtainNoExt(0, EditorColorScheme.TEXT_NORMAL.toLong()))
            )
        }
        return super.tokenizeLine(lineC, state, lineIndex)
    }

    companion object {
        const val MAX_TOKENIZE_LINE_LENGTH = 10_000
    }
}

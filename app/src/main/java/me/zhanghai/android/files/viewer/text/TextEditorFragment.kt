/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import java.nio.charset.Charset
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextEditorFragmentBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.hideSoftInput
import me.zhanghai.android.files.util.isLightTheme
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.viewModels
import me.zhanghai.android.files.viewer.text.TextEditorViewModel.EditorSavedState
import me.zhanghai.android.files.viewer.text.TextEditorViewModel.SyntaxSelection

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()
    private lateinit var argsFile: Path

    private lateinit var binding: TextEditorFragmentBinding

    private lateinit var menuBinding: MenuBinding

    private val viewModel by viewModels { { TextEditorViewModel(argsFile) } }

    private lateinit var onBackPressedCallback: OnBackPressedCallback

    private var isSettingText = false
    private var isEditorReleased = false

    private var syntaxJob: Job? = null
    private var appliedLanguageScope: String? = null
    private var hasAppliedLanguage = false
    private var detectedLanguage: SyntaxLanguage? = null

    // Created on first use because WebView is slow to start.
    private var markdownView: MarkdownView? = null
    private var markdownJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)

        lifecycleScope.launchWhenStarted {
            onBackPressedCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    ConfirmCloseDialogFragment.show(this@TextEditorFragment)
                }
            }
            launch {
                viewModel.isTextChanged.collect {
                    onBackPressedCallback.isEnabled = viewModel.isTextChanged.value
                }
            }
            addOnBackPressedCallback(onBackPressedCallback)

            launch { viewModel.encoding.collect { onEncodingChanged(it) } }
            launch { viewModel.textState.collect { onTextStateChanged(it) } }
            launch { viewModel.isTextChanged.collect { onIsTextChangedChanged(it) } }
            launch { viewModel.writeFileState.collect { onWriteFileStateChanged(it) } }
            launch { viewModel.isPreviewingMarkdown.collect { updateMarkdownPreview() } }
            launch {
                viewModel.syntaxSelection.collect {
                    updateSyntaxHighlight()
                    updateSyntaxMenuItems()
                }
            }
            launch { viewModel.isWordWrap.collect { onWordWrapChanged(it) } }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TextEditorFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val argsFile = args.intent.extraPath
        if (argsFile == null) {
            // TODO: Show a toast.
            finish()
            return
        }
        this.argsFile = argsFile

        isEditorReleased = false
        hasAppliedLanguage = false
        appliedLanguageScope = null

        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(binding.toolbar)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        }

        val context = requireContext()
        val margin = resources.getDimension(R.dimen.screen_edge_margin) / 2f
        binding.textEdit.apply {
            colorScheme = TextMateSyntaxManager.createColorScheme(context)
            typefaceText = Typeface.MONOSPACE
            typefaceLineNumber = Typeface.MONOSPACE
            setTextSize(14f)
            isLineNumberEnabled = true
            setPinLineNumber(true)
            isWordwrap = viewModel.isWordWrap.value
            setScalable(true)
            setHighlightCurrentLine(true)
            setHighlightCurrentBlock(false)
            setBlockLineEnabled(false)
            setHighlightBracketPair(true)
            setDividerWidth(0f)
            setLineNumberMarginLeft(margin)
            setDividerMargin(margin, margin)
            getComponent(EditorAutoCompletion::class.java).isEnabled = false
            setEdgeEffectColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
        }

        // Manually save and restore state in view model to avoid TransactionTooLargeException.
        val editorSavedState = viewModel.removeEditorSavedState()
        if (editorSavedState != null) {
            isSettingText = true
            binding.textEdit.setText(editorSavedState.text)
            isSettingText = false
            val content = binding.textEdit.text
            if (content.lineCount > 0) {
                val leftLine = editorSavedState.leftLine.coerceIn(0, content.lineCount - 1)
                val leftColumn = editorSavedState.leftColumn.coerceIn(
                    0, content.getColumnCount(leftLine)
                )
                val rightLine = editorSavedState.rightLine.coerceIn(0, content.lineCount - 1)
                val rightColumn = editorSavedState.rightColumn.coerceIn(
                    0, content.getColumnCount(rightLine)
                )
                binding.textEdit.setSelectionRegion(
                    leftLine, leftColumn, rightLine, rightColumn, false
                )
            }
            binding.textEdit.post {
                if (!isEditorReleased) {
                    binding.textEdit.scroller.startScroll(
                        0, 0, editorSavedState.scrollX, editorSavedState.scrollY, 0
                    )
                    binding.textEdit.scroller.abortAnimation()
                    updateAppBarLifted()
                }
            }
        }

        binding.textEdit.subscribeEvent(ContentChangeEvent::class.java) { event, _ ->
            if (isSettingText || event.action == ContentChangeEvent.ACTION_SET_NEW_TEXT) {
                return@subscribeEvent
            }
            // Might happen if the animation is running and user is quick enough.
            if (viewModel.textState.value !is DataState.Success) {
                return@subscribeEvent
            }
            viewModel.isTextChanged.value = true
        }
        binding.textEdit.subscribeEvent(ScrollEvent::class.java) { _, _ ->
            updateAppBarLifted()
        }

        // TODO: Request storage permission if not granted.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (this::binding.isInitialized && !isEditorReleased
            && viewModel.textState.value is DataState.Success) {
            val cursor = binding.textEdit.cursor
            viewModel.setEditorSavedState(
                EditorSavedState(
                    text = binding.textEdit.text.toString(),
                    leftLine = cursor.leftLine,
                    leftColumn = cursor.leftColumn,
                    rightLine = cursor.rightLine,
                    rightColumn = cursor.rightColumn,
                    scrollX = binding.textEdit.offsetX,
                    scrollY = binding.textEdit.offsetY
                )
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()

        syntaxJob?.cancel()
        syntaxJob = null
        removeMarkdownView()
        isEditorReleased = true
        binding.textEdit.release()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateSaveMenuItem()
        updateEncodingMenuItems()
        updateSyntaxMenuItems()
        updateWordWrapMenuItem()
        updatePreviewMenuItem()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_save -> {
                save()
                true
            }
            R.id.action_preview -> {
                viewModel.isPreviewingMarkdown.value = !viewModel.isPreviewingMarkdown.value
                true
            }
            R.id.action_reload -> {
                onReload()
                true
            }
            R.id.action_word_wrap -> {
                viewModel.isWordWrap.value = !viewModel.isWordWrap.value
                true
            }
            MENU_ITEM_ID_ENCODING -> {
                viewModel.encoding.value = Charset.forName(item.titleCondensed!!.toString())
                true
            }
            MENU_ITEM_ID_SYNTAX -> {
                viewModel.syntaxSelection.value = when (val key = item.titleCondensed!!.toString()) {
                    SYNTAX_AUTO_KEY -> SyntaxSelection.Auto
                    SYNTAX_PLAIN_KEY -> SyntaxSelection.PlainText
                    else -> SyntaxSelection.Explicit(key)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    fun onSupportNavigateUp(): Boolean {
        if (onBackPressedCallback.isEnabled) {
            onBackPressedCallback.handleOnBackPressed()
            return true
        }
        return false
    }

    override fun finish() {
        requireActivity().finish()
    }

    private fun onEncodingChanged(encoding: Charset) {
        updateEncodingMenuItems()
    }

    private fun updateEncodingMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val charsetName = viewModel.encoding.value.name()
        val charsetItem = menuBinding.encodingSubMenu.children
            .find { it.titleCondensed == charsetName }!!
        charsetItem.isChecked = true
    }

    private fun onWordWrapChanged(wordWrap: Boolean) {
        if (this::binding.isInitialized && !isEditorReleased) {
            binding.textEdit.isWordwrap = wordWrap
        }
        updateWordWrapMenuItem()
    }

    private fun updateWordWrapMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.wordWrapItem.isChecked = viewModel.isWordWrap.value
    }

    private fun updateSyntaxHighlight() {
        if (!this::binding.isInitialized || isEditorReleased
            || viewModel.textState.value !is DataState.Success) {
            return
        }
        val content = binding.textEdit.text
        val detected = if (content.length <= MAX_AUTO_HIGHLIGHT_TEXT_LENGTH) {
            val firstLine = if (content.lineCount > 0) content.getLineString(0) else null
            TextMateSyntaxManager.index.detect(argsFile.fileName.toString(), firstLine)
        } else {
            null
        }
        detectedLanguage = detected
        updateSyntaxMenuItems()
        val targetLanguage = when (val selection = viewModel.syntaxSelection.value) {
            is SyntaxSelection.Auto -> detected
            is SyntaxSelection.PlainText -> null
            is SyntaxSelection.Explicit -> TextMateSyntaxManager.index.findById(selection.languageId)
        }
        val targetScope = targetLanguage?.scopeName
        if (hasAppliedLanguage && targetScope == appliedLanguageScope) {
            return
        }
        syntaxJob?.cancel()
        if (targetScope == null) {
            binding.textEdit.setEditorLanguage(EmptyLanguage())
            appliedLanguageScope = null
            hasAppliedLanguage = true
            return
        }
        val isDark = !requireContext().isLightTheme
        syntaxJob = lifecycleScope.launch {
            val language = TextMateSyntaxManager.createLanguage(targetScope, isDark)
            if (!isActive || isEditorReleased) {
                language.destroy()
                return@launch
            }
            binding.textEdit.setEditorLanguage(language)
            appliedLanguageScope = targetScope
            hasAppliedLanguage = true
        }
    }

    private fun updateSyntaxMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.syntaxAutoItem.title = if (viewModel.textState.value is DataState.Success) {
            getString(
                R.string.text_editor_syntax_auto_format,
                detectedLanguage?.displayName ?: getString(R.string.text_editor_syntax_plain_text)
            )
        } else {
            getString(R.string.text_editor_syntax_auto)
        }
        val selectedKey = when (val selection = viewModel.syntaxSelection.value) {
            is SyntaxSelection.Auto -> SYNTAX_AUTO_KEY
            is SyntaxSelection.PlainText -> SYNTAX_PLAIN_KEY
            is SyntaxSelection.Explicit -> selection.languageId
        }
        menuBinding.syntaxSubMenu.children.find { it.titleCondensed == selectedKey }?.isChecked =
            true
    }

    private fun onTextStateChanged(state: DataState<String>) {
        updateTitle()
        when (state) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                if (!viewModel.isTextChanged.value) {
                    setText(state.data)
                }
                updateSyntaxHighlight()
            }
            is DataState.Error -> {
                state.throwable.printStackTrace()
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                binding.errorText.text = state.throwable.toString()
                binding.textEdit.fadeOutUnsafe()
            }
        }
        updateSyntaxMenuItems()
        updateMarkdownPreview()
    }

    private fun updateMarkdownPreview() {
        updatePreviewMenuItem()
        markdownJob?.cancel()
        val previewing = viewModel.isPreviewingMarkdown.value
            && viewModel.textState.value is DataState.Success
        binding.textEdit.isInvisible = previewing
        markdownView?.isVisible = previewing
        if (!previewing) {
            updateAppBarLifted()
            return
        }
        binding.textEdit.hideEditorWindows()
        binding.textEdit.hideSoftInput()
        binding.textEdit.clearFocus()
        val markdownView = markdownView
            ?: MarkdownView(requireContext(), argsFile) {
                removeMarkdownView()
                viewModel.isPreviewingMarkdown.value = false
            }.also {
                markdownView = it
                it.setOnScrollChangeListener { _, _, _, _, _ -> updateAppBarLifted() }
                (binding.textEdit.parent as ViewGroup).addView(it)
            }
        updateAppBarLifted()
        markdownJob = lifecycleScope.launch {
            try {
                markdownView.setMarkdown(binding.textEdit.text.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The parser rejects some pathological documents, e.g. ones with huge tables.
                e.printStackTrace()
                showToast(e.toString())
                viewModel.isPreviewingMarkdown.value = false
            }
        }
    }

    private fun updateAppBarLifted() {
        if (!this::binding.isInitialized || isEditorReleased) {
            return
        }
        val previewing = viewModel.isPreviewingMarkdown.value && markdownView != null
        binding.appBarLayout.isLifted = if (previewing) {
            (markdownView?.scrollY ?: 0) > 0
        } else {
            binding.textEdit.offsetY > 0
        }
    }

    private fun removeMarkdownView() {
        markdownJob?.cancel()
        markdownView?.let {
            (it.parent as ViewGroup).removeView(it)
            it.destroy()
        }
        markdownView = null
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call setText() again which resets things like cursor position.
        if (binding.textEdit.text.toString() != text) {
            isSettingText = true
            binding.textEdit.setText(text)
            isSettingText = false
        }
        viewModel.isTextChanged.value = false
    }

    private fun onIsTextChangedChanged(changed: Boolean) {
        updateTitle()
    }

    private fun updateTitle() {
        val fileName = viewModel.file.value.fileName.toString()
        val changed = viewModel.isTextChanged.value
        requireActivity().title = getString(
            if (changed) {
                R.string.text_editor_title_changed_format
            } else {
                R.string.text_editor_title_format
            }, fileName
        )
    }

    private fun onReload() {
        if (viewModel.isTextChanged.value) {
            ConfirmReloadDialogFragment.show(this)
        } else {
            reload()
        }
    }

    override fun reload() {
        viewModel.isTextChanged.value = false
        viewModel.reload()
    }

    private fun save() {
        val text = binding.textEdit.text.toString()
        viewModel.writeFile(argsFile, text, requireContext())
    }

    private fun onWriteFileStateChanged(state: ActionState<Pair<Path, String>, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> updateSaveMenuItem()
            is ActionState.Success -> {
                showToast(R.string.text_editor_save_success)
                viewModel.finishWritingFile()
                // The text might have been edited again while it was being saved.
                if (binding.textEdit.text.toString() == state.argument.second) {
                    viewModel.isTextChanged.value = false
                }
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> viewModel.finishWritingFile()
        }
    }

    private fun updateSaveMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.saveItem.isEnabled = viewModel.writeFileState.value.isReady
    }

    private fun updatePreviewMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val previewing = viewModel.isPreviewingMarkdown.value
        menuBinding.previewItem.apply {
            isVisible = MimeType.guessFromPath(argsFile.toString()).value == "text/markdown"
                && WebView.getCurrentWebViewPackage() != null
            setIcon(
                if (previewing) {
                    R.drawable.edit_icon_control_normal_24dp
                } else {
                    R.drawable.preview_icon_control_normal_24dp
                }
            )
            setTitle(if (previewing) R.string.edit else R.string.text_editor_preview)
        }
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class MenuBinding private constructor(
        val menu: Menu,
        val saveItem: MenuItem,
        val previewItem: MenuItem,
        val encodingSubMenu: SubMenu,
        val syntaxSubMenu: SubMenu,
        val syntaxAutoItem: MenuItem,
        val wordWrapItem: MenuItem
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.text_editor, menu)
                val encodingSubMenu = menu.findItem(R.id.action_encoding).subMenu!!
                for ((charsetName, charset) in Charset.availableCharsets()) {
                    // HACK: Use titleCondensed to store charset name.
                    encodingSubMenu.add(
                        Menu.NONE, MENU_ITEM_ID_ENCODING, Menu.NONE, charset.displayName()
                    ).titleCondensed = charsetName
                }
                encodingSubMenu.setGroupCheckable(Menu.NONE, true, true)
                val syntaxSubMenu = menu.findItem(R.id.action_syntax).subMenu!!
                val syntaxAutoItem = syntaxSubMenu.add(
                    Menu.NONE, MENU_ITEM_ID_SYNTAX, Menu.NONE, R.string.text_editor_syntax_auto
                ).apply {
                    titleCondensed = SYNTAX_AUTO_KEY
                }
                syntaxSubMenu.add(
                    Menu.NONE, MENU_ITEM_ID_SYNTAX, Menu.NONE,
                    R.string.text_editor_syntax_plain_text
                ).titleCondensed = SYNTAX_PLAIN_KEY
                for (language in TextMateSyntaxManager.index.visibleLanguages) {
                    syntaxSubMenu.add(
                        Menu.NONE, MENU_ITEM_ID_SYNTAX, Menu.NONE, language.displayName
                    ).titleCondensed = language.id
                }
                syntaxSubMenu.setGroupCheckable(Menu.NONE, true, true)
                return MenuBinding(
                    menu, menu.findItem(R.id.action_save), menu.findItem(R.id.action_preview),
                    encodingSubMenu, syntaxSubMenu, syntaxAutoItem,
                    menu.findItem(R.id.action_word_wrap)
                )
            }
        }
    }

    companion object {
        private const val MENU_ITEM_ID_ENCODING = Menu.FIRST
        private const val MENU_ITEM_ID_SYNTAX = Menu.FIRST + 1
        private const val SYNTAX_AUTO_KEY = "__auto__"
        private const val SYNTAX_PLAIN_KEY = "__plain__"
        private const val MAX_AUTO_HIGHLIGHT_TEXT_LENGTH = 2 * 1024 * 1024
    }
}

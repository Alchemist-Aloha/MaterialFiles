/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SyntaxLanguageIndexTest {
    private val assetDir = File("src/main/assets/textmate")
    private val indexFile = File(assetDir, "index.tsv")
    private val grammarsDir = File(assetDir, "grammars")
    private val index = indexFile.bufferedReader().use { SyntaxLanguageIndex(it) }

    @Test
    fun detectsByExtension() {
        assertEquals("kotlin", index.detect("Main.KT")?.id)
        assertEquals("kotlin", index.detect("build.gradle.kts")?.id)
        assertEquals("groovy", index.detect("build.gradle")?.id)
        assertEquals("typescript", index.detect("app.ts")?.id)
        assertEquals("typescript", index.detect("types.d.ts")?.id)
        assertEquals("tsx", index.detect("App.tsx")?.id)
        assertEquals("cpp", index.detect("main.cpp")?.id)
        assertEquals("cpp", index.detect("header.h")?.id)
        assertEquals("rust", index.detect("lib.rs")?.id)
        assertEquals("python", index.detect("script.py")?.id)
        assertEquals("shellscript", index.detect("run.sh")?.id)
        assertEquals("yaml", index.detect("config.yml")?.id)
        assertEquals("toml", index.detect("Cargo.toml")?.id)
        assertEquals("jsonc", index.detect("settings.jsonc")?.id)
        assertEquals("xml", index.detect("AndroidManifest.xml")?.id)
        assertEquals("sql", index.detect("schema.sql")?.id)
        assertEquals("markdown", index.detect("README.md")?.id)
        assertEquals("diff", index.detect("fix.patch")?.id)
        assertEquals("systemd", index.detect("app.service")?.id)
        assertEquals("ini", index.detect("gradle.properties")?.id)
        assertEquals("json", index.detect("a.b.json")?.id)
    }

    @Test
    fun detectsByFileNameAndPrefix() {
        assertEquals("make", index.detect("Makefile")?.id)
        assertEquals("docker", index.detect("Dockerfile")?.id)
        assertEquals("cmake", index.detect("CMakeLists.txt")?.id)
        assertEquals("shellscript", index.detect(".bashrc")?.id)
        assertEquals("ini", index.detect(".gitignore")?.id)
        assertEquals("jsonc", index.detect("tsconfig.json")?.id)
        assertEquals("toml", index.detect("Cargo.lock")?.id)
        assertEquals("git-commit", index.detect("COMMIT_EDITMSG")?.id)
        assertEquals("nginx", index.detect("nginx.conf")?.id)
        assertEquals("dotenv", index.detect(".env")?.id)
        assertEquals("dotenv", index.detect(".env.local")?.id)
        assertEquals("ruby", index.detect("Gemfile")?.id)
        assertEquals("python", index.detect("BUILD")?.id)
    }

    @Test
    fun detectsByFirstLine() {
        assertEquals("python", index.detect("script", "#!/usr/bin/env python3")?.id)
        assertEquals("python", index.detect("script", "#!/usr/bin/env python3.12")?.id)
        assertEquals("shellscript", index.detect("run", "#!/usr/bin/env -S bash -eu")?.id)
        assertEquals("shellscript", index.detect("run", "#!/bin/sh")?.id)
        assertEquals("javascript", index.detect("cli", "#!/usr/bin/env node")?.id)
        assertEquals("xml", index.detect("data", "<?xml version=\"1.0\"?>")?.id)
        assertEquals("html", index.detect("page", "<!DOCTYPE html>")?.id)
        assertEquals("diff", index.detect("changes", "diff --git a/x b/x")?.id)
    }

    @Test
    fun doesNotOverrideTxtOrTreatLeadingDotAsExtension() {
        assertNull(index.detect("notes.txt", "#!/usr/bin/env python3"))
        assertNull(index.detect("notes.txt", "<?xml version=\"1.0\"?>"))
        assertNull(index.detect("README"))
        assertNull(index.detect(".rs"))
    }

    @Test
    fun hidesInternalGrammarsFromVisibleLanguages() {
        assertTrue(index.findById("html-derivative")?.hidden == true)
        assertTrue(index.visibleLanguages.none { it.hidden })
        assertTrue(index.visibleLanguages.any { it.id == "kotlin" })
    }

    @Test
    fun everyGrammarMatchesAssetFileWithoutOrphans() {
        val indexedFiles = index.allLanguages.map { "${it.id}.json" }.toSet()
        val actualFiles = grammarsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
        assertEquals(indexedFiles, actualFiles)
    }
}

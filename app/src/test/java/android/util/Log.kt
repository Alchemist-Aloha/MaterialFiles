/*
 * Copyright (c) 2027 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

@file:Suppress("unused")

package android.util

/** No-op Log stub for JVM unit tests, because android.jar only has stubs that throw. */
object Log {
    @JvmStatic
    fun v(tag: String?, msg: String?): Int = 0

    @JvmStatic
    fun v(tag: String?, msg: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun d(tag: String?, msg: String?): Int = 0

    @JvmStatic
    fun d(tag: String?, msg: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun i(tag: String?, msg: String?): Int = 0

    @JvmStatic
    fun i(tag: String?, msg: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun w(tag: String?, msg: String?): Int = 0

    @JvmStatic
    fun w(tag: String?, msg: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun w(tag: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun e(tag: String?, msg: String?): Int = 0

    @JvmStatic
    fun e(tag: String?, msg: String?, tr: Throwable?): Int = 0

    @JvmStatic
    fun isLoggable(tag: String?, level: Int): Boolean = false
}

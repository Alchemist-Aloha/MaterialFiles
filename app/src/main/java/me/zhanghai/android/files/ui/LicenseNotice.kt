/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import androidx.annotation.RawRes
import me.zhanghai.android.files.R
import org.w3c.dom.Element
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

class LicenseNotice(
    val name: String,
    val url: String,
    val copyright: String,
    @RawRes val licenseTextRes: Int
) {
    companion object {
        private val LICENSE_TEXT_RESOURCES = mapOf(
            "Apache Software License 2.0" to R.raw.license_asl_20,
            "BSD 2-Clause License" to R.raw.license_bsd2,
            "BSD 3-Clause License" to R.raw.license_bsd3,
            "GNU General Public License 2.0" to R.raw.license_gpl_20,
            "GNU General Public License 3.0" to R.raw.license_gpl_30,
            "GNU Lesser General Public License 2.1" to R.raw.license_lgpl_21,
            "MIT License" to R.raw.license_mit,
            "Mozilla Public License 2.0" to R.raw.license_mpl_20
        )

        fun parseAll(inputStream: InputStream): List<LicenseNotice> {
            val notices = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(inputStream).getElementsByTagName("notice")
            return List(notices.length) { index ->
                val notice = notices.item(index) as Element
                fun getText(tagName: String): String =
                    notice.getElementsByTagName(tagName).item(0).textContent
                LicenseNotice(
                    getText("name"), getText("url"), getText("copyright"),
                    LICENSE_TEXT_RESOURCES.getValue(getText("license"))
                )
            }
        }
    }
}

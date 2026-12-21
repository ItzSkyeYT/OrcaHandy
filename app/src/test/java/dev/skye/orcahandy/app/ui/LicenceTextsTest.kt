package dev.skye.orcahandy.app.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenceTextsTest {
    private val folder = File("src/main/assets/licences")

    @Test
    fun everyButtonHasItsTextAndEveryTextItsButton() {
        assertEquals(LicenceTexts.all.map { it.second }.sorted(), folder.list()!!.sorted())
        for ((name, file) in LicenceTexts.all) assertTrue(name, LicenceTexts.paragraphs(File(folder, file).readText()).size > 5)
    }

    @Test
    fun theGplComesWhole() {
        val gpl = LicenceTexts.paragraphs(File(folder, "GPL-3.0.txt").readText())
        assertTrue(gpl.first(), gpl.first().startsWith("GNU GENERAL PUBLIC LICENSE"))
        assertTrue(gpl.any { it.startsWith("0. Definitions.") })
        assertTrue(gpl.any { "Disclaimer of Warranty" in it })
    }

    @Test
    fun handWrappedLinesJoinButListsAndCopyrightsKeepTheirs() {
        val text = "Copyright (c) 2011, One Author and a long enough line to be joined\nCopyright (c) 2012, Another\n\n" +
            "This program is free software: you can redistribute it and/or modify it under\nthe terms of the licence.\n\n" +
            "  * the first point goes on for long enough to be wrapped by hand here\n    and continues\n  * the second\n"
        assertEquals(
            listOf(
                "Copyright (c) 2011, One Author and a long enough line to be joined\nCopyright (c) 2012, Another",
                "This program is free software: you can redistribute it and/or modify it under the terms of the licence.",
                "* the first point goes on for long enough to be wrapped by hand here and continues\n* the second",
            ),
            LicenceTexts.paragraphs(text),
        )
    }
}

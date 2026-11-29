package com.listingprep

import com.listingprep.data.Item
import com.listingprep.data.Photo
import com.listingprep.data.Settings
import com.listingprep.data.Status
import com.listingprep.data.listingDescription
import com.listingprep.data.readyToShare
import com.listingprep.data.stripDefaults
import com.listingprep.data.withDefaults
import com.listingprep.ml.Describer
import com.listingprep.ml.Price
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the rules that quietly decide what ends up in a listing. Runs on every build. */
class RulesTest {

    // ---- reading the AI's answer ------------------------------------------

    @Test fun parsesTitleDescriptionIdentifiedAndMsrp() {
        val raw = """
            TITLE: Bose QuietComfort 45 headphones, black
            DESCRIPTION:
            Wireless noise cancelling headphones with long battery life.
            - USB-C charging
            - Includes case
            IDENTIFIED: yes
            MSRP: $329.99
        """.trimIndent()
        val l = Describer.parse(raw)
        assertEquals("Bose QuietComfort 45 headphones, black", l.title)
        assertTrue(l.identified)
        assertEquals(329.99, l.msrp!!, 0.001)
        assertFalse("control lines must not leak into the description", l.description.contains("IDENTIFIED"))
        assertFalse(l.description.contains("MSRP"))
        assertTrue(l.description.startsWith("Wireless noise cancelling"))
    }

    @Test fun unknownMsrpAndUnidentified() {
        val l = Describer.parse("TITLE: Leather wallet\nDESCRIPTION:\nGenuine leather bifold wallet with six card slots.\nIDENTIFIED: no\nMSRP: unknown")
        assertFalse(l.identified)
        assertNull(l.msrp)
    }

    @Test fun msrpWithThousandsSeparator() {
        assertEquals(1299.0, Describer.parse("TITLE: x\nDESCRIPTION:\nSomething useful here for sure.\nMSRP: HK$1,299")!!.msrp!!, 0.001)
    }

    @Test fun stripsMarkdownBold() {
        val l = Describer.parse("**TITLE:** Desk lamp\n**DESCRIPTION:**\nAdjustable LED desk lamp with three brightness levels.")
        assertEquals("Desk lamp", l.title)
    }

    @Test fun cutOffAnswerEndsOnAFullSentence() {
        val l = Describer.parse("TITLE: Desk lamp\nDESCRIPTION:\nAdjustable LED desk lamp with three brightness levels. Great for reading and late-night work, with a flexi")
        assertEquals("Adjustable LED desk lamp with three brightness levels.", l.description)
    }

    @Test fun completeAnswerIsNotTrimmed() {
        val l = Describer.parse("TITLE: Desk lamp\nDESCRIPTION:\nAdjustable LED desk lamp.\n- Three brightness levels\nIDENTIFIED: no\nMSRP: unknown")
        assertTrue(l.description.endsWith("- Three brightness levels"))
    }

        // ---- garbage detector --------------------------------------------------

    @Test fun goodListingPasses() {
        val l = Describer.Listing(
            "IKEA Markus office chair, black",
            "Comfortable high-back office chair with a mesh back and adjustable height.\n- Black mesh back\n- Tilt works",
            true,
        )
        assertFalse(Describer.looksBroken(l))
    }

    @Test fun gibberishIsCaught() {
        val l = Describer.Listing("Xqzt brrk", "zxcvbn qwrtpl mnbvcx lkjhgf zxcvbn qwrtpl mnbvcx lkjhgf ### @@@ ~~~ ^^^", true)
        assertTrue(Describer.looksBroken(l))
    }

    @Test fun repetitionLoopIsCaught() {
        val l = Describer.Listing("Chair", "great chair great chair great chair great chair great chair great chair great chair", true)
        assertTrue(Describer.looksBroken(l))
    }

    @Test fun emptyAnswerIsCaught() {
        assertTrue(Describer.looksBroken(Describer.Listing("", "", true)))
    }

    // ---- listing defaults --------------------------------------------------

    private val settings = Settings(footer = "Pickup only. Cash or bank transfer.")

    @Test fun defaultsAreAppendedOnce() {
        val text = withDefaults("Great lamp.", "Good", settings)
        assertEquals("Great lamp.\n\nCondition: Good\n\nPickup only. Cash or bank transfer.", text)
        // Running it again (e.g. after a rewrite) must not stack a second copy.
        assertEquals(text, withDefaults(text, "Good", settings))
    }

    @Test fun conditionChangeReplacesTheLine() {
        val text = withDefaults(withDefaults("Great lamp.", "Good", settings), "Like new", settings)
        assertTrue(text.contains("Condition: Like new"))
        assertFalse(text.contains("Condition: Good"))
    }

    @Test fun stripLeavesOnlyTheAiText() {
        assertEquals("Great lamp.", stripDefaults(withDefaults("Great lamp.", "Fair", settings), settings))
    }

    @Test fun sharingDoesNotDuplicateDefaults() {
        val item = Item(photos = listOf(Photo("file:///x.jpg", 0)), description = withDefaults("Great lamp.", "Good", settings), condition = "Good")
        assertEquals(item.description, item.listingDescription(settings))
    }

    @Test fun sharingAddsDefaultsToOldItems() {
        val item = Item(photos = listOf(Photo("file:///x.jpg", 0)), description = "Great lamp.", condition = "Good")
        assertTrue(item.listingDescription(settings).endsWith("Pickup only. Cash or bank transfer."))
    }

    @Test fun readyToShareNeedsPhotosTitlePriceAndDescription() {
        val base = Item(photos = listOf(Photo("file:///x.jpg", 0)), title = "Lamp", description = "Nice lamp.", price = "20", status = Status.READY)
        assertTrue(base.readyToShare())
        assertFalse(base.copy(price = "").readyToShare())
        assertFalse(base.copy(photos = emptyList()).readyToShare())
    }

    // ---- crash reports -------------------------------------------------------

    @Test fun crashTraceLeavesOutMessages() {
        val e = IllegalStateException("secret listing text hf_abc123", RuntimeException("/storage/emulated/0/DCIM/me.jpg"))
        val t = CrashLog.trace(e)
        assertTrue(t.contains("java.lang.IllegalStateException"))
        assertTrue(t.contains("Caused by java.lang.RuntimeException"))
        assertFalse(t.contains("secret"))
        assertFalse(t.contains("hf_abc123"))
        assertFalse(t.contains("DCIM"))
    }

    @Test fun crashTraceMatchesWhatTheRelayAccepts() {
        // Same patterns as relay/src/index.js: if these drift, the relay would reject reports.
        val cls = Regex("""^(Caused by )?[A-Za-z_$][\w$.]{0,200}$""")
        val frame = Regex("""^  at [\w$.<>\-]{1,300}\([\w$.?\-]{1,120}:-?\d{1,7}\)$""")
        val t = CrashLog.trace(IllegalStateException("x", RuntimeException("y")))
        t.lines().filter { it.isNotEmpty() }.forEach { line ->
            assertTrue("relay would reject: $line", cls.matches(line) || frame.matches(line))
        }
    }

    // ---- untrusted text ------------------------------------------------------

    @Test fun linksAndEmailsAreRemoved() {
        val dirty = "Great headphones. Order at https://scam.example/x or www.cheap-deals.shop\nEmail me: buyer@fake.com, see deals.xyz/now"
        val clean = com.listingprep.ml.TextSafety.clean(dirty)
        assertFalse(clean.contains("http"))
        assertFalse(clean.contains("www."))
        assertFalse(clean.contains("@"))
        assertFalse(clean.contains("deals.xyz"))
        assertTrue(clean.startsWith("Great headphones."))
    }

    @Test fun normalTextIsKept() {
        val text = "Bose QC45, 24 h battery.\n- USB-C charging\n- 77 x 147 cm, e.g. for books"
        assertEquals(text, com.listingprep.ml.TextSafety.clean(text))
    }

    // ---- update notes --------------------------------------------------------

    @Test fun releaseNotesBecomePlainText() {
        val body = "## What's new\n\n### Re-shoot a photo\n\nLong-press a photo.\n\n---\nInstall: download the APK."
        assertEquals("Re-shoot a photo\nLong-press a photo.", com.listingprep.update.Updater.notesOf(body))
    }

    @Test fun maintenanceBuildsHaveNoNotes() {
        assertEquals("", com.listingprep.update.Updater.notesOf("## What's new\n\nMaintenance build: nothing in the app changed.\n\n---\nInstall"))
    }

    @Test fun rounding() {
        assertEquals("330", Price.round(329.99))
        assertEquals("12.50", Price.round(12.5))
    }
}

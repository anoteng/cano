package no.noteng.cano.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommonsTest {
    @Test
    fun fileTitleFromPageAndUploadUrls() {
        assertEquals("File:Pico do Arieiro.jpg", Commons.fileTitle("https://commons.wikimedia.org/wiki/File:Pico_do_Arieiro.jpg"))
        assertEquals("File:Cabo Girão.jpg", Commons.fileTitle("https://commons.wikimedia.org/wiki/File:Cabo_Gir%C3%A3o.jpg?uselang=en"))
        assertEquals("File:Foo bar.jpg", Commons.fileTitle("https://upload.wikimedia.org/wikipedia/commons/a/ab/Foo_bar.jpg"))
        assertEquals(
            "File:Foo.jpg",
            Commons.fileTitle("https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Foo.jpg/800px-Foo.jpg"),
        )
        assertNull(Commons.fileTitle("https://example.com/foo.jpg"))
    }

    @Test
    fun stripsHtmlFromArtist() {
        assertEquals("Jane Doe & co", Commons.stripHtml("<a href=\"//x\">Jane   Doe</a> &amp; co"))
    }
}

package com.example.jchat.data.media

import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.URL

class GoogleAvatarDownloaderTest {
    @Test
    fun acceptsGoogleCdnHttpsUrls() {
        GoogleAvatarDownloader.validateUrl(
            URL("https://lh3.googleusercontent.com/a/profile.jpg")
        )
    }

    @Test
    fun rejectsNonGoogleHostsAndInsecureUrls() {
        assertThrows(IllegalArgumentException::class.java) {
            GoogleAvatarDownloader.validateUrl(URL("https://example.com/avatar.jpg"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleAvatarDownloader.validateUrl(URL("http://lh3.googleusercontent.com/avatar.jpg"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleAvatarDownloader.validateUrl(
                URL("https://user@lh3.googleusercontent.com/avatar.jpg")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleAvatarDownloader.validateUrl(
                URL("https://lh3.googleusercontent.com:8443/avatar.jpg")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            GoogleAvatarDownloader.validateUrl(
                URL("https://lh3.googleusercontent.com.attacker.example/avatar.jpg")
            )
        }
    }
}

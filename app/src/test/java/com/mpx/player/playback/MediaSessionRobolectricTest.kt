package com.mpx.player.playback

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Future

/** Bônus M1b: MediaSession + MediaController (mesmo processo) veem a timeline e os extras. */
@RunWith(AndroidJUnit4::class)
class MediaSessionRobolectricTest {

    private fun <T> Future<T>.await(): T {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (isDone) return get()
            Thread.sleep(10)
        }
        error("future nao completou")
    }

    @Test fun controllerRecebeTimelineEExtras() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        val session = MediaSession.Builder(ctx, player).setId("test").build()
        val controller = MediaController.Builder(ctx, session.token).buildAsync().await()
        try {
            val items = (1..3).map {
                MediaItem.Builder().setMediaId("$it").setUri(Uri.parse("fake://$it"))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("T$it").setExtras(Bundle().apply { putDouble("ord", it * 1.5) }).build())
                    .build()
            }
            player.setMediaItems(items)
            player.prepare()
            TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
            repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
            assertEquals(3, controller.mediaItemCount)
            assertEquals("2", controller.getMediaItemAt(1).mediaId)
            assertEquals(3.0, controller.getMediaItemAt(1).mediaMetadata.extras!!.getDouble("ord"), 0.0)
        } finally {
            controller.release()
            session.release()
            player.release()
        }
    }
}

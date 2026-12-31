package ink.music.playback

import dagger.Binds
import dagger.Module
import dagger.hilt.migration.DisableInstallInCheck
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.UsbExclusiveOutput
import ink.music.data.repo.DownloadedAudioLookup
import ink.music.data.repo.StreamCacheControl
import ink.music.playback.usb.UsbExclusive

@Module
@DisableInstallInCheck
abstract class PlaybackBindings {
    @Binds internal abstract fun controller(impl: SessionPlaybackController): PlaybackController
    @Binds internal abstract fun usb(impl: UsbExclusive): UsbExclusiveOutput
    @Binds @IntoSet internal abstract fun streamCache(impl: StreamCache): StreamCacheControl
    @Multibinds internal abstract fun downloads(): Set<DownloadedAudioLookup>
}

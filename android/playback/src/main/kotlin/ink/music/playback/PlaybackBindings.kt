package ink.music.playback

import dagger.Binds
import dagger.Module
import dagger.hilt.migration.DisableInstallInCheck
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import ink.music.core.contract.PlaybackController
import ink.music.data.repo.DownloadedAudioLookup
import ink.music.data.repo.StreamCacheControl

@Module
@DisableInstallInCheck
abstract class PlaybackBindings {
    @Binds internal abstract fun controller(impl: SessionPlaybackController): PlaybackController
    @Binds @IntoSet internal abstract fun streamCache(impl: StreamCache): StreamCacheControl
    @Multibinds internal abstract fun downloads(): Set<DownloadedAudioLookup>
}

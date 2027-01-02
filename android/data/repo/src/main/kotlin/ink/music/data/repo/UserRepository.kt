package ink.music.data.repo

import ink.music.core.contract.UserRepository
import ink.music.core.model.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class LiveUserRepository @Inject constructor(
    private val session: SessionRuntime, private val listening: LocalListeningHistory, @BackendScope scope: CoroutineScope,
    private val local: LocalPlaylists, private val record: LocalListeningRecord? = null,
) : UserRepository {
    private val likesLock = Mutex()
    private val localLikes = MutableStateFlow(emptySet<Long>())
    override val likedIds = localLikes.asStateFlow()

    init {
        scope.launch { local.likes.collect { likesLock.withLock { localLikes.value = it } } }
    }

    override suspend fun setLiked(trackId: Long, liked: Boolean): Outcome<Unit> {
        val snapshot = session.cacheAccount()
        return likesLock.withLock {
            val previous = localLikes.value
            localLikes.value = if (liked) previous + trackId else previous - trackId
            var saved = false
            try {
                local.change(snapshot, FAVORITES, listOf(trackId), liked).also {
                    saved = it is Outcome.Success
                    if (saved && (trackId in previous) != liked) record?.heart(trackId, liked)
                }
            } finally {
                if (!saved) localLikes.value = previous
            }
        }
    }

    override suspend fun profile(): Outcome<UserProfile> = Outcome.Success(localUser)
    override suspend fun myPlaylists() = local.all()
    override suspend fun subscribedPlaylists(): Outcome<List<PlaylistSummary>> = Outcome.Success(emptyList())
    override fun recentTracks(): Flow<List<Track>> = listening.observe(LOCAL_ACCOUNT_ID).distinctUntilChanged()
    override suspend fun removeRecent(vararg trackIds: Long) = listening.remove(LOCAL_ACCOUNT_ID, trackIds.toList())
    override suspend fun clearRecent() = listening.remove(LOCAL_ACCOUNT_ID, null)
}

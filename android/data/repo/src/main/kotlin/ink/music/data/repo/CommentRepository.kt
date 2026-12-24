package ink.music.data.repo

import ink.music.core.contract.CommentRepository
import ink.music.core.model.*
import javax.inject.Inject
import javax.inject.Singleton

/** Comments, for a catalog that has them. Writing one takes an account, so that is not to be had here. */
@Singleton
internal class LiveCommentRepository @Inject constructor(
    private val session: SessionRuntime,
    private val cache: LocalCache,
) : CommentRepository {
    override suspend fun count(trackId: Long): Outcome<Int> =
        session.cacheAccount().remote(platformOf(trackId)) { count(trackId) }

    override suspend fun comments(trackId: Long, sort: CommentSort, next: String?): Outcome<Page<Comment>> {
        val account = session.cacheAccount()
        if (next != null) return account.remote(platformOf(trackId)) { comments(trackId, sort, next) }
        return cache.fetch("comments:${account.key}:$trackId:${sort.name}", valid = account.valid,
            encode = { page -> StoredCommentPage(page.items.map(::StoredComment), page.next) },
            decode = { page -> Page(page.items.map(StoredComment::model), page.next) }) {
            account.remote(platformOf(trackId)) { comments(trackId, sort, null) }
        }
    }

    override suspend fun cachedComments(trackId: Long, sort: CommentSort): Cached<Page<Comment>>? {
        val account = session.cacheAccount()
        return cache.read<StoredCommentPage>("comments:${account.key}:$trackId:${sort.name}", valid = account.valid)
            ?.mapValue { page -> Page(page.items.map(StoredComment::model), page.next) }
    }

    override suspend fun replies(trackId: Long, commentId: Long, next: String?): Outcome<Page<Comment>> =
        session.cacheAccount().remote(platformOf(trackId)) { comments(trackId, CommentSort.NEW, next, commentId) }

    override suspend fun setLiked(trackId: Long, commentId: Long, liked: Boolean) = unsupported
    override suspend fun post(trackId: Long, text: String) = unsupported
}

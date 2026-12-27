package ink.music.core.contract

import kotlinx.coroutines.flow.StateFlow

/** GitHub 上比当前安装的更新的版本。[page] 是发布页，[file] 是安装包的下载链接，都在浏览器里打开：应用自己不下载也不安装。 */
data class NewVersion(val version: String, val page: String, val file: String?)

enum class UpdateStatus { NONE, CHECKING, NEWEST, UNREACHABLE, FAILED }

/** 检查新版本，只属于 local 分支。 */
interface AppUpdates {
    /** 比当前安装的更新的版本，没有为 null。重启后仍在，装上新版本后消失。 */
    val found: StateFlow<NewVersion?>
    /** 最近一次检查。 */
    val status: StateFlow<UpdateStatus>
    /** 自动检查，默认开启。 */
    val auto: StateFlow<Boolean>
    fun setAuto(on: Boolean)
    /** 每次打开应用时调用：到时间了就在后台检查（每天一次，失败一小时后再试）。返回还没有提示过的新版本，刚查到的下次打开时才返回。 */
    fun opened(): NewVersion?
    /** 已经提示过，不再主动提示这个版本。 */
    fun shown(new: NewVersion)
    /** 立即检查。 */
    suspend fun check()
}

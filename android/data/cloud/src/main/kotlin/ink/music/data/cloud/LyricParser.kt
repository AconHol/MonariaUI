package ink.music.data.cloud

import ink.music.core.model.Lyrics
import ink.music.core.model.parseLyrics

/** The entry point for device files and catalogs. The name is from when LRC was the only format. */
fun parseLrc(text: String, translation: String? = null): Lyrics = parseLyrics(text, translation)

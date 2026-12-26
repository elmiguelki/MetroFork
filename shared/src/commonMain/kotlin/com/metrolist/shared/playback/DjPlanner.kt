package com.metrolist.shared.playback

import com.metrolist.shared.db.entities.SongTempo
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RadioQueuePage
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isNonMusicalVideo
import com.metrolist.shared.model.isPodcast
import kotlinx.coroutines.CancellationException
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/** The mix origin of a DJ queue. It takes the place of a playlist id, so it also marks a restored queue as a DJ session. */
const val DJ_QUEUE_ORIGIN = "metrolist:dj"

private const val SOURCE_PREFIX = "metrolist:queue-source:dj:"
private const val SONGS_PER_BLOCK = 5
private const val MINIMUM_BLOCK_SONGS = 3

/** More candidates than places, so the songs that blend well can be picked from them. */
private const val CANDIDATES_PER_BLOCK = 8
private const val SEED_ATTEMPTS = 3

/** A request keeps playing for a while before the DJ goes back to its own themes. */
private const val BLOCKS_PER_REQUEST = 3
private const val YEARS_PER_DECADE = 10
private const val SKIPPED_ARTIST_WEIGHT = 0.3
private const val REJECTED_THEME_WEIGHT = 0.4

enum class DjTheme(
    internal val weight: Double,
) {
    FAVORITES(3.0),
    DISCOVERY(3.0),
    FORGOTTEN(2.0),
    MOOD(2.0),
    ARTIST(1.0),
    DECADE(1.0),

    /** Only plays when the listener asks for something. */
    REQUEST(0.0),
}

/**
 * What a run of songs has in common. [label] is the artist, the first year of the decade, YouTube Music's
 * name for the mood or what the listener asked for.
 */
data class DjBlockInfo(
    val theme: DjTheme,
    val label: String? = null,
) {
    internal fun toQueueSource() = "$SOURCE_PREFIX${theme.name}:${label.orEmpty()}"
}

val SongItem.djBlock: DjBlockInfo?
    get() {
        val source = queueSourceTitle?.takeIf { it.startsWith(SOURCE_PREFIX) }?.removePrefix(SOURCE_PREFIX) ?: return null
        val theme = DjTheme.entries.firstOrNull { it.name == source.substringBefore(':') } ?: return null
        return DjBlockInfo(theme, source.substringAfter(':', "").ifEmpty { null })
    }

/** What the DJ plays now, or next when the listener added the current song. Null while no session is running. */
val MusicQueueState.djBlock: DjBlockInfo?
    get() = entries.drop(currentIndex.coerceAtLeast(0)).firstNotNullOfOrNull { it.song.djBlock }

class DjBlock internal constructor(
    val info: DjBlockInfo,
    internal val candidates: List<SongItem>,
    internal val lead: SongItem? = null,
)

/** What the DJ knows about the listener, best match first. */
interface DjLibrary {
    suspend fun favorites(): List<SongItem>

    suspend fun forgotten(): List<SongItem>

    /** Everything the listener liked or often played. */
    suspend fun known(): List<SongItem>

    suspend fun radio(
        songId: String,
        chip: RadioQueueChip? = null,
    ): RadioQueuePage

    suspend fun tempos(songIds: List<String>): Map<String, SongTempo>
}

/**
 * Plans a DJ session one block at a time. Themes alternate, songs and moods do not come back, and artists the listener skips
 * and themes the listener switches away from become less likely. Not thread-safe.
 */
class DjPlanner(
    private val library: DjLibrary,
    private val isAllowed: (SongItem) -> Boolean,
) {
    private val recommender = SmartShuffleRecommender { library.radio(it).songs }
    private val offeredIds = mutableSetOf<String>()
    private val offeredVersions = mutableSetOf<Pair<String, String?>>()
    private val skippedArtists = mutableMapOf<String, Int>()
    private val usedLabels = mutableSetOf<String>()
    private val themeWeights = DjTheme.entries.associateWithTo(mutableMapOf(), DjTheme::weight)
    private var lastTheme: DjTheme? = null
    private var request: DjRequest? = null
    private var requestBlocksLeft = 0

    fun onSkipped(song: SongItem) {
        song.artistName?.let { skippedArtists[it] = (skippedArtists[it] ?: 0) + 1 }
    }

    fun onThemeRejected(theme: DjTheme) {
        if (theme == DjTheme.REQUEST) request = null
        themeWeights[theme] = themeWeights.getValue(theme) * REJECTED_THEME_WEIGHT
    }

    /** The first block for [newRequest], or null when none of its songs may play. Songs that already played can come back. */
    fun request(newRequest: DjRequest): DjBlock? {
        val lead = newRequest.lead?.takeIf { it.isPlayable() }
        val songs = newRequest.songs.filter { it.isPlayable() && it.id != lead?.id }.distinctBy(SongItem::versionKey)
        if (lead == null && songs.isEmpty()) return null
        request = newRequest
        requestBlocksLeft = BLOCKS_PER_REQUEST - 1
        return DjBlock(newRequest.info(), songs.weightedOrder { it.weight() }.take(CANDIDATES_PER_BLOCK), lead)
    }

    private fun continueRequest(): DjBlock? {
        val current = request?.takeIf { requestBlocksLeft > 0 } ?: return null
        requestBlocksLeft--
        return block(DjTheme.REQUEST, current.songs, current.text, oneSongPerArtist = false)
    }

    private fun DjRequest.info() = DjBlockInfo(DjTheme.REQUEST, text)

    /** The next block after the songs in [queue], or null when nothing is left or reachable. A session opens with familiar songs. */
    suspend fun next(queue: List<SongItem>): DjBlock? {
        queue.forEach(::markOffered)
        continueRequest()?.let { return it }
        plan()?.let { return it }
        // Everything has played, so start over with the songs that are not in the queue.
        offeredIds.clear()
        offeredVersions.clear()
        usedLabels.clear()
        queue.forEach(::markOffered)
        return plan()
    }

    private suspend fun plan(): DjBlock? {
        val themes =
            DjTheme.entries
                .filter { it != lastTheme && it != DjTheme.REQUEST }
                .weightedOrder { themeWeights.getValue(it) }
                .sortedByDescending { lastTheme == null && it == DjTheme.FAVORITES }
        for (theme in themes + listOfNotNull(lastTheme)) {
            val block =
                try {
                    build(theme)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                } ?: continue
            lastTheme = theme
            block.info.label?.let { usedLabels += it }
            return block
        }
        return null
    }

    /** The songs of [block] to queue behind [previous], in the order in which they blend best. */
    suspend fun arrange(
        block: DjBlock,
        previous: SongItem?,
        queue: List<SongItem>,
    ): List<SongItem> {
        val queuedIds = queue.mapTo(mutableSetOf(), SongItem::id)
        val lead = block.lead?.takeIf { it.id !in queuedIds }
        val anchor = lead ?: previous
        val songs = listOfNotNull(anchor) + block.candidates.filter { it.id !in queuedIds }
        val order = smartMixOrder(songs, library.tempos(songs.map(SongItem::id))).filter { anchor == null || it != 0 }
        val picked =
            (if (lead == null) order else listOf(0) + order)
                .take(SONGS_PER_BLOCK)
                .map { songs[it].copy(queueSourceTitle = block.info.toQueueSource(), queuePlaylistId = null) }
        picked.forEach(::markOffered)
        return picked
    }

    private suspend fun build(theme: DjTheme): DjBlock? =
        when (theme) {
            DjTheme.FAVORITES -> block(theme, library.favorites())
            DjTheme.FORGOTTEN -> block(theme, library.forgotten())
            DjTheme.DISCOVERY -> discovery()
            DjTheme.MOOD -> mood()
            DjTheme.ARTIST -> artist()
            DjTheme.DECADE -> decade()
            DjTheme.REQUEST -> null
        }

    private suspend fun discovery(): DjBlock? {
        val seeds = seeds()
        if (seeds.isEmpty()) return null
        val known = library.known().mapTo(mutableSetOf(), SongItem::versionKey)
        val songs =
            recommender.suggest(seeds, currentIndex = 0, count = CANDIDATES_PER_BLOCK * 2) {
                it.versionKey() !in known && it.isOffer()
            }
        return block(DjTheme.DISCOVERY, songs)
    }

    /** One of the moods or genres that YouTube Music offers for the radio of a favorite. */
    private suspend fun mood(): DjBlock? {
        for (seed in seeds().take(SEED_ATTEMPTS)) {
            val chip =
                library
                    .radio(seed.id)
                    .chips
                    .filter { !it.isSelected && it.title !in usedLabels }
                    .randomOrNull() ?: continue
            val songs = library.radio(seed.id, chip).songs.filter { it.id != seed.id }
            block(DjTheme.MOOD, songs, chip.title)?.let { return it }
        }
        return null
    }

    private suspend fun artist(): DjBlock? =
        largeGroup(library.known().groupBy { it.artistName })
            ?.let { (name, songs) -> block(DjTheme.ARTIST, songs, name, oneSongPerArtist = false) }

    private suspend fun decade(): DjBlock? =
        largeGroup(
            library.known().groupBy { song ->
                song.year
                    ?.takeIf { it > 0 }
                    ?.let { it - it % YEARS_PER_DECADE }
                    ?.toString()
            },
        )?.let { (decade, songs) -> block(DjTheme.DECADE, songs, decade) }

    /** A random group with enough songs left. Larger ones are likelier. */
    private fun largeGroup(groups: Map<String?, List<SongItem>>): Pair<String, List<SongItem>>? =
        groups
            .mapNotNull { (label, songs) -> label?.let { it to songs.filter { song -> song.isOffer() } } }
            .filter { (label, songs) -> label !in usedLabels && songs.size >= SONGS_PER_BLOCK }
            .weightedOrder { (_, songs) -> ln(songs.size.toDouble()) }
            .firstOrNull()

    private suspend fun seeds(): List<SongItem> =
        library
            .favorites()
            .filter { !it.isLocal && !it.isUploaded && !it.isPodcast && !it.isUnavailable }
            .weightedOrder { it.weight() }

    private fun block(
        theme: DjTheme,
        songs: List<SongItem>,
        label: String? = null,
        oneSongPerArtist: Boolean = true,
    ): DjBlock? {
        val offers =
            songs
                .filter { it.isOffer() }
                .distinctBy(SongItem::versionKey)
                .weightedOrder { it.weight() }
        val candidates = if (oneSongPerArtist) offers.distinctBy { it.artistName ?: it.id } else offers
        if (candidates.size < MINIMUM_BLOCK_SONGS) return null
        return DjBlock(DjBlockInfo(theme, label), candidates.take(CANDIDATES_PER_BLOCK))
    }

    private fun markOffered(song: SongItem) {
        offeredIds += song.id
        offeredVersions += song.versionKey()
    }

    private fun SongItem.isOffer() = id !in offeredIds && versionKey() !in offeredVersions && isPlayable()

    private fun SongItem.isPlayable() = !isUnavailable && !isPodcast && !isNonMusicalVideo && isAllowed(this)

    private fun SongItem.weight(): Double =
        // A song that just played keeps a small chance, so a short library still fills a block.
        (1.0 - 0.95 * ListeningRecency.of(id)) * SKIPPED_ARTIST_WEIGHT.pow(skippedArtists[artistName] ?: 0)
}

private val SongItem.artistName: String? get() = artists.firstOrNull()?.name

/** A random order in which an item with twice the weight is twice as likely to come first. */
private fun <T> List<T>.weightedOrder(weight: (T) -> Double): List<T> =
    map { it to -ln(1.0 - Random.nextDouble()) / weight(it) }.sortedBy { it.second }.map { it.first }

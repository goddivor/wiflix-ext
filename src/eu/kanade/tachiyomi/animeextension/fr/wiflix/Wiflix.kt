package eu.kanade.tachiyomi.animeextension.fr.wiflix

import android.util.Log
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.lib.doodextractor.DoodExtractor
import eu.kanade.tachiyomi.lib.filemoonextractor.FilemoonExtractor
import eu.kanade.tachiyomi.lib.luluextractor.LuluExtractor
import eu.kanade.tachiyomi.lib.savefileextractor.SavefileExtractor
import eu.kanade.tachiyomi.lib.streamdavextractor.StreamDavExtractor
import eu.kanade.tachiyomi.lib.streamhidevidextractor.StreamHideVidExtractor
import eu.kanade.tachiyomi.lib.upstreamextractor.UpstreamExtractor
import eu.kanade.tachiyomi.lib.uqloadextractor.UqloadExtractor
import eu.kanade.tachiyomi.lib.vidoextractor.VidoExtractor
import eu.kanade.tachiyomi.lib.voeextractor.VoeExtractor
import eu.kanade.tachiyomi.lib.vudeoextractor.VudeoExtractor
import eu.kanade.tachiyomi.multisrc.datalifeengine.DataLifeEngine
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import eu.kanade.tachiyomi.util.parallelCatchingFlatMap
import extensions.utils.getPreferencesLazy
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class Wiflix : DataLifeEngine(
    "Wiflix",
    "https://flemmix.best",
    "fr",
) {

    private val preferences by getPreferencesLazy()

    override val baseUrl: String
        get() = preferences.getString(PREF_BASE_URL_KEY, DEFAULT_BASE_URL)!!.trimEnd('/')

    override val categories = arrayOf(
        Pair("<Sélectionner>", ""),
        Pair("Séries", "/serie-en-streaming/"),
        Pair("Films", "/film-en-streaming/"),
    )

    override val genres = arrayOf(
        Pair("<Sélectionner>", ""),
        Pair("Action", "/film-en-streaming/action/"),
        Pair("Animation", "/film-en-streaming/animation/"),
        Pair("Arts Martiaux", "/film-en-streaming/arts-martiaux/"),
        Pair("Aventure", "/film-en-streaming/aventure/"),
        Pair("Biopic", "/film-en-streaming/biopic/"),
        Pair("Comédie", "/film-en-streaming/comedie/"),
        Pair("Comédie Dramatique", "/film-en-streaming/comedie-dramatique/"),
        Pair("Épouvante Horreur", "/film-en-streaming/horreur/"),
        Pair("Drame", "/film-en-streaming/drame/"),
        Pair("Documentaire", "/film-en-streaming/documentaire/"),
        Pair("Espionnage", "/film-en-streaming/espionnage/"),
        Pair("Famille", "/film-en-streaming/famille/"),
        Pair("Fantastique", "/film-en-streaming/fantastique/"),
        Pair("Guerre", "/film-en-streaming/guerre/"),
        Pair("Historique", "/film-en-streaming/historique/"),
        Pair("Musical", "/film-en-streaming/musical/"),
        Pair("Policier", "/film-en-streaming/policier/"),
        Pair("Romance", "/film-en-streaming/romance/"),
        Pair("Science-Fiction", "/film-en-streaming/science-fiction/"),
        Pair("Spectacles", "/film-en-streaming/spectacles/"),
        Pair("Thriller", "/film-en-streaming/thriller/"),
        Pair("Western", "/film-en-streaming/western/"),
    )

    // ============================== Popular ===============================

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/serie-en-streaming/page/$page/")

    // ============================== Episodes ==============================

    private val urlRegex = Regex("""loadVideo\(['"](.+?)['"]\)""")

    override fun episodeListSelector(): String = ".hostsblock div[class~=^ep\\d+(vf|vs)$]"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()

        val elements = document.select(episodeListSelector())

        if (elements.isEmpty()) {
            val filmUrls = document.select(".tabs-sel.linkstab a[onclick*=loadVideo]").mapNotNull { a ->
                urlRegex.find(a.attr("onclick"))?.groupValues?.get(1)
            }
            if (filmUrls.isEmpty()) return emptyList()

            return listOf(
                SEpisode.create().apply {
                    episode_number = 1f
                    name = "Film"
                    scanlator = "VF"
                    url = filmUrls.joinToString(",")
                },
            )
        }

        val prefLang = preferences.getString(PREF_LANG_KEY, PREF_LANG_DEFAULT)!!

        val episodes = elements.mapNotNull { element ->
            val urls = element.select("a[onclick*=loadVideo]").mapNotNull { a ->
                urlRegex.find(a.attr("onclick"))?.groupValues?.get(1)
            }
            if (urls.isEmpty()) return@mapNotNull null

            val className = element.className()
            val digits = className.filter { it.isDigit() }
            val epNum = if (digits.isNotEmpty()) digits.toFloat() else 1f
            val isVf = className.contains("vf")
            val lang = if (isVf) "vf" else "vostfr"

            if (lang != prefLang) return@mapNotNull null

            SEpisode.create().apply {
                episode_number = epNum
                name = "Episode ${epNum.toInt()}"
                scanlator = if (isVf) "VF" else "VOSTFR"
                url = urls.joinToString(",")
            }
        }
        return episodes.sort()
    }

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // ============================ Video Links =============================
    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val urls = episode.url.split(",").filter { it.isNotBlank() }
        Log.d(TAG, "getVideoList: ${urls.size} URLs to process")

        val list = urls.parallelCatchingFlatMap { url ->
            Log.d(TAG, "getVideoList: processing url=$url")
            with(url) {
                try {
                    val videos = when {
                        // LuluStream
                        contains("luluvdo.com") || contains("lulustream") -> {
                            Log.d(TAG, "getVideoList: using LuluExtractor")
                            LuluExtractor(client, headers).videosFromUrl(this, "Lulu")
                        }
                        // SaveFiles
                        contains("savefiles.com") -> {
                            Log.d(TAG, "getVideoList: using SavefileExtractor")
                            try { SavefileExtractor(client, preferences).videosFromUrl(this) } catch (_: Exception) { emptyList() }
                        }
                        // DoodStream / MyVidPlay / PlayMogo
                        contains("dsvplay.com") || contains("myvidplay.com") || contains("doods.pro") ||
                            contains("playmogo.com") -> {
                            Log.d(TAG, "getVideoList: using DoodExtractor")
                            DoodExtractor(client).videosFromUrl(this)
                        }
                        // Uqload
                        contains("uqload") -> {
                            Log.d(TAG, "getVideoList: using UqloadExtractor")
                            UqloadExtractor(client).videosFromUrl(this)
                        }
                        // Voe (uses random domain proxies)
                        contains("voe.sx") || contains("christopheruntilpoint.com") ||
                            contains("lancewhosedifficult.com") || contains("lauradaydo.com") ||
                            contains("walterprettytheir.com") || contains("crystaltreatmenteast.com") ||
                            contains("dianaavoidthey.com") || contains("jefferycontrolmodel.com") -> {
                            Log.d(TAG, "getVideoList: using VoeExtractor")
                            VoeExtractor(client, headers).videosFromUrl(this, "Voe")
                        }
                        // FileLions
                        contains("minochinos.com") || contains("filelions") -> {
                            Log.d(TAG, "getVideoList: using FilemoonExtractor")
                            try { FilemoonExtractor(client).videosFromUrl(this) } catch (_: Exception) { emptyList() }
                        }
                        // Upstream / Up4fun
                        contains("upstream.to") || contains("up4fun.top") -> {
                            Log.d(TAG, "getVideoList: using UpstreamExtractor")
                            UpstreamExtractor(client).videosFromUrl(this)
                        }
                        // Legacy players
                        contains("vido.lol") -> {
                            Log.d(TAG, "getVideoList: using VidoExtractor")
                            VidoExtractor(client).videosFromUrl(this)
                        }
                        contains("vudeo.co") -> {
                            Log.d(TAG, "getVideoList: using VudeoExtractor")
                            VudeoExtractor(client).videosFromUrl(this)
                        }
                        contains("streamvid.net") -> {
                            Log.d(TAG, "getVideoList: using StreamHideVidExtractor")
                            StreamHideVidExtractor(client, headers).videosFromUrl(this)
                        }
                        contains("streamdav.com") -> {
                            Log.d(TAG, "getVideoList: using StreamDavExtractor")
                            StreamDavExtractor(client).videosFromUrl(this)
                        }
                        // Skip known dead/unsupported
                        contains("waaw1.tv") || contains("upns.pro") || contains("upns.live") -> {
                            Log.d(TAG, "getVideoList: skipping dead player")
                            emptyList()
                        }
                        else -> {
                            Log.w(TAG, "getVideoList: no extractor matched for $url")
                            emptyList()
                        }
                    }
                    Log.d(TAG, "getVideoList: extracted ${videos.size} videos from $url")
                    videos
                } catch (e: Exception) {
                    Log.e(TAG, "getVideoList: error extracting from $url: ${e.message}", e)
                    emptyList()
                }
            }
        }
        Log.d(TAG, "getVideoList: total videos=${list.size}")
        if (list.isEmpty()) throw Exception("no player found")
        return list
    }

    override fun videoFromElement(element: Element): Video = throw UnsupportedOperationException()

    override fun videoListSelector(): String = throw UnsupportedOperationException()

    override fun videoUrlParse(document: Document): String = throw UnsupportedOperationException()

    // ============================== Settings ==============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        super.setupPreferenceScreen(screen)

        ListPreference(screen.context).apply {
            key = PREF_LANG_KEY
            title = "Langue des épisodes"
            entries = arrayOf("VF", "VOSTFR")
            entryValues = arrayOf("vf", "vostfr")
            setDefaultValue(PREF_LANG_DEFAULT)
            summary = "%s"

            setOnPreferenceChangeListener { _, newValue ->
                val selected = newValue as String
                val index = findIndexOfValue(selected)
                val entry = entryValues[index] as String
                preferences.edit().putString(key, entry).commit()
            }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_BASE_URL_KEY
            title = "URL du site"
            summary = "URL actuelle : ${preferences.getString(PREF_BASE_URL_KEY, DEFAULT_BASE_URL)}"
            dialogTitle = "Modifier l'URL du site"
            dialogMessage = "Entrez la nouvelle URL (ex: https://flemmix.best)"
            setDefaultValue(DEFAULT_BASE_URL)

            setOnPreferenceChangeListener { _, newValue ->
                summary = "URL actuelle : $newValue"
                true
            }
        }.also(screen::addPreference)
    }

    companion object {
        private const val TAG = "Wiflix"
        private const val PREF_LANG_KEY = "preferred_lang"
        private const val PREF_LANG_DEFAULT = "vf"
        private const val PREF_BASE_URL_KEY = "base_url"
        private const val DEFAULT_BASE_URL = "https://flemmix.best"
    }
}

package eu.kanade.tachiyomi.animeextension.fr.wiflix

import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.model.SAnime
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
import eu.kanade.tachiyomi.network.awaitSuccess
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

    // The site dropped the `div#dle-content` wrapper; listings are now loose `.mov.clearfix` cards.
    override fun popularAnimeSelector(): String = "div.mov.clearfix"

    override fun popularAnimeRequest(page: Int): Request = GET("$baseUrl/serie-en-streaming/page/$page/")

    // ========================= Anime Details ==============================
    // DataLifeEngine's default parser only sets title/thumbnail/genre.
    // Override to populate description + ensure genre is picked up.
    override suspend fun getAnimeDetails(anime: SAnime): SAnime {
        val response = client.newCall(animeDetailsRequest(anime)).awaitSuccess()
        val document = response.asJsoup()
        return SAnime.create().apply {
            title = anime.title
            thumbnail_url = anime.thumbnail_url
            description = document.selectFirst("div.mov-desc span[itemprop=description]")?.text()
                ?: document.selectFirst("span[itemprop=description]")?.text()
                ?: document.selectFirst("meta[name=description]")?.attr("content")
                ?: ""
            genre = document.select("span[itemprop=genre] a, div.mov-desc span[itemprop=genre] a")
                .joinToString(", ") { it.text() }
                .takeIf { it.isNotBlank() }
                ?: document.select("div.ml-desc a[href*=/xfsearch/genre/]").joinToString(", ") { it.text() }
            initialized = true
        }
    }

    // ============================== Episodes ==============================

    // loadVideo signature can be either `loadVideo('url')` or `loadVideo('url', this)`
    private val urlRegex = Regex("""loadVideo\(\s*['"]([^'"]+)['"]""")

    override fun episodeListSelector(): String = ".hostsblock div[class~=^ep\\d+(vf|vs)$]"

    override fun episodeListParse(response: Response): List<SEpisode> {
        val document = response.asJsoup()
        val elements = document.select(episodeListSelector())

        if (elements.isEmpty()) {
            // Film : les lecteurs sont des <a onclick="loadVideo(...)"> directs.
            val filmAnchors = document.select(
                ".tabs-sel.linkstab a[onclick*=loadVideo], .linkstab a[onclick*=loadVideo], .hostsblock a[onclick*=loadVideo]",
            )
            val filmUrls = filmAnchors.mapNotNull { a ->
                urlRegex.find(a.attr("onclick"))?.groupValues?.get(1)
            }.distinct()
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

        // Collecter TOUTES les URLs disponibles (VF + VOSTFR) groupées par numéro d'épisode.
        // La langue préférée ne filtre PAS le scraping ; elle est appliquée au playback.
        val byEpisode = linkedMapOf<Int, MutableMap<String, MutableList<String>>>()

        elements.forEach { element ->
            val urls = element.select("a[onclick*=loadVideo]").mapNotNull { a ->
                urlRegex.find(a.attr("onclick"))?.groupValues?.get(1)
            }
            if (urls.isEmpty()) return@forEach
            val className = element.className()
            val epNum = className.filter { it.isDigit() }.toIntOrNull() ?: return@forEach
            val lang = if (className.contains("vf")) "vf" else "vostfr"
            byEpisode.getOrPut(epNum) { mutableMapOf() }
                .getOrPut(lang) { mutableListOf() }
                .addAll(urls)
        }

        val episodes = byEpisode.map { (epNum, langMap) ->
            val vfUrls = langMap["vf"].orEmpty()
            val vostfrUrls = langMap["vostfr"].orEmpty()
            val encodedUrls = buildList {
                vfUrls.forEach { add("vf#$it") }
                vostfrUrls.forEach { add("vostfr#$it") }
            }.joinToString(",")
            val scanLabel = listOfNotNull(
                "VF".takeIf { vfUrls.isNotEmpty() },
                "VOSTFR".takeIf { vostfrUrls.isNotEmpty() },
            ).joinToString(", ")
            SEpisode.create().apply {
                episode_number = epNum.toFloat()
                name = "Episode $epNum"
                scanlator = scanLabel
                url = encodedUrls
            }
        }
        return episodes.sort()
    }

    override fun episodeFromElement(element: Element): SEpisode = throw UnsupportedOperationException()

    // ============================ Video Links =============================
    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val prefLang = preferences.getString(PREF_LANG_KEY, PREF_LANG_DEFAULT)!!

        // episode.url formats :
        // - series : "vf#url,vf#url,vostfr#url"
        // - film   : "url,url" (pas de préfixe)
        data class Entry(val lang: String?, val url: String)
        val allEntries = episode.url.split(",").filter { it.isNotBlank() }.map { item ->
            if (item.contains("#") && (item.startsWith("vf#") || item.startsWith("vostfr#"))) {
                val (lang, u) = item.split("#", limit = 2)
                Entry(lang, u)
            } else {
                Entry(null, item)
            }
        }

        val hasLangTag = allEntries.any { it.lang != null }
        val selectedEntries = if (hasLangTag) {
            val preferred = allEntries.filter { it.lang == prefLang }
            if (preferred.isNotEmpty()) {
                preferred
            } else allEntries.filter { it.lang != null }
        } else {
            allEntries
        }

        val urls = selectedEntries.map { it.url }
        val list = urls.parallelCatchingFlatMap { url ->
            with(url) {
                try {
                    when {
                        contains("luluvdo.com") || contains("lulustream") ->
                            LuluExtractor(client, headers).videosFromUrl(this, "Lulu")
                        contains("savefiles.com") ->
                            try { SavefileExtractor(client, preferences).videosFromUrl(this) } catch (_: Exception) { emptyList() }
                        contains("dsvplay.com") || contains("myvidplay.com") || contains("doods.pro") ||
                            contains("playmogo.com") ->
                            DoodExtractor(client).videosFromUrl(this)
                        contains("uqload") ->
                            UqloadExtractor(client).videosFromUrl(this)
                        contains("voe.sx") || contains("christopheruntilpoint.com") ||
                            contains("lancewhosedifficult.com") || contains("lauradaydo.com") ||
                            contains("walterprettytheir.com") || contains("crystaltreatmenteast.com") ||
                            contains("dianaavoidthey.com") || contains("jefferycontrolmodel.com") ->
                            VoeExtractor(client, headers).videosFromUrl(this, "Voe")
                        contains("minochinos.com") || contains("filelions") ->
                            try { FilemoonExtractor(client).videosFromUrl(this) } catch (_: Exception) { emptyList() }
                        contains("upstream.to") || contains("up4fun.top") ->
                            UpstreamExtractor(client).videosFromUrl(this)
                        contains("vido.lol") ->
                            VidoExtractor(client).videosFromUrl(this)
                        contains("vudeo.co") ->
                            VudeoExtractor(client).videosFromUrl(this)
                        contains("streamvid.net") ->
                            StreamHideVidExtractor(client, headers).videosFromUrl(this)
                        contains("streamdav.com") ->
                            StreamDavExtractor(client).videosFromUrl(this)
                        // Skip known dead/unsupported (they inject ad-only playlists)
                        contains("waaw1.tv") || contains("upns.pro") || contains("upns.live") ||
                            contains("hgcloud.to") || contains("flemmix.upns") ->
                            emptyList()
                        else -> emptyList()
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }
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
        private const val PREF_LANG_KEY = "preferred_lang"
        private const val PREF_LANG_DEFAULT = "vf"
        private const val PREF_BASE_URL_KEY = "base_url"
        private const val DEFAULT_BASE_URL = "https://flemmix.best"
    }
}

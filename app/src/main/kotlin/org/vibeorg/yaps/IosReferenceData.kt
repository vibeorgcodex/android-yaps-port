package org.vibeorg.yaps

import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap

/** Content captured in the user-supplied iOS QA record, separate from normal account state.  */
internal object IosReferenceData {
    private val FAVORITE_ORDER =
        arrayOf<String?>(
            "kp-447301",
            "kp-5283168",
            "kp-589290",
            "kp-4540126",
            "gb-E_xrEAAAQBAJ",
            "zamirovskaya-things",
            "fedorova-35-july",
            "gb-wuiaEAAAQBAJ",
            "track-741235352",
            "track-30910351",
            "track-672271572",
            "dz-4179081",
            "dz-11052788",
            "dz-8287582",
            "dz-6705100",
            "dz-447073745",
            "dz-2948621",
            "dz-160648172",
            "dz-14880659",
        )
    private val DOWNLOAD_ORDER =
        arrayOf<String?>(
            "kp-2000461",
            "kp-5283168",
            "gb-wuiaEAAAQBAJ",
            "gb-mAWwDQAAQBAJ",
            "track-138539981",
            "track-138546815",
            "track-1021196862",
            "track-910120",
            "track-131744046",
            "track-68515055",
            "track-70322130",
            "track-958109",
            "track-944791",
            "track-936899",
            "track-104234648",
            "track-2246288",
            "track-1265932532",
            "track-942505",
            "track-106380372",
            "track-982678",
            "track-3129748",
            "track-3614317",
            "track-3110852",
            "track-103052662",
            "track-63480987",
            "track-461043312",
            "track-13791930",
            "track-948331",
            "track-3360821",
            "track-448265892",
            "track-836932812",
            "track-2173954687",
            "track-540172652",
            "track-5093604",
            "track-30910351",
            "track-672271572",
            "track-2302698185",
            "track-1717942497",
            "track-7179758",
            "track-29373661",
            "track-138546809",
            "track-131744724",
            "track-5093617",
            "dz-597350882",
            "dz-14880659",
        )

    fun favorites(
        local: MutableList<Catalog.Item>,
        saved: MutableList<Catalog.Item>,
    ): MutableList<Catalog.Item> {
        val known: MutableMap<String?, Catalog.Item?> =
            IosReferenceData.index(local)
        for (fallback: Catalog.Item? in Arrays.asList<Catalog.Item>(
            IosReferenceData.asset(
                "zamirovskaya-things",
                "book",
                "Некоторые вещи уже произошли",
                "Татьяна Замировская",
                "mockBookZamirovskaya",
            ),
            IosReferenceData.asset(
                "fedorova-35-july",
                "book",
                "35 июля. Но это не точно",
                "Аня Фёдорова",
                "mockBookFedorova",
            ),
            IosReferenceData.aquarium(),
            IosReferenceData.asset("dz-6705100", "artist", "Musia Totibadze", "", "promoHQMusiaArtist"),
            IosReferenceData.album("447073745", "Bending Hectic", "The Smile", "9b141e7d5d90de5d992601f92b00cd9c"),
            IosReferenceData.album("2948621", "Coastal", "The Field Mice", "1897723b4f8e8eb0c4219191e58144ed"),
            IosReferenceData.album(
                "160648172",
                "Love Will Tear Us Apart",
                "Joy Division",
                "782d05923f29f050b1c799e2d5994526",
            ),
        )) {
            known.putIfAbsent(fallback!!.id, fallback)
        }
        val ordered: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (id: String? in IosReferenceData.FAVORITE_ORDER) {
            val item: Catalog.Item? = known.get(id)
            if (item != null) ordered.add(item)
        }
        for (item: Catalog.Item in saved) {
            if (!ordered.contains(known.get(item.id)) && !("kp-2000461" == item.id)) ordered.add(item)
        }
        return ordered
    }

    fun downloads(
        local: MutableList<Catalog.Item>,
        real: MutableList<Catalog.Item>,
        dismissed: MutableSet<String?>,
    ): MutableList<Catalog.Item> {
        val known: MutableMap<String?, Catalog.Item?> =
            IosReferenceData.index(local)
        val result: MutableMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        for (item: Catalog.Item in real) result.put(item.key(), item)
        for (id: String? in IosReferenceData.DOWNLOAD_ORDER) {
            val item: Catalog.Item? = known.get(id)
            if (item != null && !dismissed.contains(item.key())) result.putIfAbsent(item.key(), item)
        }
        return ArrayList<Catalog.Item>(result.values)
    }

    fun isDownload(item: Catalog.Item): Boolean = Arrays.asList<String?>(*IosReferenceData.DOWNLOAD_ORDER).contains(item.id)

    @JvmStatic fun progress(
        item: Catalog.Item,
        shelf: Int,
    ): Double {
        when (item.id) {
            "kp-5283168" -> return if (shelf == 0) .31 else 0.0
            "kp-589290" -> return .64
            "fedorova-35-july" -> return .29
            "gb-wuiaEAAAQBAJ" -> return .34
            else -> return 0.0
        }
    }

    @JvmStatic fun aquarium(): Catalog.Item =
        Catalog.Item(
            "dz-4179081",
            "artist",
            "Аквариум",
            "",
            "",
            "https://cdn-images.dzcdn.net/images/artist/7235346cb03b024ce187eca16aad019f/250x250-000000-80-0-0.jpg",
            "",
            "https://www.deezer.com/artist/4179081",
        )

    @JvmStatic fun weekend(capture: Boolean): MutableList<Catalog.Item> {
        val films: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val titles: Array<String?> =
            arrayOf<String?>("Летучий корабль", "Сто лет тому вперёд", "Батя", "Пророк")
        for (i: Int in (if (capture) 2 else 0)..<titles.size) {
            films.add(IosReferenceData.asset("mock-weekend-" + i, "movie", titles[i], "", "mockMoviePoster"))
        }
        return films
    }

    @JvmStatic fun search(
        normalized: String?,
        local: MutableList<Catalog.Item>,
    ): MutableList<Catalog.Item> {
        if ("dune" == normalized) {
            return Arrays.asList<Catalog.Item>(
                IosReferenceData.searchHit("artist", "Dune", ""),
                IosReferenceData.searchHit("playlist", "Dune", "anonymous"),
                IosReferenceData.searchHit("track", "Dunes & Icebergs", "Bekar"),
                IosReferenceData.searchHit("album", "Dune (Original Motion Picture Soundtrack)", "Hans Zimmer"),
                IosReferenceData.searchHit("album", "Dune (Original Motion Picture Soundtrack)", "Toto"),
                IosReferenceData.searchHit("artist", "DUNE (Friday)", ""),
                IosReferenceData.searchHit("album", "Dune (Remastered 2017)", "Klaus Schulze"),
                IosReferenceData.searchHit("album", "Dune (Part One and Two)", "Nohan"),
                IosReferenceData.searchHit("playlist", "Dune Ambient 🌙 music for relaxation", "Naboo Garden"),
                IosReferenceData.searchHit("playlist", "Dune 2", "anonymous"),
                IosReferenceData.searchHit("track", "The Reason", "Dune"),
                IosReferenceData.searchHit("track", "Grenade", "Dune"),
                IosReferenceData.searchHit("playlist", "London Ukulele club", "Pauline Ducat"),
                IosReferenceData.searchHit("playlist", "100% Brooks & Dunn", "Deezer Artist Editor"),
                IosReferenceData.searchHit("track", "Ai No Corrida", "Quincy Jones"),
                IosReferenceData.searchHit("playlist", "Drops of Jupiter (Tell Me)", "Bikini Bandits"),
                IosReferenceData.searchHit("playlist", "Timothée Chalamet Fan Club <3", "Camojada"),
                IosReferenceData.searchHit("playlist", "Morgan Wallen_Nashville", "Cynthia.Peletier"),
            )
        }
        if ("дюна" == normalized) {
            val results: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>(
                    Arrays.asList<Catalog.Item>(
                        IosReferenceData.searchHit("track", "Дюна", "The Chemodan"),
                        IosReferenceData.searchHit("artist", "Дюна", ""),
                        IosReferenceData.searchHit("track", "ДЮНА", "TOHASS"),
                        IosReferenceData.searchHit("track", "Дюна", "BitUs"),
                        IosReferenceData.searchHit("album", "Дюна", "Sam"),
                        IosReferenceData.searchHit("album", "Дюна", "Konstantyn Kosty"),
                    ),
                )
            results.addAll(local)
            return results
        }
        return mutableListOf<Catalog.Item>()
    }

    private fun searchHit(
        kind: String?,
        title: String?,
        subtitle: String?,
    ): Catalog.Item =
        Catalog.Item(
            "qa-search-" + java.lang.Integer.toUnsignedString((kind + title + subtitle).hashCode()),
            kind,
            title,
            subtitle,
            "",
            "",
            "",
            "",
        )

    private fun album(
        id: String?,
        title: String?,
        artist: String?,
        cover: String?,
    ): Catalog.Item =
        Catalog.Item(
            "dz-" + id,
            "album",
            title,
            artist,
            "",
            "https://cdn-images.dzcdn.net/images/cover/" + cover + "/500x500-000000-80-0-0.jpg",
            "",
            "https://www.deezer.com/album/" + id,
        )

    private fun asset(
        id: String?,
        type: String?,
        name: String?,
        author: String?,
        key: String?,
    ): Catalog.Item = Catalog.Item(id, type, name, author, "", "asset:" + key, "", "")

    private fun index(local: MutableList<Catalog.Item>): MutableMap<String?, Catalog.Item?> {
        val known: MutableMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        for (item: Catalog.Item in local) known.putIfAbsent(item.id, item)
        return known
    }
}

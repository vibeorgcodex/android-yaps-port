package org.vibeorg.yaps

import java.text.BreakIterator
import java.util.Locale

/** Provides display metadata for print titles that ship without a catalog description. */
internal object BookDescriptions {
    @JvmStatic
    fun shortSynopsis(input: String): String {
        val limit = 120
        if (input.length <= limit) return input
        val sentences = BreakIterator.getSentenceInstance(Locale.forLanguageTag("ru"))
        sentences.setText(input)
        val end = sentences.next()
        if (end in 1..limit) return input.substring(0, end).trim { it <= ' ' }
        val word = input.lastIndexOf(' ', limit - 1)
        val cut = if (word > limit / 2) word else limit - 1
        return input.substring(0, cut).trim { it <= ' ' } + "…"
    }

    @JvmStatic
    fun synopsis(
        item: Catalog.Item,
        fullText: String,
    ): String {
        val title = Catalog.normalize(item.title)
        if (item.description.isNotEmpty() && Catalog.normalize(item.description) != title) return item.description
        return when (item.id) {
            "gb-E_xrEAAAQBAJ" -> {
                "Уинстон Смит переписывает старые газеты в Министерстве правды. Дневник, который он решается вести тайком, ставит под угрозу его жизнь."
            }

            "gb-JY5EDwAAQBAJ" -> {
                "Студент Родион Раскольников проверяет свою теорию о праве сильного. После преступления ему предстоит решить, как жить с его последствиями."
            }

            "gb-mAWwDQAAQBAJ" -> {
                "Юваль Ной Харари прослеживает историю Homo sapiens от первых сообществ охотников и собирателей до государств и промышленной эпохи."
            }

            "gb-nj1mEQAAQBAJ" -> {
                "Роберт Сапольски разбирает поступки человека на разных временных масштабах — от работы нейронов за секунду до действия до влияния детства и эволюции."
            }

            "gb-6rbPEQAAQBAJ" -> {
                "Лётчик, потерпевший аварию в Сахаре, встречает маленького путешественника с далёкой планеты. Тот рассказывает ему о розе, лисе и своих странствиях."
            }

            "local-shelf-dragons" -> {
                "В мире накануне очередного Катаклизма появляются люди из других реальностей. Виктор и его спутница Тэль оказываются в центре борьбы магических кланов."
            }

            "local-shelf-atomic" -> {
                "Роман по миру Atomic Heart переносит действие в альтернативный Советский Союз, где открытия в области робототехники меняют жизнь целой страны."
            }

            else -> {
                fullText
                    .splitToSequence('\n')
                    .map { paragraph -> paragraph.trim { it <= ' ' } }
                    .firstOrNull { it.length > 24 && Catalog.normalize(it) != title }
                    .orEmpty()
            }
        }
    }

    @JvmStatic
    fun genre(item: Catalog.Item): String =
        when (item.id) {
            "gb-E_xrEAAAQBAJ" -> "Антиутопия"

            "local-shelf-dragons" -> "Фэнтези"

            "local-shelf-atomic" -> "Научная фантастика"

            "gb-nj1mEQAAQBAJ", "gb-8pCRDwAAQBAJ", "gb-mAWwDQAAQBAJ" -> "Научно-популярная литература"

            "gb-6rbPEQAAQBAJ", "open-book-nesbit-five-children" -> "Сказка"

            "open-book-borodino", "open-book-svetlana", "open-book-railway",
            "open-book-oleg", "open-book-crow",
            -> "Поэзия"

            "open-book-wells-time-machine", "open-book-shelley-frankenstein" -> "Фантастика"

            "open-book-stevenson-treasure", "open-book-doyle-lost-world" -> "Приключения"

            "technofeudalism", "bullshit-jobs" -> "Общество"

            "open-book-war-and-peace-1", "open-book-crime-punishment",
            "gb-JY5EDwAAQBAJ", "gb-AMoTDgAAQBAJ", "gb-5UhmEQAAQBAJ", "gb-wuiaEAAAQBAJ",
            -> "Роман"

            else -> if (item.id.startsWith("open-tolstoy-")) "Рассказ" else ""
        }

    @JvmStatic
    fun originalYear(item: Catalog.Item): String =
        when (item.id) {
            "gb-E_xrEAAAQBAJ" -> "1949"
            "open-book-war-and-peace-1" -> "1869"
            "open-book-crime-punishment", "gb-JY5EDwAAQBAJ" -> "1866"
            "gb-5UhmEQAAQBAJ" -> "1875–1877"
            "gb-AMoTDgAAQBAJ" -> "1947"
            "gb-6rbPEQAAQBAJ" -> "1943"
            "gb-wuiaEAAAQBAJ" -> "1966–1967"
            "gb-8pCRDwAAQBAJ" -> "1988"
            "gb-mAWwDQAAQBAJ" -> "2011"
            "gb-nj1mEQAAQBAJ" -> "2017"
            "bullshit-jobs" -> "2018"
            "technofeudalism" -> "2023"
            else -> ""
        }
}

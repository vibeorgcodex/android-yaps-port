package org.vibeorg.yaps

import java.util.concurrent.ThreadLocalRandom

/** The three receipt vocabularies from PromoFeedbackCopy.swift. */
internal object PromoFeedbackCopy {
    const val FADE_MS = 800
    const val RECEIPT_MS = 4000

    private val LIKES =
        arrayOf(
            "Учтём оценку в рекомендациях",
            "Будем советовать больше такого",
            "Покажем больше похожего",
            "Учли ваш вкус для рекомендаций",
            "Теперь будем чаще предлагать такое",
            "Запомнили: вам нравится такое",
            "Подберём больше похожего для вас",
            "Таких рекомендаций будет больше",
            "Учли: такого хочется больше",
            "Будем чаще советовать похожее",
        )

    private val DISLIKES =
        arrayOf(
            "Будем показывать меньше такого",
            "Станем реже советовать такое",
            "Покажем меньше похожего",
            "Учли: такого будет меньше",
            "Будем реже предлагать похожее",
            "Таких рекомендаций станет меньше",
            "Запомнили: такое советуем реже",
            "Учтём оценку: реже предложим похожее",
            "В рекомендациях будет меньше такого",
            "Похожее будем показывать реже",
        )

    private val SAVES =
        arrayOf(
            "Сохранили в «Моё»",
            "Добавили в «Моё»",
            "Теперь в разделе «Моё»",
            "Сохранили на потом",
            "Сохранили — можно вернуться позже",
            "Теперь под рукой в «Моё»",
            "Сохранили, чтобы не потерялось",
            "Можно найти в разделе «Моё»",
            "Готово — сохранили",
            "Сохранено в вашей коллекции",
        )

    @JvmStatic
    fun liked(): String = LIKES[ThreadLocalRandom.current().nextInt(LIKES.size)]

    @JvmStatic
    fun disliked(): String = DISLIKES[ThreadLocalRandom.current().nextInt(DISLIKES.size)]

    @JvmStatic
    fun saved(): String = SAVES[ThreadLocalRandom.current().nextInt(SAVES.size)]
}

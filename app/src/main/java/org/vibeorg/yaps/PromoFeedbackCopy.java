package org.vibeorg.yaps;

import java.util.concurrent.ThreadLocalRandom;

/** The three receipt vocabularies from PromoFeedbackCopy.swift. */
final class PromoFeedbackCopy {
    static final int FADE_MS = 800;
    static final int RECEIPT_MS = 4000;

    private static final String[] LIKES = {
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
    };

    private static final String[] DISLIKES = {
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
    };

    private static final String[] SAVES = {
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
    };

    static String liked() {
        return LIKES[ThreadLocalRandom.current().nextInt(LIKES.length)];
    }

    static String disliked() {
        return DISLIKES[ThreadLocalRandom.current().nextInt(DISLIKES.length)];
    }

    static String saved() {
        return SAVES[ThreadLocalRandom.current().nextInt(SAVES.length)];
    }

    private PromoFeedbackCopy() {}
}

package org.vibeorg.yaps;

final class IosContentLayout {
    static final float PEEK = 24f;

    private IosContentLayout() {}

    static int mosaicColumns(int available, int gutter, int minimum) {
        return Math.max(3, (available + gutter) / (minimum + gutter));
    }

    /** Distance from the left edge of the visible viewport to the next card is viewport minus 24 dp. */
    static float peekWidth(float viewportDp, float leadingDp, int whole, float gapDp) {
        return Math.max(1f, (viewportDp - leadingDp - PEEK) / Math.max(1, whole) - gapDp);
    }

    static float shelfCard(float viewportDp, int phoneWhole, int gapDp, float maxCardDp) {
        int whole = Math.max(phoneWhole, (int) Math.ceil((viewportDp - 16 - PEEK) / (maxCardDp + gapDp)));
        return peekWidth(viewportDp, 16, whole, gapDp);
    }

    /** Centred covers, with a 24 dp portion of the rotated adjacent cover visible at each edge. */
    static float bookPromoStep(float viewport, float width, float height) {
        double tilt = Math.toRadians(3);
        float rotatedHalf = .43f * (float) (width * Math.cos(tilt) + height * Math.sin(tilt));
        return Math.max(1, viewport / 2 + rotatedHalf - PEEK);
    }

    static float albumShelfWidth(float viewport) {
        int whole = Math.max(2, (int) Math.ceil((viewport - 16) / 232f - .5f));
        return Math.max(1f, (viewport - 16 - 8 * whole) / (whole + .5f));
    }

    static float mediumMusicCard(float viewportDp) {
        return shelfCard(viewportDp, 2, 8, 224);
    }

    static float collectionCard(float viewportDp) {
        return shelfCard(viewportDp, 4, 8, 192);
    }
}

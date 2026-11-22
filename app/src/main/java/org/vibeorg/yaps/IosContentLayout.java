package org.vibeorg.yaps;

final class IosContentLayout {
    private IosContentLayout() {}

    static int mosaicColumns(int available, int gutter, int minimum) {
        return Math.max(3, (available + gutter) / (minimum + gutter));
    }

    static float mediumMusicCard(float viewportDp) {
        // Two complete covers, two gaps, 16 dp leading padding and 24 dp of the next cover.
        // On expanded Android windows additional cards fit at the large end of the phone scale.
        return Math.max(68, Math.min(224, (viewportDp - 16 - 24 - 2 * 8) / 2));
    }

    static float collectionCard(float viewportDp) {
        // Four complete items and the next 24 pt remain visible, with one 16 pt leading edge.
        return Math.max(40, (viewportDp - 16 - 24 - 4 * 8) / 4);
    }
}

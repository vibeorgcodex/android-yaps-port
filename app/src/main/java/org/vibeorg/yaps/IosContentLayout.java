package org.vibeorg.yaps;

final class IosContentLayout {
    private IosContentLayout() {}

    static int mosaicColumns(int available, int gutter, int minimum) {
        return Math.max(3, (available + gutter) / (minimum + gutter));
    }

    static float collectionCard(float viewportDp) {
        // Four complete items and the next 24 pt remain visible, with one 16 pt leading edge.
        return Math.max(40, (viewportDp - 16 - 24 - 4 * 8) / 4);
    }
}

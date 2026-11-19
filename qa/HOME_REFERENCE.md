# Home reference from iOS 26.5

The supplied screenshots are 1206 × 2622 pixels at 3 pixels per point. The mix and Recently recordings are 804 × 1748 pixels at 30 fps. Both record a 402 × 874-point viewport.

| Element | iOS position or size at rest |
| --- | --- |
| System top inset | 62 pt |
| Header | 56 pt high |
| Recently, collapsed | Top 126 pt, artwork height 68 pt |
| Recently, expanded | Top 126 pt, artwork height 112 pt, caption reserve 36 pt |
| First square Recently tile | x = 8 pt, width 68 pt collapsed or 112 pt expanded |
| Promo center | (201, 411) pt collapsed, (201, 491) pt expanded |
| Current wave image frame | Approx. 239 pt × 239 pt |
| Current wave reactions | y = 243–283 pt collapsed, y = 323–363 pt expanded |
| First shelf art | Top 719 pt collapsed |

The mix recording starts after browsing Recently. The collapsed row retains a horizontal offset, and the feed is about 10 pt above the initial frame. The Android gesture consumes the same first 64 / 0.55 ≈ 116.36 dp of upward travel during collapse. Use the initial, expanded, or scrolled Android frame for the corresponding measurement.

## Regression checks

Both archives show a downward thumb and a music save heart above the station. A wrong icon in a 20-point frame can pass a whole-screen comparison. Run the silhouette check on iOS `01-home.jpg`, part 2 `20-mix-wave-playing.jpg` and the matching Android Home PNG in a 402 × 874 viewport. It reports the winning glyph among five alternatives, the expected glyph’s intersection over union, and a pass flag. The gate requires IoU ≥ 0.80 and a margin ≥ 0.18 over the closest alternative. The script corrects for uniform compositor letterboxing and allows up to 7 source pixels of registration in each direction. Python dependencies are Pillow and NumPy.

```sh
python3 qa/check-home-reactions.py /path/to/01-home.jpg /path/to/20-mix-wave-playing.jpg /path/to/android/home.png
```

On a clean demo Home the Recently strip, art and its margins occupy zero height. At the reference width the central station moves up 100 pt, from y = 411 to y = 311. A subsequent play or read creates a row from the demo session. `qa/check-home.sh` checks the source geometry, custom media width and reaction mappings. The `demo-enable` and `demo-return` instrumentation scopes cover the screen and account transitions.

## Artwork

Four crops in `app/src/main/assets/home_reference` supply missing artwork from the owner's archive. Coordinates below are left, top, right, and bottom in the 402 × 874-point frame. The assets use the source JPEG's 3× pixels.

| Asset | Source screenshot | Crop |
| --- | --- | --- |
| `bosnian-rainbows.png` | `03-recently-browse.jpg` | (44, 126, 156, 238) |
| `the-singles.png` | `03-recently-browse.jpg` | (284, 126, 396, 238) |
| `project-still.png` | `01-home.jpg` | (84, 126, 186, 187) |
| `am-side.png` | `01-home.jpg` | (0, 410, 99, 518) |

The AM fragment is an offline side preview. Opening the album uses its canonical catalog identity and artwork URL. Album cover sources for the next two mix cards are recorded separately. [iOS assets](IOS_ASSETS.md)

`scripts/bake-home-wave-art.py` applies the original SwiftUI composition and the two-axis Metal blur to the source portraits, palettes, and texture. The resulting five RGBA images keep rendering cost independent of the blur radius. Within the Cream Soda artwork, the baked 718-pixel frame registered at (603, 1233) differed from the matching source rectangle by a mean absolute RGB error of 2.02 on the 0–255 scale, evaluated over pixels with alpha greater than 247. The registration is within one source pixel of the SwiftUI frame calculation. This is a comparison of the baked artwork to the supplied iOS frame.

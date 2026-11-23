#!/usr/bin/env python3
"""Bake the original iOS artist-wave layers and Metal blur into Android RGBA assets."""

from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageOps

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
SCALE = 6
SIZE = 170 * SCALE
CIRCLE = 140 * SCALE
PORTFOLIO = {
    5535442: "promoHQCreamArtist",
    248738922: "promoHQZolotoArtist",
    8287582: "promoHQAntohaArtist",
    11052788: "promoHQMonetochkaArtist",
    57812002: "promoHQDoraArtist",
}


def asset(key):
    path = next((ASSETS / "ios_visual/images").glob(key + ".*"))
    return ImageOps.fit(Image.open(path).convert("RGBA"), (CIRCLE, CIRCLE), Image.Resampling.LANCZOS)


def draw_artist(artist, portrait):
    face = Image.alpha_composite(asset(portrait), asset(f"promoArtistWaveColor{artist % 16}"))
    face = np.asarray(face).copy().astype(np.float32) / 255
    texture = np.asarray(asset("promoArtistWaveTexture"), dtype=np.float32) / 255
    # Screen with the alpha of the original texture; keep the underlying portrait alpha.
    face[:, :, :3] += (1 - face[:, :, :3]) * texture[:, :, :3] * texture[:, :, 3:4]
    mask = Image.new("L", (SIZE, SIZE))
    edge = (SIZE - CIRCLE) // 2
    ImageDraw.Draw(mask).ellipse((edge, edge, edge + CIRCLE - 1, edge + CIRCLE - 1), fill=255)
    canvas = np.zeros((SIZE, SIZE, 4), dtype=np.float32)
    canvas[edge:edge + CIRCLE, edge:edge + CIRCLE] = face
    alpha = np.asarray(mask, dtype=np.float32) / 255
    canvas[:, :, :3] *= alpha[:, :, None]
    canvas[:, :, 3] = alpha
    return canvas


def blur(canvas):
    # Port of Shaders/PromoArtistProgressiveBlur.metal. Positions and radii stay
    # in the original 170-point working frame; keep source resolution for high-density Android screens.
    y, x = np.mgrid[0:SIZE, 0:SIZE].astype(np.float32)
    start_x, start_y = 0.0064102565, 0.0032051282
    dx, dy = 0.42948717 - start_x, 0.42628205 - start_y
    length_squared = dx * dx + dy * dy
    u, v = (x + 0.5) / SIZE, (y + 0.5) / SIZE
    near = 1 - np.clip(((u - start_x) * dx + (v - start_y) * dy) / length_squared, 0, 1)
    far = 1 - np.clip(((1 - u - start_x) * dx + (1 - v - start_y) * dy) / length_squared, 0, 1)
    radius = 25 * (SIZE / 170) * np.maximum(near, far)
    varying = range(-8, 9)
    weights = np.exp(-2 * np.square(np.asarray(varying) / 8))

    yi, xi = y.astype(np.int32), x.astype(np.int32)
    for direction, coordinates in (("horizontal", x), ("vertical", y)):
        result = np.zeros_like(canvas)
        for position, weight in zip(varying, weights):
            sample = np.clip(coordinates + position * radius / 8, 0, SIZE - 1)
            floor = sample.astype(np.int32)
            ceil = np.minimum(SIZE - 1, floor + 1)
            fraction = (sample - floor)[:, :, None]
            if direction == "horizontal":
                a, b = canvas[yi, floor], canvas[yi, ceil]
            else:
                a, b = canvas[floor, xi], canvas[ceil, xi]
            result += (a * (1 - fraction) + b * fraction) * weight
        canvas = result / weights.sum()

    # Reverse premultiplication for the PNG and take the original 156-point viewport.
    alpha = canvas[:, :, 3:4]
    np.divide(canvas[:, :, :3], alpha, out=canvas[:, :, :3], where=alpha > 0)
    edge = (170 - 156) * SCALE // 2
    pixels = np.clip(np.round(255 * canvas[edge:SIZE - edge, edge:SIZE - edge]), 0, 255)
    return Image.fromarray(pixels.astype(np.uint8), "RGBA")


for artist_id, source in PORTFOLIO.items():
    image = blur(draw_artist(artist_id, source))
    image.save(ASSETS / "ios_visual/waves" / f"{artist_id}.webp", quality=91, method=5)

"""Rasterize the static ProfileGlow vector from ProfileScreen.swift for Android sRGB displays."""
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

stops = [0, .053942, .10788, .22017, .33245, .49934, .66623, .74967, .83311, .91656, .95828, 1]
p3 = np.asarray([[255, 92, 77], [245, 81, 118], [235, 70, 159], [183, 68, 199],
                 [131, 65, 239], [98, 49, 179], [66, 33, 120], [49, 24, 90],
                 [33, 16, 60], [16, 8, 30], [8, 4, 15], [0, 0, 0]]) / 255.
linear = np.where(p3 <= .04045, p3 / 12.92, ((p3 + .055) / 1.055) ** 2.4)
matrix = np.array([[.8224621, .1775380, 0], [.0331941, .9668058, 0],
                   [.0170827, .0723974, .9105199]])
linear = np.clip(linear @ np.linalg.inv(matrix).T, 0, 1)
srgb = np.where(linear <= .0031308, linear * 12.92, 1.055 * linear ** (1 / 2.4) - .055)

width, height, spill = 580, 333, 176
y, x = np.mgrid[:height, :width]
coordinates = np.stack([x + .5 - 279.53, y + .5 - 147.63])
ellipse = np.linalg.solve([[24.865, -25.677], [19.795, 11.214]], coordinates.reshape(2, -1))
distance = np.linalg.norm(ellipse, axis=0).reshape(height, width) / 10
pixels = np.stack([np.interp(distance, stops, srgb[:, c]) for c in range(3)], axis=-1)
glow = Image.new('RGB', (width, height + spill * 2))
glow.paste(Image.fromarray(np.uint8(np.rint(255 * pixels))), (0, spill))
path = Path(__file__).resolve().parents[1] / 'app/src/main/res/drawable-nodpi/profile_glow.webp'
glow.filter(ImageFilter.GaussianBlur(58.649)).save(path, lossless=True, method=6)

# Soft edges of the points bubble from ProfilePointsBubble. Render in a padded box
# because the final 2.656-pt blur extends beyond the 61 × 59.948 capsule.
from PIL import ImageChops, ImageDraw

scale, pad = 3, 10
w, h = 61, 59.948
shape = tuple(round(n * scale) for n in (w + 2*pad, h + 2*pad))
edges = tuple(round(n * scale) for n in (pad, pad, pad + w, pad + h))
mask = Image.new("L", shape)
ImageDraw.Draw(mask).rounded_rectangle(edges, radius=round(h*scale/2), fill=255)
surface = Image.new("RGBA", shape, (0, 0, 0, 0))
def put(rgb, alpha):
    layer = Image.new("RGBA", shape, rgb + (0,))
    layer.putalpha(alpha)
    surface.alpha_composite(layer)
put((189, 189, 189), mask.point(lambda a: round(a*.01)))
for opacity, blur, dx, dy in ((.29, 18.431/2, 5.977, 5.123), (1, 11.089/2, -.664, -3.985)):
    shadow = ImageChops.offset(ImageChops.invert(mask), round(dx*scale), round(dy*scale))
    shadow = ImageChops.multiply(mask, shadow.filter(ImageFilter.GaussianBlur(blur*scale)))
    put((255, 158, 255), shadow.point(lambda a: round(a*opacity)))
stroke = Image.new("L", shape)
ImageDraw.Draw(stroke).rounded_rectangle(edges, radius=round(h*scale/2), outline=51, width=round(.855*scale))
put((255, 255, 255), stroke)
surface = surface.convert('RGBa').filter(ImageFilter.GaussianBlur(2.656*scale)).convert('RGBA')
surface.putalpha(surface.getchannel("A").point(lambda a: round(a*.4)))
surface.save(path.with_name("profile_points.webp"), lossless=True, method=6)

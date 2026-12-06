"""Vanilla's buttons, sliders and text fields in Craftov's colours (#210, #221).

The client draws every button of its own screens (pause, options, the new-player briefing's dialog,
confirmations) from these nine-slice sprites, so while Craftov's pack is loaded they match the rest of
its UI: a dark raised plate with a hairline frame, an amber frame and a lifted plate under the pointer,
and a sunken, dimmer plate when disabled. Drawn at SCALE texels per GUI pixel; the .mcmeta keeps
vanilla's logical size and border, so the client scales them like any high-resolution pack.
"""
from PIL import Image, ImageDraw

import palette as P
from px import rgb

SCALE = 4


def _plate(w, h, fill, frame, inner=None, top=None, bottom=None):
    """A w x h GUI px plate (drawn SCALE times larger): fill, a 1 px frame, an optional inner 1 px
    highlight line along the top and a shade line along the bottom."""
    s = SCALE
    img = Image.new('RGBA', (w * s, h * s), rgb(fill))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w * s - 1, h * s - 1], outline=rgb(frame), width=s)
    if top is not None:
        d.rectangle([s, s, w * s - s - 1, 2 * s - 1], fill=rgb(top))
    if bottom is not None:
        d.rectangle([s, h * s - 2 * s, w * s - s - 1, h * s - s - 1], fill=rgb(bottom))
    if inner is not None:
        d.rectangle([s, s, s * 2 - 1, h * s - s - 1], fill=rgb(inner))
    return img


def nine_slice(w, h, border):
    b = border if isinstance(border, dict) else border
    return {'gui': {'scaling': {'type': 'nine_slice', 'width': w, 'height': h, 'border': b}}}


def sprites():
    """{relative path under textures/gui/sprites: (image, mcmeta)}."""
    out = {}
    out['widget/button'] = (_plate(200, 20, P.RAISED, P.LINE, top='#262D37', bottom='#11151A'), nine_slice(200, 20, 3))
    out['widget/button_highlighted'] = (_plate(200, 20, '#262D37', P.ACCENT, inner=P.ACCENT, top='#303846', bottom='#151A20'),
                                        nine_slice(200, 20, 3))
    out['widget/button_disabled'] = (_plate(200, 20, P.BG, '#20262E'), nine_slice(200, 20, 3))
    out['widget/slider'] = (_plate(200, 20, P.BG, P.LINE), nine_slice(200, 20, 1))
    out['widget/slider_highlighted'] = (_plate(200, 20, P.BG, P.ACCENT), nine_slice(200, 20, 1))
    handle_border = {'left': 2, 'top': 2, 'right': 2, 'bottom': 3}
    out['widget/slider_handle'] = (_plate(8, 20, P.MUTED, P.LINE, bottom='#6F7680'), nine_slice(8, 20, handle_border))
    out['widget/slider_handle_highlighted'] = (_plate(8, 20, P.ACCENT, '#8A6420', bottom='#B98A33'), nine_slice(8, 20, handle_border))
    out['widget/text_field'] = (_plate(200, 20, P.BG, P.LINE), nine_slice(200, 20, 1))
    out['widget/text_field_highlighted'] = (_plate(200, 20, P.BG, P.ACCENT), nine_slice(200, 20, 1))
    return out

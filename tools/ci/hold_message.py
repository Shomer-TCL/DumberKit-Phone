"""Theme-independent evidence of the transient hold-error message box."""

SAMPLE_X = (13, 16, 19, 221, 224, 227)
MESSAGE_Y = 202
BACKGROUND_Y = (96, 110, 124)


def message_box_visible(pixels, width, height):
    """Detect a uniform box at the expected edges, distinct from bare call background.

    The call controls and the clock are near the middle. Reference the bare
    background on the same left/right edges above them, not an absolute
    brightness threshold (the default light call screen is itself bright).
    """
    assert (width, height) == (240, 320), (width, height)
    assert len(pixels) == width * height * 4

    def rgb(x, y):
        offset = (y * width + x) * 4
        return pixels[offset:offset + 3]

    observed = [rgb(x, MESSAGE_Y) for x in SAMPLE_X]
    background = [tuple(sorted(rgb(x, y)[c] for y in BACKGROUND_Y)[1] for c in range(3))
                  for x in SAMPLE_X]
    # All of both ends must change from the unoccluded background; their
    # color must agree, since they are blank ends of the same message box.
    return (all(max(abs(a - b) for a, b in zip(fore, back)) >= 8
                for fore, back in zip(observed, background))
            and all(max(p[c] for p in observed) - min(p[c] for p in observed) <= 12
                    for c in range(3)))

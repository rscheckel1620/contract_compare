"""Map counterclockwise quarter-turn OCR boxes back to the uploaded pixel frame."""


def original_polygon(polygon, angle, width, height):
    if angle not in (0, 90, 180, 270):
        raise ValueError('Only quarter turns are supported')
    points = []
    for x, y in polygon:
        x, y = float(x), float(y)
        if angle == 90:
            x, y = width - 1 - y, x
        elif angle == 180:
            x, y = width - 1 - x, height - 1 - y
        elif angle == 270:
            x, y = y, height - 1 - x
        points.append([min(1, max(0, x / width)), min(1, max(0, y / height))])
    return points

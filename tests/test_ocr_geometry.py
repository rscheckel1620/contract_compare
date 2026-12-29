"""Verify inverse source coordinates against independent NumPy pixel rotations."""
import pathlib
import sys
import unittest
import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / 'ocr'))
from geometry import original_polygon


class OriginalCoordinateTest(unittest.TestCase):
    def test_every_pixel_round_trips_for_each_quarter_turn(self):
        source = np.arange(35).reshape(5, 7)
        for angle in (0, 90, 180, 270):
            rotated = np.rot90(source, angle // 90)
            for original_y, original_x in np.ndindex(source.shape):
                y, x = np.argwhere(rotated == source[original_y, original_x])[0]
                actual = original_polygon([[x, y]], angle, 7, 5)[0]
                self.assertAlmostEqual(actual[0], original_x / 7)
                self.assertAlmostEqual(actual[1], original_y / 5)


if __name__ == '__main__':
    unittest.main()

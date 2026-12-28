"""Host-only regression for the hold message's screen evidence."""
import unittest
from hold_message import message_box_visible, SAMPLE_X, MESSAGE_Y


class HoldMessageBoxTest(unittest.TestCase):
    def surface(self, background, box=None, ends=SAMPLE_X):
        # RGBA, as returned by Android's raw screencap.
        pixels = bytearray(bytes((*background, 255)) * (240 * 320))
        if box is not None:
            for x in ends:
                offset = (MESSAGE_Y * 240 + x) * 4
                pixels[offset:offset + 4] = bytes((*box, 255))
        return pixels

    def test_observed_plain_light_call_screen_is_not_a_message(self):
        # Exact six-edge background RGB from release and debug native artifacts.
        self.assertFalse(message_box_visible(self.surface((226, 236, 247)), 240, 320))

    def test_plain_dark_screen_is_not_a_message_either(self):
        self.assertFalse(message_box_visible(self.surface((32, 42, 52)), 240, 320))

    def test_contrasting_light_and_dark_boxes_are_messages(self):
        for background, box in (((226, 236, 247), (250, 250, 250)),
                                ((32, 42, 52), (245, 245, 245)),
                                ((226, 236, 247), (32, 32, 32))):
            self.assertTrue(message_box_visible(self.surface(background, box), 240, 320))

    def test_one_side_or_middle_control_cannot_count_as_box(self):
        self.assertFalse(message_box_visible(self.surface((226, 236, 247), (255, 255, 255), SAMPLE_X[:3]), 240, 320))


if __name__ == "__main__":
    unittest.main()

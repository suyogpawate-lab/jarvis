import unittest

from voice.tts_manager import _paplay_raw_audio_command


class TTSPlaybackContractTests(unittest.TestCase):
    def test_paplay_raw_audio_command_uses_the_requested_pcm_format(self):
        command = _paplay_raw_audio_command(sample_width=2, sample_rate=24000, channels=1)
        self.assertEqual(
            command,
            ["paplay", "--raw", "--channels=1", "--rate=24000", "--format=s16le"],
        )

    def test_unsupported_pcm_width_fails_before_starting_player(self):
        with self.assertRaisesRegex(RuntimeError, "Unsupported PCM sample width"):
            _paplay_raw_audio_command(sample_width=8, sample_rate=24000, channels=1)


if __name__ == "__main__":
    unittest.main()

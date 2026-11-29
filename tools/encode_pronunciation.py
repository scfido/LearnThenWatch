"""Encode development-only WAV files as small Android-compatible MP3 assets."""
import subprocess

import imageio_ffmpeg

FFMPEG = imageio_ffmpeg.get_ffmpeg_exe()


def encode_wav(source, destination):
    subprocess.run([FFMPEG, "-v", "error", "-y", "-i", str(source), "-af", "silenceremove=start_periods=1:start_duration=0.03:start_threshold=-55dB,apad=pad_dur=0.12", "-ar", "22050", "-ac", "1", "-b:a", "32k", "-write_xing", "0", "-map_metadata", "-1", str(destination)], check=True, capture_output=True)

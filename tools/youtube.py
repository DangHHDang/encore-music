"""YouTube for Encore Music, done on the laptop with yt-dlp: the phone's Android 4.3 cannot reach YouTube itself.

search(query)  -> [(id, seconds, title, channel)], the first results of a YouTube search
fetch(video)   -> path of an .m4a in the cache: the AAC audio YouTube sends, not re-encoded, put by ffmpeg into a
                  plain MP4 the phone's decoder reads, tagged with title, artist, album "YouTube" and a square cover

Needs, on the laptop:  pip install -U "yt-dlp[default]" mutagen imageio-ffmpeg
plus a JavaScript runtime for YouTube's player challenges (Node.js 20 or newer, or Deno).
yt-dlp runs as a separate process (not imported), so it is found even when serve.py runs under python -I.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import threading

ID = re.compile(r'^[A-Za-z0-9_-]{11}$')
CACHE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'yt_cache')
INSTALL = 'pip install -U "yt-dlp[default]" mutagen imageio-ffmpeg'


class Error(Exception):
    """A failure to show on the phone, in Vietnamese."""


_ffmpeg = None
_locks = {}
_locks_lock = threading.Lock()


def ffmpeg():
    """ffmpeg from the imageio-ffmpeg package, else one on PATH; None when neither is there."""
    global _ffmpeg
    if _ffmpeg is None:
        try:
            out = subprocess.run([sys.executable, '-c', 'import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())'],
                                 capture_output=True, timeout=30)
            path = out.stdout.decode('utf-8', 'replace').strip()
            _ffmpeg = path if out.returncode == 0 and os.path.isfile(path) else (shutil.which('ffmpeg') or '')
        except (OSError, subprocess.SubprocessError):
            _ffmpeg = shutil.which('ffmpeg') or ''
    return _ffmpeg or None


def js_runtimes():
    """The runtimes yt-dlp may use, those found on PATH: Deno is its default, Node.js is the usual one on Windows."""
    found = [name for name in ('deno', 'node') if shutil.which(name)]
    return ['--js-runtimes', ','.join(found)] if found else []


def yt_dlp(args, timeout):
    try:
        out = subprocess.run([sys.executable, '-m', 'yt_dlp', '--no-warnings', '--ignore-config'] + js_runtimes() + args,
                             capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise Error('YouTube trả lời quá chậm, thử lại sau.')
    err = out.stderr.decode('utf-8', 'replace')
    if out.returncode != 0:
        if 'No module named yt_dlp' in err:
            raise Error('Laptop chưa cài yt-dlp. Chạy: ' + INSTALL)
        lines = [line for line in err.splitlines() if 'ERROR' in line]
        print('yt-dlp:', err.strip()[-2000:], flush=True)
        raise Error('YouTube báo lỗi: ' + (lines[-1] if lines else err.strip()[-300:] or 'không rõ'))
    return out.stdout.decode('utf-8', 'replace')


def clean(s):
    """One line of text without tabs, for the phone's tab-separated list."""
    return re.sub(r'[\t\r\n]+', ' ', s or '').strip()


def search(query, count=15):
    query = clean(query)
    if not query:
        return []
    # A flat search reads only the result page: no video is opened, so it takes a second or two.
    out = yt_dlp(['--flat-playlist', '--dump-json', 'ytsearch%d:%s' % (count, query)], 60)
    results = []
    for line in out.splitlines():
        try:
            v = json.loads(line)
        except ValueError:
            continue
        vid = v.get('id') or ''
        if not ID.match(vid) or v.get('live_status') in ('is_live', 'is_upcoming'):
            continue
        channel = v.get('channel') or v.get('uploader') or ''
        results.append((vid, int(v.get('duration') or 0), clean(v.get('title')), clean(channel)))
    return results


def fetch(video):
    """The cached .m4a for a video id, downloading it first if needed; one download per id at a time."""
    if not ID.match(video):
        raise Error('Mã video không hợp lệ.')
    path = os.path.join(CACHE, video + '.m4a')
    with _locks_lock:
        lock = _locks.setdefault(video, threading.Lock())
    with lock:
        if os.path.isfile(path):
            return path
        ff = ffmpeg()
        if not ff:
            raise Error('Laptop chưa có ffmpeg. Chạy: ' + INSTALL)
        os.makedirs(CACHE, exist_ok=True)
        yt_dlp([
            '--no-playlist', '-f', 'bestaudio[ext=m4a]/bestaudio',
            '-x', '--audio-format', 'm4a', '--ffmpeg-location', ff,
            # Title and artist as YouTube Music names them when it knows the song, else the video's own.
            '--parse-metadata', '%(track,title)s:%(meta_title)s',
            '--parse-metadata', '%(artist,creator,uploader)s:%(meta_artist)s',
            '--replace-in-metadata', 'meta_artist', r' - Topic$', '',
            '--parse-metadata', '%(album|YouTube)s:%(meta_album)s',
            '--embed-metadata', '--embed-thumbnail', '--convert-thumbnails', 'jpg',
            # The 16:9 thumbnail cropped to its centre square, like an album cover.
            '--ppa', "ThumbnailsConvertor+ffmpeg_o:-c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"",
            '-o', os.path.join(CACHE, '%(id)s.%(ext)s'),
            'https://www.youtube.com/watch?v=' + video,
        ], 600)
        if not os.path.isfile(path):
            raise Error('yt-dlp chạy xong nhưng không thấy file nhạc.')
        return path

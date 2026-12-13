"""YouTube for Encore Music, done on the laptop with yt-dlp: the phone's Android 4.3 cannot reach YouTube itself.

search(query)  -> [(id, seconds, song, artist)], the first results of a YouTube search, titles tidied (see tidy)
fetch(video)   -> path of an .m4a in the cache: the AAC audio YouTube sends, not re-encoded, put by ffmpeg into a
                  plain MP4 the phone's decoder reads, tagged with the tidied song and artist, an album (YouTube
                  Music's, else the song's own name) and a square cover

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
import unicodedata
import urllib.request

ID = re.compile(r'^[A-Za-z0-9_-]{11}$')
CACHE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'yt_cache')
INSTALL = 'pip install -U "yt-dlp[default]" mutagen imageio-ffmpeg'
NOT_READY = 'YouTube chưa sẵn sàng, thử lại sau.'


class Error(Exception):
    """A failure to show on the phone, in Vietnamese. The phone sees only "YouTube": it never names the laptop.
    detail, when given, is what went wrong on the laptop, for its own log (serve.py prints it)."""

    def __init__(self, message, detail=None):
        super().__init__(message)
        self.detail = detail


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
            raise Error(NOT_READY, 'Laptop chưa cài yt-dlp. Chạy: ' + INSTALL)
        lines = [line for line in err.splitlines() if 'ERROR' in line]
        print('yt-dlp:', err.strip()[-2000:], flush=True)
        raise Error('YouTube báo lỗi: ' + (lines[-1] if lines else err.strip()[-300:] or 'không rõ'))
    return out.stdout.decode('utf-8', 'replace')


def clean(s):
    """One line of text without tabs, for the phone's tab-separated list."""
    return re.sub(r'[\t\r\n]+', ' ', s or '').strip()


# Words that only say what kind of upload it is ("OFFICIAL MUSIC VIDEO", "[MV]", "(Lyrics)", "Âm nhạc chính thức").
NOISE = {'official', 'music', 'video', 'mv', 'm', 'v', 'audio', 'lyric', 'lyrics', 'visualizer', '4k', 'hd', 'hq',
         'full', '1080p', '720p', 'vietsub', 'teaser', 'am', 'nhac', 'ban', 'chinh', 'thuc', 'lyrical'}
SEPARATORS = re.compile(r'\s+[|｜/]+\s+|\s*[|｜]\s*|\s+[-–—]\s+')
BRACKETS = re.compile(r'[(\[【]([^)\]】]*)[)\]】]')
CHANNEL_SUFFIX = re.compile(r'\s*(?:[-–]\s*topic|official(?:\s+channel)?|vevo|channel|tv)\s*$', re.I)
WORD = re.compile(r'[^\W_]+(?:[-\'][^\W_]+)*')


def plain(s):
    """Lower case without Vietnamese marks: "Âm Nhạc" -> "am nhac"."""
    s = unicodedata.normalize('NFD', s.replace('đ', 'd').replace('Đ', 'D'))
    return ''.join(c for c in s if not unicodedata.combining(c)).lower()


def fold(s):
    """Letters and digits only, to compare names: "Sơn Tùng M-TP" -> "sontungmtp"."""
    return ''.join(c for c in plain(s) if c.isalnum())


def words(s):
    return re.findall(r'[a-z0-9]+', plain(s))


def is_noise(s):
    w = words(s)
    return not w or all(x in NOISE for x in w)


def unshout(s):
    """ALL CAPS to Title Case, word by word. Kept as they are: a word with a digit (80s) and the short pieces of a
    hyphenated name (M-TP); "7-MINUTE" becomes "7-Minute"."""
    letters = [c for c in s if c.isalpha()]
    if not letters or any(c.islower() for c in letters):
        return s

    def word(m):
        w = m.group(0)
        if '-' in w:
            return '-'.join(p if len(p) <= 3 or any(c.isdigit() for c in p) else p[0] + p[1:].lower()
                            for p in w.split('-'))
        return w if any(c.isdigit() for c in w) else w[0] + w[1:].lower()
    return WORD.sub(word, s)


def artist_of(channel):
    """The channel's name without "Official", " - Topic", "VEVO" and the like."""
    name = channel.strip()
    while True:
        shorter = CHANNEL_SUFFIX.sub('', name)
        if shorter == name or not shorter:
            return name
        name = shorter


def tidy(title, channel):
    """(song, artist) from a video title such as "SƠN TÙNG M-TP | CHÚNG TA CỦA TƯƠNG LAI | OFFICIAL MUSIC VIDEO"
    by "Sơn Tùng M-TP Official": ("Chúng Ta Của Tương Lai", "Sơn Tùng M-TP")."""
    artist = artist_of(clean(channel))
    s = re.sub(r'(?:^|\s)#\S+', ' ', clean(title))
    s = BRACKETS.sub(lambda m: ' ' if is_noise(m.group(1)) else m.group(0), s)
    parts = [p.strip(' -–—|') for p in SEPARATORS.split(s)]
    parts = [p for p in parts if p and not is_noise(p) and not re.match(r'(?i)(prod\b|produced by)', p)]
    # A part that is the channel's own name is the artist, not the song; so is a first part the channel's name
    # starts with ("Đen - Mang Tiền Về Cho Mẹ" by "Đen Vâu").
    key = fold(artist)

    def is_artist(i, p):
        k = fold(p)
        return bool(key) and (k == key or (i == 0 and len(parts) > 1 and len(k) >= 3 and key.startswith(k)
                                           and plain(artist).startswith(plain(p) + ' ')))
    song = [p for i, p in enumerate(parts) if not is_artist(i, p)]
    # "Đen x JustaTee - Đi Về Nhà" by "Đen Vâu": a first part naming the channel's artist with others is the
    # credit, and becomes the artist.
    if len(song) == len(parts) > 1:
        names = re.split(r'(?i)\s+(?:x|&|ft\.?|feat\.?|và|with)\s+|\s*,\s*', parts[0])
        if len(names) > 1 and is_artist(0, names[0]):
            artist = parts[0]
            song = parts[1:]
    if not song:
        song = parts
    result = ' - '.join(unshout(p) for p in song).strip()
    return (re.sub(r'\s{2,}', ' ', result) or clean(title)), (artist or clean(channel))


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
        song, artist = tidy(v.get('title') or '', v.get('channel') or v.get('uploader') or '')
        results.append((vid, int(v.get('duration') or 0), song, artist))
    return results


def thumb(video):
    """A result's thumbnail (320x180 JPEG), kept in the cache; the phone crops it square itself."""
    if not ID.match(video):
        raise Error('Mã video không hợp lệ.')
    path = os.path.join(CACHE, 'thumbs', video + '.jpg')
    if not os.path.isfile(path):
        try:
            with urllib.request.urlopen('https://i.ytimg.com/vi/%s/mqdefault.jpg' % video, timeout=15) as r:
                data = r.read(2 * 1024 * 1024)
        except OSError as e:
            raise Error('Không tải được ảnh: %s' % e)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path + '.part', 'wb') as f:
            f.write(data)
        os.replace(path + '.part', path)
    return path


def retag(path):
    """Tidies the title and artist yt-dlp wrote (see tidy). The album is YouTube Music's when it named one,
    else the song itself, as for a single, so songs never pile up in one "YouTube" album (or one named after
    their folder). Run on every fetch, so songs cached by an older version are put right too."""
    try:
        from mutagen.mp4 import MP4
    except ImportError:
        raise Error(NOT_READY, 'Laptop chưa cài mutagen. Chạy: ' + INSTALL)
    m = MP4(path)
    tags = m.tags if m.tags is not None else {}
    first = lambda key: (tags.get(key) or [''])[0]
    song, artist = tidy(first('\xa9nam'), first('\xa9ART'))
    album = first('\xa9alb')
    if not album or album == 'YouTube':
        album = song
    if (song, artist, album) != (first('\xa9nam'), first('\xa9ART'), first('\xa9alb')):
        if m.tags is None:
            m.add_tags()
        m.tags['\xa9nam'], m.tags['\xa9ART'], m.tags['\xa9alb'] = [song], [artist], [album]
        m.save()


def fetch(video):
    """The cached .m4a for a video id, downloading it first if needed; one download per id at a time."""
    if not ID.match(video):
        raise Error('Mã video không hợp lệ.')
    path = os.path.join(CACHE, video + '.m4a')
    with _locks_lock:
        lock = _locks.setdefault(video, threading.Lock())
    with lock:
        if os.path.isfile(path):
            retag(path)
            return path
        ff = ffmpeg()
        if not ff:
            raise Error(NOT_READY, 'Laptop chưa có ffmpeg. Chạy: ' + INSTALL)
        os.makedirs(CACHE, exist_ok=True)
        # HLS audio first (234 high, 233 low: AAC, 128 kbps for 234, the same as the direct 140): its URLs need no
        # "n" challenge solved, which broke on 2026-12-13 when YouTube changed its player and yt-dlp's solver
        # failed, so the direct formats answered 403. The direct ones stay as the fallback for when HLS goes.
        error = None
        for formats in ('234/233', 'bestaudio[ext=m4a]/bestaudio'):
            for f in os.listdir(CACHE):
                if f.startswith(video + '.'):
                    os.remove(os.path.join(CACHE, f))  # a failed try's leftovers
            try:
                yt_dlp([
                    '--no-playlist', '-f', formats,
                    '-x', '--audio-format', 'm4a', '--ffmpeg-location', ff,
                    # Title and artist as YouTube Music names them when it knows the song, else the video's own.
                    '--parse-metadata', '%(track,title)s:%(meta_title)s',
                    '--parse-metadata', '%(artist,creator,uploader)s:%(meta_artist)s',
                    '--embed-metadata', '--embed-thumbnail', '--convert-thumbnails', 'jpg',
                    # The 16:9 thumbnail cropped to its centre square, like an album cover.
                    '--ppa', "ThumbnailsConvertor+ffmpeg_o:-c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"",
                    '-o', os.path.join(CACHE, '%(id)s.%(ext)s'),
                    'https://www.youtube.com/watch?v=' + video,
                ], 600)
                error = None
                break
            except Error as e:
                print('YouTube: định dạng %s không tải được: %s' % (formats, e.detail or e), flush=True)
                error = e
        if error:
            raise error
        if not os.path.isfile(path):
            raise Error('Không tải được bài này, thử bài khác.', 'yt-dlp chạy xong nhưng không thấy file nhạc.')
        retag(path)
        return path

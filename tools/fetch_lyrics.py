"""Finds lyrics on lrclib.net for the songs in a folder and saves them as .lrc files next to them.

    python fetch_lyrics.py <folder> [--force] [--dry-run]

For each MP3 without an .lrc of the same name, the song's title is cleaned of video-style extras ("| VIDEO
LYRIC", "(Bản Hot TikTok)", "Remix", the channel after "|" or " - ") and searched for. A result counts only
if its title matches; among those, one whose artist appears in the file's tags, that has synced lyrics and
whose length is closest wins. Synced (timed) lyrics are saved only when the song's length is within
SYNC_TOLERANCE_S of the result's, since a remix of a different length would show the wrong line at the wrong
time; otherwise the plain lyrics are saved and the app shows them without following the music.

Only the cleaned title (and nothing about the user) is sent to lrclib.net.
"""
import json
import os
import re
import sys
import unicodedata
import urllib.parse
import urllib.request

API = 'https://lrclib.net/api/search'
USER_AGENT = 'EncoreMusic-lyrics/1.0 (personal music player)'
SYNC_TOLERANCE_S = 3

# Words that describe the upload, not the song.
NOISE = re.compile(r'(?i)\b(video lyrics?|lyrics? video|official( music)? video|mv|audio|remix|ver(sion)?\.?|'
                   r'bản hot tiktok|hot tiktok|tiktok|nhạc hot|cover|live|karaoke|beat|lofi|lo-fi|speed up|'
                   r'sped up|slowed( \+ reverb)?)\b')


# ---- tags ----

def _syncsafe(b):
    return (b[0] << 21) | (b[1] << 14) | (b[2] << 7) | b[3]


def read_tags(path):
    """{'TIT2': title, 'TPE1': artist, ...} from the ID3v2 tag, and the byte offset where the audio starts."""
    tags = {}
    with open(path, 'rb') as f:
        head = f.read(10)
        if head[:3] != b'ID3':
            return tags, 0
        ver, size = head[3], _syncsafe(head[6:10])
        data = f.read(size)
    pos = 0
    while pos + 10 <= len(data):
        fid = data[pos:pos + 4]
        if not re.fullmatch(rb'[A-Z0-9]{4}', fid):
            break
        fsize = _syncsafe(data[pos + 4:pos + 8]) if ver == 4 else int.from_bytes(data[pos + 4:pos + 8], 'big')
        body = data[pos + 10:pos + 10 + fsize]
        if fid.startswith(b'T') and body:
            enc = {0: 'latin-1', 1: 'utf-16', 2: 'utf-16-be', 3: 'utf-8'}.get(body[0], 'latin-1')
            tags[fid.decode()] = body[1:].decode(enc, 'replace').replace('\x00', ' ').strip()
        pos += 10 + fsize
    return tags, 10 + size


# ---- length ----

BITRATES = {  # MPEG-1 Layer III and MPEG-2/2.5 Layer III, kbit/s
    1: [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],
    2: [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
}
RATES = {3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000]}


def mp3_seconds(path, audio_start):
    """The song's length from the first frame: the Xing/Info frame count if present, else the bitrate."""
    size = os.path.getsize(path)
    with open(path, 'rb') as f:
        f.seek(audio_start)
        buf = f.read(64 * 1024)
    for i in range(len(buf) - 4):
        if buf[i] != 0xFF or (buf[i + 1] & 0xE0) != 0xE0:
            continue
        version = (buf[i + 1] >> 3) & 3   # 3 = MPEG-1, 2 = MPEG-2, 0 = MPEG-2.5
        layer = (buf[i + 1] >> 1) & 3     # 1 = Layer III
        br_idx, sr_idx = buf[i + 2] >> 4, (buf[i + 2] >> 2) & 3
        if version == 1 or layer != 1 or br_idx in (0, 15) or sr_idx == 3:
            continue
        rate = RATES[version][sr_idx]
        samples = 1152 if version == 3 else 576
        mono = (buf[i + 3] >> 6) == 3
        side = (17 if mono else 32) if version == 3 else (9 if mono else 17)
        x = i + 4 + side
        if buf[x:x + 4] in (b'Xing', b'Info') and buf[x + 7] & 1:
            frames = int.from_bytes(buf[x + 8:x + 12], 'big')
            return frames * samples / rate
        kbps = BITRATES[1 if version == 3 else 2][br_idx]
        return (size - audio_start - 128) * 8 / (kbps * 1000)
    return None


# ---- matching ----

def fold(s):
    s = unicodedata.normalize('NFD', s or '')
    s = ''.join(ch for ch in s if unicodedata.category(ch) != 'Mn').replace('đ', 'd').replace('Đ', 'D')
    return re.sub(r'[^a-z0-9]+', ' ', s.lower()).strip()


def clean_title(raw):
    """The song name alone: first part before '|' or ' - ', without brackets or upload words."""
    t = re.split(r'\s*\|\s*|\s+-\s+', raw)[0]
    t = re.sub(r'[\(\[\{].*?[\)\]\}]', ' ', t)
    t = NOISE.sub(' ', t)
    return re.sub(r'\s+', ' ', t).strip()


def search(title):
    url = API + '?' + urllib.parse.urlencode({'track_name': title})
    req = urllib.request.Request(url, headers={'User-Agent': USER_AGENT})
    with urllib.request.urlopen(req, timeout=20) as r:
        return json.load(r)


def best_match(results, title, tag_text, seconds):
    want = fold(title)
    tags = fold(tag_text)
    picked, best = None, None
    for r in results:
        if r.get('instrumental') or not (r.get('syncedLyrics') or r.get('plainLyrics')):
            continue
        if fold(clean_title(r.get('trackName', ''))) != want:
            continue
        artist = fold(r.get('artistName', ''))
        artist_hit = bool(artist) and (artist in tags or any(p and p in tags for p in artist.split(' x ')))
        gap = abs(r['duration'] - seconds) if seconds and r.get('duration') else 999
        score = (artist_hit, bool(r.get('syncedLyrics')) and gap <= SYNC_TOLERANCE_S, -gap)
        if best is None or score > best:
            picked, best = r, score
    return picked


# ---- main ----

def main():
    sys.stdout.reconfigure(encoding='utf-8')
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    force, dry = '--force' in sys.argv, '--dry-run' in sys.argv
    if not args:
        print(__doc__)
        return
    for dirpath, _, names in os.walk(args[0]):
        for name in sorted(names):
            if not name.lower().endswith('.mp3'):
                continue
            path = os.path.join(dirpath, name)
            lrc = os.path.splitext(path)[0] + '.lrc'
            if os.path.exists(lrc) and not force:
                print('· %s: đã có .lrc, bỏ qua' % name)
                continue
            tags, audio_start = read_tags(path)
            raw = tags.get('TIT2') or os.path.splitext(name)[0]
            title = clean_title(raw)
            seconds = mp3_seconds(path, audio_start)
            try:
                results = search(title)
            except OSError as e:
                print('✗ %s: không kết nối được lrclib.net (%s)' % (name, e))
                continue
            match = best_match(results, title, ' '.join(tags.values()) + ' ' + name, seconds)
            if not match:
                print('✗ %s: không tìm thấy lời cho "%s" (%s)' % (name, title,
                      'lrclib.net không có bài này' if not results else
                      '%d kết quả nhưng không cái nào khớp tên bài' % len(results)))
                continue
            gap = abs(match['duration'] - seconds) if seconds and match.get('duration') else None
            synced = match.get('syncedLyrics') and gap is not None and gap <= SYNC_TOLERANCE_S
            body = match['syncedLyrics'] if synced else (match.get('plainLyrics') or
                                                         re.sub(r'(?m)^\[[\d:.]+\]\s*', '', match['syncedLyrics']))
            head = '[ti:%s]\n[ar:%s]\n[by:lrclib.net]\n' % (match['trackName'], match['artistName'])
            kind = 'chạy theo nhạc' if synced else 'lời thường'
            why = '' if synced else (' — bài dài %ds, bản trên lrclib %ds, lệch nên không dùng mốc thời gian'
                                     % (seconds or 0, match['duration']) if match.get('syncedLyrics') else
                                     ' — lrclib chỉ có lời thường')
            print('✓ %s: "%s" – %s (%s)%s' % (name, match['trackName'], match['artistName'], kind, why))
            if not dry:
                with open(lrc, 'w', encoding='utf-8', newline='\n') as f:
                    f.write(head + body.strip() + '\n')


if __name__ == '__main__':
    main()

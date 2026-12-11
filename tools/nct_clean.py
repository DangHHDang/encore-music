"""Removes NhacCuaTui's branding from MP3 tags, leaving the song's own title, artist and cover.

    python nct_clean.py <file or folder>...      clean in place and list what was removed

What goes: every ID3v2 frame that mentions NhacCuaTui (album "NhacCuaTui.com", the comment, the copyright, ...),
the ID3v1 fields that do, and the cover picture when it is NhacCuaTui's stock logo (white headphones on blue)
rather than real art. The audio is copied unchanged. tools/serve.py runs this on the transfer folder before the
phone downloads, so "Nhận nhạc từ laptop" receives clean files.
"""
import hashlib
import io
import os
import re
import sys

MARK = 'nhaccuatui'

# NhacCuaTui's stock cover, recognised by its exact bytes or, re-encoded, by its look (see _looks_like_logo).
LOGO_SHA1 = {'46fd7e6456898dd9a2844ee42bf186d01406360d'}
LOGO_AHASH = 0x30003c007e00ff01ff83ff83ffc3ffc3ff83ff01ff00fe007c0000000000000
LOGO_RGB = (76, 196, 226)

FRAME_ID = re.compile(rb'[A-Z0-9]{4}')


def _syncsafe(b):
    return (b[0] << 21) | (b[1] << 14) | (b[2] << 7) | b[3]


def _to_syncsafe(n):
    return bytes([(n >> 21) & 0x7F, (n >> 14) & 0x7F, (n >> 7) & 0x7F, n & 0x7F])


def _mentions_mark(body):
    """True if the frame's text names NhacCuaTui, whatever ID3 text encoding it uses."""
    texts = [body.decode('latin-1')]
    for offset in (0, 1):
        for enc in ('utf-16-le', 'utf-16-be'):
            texts.append(body[offset:].decode(enc, 'ignore'))
    return any(MARK in t.lower() for t in texts)


def _picture_data(body):
    """The image bytes of an APIC frame body, or None if it cannot be parsed."""
    enc = body[0]
    mime_end = body.find(b'\0', 1)
    if mime_end < 0 or mime_end + 2 > len(body):
        return None
    i = mime_end + 2  # skip the picture type byte
    if enc in (1, 2):  # UTF-16: description ends with a two-byte zero on an even boundary
        while i + 1 < len(body) and body[i:i + 2] != b'\0\0':
            i += 2
        return body[i + 2:] if i + 1 < len(body) else None
    end = body.find(b'\0', i)
    return body[end + 1:] if end >= 0 else None


def _looks_like_logo(data):
    try:
        from PIL import Image, ImageStat
    except ImportError:
        return False
    try:
        im = Image.open(io.BytesIO(data)).convert('RGB')
    except Exception:
        return False
    mean = ImageStat.Stat(im).mean
    if max(abs(a - b) for a, b in zip(mean, LOGO_RGB)) > 18:
        return False
    h = 0
    for v in _ahash_pixels(im):
        h = (h << 1) | v
    return bin(h ^ LOGO_AHASH).count('1') <= 24


def _ahash_pixels(im):
    from PIL import Image
    g = im.convert('L').resize((16, 16), Image.LANCZOS)
    px = list(g.tobytes())
    avg = sum(px) / len(px)
    return [1 if v > avg else 0 for v in px]


def _is_logo(data):
    return hashlib.sha1(data).hexdigest() in LOGO_SHA1 or _looks_like_logo(data)


def _clean_id3v2(head, f):
    """(new tag bytes, removed frame ids) for the tag at the start of f, or (None, why) if it is left alone."""
    if head[:3] != b'ID3':
        return None, []
    ver, flags = head[3], head[5]
    if ver not in (3, 4):
        return None, ['ID3v2.%d is not handled' % ver]
    if flags & 0xD0:  # unsynchronisation, extended header, footer: rare, and rewriting them risks the file
        return None, ['tag flags 0x%02x are not handled' % flags]
    size = _syncsafe(head[6:10])
    tag = f.read(size)
    if len(tag) < size:
        return None, ['tag is cut short']
    kept, removed, pos = [], [], 0
    while pos + 10 <= len(tag):
        fid = tag[pos:pos + 4]
        if fid == b'\0\0\0\0':
            break  # padding
        if not FRAME_ID.fullmatch(fid):
            return None, ['unreadable frame at byte %d' % pos]
        fsize = _syncsafe(tag[pos + 4:pos + 8]) if ver == 4 else int.from_bytes(tag[pos + 4:pos + 8], 'big')
        end = pos + 10 + fsize
        if end > len(tag):
            return None, ['frame %s runs past the tag' % fid.decode()]
        body = tag[pos + 10:end]
        if fid == b'APIC':
            data = _picture_data(body)
            drop = data is not None and _is_logo(data)
        else:
            drop = _mentions_mark(body)
        if drop:
            removed.append(fid.decode())
        else:
            kept.append(tag[pos:end])
        pos = end
    if not removed:
        return None, []
    frames = b''.join(kept)
    return b'ID3' + bytes([ver, 0, 0]) + _to_syncsafe(len(frames)) + frames, removed


def _clean_id3v1(tail):
    """(new 128-byte tag, removed field names); the tag is None when nothing changes."""
    if len(tail) != 128 or tail[:3] != b'TAG':
        return None, []
    t = bytearray(tail)
    removed = []
    # ID3v1.1 keeps the track number in the comment's last two bytes.
    comment_end = 125 if t[125] == 0 and t[126] != 0 else 127
    for name, a, b in (('v1 title', 3, 33), ('v1 artist', 33, 63), ('v1 album', 63, 93),
                       ('v1 comment', 97, comment_end)):
        if MARK in bytes(t[a:b]).decode('latin-1').lower():
            t[a:b] = bytes(b - a)
            removed.append(name)
    return (bytes(t) if removed else None), removed


def clean(path):
    """Cleans one MP3 in place. Returns the removed parts (empty if none) or raises OSError."""
    if not path.lower().endswith('.mp3'):
        return []
    with open(path, 'rb') as f:
        head = f.read(10)
        new_v2, removed = _clean_id3v2(head, f)
        if new_v2 is None and removed:
            raise OSError('left as is: ' + removed[0])
        old_v2_len = 10 + _syncsafe(head[6:10]) if new_v2 is not None else 0
        total = f.seek(0, os.SEEK_END)
        tail = b''
        if total >= 128:
            f.seek(total - 128)
            tail = f.read(128)
        new_v1, removed_v1 = _clean_id3v1(tail)
        removed = removed + removed_v1
        if not removed:
            return []
        f.seek(old_v2_len)
        audio = f.read(total - old_v2_len - (128 if new_v1 else 0))
    tmp = path + '.nct-tmp'
    with open(tmp, 'wb') as out:
        out.write(new_v2 if new_v2 is not None else b'')
        out.write(audio)
        if new_v1:
            out.write(new_v1)
    os.replace(tmp, path)
    return removed


def clean_tree(root, log=print):
    for dirpath, _, names in os.walk(root):
        for name in sorted(names):
            if not name.lower().endswith('.mp3'):
                continue
            full = os.path.join(dirpath, name)
            try:
                removed = clean(full)
            except OSError as e:
                log('NhacCuaTui: %s: %s' % (name, e))
                continue
            if removed:
                log('NhacCuaTui: đã dọn %s (%s)' % (name, ', '.join(removed)))


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    for arg in sys.argv[1:]:
        if os.path.isdir(arg):
            clean_tree(arg)
        else:
            print(arg, clean(arg) or 'không có gì để dọn')

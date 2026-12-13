"""Serves EncoreMusic.apk and a transfer folder to the BlackBerry, over the USB link or the home Wi-Fi.

    python serve.py <host> <port> <EncoreMusic.apk> <transfer folder>      (host 0.0.0.0: every network)

GET /                  page to download the APK (named on it by app and version, read with aapt2), the kept
                       newest kept build of each other app, music, lyrics and wallpapers in the browser
GET /api/info          "encore-music", then the laptop's IPv4 addresses, one per line: the phone keeps them to find
                       the laptop again on the Wi-Fi, whose address the router may change
GET /api/list          "size<TAB>path" per line: the music and .lrc files, for the app's bulk download
GET /music/<path>      one file from the transfer folder
GET /release/<name>    one of the APKs kept in release/, next to the build folder (such as the user version);
                       older builds go in release/old/, which is not served
GET /api/yt/search?q=  "id<TAB>seconds<TAB>song<TAB>artist" per line: a YouTube search (see youtube.py)
GET /api/yt/get?id=    the song's audio as a tagged .m4a, downloaded with yt-dlp first (can take half a minute)
                       Both answer 502 with a Vietnamese message in the body when something fails.
Only files found by walking the transfer folder are served; request paths are never joined onto disk paths.
Before music is listed or sent, NhacCuaTui's branding is removed from the MP3s in place (see nct_clean.py).
"""
import html
import http.server
import os
import re
import socket
import subprocess
import sys
import threading
import urllib.parse

# Vietnamese in the log must not end a request when the output goes to a file or pipe (Windows' code page there).
sys.stdout.reconfigure(encoding='utf-8', errors='replace')
# python -I leaves the script's folder off sys.path.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import nct_clean  # noqa: E402
import youtube  # noqa: E402

host, port, apk, media_dir = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
MUSIC = ('.mp3', '.m4a', '.m4b', '.aac', '.flac', '.ogg', '.oga', '.wav', '.lrc')
IMAGES = ('.png', '.jpg', '.jpeg')
TYPES = {'.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.m4b': 'audio/mp4', '.aac': 'audio/aac',
         '.flac': 'audio/flac', '.ogg': 'audio/ogg', '.oga': 'audio/ogg', '.wav': 'audio/wav',
         '.lrc': 'text/plain; charset=utf-8', '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg'}
apk_name = os.path.basename(apk)
release_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(apk))), 'release')


AAPT = r'D:\android\sdk\build-tools\35.0.1\aapt2.exe'
_badging = {}


def app_of(path):
    """(label, version) of an APK, read with aapt2 ("Encore Dev", "0.6.43"); cached while the file is unchanged."""
    st = os.stat(path)
    key = (path, st.st_mtime_ns, st.st_size)
    if key not in _badging:
        label, version = 'Encore Music', ''
        try:
            out = subprocess.run([AAPT, 'dump', 'badging', path], capture_output=True, timeout=20).stdout
            text = out.decode('utf-8', 'replace')
            m = re.search(r"application-label:'([^']*)'", text)
            v = re.search(r"versionName='([^']*)'", text)
            label, version = (m.group(1) if m else label), (v.group(1) if v else version)
        except (OSError, subprocess.SubprocessError):
            pass
        _badging[key] = (label, version)
    return _badging[key]


def version_key(name):
    """EncoreMusic-v2-0.6.41.apk -> (0, 6, 41), to sort the kept builds newest first."""
    return tuple(int(n) for n in re.findall(r'\d+', name.rsplit('-', 1)[-1]))


def releases():
    """File name -> absolute path of the APKs in the release folder."""
    if not os.path.isdir(release_dir):
        return {}
    return {f: os.path.join(release_dir, f) for f in sorted(os.listdir(release_dir)) if f.lower().endswith('.apk')}


def files(exts):
    """Relative path -> absolute path for files under media_dir with one of the extensions."""
    out = {}
    for root, _, names in os.walk(media_dir):
        for f in sorted(names):
            if f.lower().endswith(exts):
                full = os.path.join(root, f)
                out[os.path.relpath(full, media_dir).replace('\\', '/')] = full
    return dict(sorted(out.items()))


_clean_lock = threading.Lock()
_checked = {}  # path -> (mtime, size) when it was last found clean, so unchanged files are not read again


def clean_music():
    """Removes NhacCuaTui's album, comment, copyright and stock logo from the MP3s in the transfer folder."""
    with _clean_lock:
        for full in files(('.mp3',)).values():
            st = os.stat(full)
            if _checked.get(full) == (st.st_mtime_ns, st.st_size):
                continue
            try:
                removed = nct_clean.clean(full)
                if removed:
                    print('NhacCuaTui: đã dọn %s (%s)' % (os.path.basename(full), ', '.join(removed)), flush=True)
            except OSError as e:
                print('NhacCuaTui: %s: %s' % (os.path.basename(full), e), flush=True)
            st = os.stat(full)
            _checked[full] = (st.st_mtime_ns, st.st_size)


def items(entries):
    return ''.join(
        '<li><a href="/music/%s">%s</a> <small>%.1f MB</small></li>'
        % (urllib.parse.quote(rel), html.escape(rel), os.path.getsize(full) / 1048576)
        for rel, full in entries.items())


def page():
    music = files(MUSIC)
    images = files(IMAGES)
    music_html = items(music) or '<li><small>Chưa có bài nào. Chép nhạc vào %s rồi tải lại trang.</small></li>' \
        % html.escape(media_dir)
    image_html = ('<h3>Hình nền (%d)</h3><p><small>Tải về, mở trong Pictures rồi đặt làm hình nền.</small></p>'
                  '<ul>%s</ul>' % (len(images), items(images))) if images else ''
    # The newest kept build of each app (older ones live in release/old/, not listed). An app's kept build is left
    # out when the fresh build is the same app and at least as new, so the page never offers two of one app.
    label, version = app_of(apk)
    release_html = ''
    for tag, app, title in (('-v1-', 'Encore Music', 'Encore Music · bản cho người dùng'),
                            ('-v2-', 'Encore Dev', 'Encore Dev · bản thử')):
        names = sorted((f for f in releases() if tag in f), key=version_key, reverse=True)
        if not names or (app == label and version_key('x-' + version) >= version_key(names[0])):
            continue
        kept = names[0].rsplit('-', 1)[-1][:-4]
        release_html += ('<h3>%s</h3><p><a class="btn2" href="/release/%s">Tải %s %s</a></p>'
                         % (title, urllib.parse.quote(names[0]), html.escape(app), html.escape(kept)))
    build_html = ('<p><a class="btn" href="/%s?v=%s">Tải %s %s</a></p><p><small>Bản vừa build trên laptop.'
                  '</small></p>' % (apk_name, urllib.parse.quote(version), html.escape(label), html.escape(version)))
    return ('<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width">'
            '<title>Encore Music</title><style>body{background:#0e1014;color:#f2f3f5;font-family:sans-serif;padding:12px}'
            'a{color:#2bd9a0}li{margin:12px 0}small{color:#98a0ac}.btn{display:inline-block;padding:12px 22px;'
            'background:#2bd9a0;color:#0e1014;border-radius:22px;font-weight:bold;text-decoration:none}'
            '.btn2{display:inline-block;padding:9px 18px;border:1px solid #2bd9a0;border-radius:20px;'
            'text-decoration:none}</style>'
            '</head><body><h2>Encore Music</h2>%s%s'
            '<h3>Nhạc từ laptop (%d)</h3><p><small>Nhanh hơn: trong Encore Music, mở Trang chủ, bấm '
            '“Nhận nhạc từ laptop” để tải tất cả một lần.</small></p><ul>%s</ul>%s</body></html>'
            % (build_html, release_html, len(music), music_html, image_html)).encode('utf-8')


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        path = urllib.parse.unquote(self.path.split('?')[0])
        if path == '/' + apk_name:
            # Named by app and version ("EncoreDev-0.6.43.apk"), so the phone keeps no stale copy of the same name.
            label, version = app_of(apk)
            name = label.replace(' ', '') + ('-' + version if version else '') + '.apk'
            self.send_bytes(open(apk, 'rb').read(), 'application/vnd.android.package-archive', name)
        elif path.startswith('/release/') and path[len('/release/'):] in releases():
            name = path[len('/release/'):]
            self.send_file(releases()[name], 'application/vnd.android.package-archive', name)
        elif path in ('/', '/index.html'):
            clean_music()
            self.send_bytes(page(), 'text/html; charset=utf-8')
        elif path == '/api/info':
            self.send_bytes(('encore-music\n' + ''.join(a + '\n' for a in addresses())).encode('utf-8'),
                            'text/plain; charset=utf-8', quiet=True)
        elif path == '/api/list':
            clean_music()
            body =''.join('%d\t%s\n' % (os.path.getsize(full), rel) for rel, full in files(MUSIC).items())
            self.send_bytes(body.encode('utf-8'), 'text/plain; charset=utf-8')
        elif path.startswith('/music/'):
            clean_music()
            served = files(MUSIC + IMAGES)
            rel = path[len('/music/'):]
            if rel not in served:
                self.send_error(404)
                return
            self.send_file(served[rel], TYPES.get(os.path.splitext(rel)[1].lower(), 'application/octet-stream'),
                           os.path.basename(rel))
        elif path == '/api/yt/thumb':
            vid = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query).get('id', [''])[0]
            try:
                with open(youtube.thumb(vid), 'rb') as f:
                    self.send_bytes(f.read(), 'image/jpeg', quiet=True)
            except youtube.Error as e:
                self.send_bytes(str(e).encode('utf-8'), 'text/plain; charset=utf-8', status=502)
        elif path in ('/api/yt/search', '/api/yt/get'):
            query = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
            try:
                if path == '/api/yt/search':
                    q = query.get('q', [''])[0]
                    print('YouTube: tìm “%s”' % q, flush=True)
                    body = ''.join('%s\t%d\t%s\t%s\n' % r for r in youtube.search(q))
                    self.send_bytes(body.encode('utf-8'), 'text/plain; charset=utf-8')
                else:
                    vid = query.get('id', [''])[0]
                    print('YouTube: lấy %s' % vid, flush=True)
                    self.send_file(youtube.fetch(vid), 'audio/mp4', vid + '.m4a')
            except youtube.Error as e:
                print('YouTube:', e.detail or e, flush=True)
                self.send_bytes(str(e).encode('utf-8'), 'text/plain; charset=utf-8', status=502)
        else:
            self.send_error(404)

    def log_request(self, code='-', size='-'):
        if not getattr(self, 'quiet', False):
            super().log_request(code, size)

    def send_bytes(self, body, ctype, download_name=None, status=200, quiet=False):
        self.quiet = quiet  # thumbnails come fifteen at a time: they would bury the rest of the log
        self.send_response(status)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        if download_name:
            self.send_header('Content-Disposition', 'attachment; filename="%s"' % download_name)
        self.end_headers()
        self.wfile.write(body)
        if not quiet:
            print('served', self.path, 'to', self.client_address[0], flush=True)

    def send_file(self, full, ctype, name):
        self.send_response(200)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(os.path.getsize(full)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Disposition', "attachment; filename*=UTF-8''%s" % urllib.parse.quote(name))
        self.end_headers()
        with open(full, 'rb') as f:
            while True:
                chunk = f.read(65536)
                if not chunk:
                    break
                self.wfile.write(chunk)
        print('served file', name, 'to', self.client_address[0], flush=True)


def addresses():
    """This laptop's IPv4 addresses on its networks (the USB link's 169.254 one left out: it changes each time)."""
    try:
        found = {info[4][0] for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)}
    except OSError:
        return []
    return sorted(a for a in found if not a.startswith(('127.', '169.254.')))


print('listening on http://%s:%d/' % (host, port), flush=True)
http.server.ThreadingHTTPServer((host, port), Handler).serve_forever()

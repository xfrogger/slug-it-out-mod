"""Builds a modded APK from your own copy of Slugterra: Slug It Out! 2.9.3.

Usage: python patch.py <original.apk> normal|infinite-coins
Needs: Python 3.8+, Java 11+, Android SDK build-tools (ANDROID_HOME, or BUILD_TOOLS pointing at the build-tools folder).
"""
import hashlib, os, pathlib, shutil, struct, subprocess, sys, zipfile

if len(sys.argv) != 3 or sys.argv[2] not in ('normal', 'infinite-coins'): sys.exit(__doc__)
src, mode = sys.argv[1:]
HERE = pathlib.Path(__file__).resolve().parent
dex, bridge = HERE / 'bin/classes.dex', HERE / 'bin/libslugbridge.so'
SHA256 = '399203245dec22831c74ae558785a04415c62c0ccd93891063164edbe88f4b0b'
PKG = 'com.nerdcorps.slugitout'
# different packages, so the two versions never share a save and the original game stays installed
NEW = {'normal': 'com.nerdcorps.slugbase1', 'infinite-coins': 'com.nerdcorps.slugsoldi'}[mode]

def build_tools():
    if os.environ.get('BUILD_TOOLS'): return pathlib.Path(os.environ['BUILD_TOOLS'])
    for v in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        found = [p for p in pathlib.Path(os.environ.get(v) or 'missing').glob('build-tools/*') if (p / 'lib/apksigner.jar').exists()]
        if found: return max(found, key=lambda p: [int(x) for x in p.name.split('-')[0].split('.') if x.isdigit()])
    sys.exit('Android SDK build-tools not found: set ANDROID_HOME or BUILD_TOOLS.')

def java(name):
    home = os.environ.get('JAVA_HOME')
    return str(pathlib.Path(home) / 'bin' / name) if home else shutil.which(name) or sys.exit(f'{name} not found: install Java 11+ or set JAVA_HOME.')

tools, java_, keytool = build_tools(), java('java'), java('keytool')
h = hashlib.sha256()
with open(src, 'rb') as f:
    while b := f.read(1 << 22): h.update(b)
if h.hexdigest() != SHA256: sys.exit(f'Unsupported APK.\nExpected SHA-256: {SHA256}\nYours:            {h.hexdigest()}')
out = pathlib.Path(f'Slug-It-Out-{mode}.apk')
raw, aligned = out.with_suffix('.raw'), out.with_suffix('.aligned')

def sub(d, a, b, minimum=1):
    """Same-length replacement in UTF-8 and UTF-16."""
    assert len(a) == len(b), (a, b)
    n = 0
    for enc in ('utf-8', 'utf-16-le'):
        n += d.count(a.encode(enc)); d = d.replace(a.encode(enc), b.encode(enc))
    assert n >= minimum, a
    return d

def manifest(d):
    d = sub(d, PKG, NEW)
    d = sub(d, 'com.apportable.activity.VerdeActivity', 'com.apportable.activity.PatchActivity')
    # targetSdkVersion: resource 0x01010270, integer 22 -> 24 (the minimum Android 15 accepts)
    d = bytearray(d); p = 8; ids = []; done = 0
    while p < len(d):
        t, h, s = struct.unpack_from('<HHI', d, p)
        if t == 0x180: ids = struct.unpack_from('<%dI' % ((s - 8) // 4), d, p + 8)
        if t == 0x102:
            for i in range(struct.unpack_from('<H', d, p + 28)[0]):
                q = p + 36 + 20 * i; k = struct.unpack_from('<I', d, q + 4)[0]
                if k < len(ids) and ids[k] == 0x01010270:
                    assert struct.unpack_from('<I', d, q + 16)[0] == 22
                    struct.pack_into('<I', d, q + 16, 24); done += 1
        p += s
    assert done == 1
    return bytes(d)

def libsystem(d):
    """Text relocations -> writable segment: allowed with targetSdk 24-25."""
    d = bytearray(d); ph, = struct.unpack_from('<I', d, 28); es, n = struct.unpack_from('<HH', d, 42); hit = 0
    for i in range(n):
        q = ph + i * es; t, off, _, _, size, _, fl, _ = struct.unpack_from('<8I', d, q)
        if t == 1 and fl & 1: struct.pack_into('<I', d, q + 24, fl | 2)
        if t == 2:
            for e in range(off, off + size, 8):
                tag, v = struct.unpack_from('<II', d, e)
                if tag == 22: struct.pack_into('<II', d, e, 21, 0); hit += 1
                if tag == 30 and v & 4: struct.pack_into('<I', d, e + 4, v & ~4); hit += 1
    assert hit
    return bytes(d)

def application(d):
    """-[ProfileSave_37 coins]: the supported source APK always returns 5242880."""
    cheat = bytes.fromhex('0506a0e31eff2fe1'); b = bytearray(d)
    # also CoinDisplay, ProductInfo and CoinBreakdownEntry: unless restored, every reward is worth 5242880 coins
    for at, real in ((0x4c1340, '10109fe510209fe5'), (0x360024, '14109fe514209fe5'), (0x38df14, '10109fe510209fe5'), (0x4c2a68, '10109fe510209fe5')):
        assert d[at:at + 8] == cheat and d[at + 8:at + 16] == bytes.fromhex('01108fe0011092e7')
        if mode != 'infinite-coins': b[at:at + 8] = bytes.fromhex(real)
    return bytes(b)

def coregraphics(d):
    a, b = b'/sdcard/system_fonts.xml\0', b'/proc/self/fd/200\0'
    assert d.count(a) == 1
    return d.replace(a, b.ljust(len(a), b'\0'))

def needed_icu(d):
    # from targetSdk 23 "libicu.so" resolves to the system one first (Android 12+): the other libraries use the copy libicv.so
    return d.replace(b'\0libicu.so\0', b'\0libicv.so\0')

EDIT = {'AndroidManifest.xml': manifest,
        'resources.arsc': lambda d: sub(d, PKG, NEW),
        'lib/armeabi/libSystem.so': libsystem, 'lib/armeabi/libApplication.so': application,
        'lib/armeabi/libCoreGraphics.so': coregraphics}
with zipfile.ZipFile(src) as z, zipfile.ZipFile(raw, 'w') as o:
    left = set(EDIT)
    for i in z.infolist():
        if i.filename.startswith('META-INF/') and i.filename.endswith(('.SF', '.RSA', 'MANIFEST.MF')): continue
        # the game reads lib/armeabi; some phones install only if armeabi-v7a exists (same code)
        names = [i.filename]
        if i.filename.startswith('lib/armeabi/'): names.append(i.filename.replace('lib/armeabi/', 'lib/armeabi-v7a/'))
        if i.filename == 'lib/armeabi/libicu.so': names += [x.replace('libicu', 'libicv') for x in names]
        edited = EDIT[i.filename](z.read(i)) if i.filename in EDIT else None
        if i.filename.startswith('lib/'): edited = needed_icu(edited or z.read(i))
        left.discard(i.filename)
        for name in names:
            n = zipfile.ZipInfo(name, i.date_time); n.compress_type = i.compress_type
            if edited is not None:
                o.writestr(n, edited, compresslevel=1); continue
            n.file_size = i.file_size
            with z.open(i) as r, o.open(n, 'w') as w:
                while b := r.read(1 << 22): w.write(b)
    assert not left, left
    o.write(dex, 'classes2.dex', zipfile.ZIP_DEFLATED)
    for abi in ('armeabi', 'armeabi-v7a'): o.write(bridge, f'lib/{abi}/libslugbridge.so', zipfile.ZIP_DEFLATED)

key = HERE / 'my-signing-key.keystore' # created on first use: keep it, updates must be signed with the same key
if not key.exists():
    subprocess.run([keytool, '-genkeypair', '-keystore', str(key), '-storepass', 'android', '-keypass', 'android', '-alias', 'mod', '-keyalg', 'RSA',
                    '-keysize', '2048', '-validity', '10000', '-dname', 'CN=SlugItOutMod'], check=True)
subprocess.run([str(tools / ('zipalign.exe' if os.name == 'nt' else 'zipalign')), '-f', '4', str(raw), str(aligned)], check=True)
subprocess.run([java_, '-jar', str(tools / 'lib/apksigner.jar'), 'sign', '--ks', str(key), '--ks-pass', 'pass:android', '--min-sdk-version', '24',
                '--v4-signing-enabled', 'false', '--out', str(out), str(aligned)], check=True)
raw.unlink(); aligned.unlink()
print(f'Done: {out.resolve()}')

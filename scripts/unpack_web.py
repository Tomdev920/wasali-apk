"""Extract static site assets only, without symlinks or paths outside the asset root."""
from pathlib import Path, PurePosixPath
from zipfile import ZipFile
import shutil
import stat
import sys

archive, destination = sys.argv[1:]
root = Path(destination)
with ZipFile(archive) as z:
    entries = z.infolist()
    if len(entries) > 5000 or sum(e.file_size for e in entries) > 150 * 1024 * 1024:
        raise SystemExit('ZIP exceeds the expanded size or file-count limit.')
    for e in entries:
        path = PurePosixPath(e.filename)
        if not path.parts or path.is_absolute() or '..' in path.parts or '\\' in e.filename:
            raise SystemExit('ZIP contains an invalid path.')
        kind = stat.S_IFMT(e.external_attr >> 16)
        if kind not in (0, stat.S_IFREG, stat.S_IFDIR):
            raise SystemExit('ZIP contains a non-regular file.')
        if any(part in ('__MACOSX', '.DS_Store', '.git', '.env') or part.startswith('.env.') for part in path.parts):
            continue
        target = root.joinpath(*path.parts)
        if e.is_dir():
            target.mkdir(parents=True, exist_ok=True)
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        with z.open(e) as source, target.open('xb') as sink:
            shutil.copyfileobj(source, sink)
while not (root / 'index.html').is_file():
    children = list(root.iterdir())
    if len(children) != 1 or not children[0].is_dir():
        break
    inner = children[0]
    for path in inner.iterdir():
        path.rename(root / path.name)
    inner.rmdir()
if not (root / 'index.html').is_file():
    pages = sorted((p for p in root.iterdir() if p.is_file() and p.suffix.lower() in ('.html', '.htm')),
                   key=lambda p: (p.stem.lower() != 'index', p.name))
    if not pages:
        raise SystemExit('Put index.html or another HTML page at the site root in the ZIP.')
    shutil.copyfile(pages[0], root / 'index.html')

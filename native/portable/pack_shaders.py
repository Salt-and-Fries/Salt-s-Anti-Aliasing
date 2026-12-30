"""Pack the corrected Windows SDK's generated Vulkan shader headers for all POSIX builds."""
import gzip
import hashlib
from pathlib import Path
import sys
import tarfile

source = Path(sys.argv[1]) / 'sdk/src/backends/shaders/vk'
headers = sorted(source.glob('ffx_fsr*.h'))
if len(headers) != 452:
    raise ValueError('Expected the complete FSR 2 and FSR 3.1 shader set in a clean SDK build')
dest = Path(__file__).with_name('shaders.tar.gz')
with dest.open('wb') as stream, gzip.GzipFile(filename='', fileobj=stream, mode='wb', mtime=0) as compressed:
    with tarfile.open(fileobj=compressed, mode='w') as archive:
        for path in headers:
            entry = tarfile.TarInfo(path.name)
            entry.size = path.stat().st_size
            with path.open('rb') as header:
                archive.addfile(entry, header)
print(hashlib.sha256(dest.read_bytes()).hexdigest())

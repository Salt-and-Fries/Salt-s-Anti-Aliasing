"""Build FSR 2 and 3 for the current Linux or macOS host using the pinned AMD SDK."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile

HERE = Path(__file__).resolve().parent
SDK = 'c6efa6bf7f2027b3ec94f28578bb5965eabb9e55'
SHADERS = '9da7c354bb6bbee6aa2c0dbbb698cfdff1933f0c35e2d98509bdc0170a475366'


def unpack(archive, dest):
    with tarfile.open(archive) as src:
        for entry in src:
            if (entry.isfile() and not Path(entry.name).is_absolute()
                    and '..' not in Path(entry.name).parts):
                target = dest / entry.name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(src.extractfile(entry).read())


def build():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('sdk', type=Path, help='FidelityFX SDK git checkout')
    parser.add_argument('out', type=Path)
    parser.add_argument('--headers', default='/usr/include', type=Path)
    args = parser.parse_args()
    if sys.platform not in ('darwin', 'linux'):
        parser.error('Use the Windows project on Windows')
    apple = sys.platform == 'darwin'
    arch = {'aarch64': 'arm64', 'arm64': 'arm64', 'x86_64': 'x86_64'}[platform.machine()]
    dest = args.out.resolve() / (('macos-' if apple else 'linux-') + arch)
    dest.mkdir(exist_ok=True, parents=True)
    jni = Path(os.environ['JAVA_HOME']) / 'include'
    if not (args.headers / 'vulkan/vulkan.h').is_file():
        parser.error('Missing Vulkan headers')
    archive = HERE / 'shaders.tar.gz'
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SHADERS:
        raise ValueError('Incorrect AMD shader inputs')
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)

        def run(*args):
            subprocess.run(args, cwd=root, check=True)

        run('git', '-C', args.sdk.resolve(), 'archive', '--format=tar', '-o', root/'sdk.tar',
            SDK, 'sdk/include', 'sdk/src', 'ffx-api/src', 'ffx-api/include')
        unpack(root/'sdk.tar', root)
        unpack(archive, root/'shaders')
        shutil.copytree(HERE.parent/'fsr_bridge/src', root/'bridge')
        for path in (root/"bridge").glob("*"):
            path.write_bytes(path.read_bytes().replace(b"\r\n", b"\n"))
        for patch in ('sdk', 'api', 'bridge'):
            run('git', 'apply', '--whitespace=nowarn', *(['--directory=bridge'] if patch == 'bridge' else []),
                HERE / (patch + '.patch'))

        common = [os.environ.get('CXX', 'clang++'), '-std=c++20', '-fPIC', '-O2', '-DNDEBUG',
                  '-fvisibility=hidden', '-fvisibility-inlines-hidden', '-Iffx-api/include',
                  '-I' + str(args.headers.resolve()), '-pthread']
        if apple:
            common += ['-mmacosx-version-min=12.0']
        flags = ['-Iffx-api/src', '-Isdk/include', '-Isdk/include/FidelityFX/host', '-Isdk/src/shared',
                 '-Isdk/src/backends/shared', '-Isdk/src/components', '-Ishaders', '-Isdk/include/FidelityFX/gpu',
                 '-Isdk/include/FidelityFX/gpu/fsr3upscaler', '-include', HERE/'compat.h', '-include', HERE/'dispatch.h',
                 '-DFFX_GCC', '-DFFX_SDK_DEFAULT_CONTEXT_SIZE=(1024 * 256)', '-DFFX_FSR3UPSCALER',
                 '-DFFX_FSR2', '-DFFX_BACKEND_VK', '-Wno-deprecated-declarations', '-Wno-unused-value']
        units = [*sorted((root/'sdk/src/shared').glob('*.cpp')), HERE/'providers.cpp',
                 root/'sdk/src/backends/vk/ffx_vk.cpp', root/'sdk/src/backends/shared/ffx_shader_blobs.cpp']
        for component in ('fsr2', 'fsr3upscaler'):
            units.extend([root/f'sdk/src/components/{component}/ffx_{component}.cpp',
                          root/f'sdk/src/backends/shared/blob_accessors/ffx_{component}_shaderblobs.cpp'])
        units.extend(root/f'ffx-api/src/{name}.cpp' for name in
                     ('ffx_api', 'backends', 'ffx_provider_fsr2', 'ffx_provider_fsr3upscale', 'validation'))

        def compile_unit(unit):
            obj = unit.stem + '.o'
            run(*common, *flags, '-c', unit, '-o', obj)
            return obj

        def link(name, *files):
            filename = 'lib' + name + ('.dylib' if apple else '.so')
            options = (['-dynamiclib', '-Wl,-install_name,@rpath/' + filename] if apple else
                       ['-shared', '-ldl', '-Wl,-z,defs,-z,relro,-z,now', '-Wl,-soname,' + filename])
            run(*common, *files, *options, '-o', filename)
            if apple:
                run('strip', '-x', filename)
                run('codesign', '--force', '--sign', '-', '--timestamp=none', filename)
                run('codesign', '--verify', '--strict', filename)
            else:
                run('strip', '--strip-unneeded', filename)
            shutil.copyfile(root/filename, dest/filename)
            print(hashlib.sha256((dest/filename).read_bytes()).hexdigest(), filename)

        with ThreadPoolExecutor(max_workers=min(os.cpu_count() or 2, 6)) as pool:
            objects = list(pool.map(compile_unit, units))
        link('amd_fidelityfx_vk', *objects)
        link('salts_fsr_bridge', '-I' + str(jni), '-I' + str(jni/sys.platform),
             '-DSALTS_FSR_WITH_FFX_SDK=1', 'bridge/salts_fsr_bridge.cpp')


if __name__ == '__main__':
    build()

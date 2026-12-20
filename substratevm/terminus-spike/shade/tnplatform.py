"""Platform helpers shared by the build scripts and the plug-in launcher (Linux, macOS and Windows)."""
import os
import platform
import re
import shlex
import shutil
import subprocess
import sys

WINDOWS = os.name == 'nt'


def exe(path):
    """An executable path: adds .exe on Windows."""
    return path + '.exe' if WINDOWS and not path.lower().endswith(('.exe', '.cmd', '.bat')) else path


def tool(home, name):
    """A program in HOME/bin: NAME, NAME.exe or NAME.cmd, whichever exists."""
    base = os.path.join(home, 'bin', name)
    if WINDOWS:
        for suffix in ('.exe', '.cmd', '.bat'):
            if os.path.exists(base + suffix):
                return base + suffix
    return base


def platform_dir():
    """The directory name Native Image uses for this platform, such as linux-amd64 or windows-amd64."""
    system = {'linux': 'linux', 'darwin': 'darwin', 'windows': 'windows'}.get(platform.system().lower(), platform.system().lower())
    machine = platform.machine().lower()
    arch = {'x86_64': 'amd64', 'amd64': 'amd64', 'aarch64': 'aarch64', 'arm64': 'aarch64'}.get(machine, machine)
    return f'{system}-{arch}'


def shared_library_pattern():
    return '*.dll' if WINDOWS else '*.dylib' if sys.platform == 'darwin' else '*.so'


def mx_command():
    """The command that runs mx: $MX, then mx on the PATH, then ~/mx/mx."""
    mx = os.environ.get('MX') or shutil.which('mx') or os.path.expanduser(os.path.join('~', 'mx', 'mx'))
    if WINDOWS and not mx.lower().endswith(('.cmd', '.bat', '.exe')):
        if os.path.exists(mx + '.cmd'):
            return [mx + '.cmd']
        if os.path.exists(os.path.join(os.path.dirname(mx), 'mx.py')):
            return [sys.executable, os.path.join(os.path.dirname(mx), 'mx.py')]
    return [mx]


def default_jdk():
    return os.path.expanduser(os.path.join('~', '.mx', 'jdks', 'labsjdk-ce-latest-jvmci-25.7-b28_amd64'))


def same_path(a, b):
    return os.path.normcase(os.path.realpath(a)) == os.path.normcase(os.path.realpath(b))


def driver_command(output, java):
    """The builder command that `native-image --verbose --dry-run` printed, as a list that starts with JAVA.

    The driver quotes arguments POSIX-style on every platform (SubstrateUtil.getShellCommandString), so
    Windows paths with backslashes arrive single-quoted and shlex reads them unchanged. Environment
    assignments before the java executable are skipped. Returns None if there is no such command."""
    text = output.replace('\r\n', '\n')
    start = text.find('Executing [')
    if start < 0:
        return None
    end = text.find('\n]', start)
    body = text[text.index('\n', start) + 1:end if end >= 0 else len(text)].replace('\\\n', ' ')
    tokens = shlex.split(body)
    candidates = {os.path.normcase(os.path.realpath(p)) for p in (java, exe(java)) if os.path.exists(p)}
    for i, t in enumerate(tokens):
        if os.path.normcase(os.path.realpath(t)) in candidates if os.path.isabs(t) else False:
            return tokens[i:]
    return None


ARGFILE_SPECIAL = re.compile(r'[\s"\'#]')


def argfile_quote(arg):
    """Quotes an argument for a java or native-image @argfile: backslashes are escapes only inside quotes."""
    if arg and not ARGFILE_SPECIAL.search(arg):
        return arg
    return '"' + arg.replace('\\', '\\\\').replace('"', '\\"').replace('\n', '\\n').replace('\r', '\\r').replace('\t', '\\t') + '"'


def write_argfile(path, args):
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(argfile_quote(a) for a in args) + '\n')


def run(command, **kwargs):
    """Runs a command and stops this script if it fails."""
    result = subprocess.run(command, **kwargs)
    if result.returncode != 0:
        sys.exit(f'failed ({result.returncode}): {shlex.join(str(c) for c in command)[:500]}')
    return result
